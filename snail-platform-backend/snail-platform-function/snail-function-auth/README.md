# snail-function-auth

认证业务模块：怎么证明你是谁的完整实现——四条登录链（密码/短信/第三方扫码/单点签到）、
多账号选择、三套验证码体系、防爆破计数、注册与忘记密码、JWT 签发接线。
它只负责“怎么取得身份”，令牌校验、权限判定与用户数据分别归框架层和系统模块。

- 所属工程：[`snail-platform-backend`](../../pom.xml)（Maven 三层：framework / function / start）
- 基础包名：`com.snail.platform.function.auth`
- 版本：`0.0.1` ｜ License：[MIT](../../../LICENSE)

## 目录

- [这个模块负责什么](#这个模块负责什么)
- [在平台中的位置](#在平台中的位置)
- [包结构](#包结构)
- [整体设计](#整体设计)
  - [端点与认证边界](#端点与认证边界)
  - [四条登录链](#四条登录链)
  - [多账号选择（pick）机制](#多账号选择pick机制)
  - [登录端坐标与分端统计](#登录端坐标与分端统计)
  - [验证码生命周期](#验证码生命周期)
  - [防爆破与失败分类](#防爆破与失败分类)
  - [令牌与吊销模型](#令牌与吊销模型)
  - [多租户旁路与日志归属](#多租户旁路与日志归属)
  - [防枚举口径](#防枚举口径)
- [详细设计：按类](#详细设计按类)
- [存储与键约定](#存储与键约定)
- [接口契约](#接口契约)
- [使用方式](#使用方式)
- [验证手段](#验证手段)
- [已知边界与注意事项](#已知边界与注意事项)

## 这个模块负责什么

**负责**：

- 四条登录链：密码登录（图形码人机闸）、短信登录（多账号跨租户定位）、第三方扫码登录
  （钉钉/飞书/企业微信，state 防 CSRF + JIT 手机号绑定）、单点签到（`ssoCheckIn`）；
- 多账号选择（pick）：验证码在首次调用即核销，`pickKey` 一次性凭证是“已验真”的唯一证明；
- 三套验证码：图形码（登录/发码人机闸）、短信码（登录/注册/找回三场景）、邮件码（找回邮箱通道）；
- 防爆破：凭证锁定（IP+主体）、验证码失败桶、发送三道限流（间隔/手机号日额/IP 日额）、
  OAuth state 签发限流、重置尝试限流，全部原子计数委托 `SnailRateGuard`；
- 登录成功签发 `token_version` 仍有效的 JWT；登出/注册/找回重置时自增版本吊销全部设备；
- 开放注册（默认关）与忘记密码（手机/邮箱双通道，默认关）；
- `/me` 返回登录人、组织/租户、生效角色、权限码与租户五系统开关（`tenantFeatures`）；
- 每次业务成功或拒绝都写一条 `sys_login_log`，成功另按端 SADD 分端统计键。

**不负责**：

| 事情 | 归谁 |
| --- | --- |
| JWT 签名/验签、认证过滤器、`SecurityContext`、`@PreAuthorize` 判定、401/403 输出 | `snail-framework-security` |
| 口令强度策略（`PasswordPolicy` 唯一裁决）、`sys_user`/`sys_tenant` 业务规则、`userSession` 端口实现 | `snail-function-system` |
| 管理员建号/重置口令/强制下线/停用（含其 `token_version` 递增）、会话自愈回填 | `snail-function-system` |
| `sys_user_identity` 的解绑（自助删除） | `snail-function-system` 的 `ProfileService`（绑定写入在本模块） |
| 短信/邮件网关、第三方厂商协议适配（授权码/令牌交换、用户信息拉取） | `snail-function-external` 的 `SmsPort`/`MailPort`/`SocialAuthPort` 实现 |
| 租户行级过滤 SQL、审计字段填充、分页 | `snail-framework-db` |
| 登录日志与操作日志的查询、导出、统计 | `snail-function-system` 的 `log` 子域 |
| 前端令牌存取、路由守卫、按钮判权 | `snail-platform-frontend-admin` |
| 刷新令牌、令牌黑名单、单设备下线 | 本期不提供，见[已知边界](#已知边界与注意事项) |

本模块不提供 `@Configuration` 与启动类：`JwtTokenService` 由 framework-security 装配，业务 Bean 由
`snail-platform-start` 扫描进容器。模块自身只是一个被依赖的 jar。

## 在平台中的位置

```
前端登录页 ──GET  /system/auth/captcha──▶ AuthController ──▶ CaptchaService ──▶ Valkey
           ──POST /system/auth/login────▶ AuthController ──▶ AuthService
                ├─▶ LoginFailGuard ──▶ SnailRateGuard ──▶ Valkey(凭证计数)
                ├─▶ CaptchaService / SmsCaptchaService(验证码核销)
                ├─▶ SysUserMapper / SysTenantMapper(旁路窗口直读,不调 system service)
                ├─▶ JwtTokenService(framework-security)──▶ JWT(HS256)
                ├─▶ SysLoginLogMapper ──▶ sys_login_log(唯一写入点)
                └─▶ CacheEvictor ──▶ userSession 缓存点清

短信登录 ──SmsCaptchaService(发送三道限流)──▶ SmsPort(external)──▶ 网关
第三方   ──OAuthStateService──▶ SocialAuthPort(external)──▶ 厂商授权页/令牌交换
注册/找回 ──PasswordPolicy(system,口令强度唯一裁决)

后续请求 ──Authorization: Bearer <token>──▶ SnailAuthFilter(framework-security)
              ├─▶ JwtTokenService.verify
              ├─▶ LoginUserProvider ──▶ UserSessionService(userSession 缓存)
              └─▶ UserAuthorityProvider ──▶ UserPermissionService(userPerms 缓存)
```

跨模块依赖两条：`auth → system`（直接读 PO/Mapper + `CacheEvictor` + `PasswordPolicy`，不调 system
service；整体豁免是登记在册的架构决定，构件边界测试尚未入仓，新模块不能效仿）与
`auth → external`（三个端口全部 `ObjectProvider` 注入、缺席降级）。`pom.xml` 里注明了收敛方向：
业务互调变密时改走 system 的 `api` 包契约。

认证只负责“认证”。每次请求的租户注入、登录人快照与权限码解析都在 `SnailAuthFilter` 内完成，
本模块的 `/me` 只是把这些上下文取出来返回。

## 包结构

```
com.snail.platform.function.auth
├── SnailAuthProperties.java        snail.auth.* 配置(短信登录/找回/注册/OAuth 四组开关)
├── controller/
│   ├── AuthController.java         /system/auth 14 端点；不含业务分支
│   └── OAuthLoginController.java   /system/auth/oauth 4 端点；不含业务分支
├── service/
│   ├── AuthService.java            登录四链、多账号选择、登出、ssoCheckIn、登录日志与统计
│   ├── CaptchaService.java         图形码：生成限流、一次性核销、失败桶
│   ├── SmsCaptchaService.java      短信码：三场景隔离、发送三道限流、verify/verifyPeek
│   ├── MailCaptchaService.java     邮件码：与短信码同构镜像(找回邮箱通道)
│   ├── LoginFailGuard.java         凭证维度(IP+主体)的计数与锁定判定
│   ├── LoginPickService.java       短信链 pickKey 凭证
│   ├── OAuthPickService.java       OAuth 链 pickKey 凭证
│   ├── OAuthStateService.java      OAuth state 凭证(CSRF 防线)
│   ├── LoginScene.java             登录端坐标(7 端)与白名单正则
│   ├── LoginRejects.java           登录失败的分类异常(Credential/Captcha/Access/Scene)
│   ├── RegisterService.java        开放注册(默认关)
│   └── ForgotPasswordService.java  忘记密码(手机/邮箱双通道,默认关)
└── dto/                            19 个契约类,全部 @Schema 中文说明
    ├── CaptchaVO / LoginOptionsVO / OAuthAuthorizeVO          出参
    ├── LoginRequest / SmsLoginRequest / OAuthLoginRequest     登录入参(字段交集为零,不复用)
    ├── SmsPickRequest / OAuthPickRequest / SsoCheckInRequest  选择与签到入参
    ├── LoginSuccessVO / LoginAccountsVO / LoginUserVO         成功/候选/登录人出参
    └── RegisterSmsCodeRequest / RegisterRequest / ForgotPassword*(4 个)  注册与找回入参
```

## 整体设计

### 端点与认证边界

18 个端点全部挂在 `/system/auth` 下：

| 方法 路径 | 准入 | 说明 |
| --- | --- | --- |
| `GET /options` | 匿名 | 登录页统一开关：短信/忘记密码/注册总开关 + 第三方开放来源 |
| `GET /captcha` | 匿名 | 图形验证码（PNG data-uri） |
| `POST /login` | 匿名 | 密码登录 |
| `POST /sms-captcha` | 匿名 | 发送短信验证码（图形码人机闸） |
| `POST /login-sms` | 匿名 | 短信登录，多命中返回候选列表 |
| `POST /login-sms/pick` | 匿名 | 多账号选择换令牌 |
| `POST /forgot-password/{sms-code,email-code,verify-code,reset}` | 匿名 | 找回密码四步（总开关默认关） |
| `POST /register/sms-code` | 匿名 | 注册发码（总开关默认关） |
| `POST /register` | 匿名 | 开放注册（总开关默认关） |
| `GET /oauth/options` | 匿名 | 第三方入口列表（凭证齐备者） |
| `GET /oauth/authorize` | 匿名 | 签发第三方授权跳转（state） |
| `POST /oauth/login` | 匿名 | 第三方授权码登录 |
| `POST /oauth/pick` | 匿名 | 第三方多账号选择换令牌 |
| `POST /logout` | 已登录 | 自增令牌版本，全部设备失效 |
| `POST /sso` | 已登录 | 单点跳转落地签到（补 `login_type=sso` 日志） |
| `GET /me` | 已登录 | 登录人、组织/租户、角色、权限码、`tenantFeatures` |

匿名端点有**两层**准入声明：`SnailSecurityConfig` 的路径白名单与 Controller 上的
`@PreAuthorize("permitAll()")`。前者让请求在没有令牌时也能到达端点，后者是方法级兜底；
其余端点一律 `isAuthenticated()`。白名单只收认证入口与接口文档路径，业务端点不允许加进来。

`/me` 同时是**过滤器链的自检点**：令牌合法时返回 `code=0`；令牌被吊销、用户停用或租户停用时，
`SnailAuthFilter` 保持匿名，最终由安全链入口点返回 HTTP 401。

### 四条登录链

四条链共用同一套收尾（`issueToken`）与日志收口（`writeLoginLog`），差异在校验链本身。

**密码链**（`login`）——顺序固定，顺序本身是防御：

1. **规范化与锁定检查**：登录名去首尾空白，取来源 IP；同一 IP+登录名达到阈值直接拒绝——
   检查在验证码核销**之前**，被锁的攻击者连验证码额度都烧不掉；
2. **验证码核销**：失败按验证码维度计数；通过即作废；
3. **定位用户**：`withoutTenant` 窄旁路按全表唯一登录名查询；查无此人仍执行一次同 cost 的
   哑 BCrypt（`TIMING_EQUALIZER_HASH`），回包时间不构成免口令枚举的 oracle；
4. **租户状态 → 用户状态**：停用/到期不计数（运营态，重试无意义）；
5. **口令比对**：BCrypt；**scene 闸在比对之后**——探测租户端开通状态必须先持有正确口令；
6. **成功收尾**：清零凭证计数 → 签发 → 写日志与统计。

**短信链**（`loginBySms`）：锁定（IP+手机号）→ 短信码 GETDEL 核销 → 按 phone **跨租户**定位
（多账号）→ 状态预筛（停用/到期候选静默剔除）→ 单命中签发 / 多命中发 pickKey。
无 BCrypt，防枚举改由“账号不存在也计凭证失败”承担；手机号形态闸在锁定之前。

**OAuth 链**（`loginByOauth`）：state 一次性核销（同时比对回调地址与登记值）→
`SocialAuthPort.exchange` 换厂商身份 → 锁定检查（openId 此刻才可知）→ `sys_user_identity`
绑定定位 → 未绑定时 JIT 手机号绑定 → 签发或 pickKey。state 签发按 IP 限流 20/分钟。

**SSO 签到**（`ssoCheckIn`）：已登录用户经 ssotoken 跳转独立端（workflow/dashboard/portal/monitor）
后的落地上报，复核租户 scene 开通态并补 `login_type=sso` 日志；admin 直登链自己就有日志，不必调。

### 多账号选择（pick）机制

验证码在首次调用即核销，`pickKey`（高熵 UUID + 2 分钟 TTL + GETDEL 一次一用）是“已验真”的
唯一证明。pick 链：pickKey 核销 → 所选 userId 必须在候选集内 → **scene 闸重过一遍**
（选择等待期间租户可能被收回该端）→ 复检状态 → 签发。OAuth 变体额外记录 `source|openId` 供落绑定。
两个变体（`LoginPickService`/`OAuthPickService`）刻意独立成小类，密码登录将来若也要多账号选择可原样复用。

### 登录端坐标与分端统计

`LoginScene` 定义 7 个登录端：`admin/workflow/app/miniapp/dashboard/portal/monitor`；null 归一 admin；
非法值死在 DTO 的 `@Pattern`（进 service 的 try/catch 会被准入改写吞掉文案，所以白名单前置）。
scene 映射租户五系统开关（`tenantFeaturesOf` 实时查库、不进 JWT）；`monitor` 端特例：不看租户开关，
只放行平台租户 id=1。成功登录按端 SADD `SnailRedisKeys.statLogin/statActive`（日活跃键 48h 过期）。

### 验证码生命周期

三套同构：**答案 GETDEL 一次一用**（图形码 2 分钟 4 位；短信/邮件码 5 分钟 6 位）+ **失败桶**
（10 分钟 10 次）+ **发送限流三道闸**（短信/邮件：同号码 60 秒间隔、同号码 24h 10 条、
同 IP 24h 20 条）。场景隔离：短信码键按场景编码分段（`login` 沿用历史形态，`reset`/`register`
插段），已在线旧码不受部署影响。答案只存 Valkey，不落表、不写日志。

### 防爆破与失败分类

`LoginRejects` 四类共用 `BizException` 通道（一律 400），计数处置不同：

| 分类 | 触发场景 | 计数 | 阈值与窗口 |
| --- | --- | --- | --- |
| `Credential` | 口令错误、账号不存在（短信链含错码） | IP+主体（登录名/手机号） | 5 次 / 10 分钟 |
| `Captcha` | 验证码缺失、过期、答案错误 | 各验证码服务按 IP 自计 | 10 次 / 10 分钟 |
| `Access` | 租户停用/到期、账号停用、通道缺席 | 不计数 | — |
| `Scene`（继承 Access） | 租户未开通该登录端 | 不计数 | 文案“租户未开通{端名}”，仅在持有正确凭证后出现 |

计数窗口从**首次失败**起算，锁定期间重试不累加；成功登录清零对应计数。
分类只服务计数，Access 类对外统一改写“账号或密码错误”。

### 令牌与吊销模型

`JwtTokenService`（framework-security）以 HS256 签发，载荷只有五项身份事实：
`uid/tid/uname/oid/ver`。有效期由 `snail.security.jwt.expire-minutes` 决定（当前 120 分钟）。
本期没有 refresh token，也没有 jti 黑名单。

**吊销链**：`sys_user.token_version` 是唯一开关，递增触发点分布在账号生命周期两侧：

```
auth 侧:登出 / 注册成功 / 找回重置        system 侧:管理员重置口令 / 强制下线 / 停用用户
  → token_version + 1 → 点清 userSession 快照
  → SnailAuthFilter 下次请求比对令牌 ver 与快照 tokenVersion → 不一致即 401
```

登出/改密必须同时清 `userSession`：否则下次登录时过滤器读到旧版本快照，会把刚签发的新令牌判成已吊销。
注意：点清在**事务体内**执行（先更新版本再 evict，同事务提交），并发读回填旧快照的窗口收口
（`TransactionSynchronization.afterCommit`）是待办项，见[已知边界](#已知边界与注意事项)。

### 多租户旁路与日志归属

`sys_user` 是租户过滤表，但登录发生在租户上下文建立之前。所有无登录态查询/写入都收口在
`withoutTenant`/`asTenant` 的单语句窄窗口（定位用户、注册唯一性检查、注册插入的审计归属、
找回重置）。`sys_tenant` 在拦截器 ignore 清单，按 ID 直接读取。

登录日志的 `tenant_id` 有三种来源：已定位到用户记用户所属租户；定位前失败记 `0`
（验证码失败、锁定拦截、账号不存在）；成功记用户所属租户并回填 `user_id`。
`tenant_id=0` 语义是“登录链还没定位到用户”，不是“归属不明”，只有平台侧跨租户查询可见。
`login_type` 列：`password/sms/sso/dingtalk/feishu/wecom`。

### 防枚举口径

- 对外文案统一：用户不存在、口令错误与准入类拒绝共用“账号或密码错误”；细粒度原因只进 `sys_login_log`；
- **时序对齐**：查无此人也执行同 cost 哑 BCrypt；
- **发码不预检**（B1-04）：短信/注册/找回发码不预检账号占用，对外一律“已发送”；短信网关失败
  同样不回“发送失败”（否则不存在的号回成功、存在的号回失败，差分响应即枚举口），
  排查看 `sys_external_call_log`；
- 多账号候选只展示租户名/用户名/昵称，跨租户信息最小暴露。

## 详细设计：按类

### `AuthController` / `OAuthLoginController`

零业务分支，纯转发；`@Valid` 校验请求契约；匿名端点标 `@PreAuthorize("permitAll()")`。
`logout` 从 `LoginUserContextHolder` 取当前用户 ID；`me` 把请求级快照、权限码与 `tenantFeatures`
组装出参；快照为空的分支是防御性兜底，正常链路不可达。

### `AuthService`

登录四链 + 多账号选择 + 登出 + ssoCheckIn 的宿主（约 970 行）。

- **校验链模板**：锁定 → 人机（密码链）/凭证核销 → 定位（旁路窗口）→ 租户 → 用户 → 凭证 → scene → 签发；
- **catch 分流**：`Credential` 计数、`Captcha`/`Scene` 原样透传、`Access` 统一改写防枚举；
- **`issueToken`**：统一收尾（令牌 claims 取当前 token_version；成功日志带登录方式与登录端；
  VO 含 `requirePwdChange = passwordModifyTime == null`，配合 `ForcePasswordChangeFilter` 强制改密闸）；
- **`logout`**：单条 SQL `token_version = token_version + 1`（update 传空实体，符合全仓 wrapper
  纪律），随后点清 `userSession`；租户上下文缺失时跳过点清交由 TTL 兜底；
- **`writeLoginLog`**：四条链唯一汇出点，解析 UA 填浏览器/系统，成功分支 SADD 统计键；
  落库失败吞掉只留 debug——登录留痕是旁路，不能反向改变登录结果。

### 验证码三服务（`CaptchaService` / `SmsCaptchaService` / `MailCaptchaService`）

- 图形码：`issue`（限流→计数→画图→写键）、`verify`（查失败桶→GETDEL→比对）；
- 短信/邮件码：`issue`（三道发送闸→生成→写键→经端口发送）、`verify`（GETDEL 核销）、
  `verifyPeek`（只比对不核销——找回密码两步式用：预检通过才展示新密码表单，重试不需重新取码）；
- 场景编码（`login/reset/register`）隔离键段；答案只出现一次在发送参数里，任何日志不输出；
- 发送链按尝试计账：闸一过就记录额度，失败不退额度；未命中号码同样计费。

### 凭证三小类（`LoginPickService` / `OAuthPickService` / `OAuthStateService`）

同构形态：高熵 UUID + 短 TTL + GETDEL 一次一用 + 值内嵌候选/绑定信息。差异只在 TTL
（pick 2 分钟 / state 5 分钟）与值语义（候选 userId 集合 / `source|openId` / 回调地址）。

### `LoginFailGuard` / `LoginRejects` / `LoginScene`

- `LoginFailGuard`：只持有键名与阈值（5 次/10 分钟），原子计数在 `SnailRateGuard`；
  键是 IP+主体组合——只按登录名计数会让任何人用假用户名把真实账号刷进锁定；
- `LoginRejects`：四类失败异常，均 400；分类决定计数桶与文案改写；
- `LoginScene`：7 端白名单正则 `PATTERN` 被 DTO `@Pattern` 引用（白名单必须在参数校验层生效，
  理由见上）。

### `RegisterService` / `ForgotPasswordService`

- **注册**：档案闸（总开关）→ 登录名/手机/邮箱唯一性 → 租户准入（`FOR UPDATE` 锁行计数）→
  **短信码核销排在烧码动作最后**（格式/占用类失败不烧码）→ 建号（默认租户 1 根组织、
  `common` 角色按 role_code 定位防种子变动、状态正常免审核）→ 吊销位（新号无需）；
- **找回**：手机/邮箱双通道 + 两步式（`verifyPeek` 预检 → `reset` GETDEL 核销 + PasswordPolicy
  + BCrypt + `token_version+1`）；重置尝试限流 10 次/小时/IP；一绑多号时透传引导文案
  （验证码已验真才可达）；防枚举同全局口径。

### `SnailAuthProperties`

`snail.auth.*` 四组开关，绑定 `config/auth.yml` + `SNAIL_*` 环境变量：
`forgot-password.enabled`（默认 false）、`register.enabled`（默认 false）、
`sms-login.enabled`（默认 true，模板码 `${SNAIL_SMS_LOGIN_TEMPLATE:100001}`）、
`oauth.enabled`（默认 true）+ `phone-bind.enabled` + 三来源回调白名单（默认 dev 联调值，生产须覆盖）。

## 存储与键约定

### Valkey / Redis（键段 `snail:auth:*`，键名常量散在各 service 私有前缀，收口进 `SnailRedisKeys` 的仅统计两键）

| 键 | 值 | TTL / 阈值 | 写入方 |
| --- | --- | --- | --- |
| `snail:auth:captcha:{key}` | 图形码答案 | 2 分钟，GETDEL 核销 | `CaptchaService` |
| `snail:auth:captcha-issue:{ip}` | 生成次数 | 1 分钟 / 20 张 | `CaptchaService` |
| `snail:auth:captcha-fail:{ip}` | 校验失败次数 | 10 分钟 / 10 次 | `CaptchaService` |
| `snail:auth:fail:credential:{ip}:{主体}` | 凭证失败次数 | 10 分钟 / 5 次（主体=登录名/手机号） | `LoginFailGuard` |
| `snail:auth:sms[:{scene}]:{phone}` | 短信码答案 | 5 分钟 / 6 位，GETDEL | `SmsCaptchaService` |
| `snail:auth:sms-fail:{ip}` | 错码失败 | 10 分钟 / 10 次 | `SmsCaptchaService` |
| `snail:auth:sms-interval:{phone}` | 发送间隔 | 60 秒 / 1 条 | `SmsCaptchaService` |
| `snail:auth:sms-daily:{phone}` | 号码日额 | 24 小时 / 10 条 | `SmsCaptchaService` |
| `snail:auth:sms-ip-daily:{ip}` | IP 日额 | 24 小时 / 20 条 | `SmsCaptchaService` |
| `snail:auth:mail*`（同构五键） | 邮件码体系 | 与短信码同口径 | `MailCaptchaService` |
| `snail:auth:sms-pick:{key}` / `oauth-pick:{key}` | pick 凭证（候选集） | 2 分钟，GETDEL | 两个 PickService |
| `snail:auth:oauth-state:{key}` | state（回调地址） | 5 分钟，GETDEL | `OAuthStateService` |
| `snail:auth:oauth-issue:{ip}` | state 签发次数 | 1 分钟 / 20 次 | `AuthService.oauthAuthorize` |
| `snail:auth:pwreset:{ip}` | 重置尝试 | 1 小时 / 10 次 | `ForgotPasswordService` |
| `snail:stat:login:{tenantId}:{scene}` / `stat:active:{tenantId}:{day}` | 分端统计 SET | 永久 / 48h | `SnailRedisKeys` 收口 |

计数原子性由 `SnailRateGuard` 的 Lua 脚本保证：只有第一次 `INCR` 时挂过期，窗口从首次失败起算。

### 缓存

本模块**只清不建**缓存：登出/改密链点清 `userSession`（`tenantId:userId`）；`/me` 经
`UserAuthorityProvider` 只读 `userPerms`。两个缓存的生产处都在 `snail-function-system`，
规格在 start 的配置单点声明。

### 数据库

| 表 | 动作 | 说明 |
| --- | --- | --- |
| `sys_user` | 读、更新 | 旁路定位；登出/注册/找回重置自增 `token_version` |
| `sys_tenant` | 读 | ignore 清单内按 ID 直取；注册走 `FOR UPDATE` 行锁计数 |
| `sys_login_log` | 写 | 模块内唯一写入点；`status` 1/0；`tenant_id=0`=定位前失败 |
| `sys_user_identity` | 读、写、更新 | 第三方绑定（写入/更新在本模块；解绑在 system） |
| `sys_role` 等 | 读 | 注册按 `role_code=common` 定位默认角色 |

## 接口契约

### 响应信封

统一 `R{code, message, data}`：成功 `code=0`。业务拒绝返回 **HTTP 200 + 非 0 业务码**，
由 `GlobalExceptionHandler` 翻译；只有传输层与鉴权层的拒绝落到真实状态码（401/403/404/405）。

### 密码登录（其余链同构，字段见各 DTO 的 @Schema）

```bash
curl -s http://localhost:8080/system/auth/captcha          # 取 captchaKey + 图片
curl -s http://localhost:8080/system/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"admin123","captchaKey":"<key>","captchaCode":"<4 位>"}'
```

成功出参：`token/tokenType(Bearer)/expiresIn/userId/username/nickname/tenantId/tenantName/requirePwdChange`。
字段是登录时刻的快照，后续变更以 `/me` 为准；`requirePwdChange=true` 时前端引导改密，
否则被 `ForcePasswordChangeFilter` 兜底 403。

### 业务错误文案

| 场景 | message |
| --- | --- |
| 验证码类（缺失/过期/错误/超限） | 请输入验证码 / 验证码已过期,请重新获取 / 验证码错误 / 验证码错误次数过多,请稍后再试 |
| 账号不存在、口令错误、准入类拒绝 | 账号或密码错误（细因只进登录日志） |
| 凭证失败超限 | 失败次数过多,请稍后再试 |
| 短信/邮件发送超限 | 短信/邮件发送过于频繁,请稍后再试（不区分命中哪道闸） |
| pick 凭证失效 | 选择已过期,请重新登录 |
| scene 未开通 | 租户未开通{端名}（仅持有正确凭证后可见） |
| 注册占用类 | 登录名已存在 / 手机号已被使用 / 邮箱已被使用（提交步才可见，发码步不预检） |
| 一绑多号找回 | 该手机号/邮箱绑定了多个账号,请联系管理员处理 |

验证码类文案在用户定位之前返回，不泄露账号存在性，原样回前端；定位之后的准入类拒绝
统一收敛成“账号或密码错误”。

## 使用方式

### 构建与启动

```bash
cd snail-platform-backend
mvn clean install                                        # 全量构建
mvn -pl snail-platform-start spring-boot:run             # dev profile
mvn -q -pl snail-platform-function/snail-function-auth -am -DskipTests compile   # 只编译本模块
```

关键配置（`snail.auth.*` 绑定 `SnailAuthProperties`，`config/auth.yml` + 环境变量）：

| 配置 | 说明 |
| --- | --- |
| `snail.auth.forgot-password.enabled` | 忘记密码总开关，默认 false |
| `snail.auth.register.enabled` | 开放注册总开关，默认 false |
| `snail.auth.sms-login.enabled` / `.template-code` | 短信登录开关与模板码（`SNAIL_SMS_LOGIN_TEMPLATE`） |
| `snail.auth.oauth.enabled` / `.phone-bind.enabled` / `.sources.*.redirect-uris` | 第三方登录总开关、JIT 绑定开关、三来源回调白名单（默认 dev 联调值，生产须覆盖） |
| `snail.security.jwt.secret` / `.expire-minutes` | JWT 密钥（prod 缺失即启动失败）与有效期 |
| `snail.security.trusted-proxies` / `.metrics.*` | 见 framework-security README |
| `spring.mail.*` / 短信通道配置 | 邮件码与短信网关的通道侧配置（external 模块） |

### 走一遍登录

- 密码：取码 → `POST /login` → 带 `Authorization: Bearer` → `POST /logout` 全设备吊销；
- 短信：`POST /sms-captcha`（带图形码）→ 收码 → `POST /login-sms` → 多命中时 `POST /login-sms/pick`；
- 第三方：`GET /oauth/authorize` 跳厂商 → 回调带 code+state → `POST /oauth/login`（多绑定走 `/oauth/pick`）；
- 前端接法与既有约定（失败后必须重新取码、唯一 axios 出口、redirect 只接受站内路径）不变，
  见 `snail-platform-frontend-admin` 的 `src/api/auth.ts` / `src/stores/auth.ts` / `useLogin.ts`。

### 常见改动

- **新增失败分类**：`LoginRejects` 加子类并定计数维度 → `AuthService` catch 接入 → 不改对外错误码约定；
- **调整阈值**：各服务的键名与阈值都是类内常量，改阈值不影响已存在的计数键（旧窗口自然过期）；
- **新增登录端**：`LoginScene` 加枚举与正则段 + 租户 `sys_tenant` 开关列对齐 + 统计键自动按端分段；
- **新增认证端点**：默认必须认证；确需匿名时同时改 `SnailSecurityConfig` 白名单与端点
  `@PreAuthorize`，并在 README 与安全评审里说明理由；业务端点不得加入白名单。

## 验证手段

- 本模块无独立单测；端到端流程测试（登录四链/吊销/验证码）规划中、尚未入仓（start 无 src/test）；
- 模块编译：`mvn -q -pl snail-platform-function/snail-function-auth -am -DskipTests compile`；
- 全量回归：在 `snail-platform-backend` 执行 `mvn test`（需要可连的 MySQL 与 Valkey/Redis）；
- 手工链路验证按上文“走一遍登录”，`/me` 是过滤器链自检点（令牌被吊销应得 HTTP 401）。

## 已知边界与注意事项

1. **没有 refresh token 与令牌黑名单**。令牌到期即失效；吊销依赖 `token_version` 比对，
   生效时点是“下一次请求”。
2. **登出是全局下线**。`token_version` 自增后该用户所有设备同时失效，本期没有单设备会话概念。
3. **登录日志不是账本**。落库失败被吞掉，不另行记录；基础设施故障直接 500，不写登录日志。
4. **计数桶互相独立**。验证码失败锁 IP，凭证失败锁 IP+主体；同一 NAT 出口共享验证码计数。
5. **锁定期间不累加计数**。窗口从首次失败起算，重试不延长锁定，但“持续攻击”与“偶尔重试”窗口同长。
6. **检查与累加不是同一原子操作**。并发请求可能略微超过阈值，量级受并发度限制。
7. **来源 IP 经 `ClientIpResolver` 统一解析**（framework-core + `snail.security.trusted-proxies`）；
   prod 未配可信代理时启动期告警——代理网段配错或漏配仍可能让计数键落到代理 IP 上。
8. **准入类细粒度原因只进登录日志**。能读登录日志的人可据此判断账号存在性；用户不存在与
   口令错误共用同一文案，验证码失败发生在定位之前、不携带账号信息。
9. **来源为空的归一化不完全一致**。`LoginFailGuard` 只把 `null` 归一成 `unknown`，
   验证码服务把 `null` 与空白都归一；影响限于计数键形态，不构成绕过。
10. **`/me` 的空快照分支不可达**；若真执行会得到 HTTP 200 + `code=401`，与安全链的 HTTP 401 不同。
11. **验证码位数与前端耦合**。图形码 4 位、短信/邮件码 6 位，前端校验独立写在前端；
    调整必须两侧同改。
12. **口令长度上限 64 字符**。BCrypt 只在 72 字节内可靠生效；强度策略归 `PasswordPolicy`（system）。
13. **`sys_login_log.tenant_id=0` 不是“归属不明”**，而是“登录链还没定位到用户就失败了”。
14. **白名单是安全边界**。匿名业务端点共 14 个（登录四链 + 注册/找回 + OAuth + options/captcha），
    全部经两层准入声明；新增匿名端点必须同时改代码、白名单与文档，并说明攻击面。
15. **吊销触发点分散两模块**。`token_version` 递增在 auth（登出/注册/找回重置）与 system
    （重置口令/强制下线/停用）共 6 处，均需手工配套 `CacheEvictor` 点清——漏调即吊销不彻底；
    收口为统一“吊销会话”端口是待办。
16. **点清发生在事务内**。登出/改密先更新版本再点清 `userSession`，同事务提交；事务提交前的
    并发读理论上可把旧版本快照回填缓存。收口到 `TransactionSynchronization.afterCommit` 是待办。
17. **`sys_user_identity` 写路径分散**。绑定写入在本模块、解绑在 system 的 `ProfileService`；
    归属调整是待办（auth→system 依赖方向不变）。
18. **注册/找回默认关闭**。`snail.auth.*` 双开关默认 false；开启前确认防滥用闸（图形码+限流）
    与外部通道（短信/邮件）已就绪。

## License

[MIT](../../../LICENSE)
