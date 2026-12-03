# snail-framework-core

平台的技术地基：统一响应信封、业务异常、分页契约、租户与登录人上下文、traceId、HTTP 异常翻译、客户端 IP 解析与缓存总闸。

所有 framework 构件与业务模块都依赖它；它不依赖任何业务模块，也不知道任何表、端点或业务文案。

- 所属工程：[`snail-platform-backend`](../../pom.xml)
- 基础包名：`com.snail.platform.framework.core`
- 版本：`0.0.1` ｜ License：[MIT](../../../LICENSE)

## 目录

- [这个模块负责什么](#这个模块负责什么)
- [在全项目中的位置](#在全项目中的位置)
- [包结构](#包结构)
- [功能详解](#功能详解)
  - [统一响应信封：R 与 PageResult](#统一响应信封r-与-pageresult)
  - [业务异常：BizException](#业务异常bizexception)
  - [分页契约：PageQuery](#分页契约pagequery)
  - [登录人上下文：LoginUser 与 LoginUserContextHolder](#登录人上下文loginuser-与-loginusercontextholder)
  - [租户上下文：TenantContextHolder 与三类受控旁路](#租户上下文tenantcontextholder-与三类受控旁路)
  - [traceId：TraceFilter](#traceIdtracefilter)
  - [异常翻译：GlobalExceptionHandler](#异常翻译globalexceptionhandler)
  - [客户端 IP：ClientIpResolver](#客户端-ipclientipresolver)
  - [缓存总闸：SnailCacheConfig](#缓存总闸snailcacheconfig)
- [一次请求的完整生命周期](#一次请求的完整生命周期)
- [使用方案](#使用方案)
- [装配方式：这些类如何进入应用](#装配方式这些类如何进入应用)
- [配置项](#配置项)
- [验证手段](#验证手段)
- [已知边界与注意事项](#已知边界与注意事项)
- [如何结合源码读懂本模块与全项目](#如何结合源码读懂本模块与全项目)

## 这个模块负责什么

**负责**：

- `R<T>` 响应信封：`code / message / data`，成功码恒为 `0`；
- `BizException` 业务异常及 400/401/403 快捷工厂；
- 分页契约：`PageQuery`（入参型抽象）与 `PageResult`（出参载体）；
- 登录人快照 `LoginUser` 与请求级持有 `LoginUserContextHolder`；
- 租户身份 `TenantContextHolder`，含三类受控旁路窗口；
- `TraceFilter`：每请求 traceId 的生成、沿用、MDC 与响应头；
- `GlobalExceptionHandler`：HTTP 边界异常到 `R` 的唯一翻译；
- `ClientIpResolver`：客户端 IP 的唯一取法（可信代理网段内的 XFF 才可信）；
- `SnailCacheConfig`：Spring Cache 注解体系的总开关。

**不负责**：

| 事情 | 归谁 |
| --- | --- |
| 分页对象装配、排序白名单 | `snail-framework-db` 的 `PageAssembler` |
| 租户条件注入 SQL | `snail-framework-db` 的租户拦截器 |
| 登录人快照的解析来源 | `snail-framework-security` + `LoginUserProvider` 实现 |
| 401/403 的过滤链输出 | `snail-framework-security` |
| `ClientIpResolver` Bean 的构建 | `snail-framework-security` 的 `SnailSecurityConfig`（类住 core、Bean 造在 security——core 不认配置） |
| 缓存实现、缓存名单与 TTL | `snail-platform-start` 的 `CacheSpecConfig` |
| 操作留痕 | `snail-framework-log` |

## 在全项目中的位置

后端是一个三层 Maven 多模块工程，依赖方向自上而下、绝不回引：

```
start（启动与配置单点）
  └── function-*（业务域：system / auth / monitor / notify / storage / external / workflow）
        └── framework（技术基建，Enforcer 保证永不依赖 function）
              ├── snail-framework-core   ← 本模块：全平台共享的最小公约数
              ├── snail-framework-db / redis / security / log / excel / storage / workflow
```

core 是所有 14 个兄弟模块的直接依赖，定义它们对话时用的"共同语言"。核心数据流：

```
Controller ──返回 R<T>──────────────┐
Service ──抛 BizException───────────┤
                                     ▼
                          GlobalExceptionHandler ──▶ R<T> JSON

SnailAuthFilter（security）
   ├─ TenantContextHolder.set(tenantId) ──▶ framework-db 租户拦截器
   ├─ LoginUserContextHolder.set(快照)  ──▶ framework-db 审计填充 / framework-log 操作人
   └─ LoginUser.roles                  ──▶ framework-workflow 候选角色判定

TraceFilter ──▶ MDC.traceId ──▶ logback %X{traceId} / OperLogRecord.traceId

ClientIpResolver ──▶ 认证风控分桶 / OperLogAspect 客户端 IP / MetricsScrapeFilter 抓取闸门
```

本模块只引 Spring Web/Validation/Cache、Caffeine、swagger-annotations 与 Hutool，不引安全、数据库、Flowable——所以它能被所有模块安全依赖而不产生环。

## 包结构

```
com.snail.platform.framework.core
├── config/
│   └── SnailCacheConfig.java        @EnableCaching 总闸
├── context/
│   ├── LoginUser.java               登录人请求级富快照
│   ├── LoginUserContextHolder.java  快照的 ThreadLocal 持有
│   └── TenantContextHolder.java     租户 ThreadLocal + 三类旁路窗口
├── exception/
│   └── BizException.java            业务异常（code + 可展示文案）
├── query/
│   └── PageQuery.java               分页入参型抽象
├── response/
│   ├── R.java                       统一响应信封
│   └── PageResult.java              分页结果载体
└── web/
    ├── ClientIpResolver.java        客户端 IP 唯一取法
    ├── GlobalExceptionHandler.java  异常 → R
    └── TraceFilter.java             traceId 过滤器
```

另含 `util/` 包的通用工具(无业务语义的纯函数与常量)：

| 类 | 内容 |
| --- | --- |
| `SnailDateFormats` | 常用 `DateTimeFormatter` 常量:`DAY`(yyyyMMdd)、`MONTH`(yyyyMM)、`FILE_STAMP`(yyyyMMddHHmmss)、`DATETIME`(yyyy-MM-dd HH:mm:ss) |
| `SnailHttpUtils` | `basicAuth(user, pass)` Basic 认证头拼装、`stripTrailingSlash(url)` |
| `SnailFileNames` | `BYTES_PER_MB` 字节常量、`sanitizeFileName(name)` 文件名清洗(去路径段/替换非法字符/保扩展名截断到 255) |
| `SnailMaskers` | `maskEmail`/`maskPhone` 形态保留式打码 |

迁入标准：只收无业务属性的通用能力；业务域常量(Redis 键、认证配置、文件类型码)一律留在各自模块。


## 功能详解

### 统一响应信封：R 与 PageResult

**类**：[`R`](src/main/java/com/snail/platform/framework/core/response/R.java)、[`PageResult`](src/main/java/com/snail/platform/framework/core/response/PageResult.java)

`R` 是 `record R<T>(int code, String message, T data)`，全平台 HTTP 响应的唯一信封：

| 成员 | 说明 |
| --- | --- |
| `R.SUCCESS` | 成功码常量 `0`，全库唯一约定，禁止出现第二个成功码 |
| `R.ok(data)` / `R.ok()` | 成功出口；写操作不返回数据时用后者 |
| `R.fail(code, message)` | 失败出口；只给业务码与可展示文案，没有携带数据的失败形态 |

`PageResult` 是 `record PageResult<T>(List<T> rows, long total)`，塞在 `R.data` 里。设计口径：**页码与条数属于入参（见 `PageQuery`），本类只承载结果，不回显**。`total` 用 `long` 防大表行数溢出。

前端消费契约：`code == 0` 即成功；`code != 0` 时 `message` 可直接展示给使用者（由 `GlobalExceptionHandler` 截断兜底）。

### 业务异常：BizException

**类**：[`BizException`](src/main/java/com/snail/platform/framework/core/exception/BizException.java)

继承 `RuntimeException`：业务拒绝不强制调用方 try-catch，统一由 `GlobalExceptionHandler` 翻译。字段 `code` 为 final，构造后不可篡改。

| 工厂 | code | 语义 |
| --- | --- | --- |
| `BizException.badRequest(msg)` | 400 | 参数或操作被拒绝 |
| `BizException.unauthorized(msg)` | 401 | 未认证或凭证失效 |
| `BizException.forbidden(msg)` | 403 | 已认证但无权限 |

**约定**：系统级故障（数据库宕机、下游超时等未预期异常）不要用本类——那是未预期异常，统一按 500 兜底并记 error 日志。业务层需要新的拒绝形态时给足业务码，而不是把 400 当万能筐。

### 分页契约：PageQuery

**类**：[`PageQuery`](src/main/java/com/snail/platform/framework/core/query/PageQuery.java)

只有两个方法的接口：`Integer pageNum()`（从 1 起）与 `Integer pageSize()`。设计要点：

- **接口而非基类**：各域 `XxxQuery` 已是 record，Java 单继承下用接口做"型"约束才通；
- **"型前瞻、形就地"**：接口只约定"有页码、有每页条数"，不规定默认值——各域 Query 自带字段与紧凑构造器默认值（不传即 null，紧凑构造器落默认值，上限校验 200）；
- **装配点单挂**：`PageAssembler.from(PageQuery)`（db 模块）是 MyBatis-Plus `Page` 的唯一装配入口。深翻保护、上限调整等后续分页机制只挂装配点一处，不回改 20+ 个业务 Query 契约。

### 登录人上下文：LoginUser 与 LoginUserContextHolder

**类**：[`LoginUser`](src/main/java/com/snail/platform/framework/core/context/LoginUser.java)、[`LoginUserContextHolder`](src/main/java/com/snail/platform/framework/core/context/LoginUserContextHolder.java)

`LoginUser` 是认证过滤器**一次装配**的请求级富快照（record，不可变）：

| 字段 | 说明 |
| --- | --- |
| `userId / tenantId / username / orgId` | 令牌身份四元组 + 组织维度 |
| `tenantName / nickname / orgName` | 冗余展示字段，业务展示不必回查数据库 |
| `tokenVersion` | 令牌吊销口径的请求侧凭据——认证过滤器拿它与 JWT 的 `ver` 声明比对，不一致视同令牌已被吊销；改密/重置/停用/强制下线时自增 |
| `roles: List<RoleInfo>` | 生效角色摘要（roleId/roleCode/roleName），只含启用角色；供前端判角与展示，**不参与服务端判权**（判权由权限码每请求经 `UserAuthorityProvider` 解析） |
| `passwordChangeRequired` | 由 `sys_user.password_modify_time IS NULL` 派生，`ForcePasswordChangeFilter` 据此拦截到改密页 |

关键约束：

- 紧凑构造器把 `roles` 归一化：null 落空集，非 null 复制为不可变副本——消费方拿到的快照不可被篡改，`roles` 恒非 null；
- `LoginUser.minimal(...)` 兜底工厂：用户已删/停用或解析端口缺省时的最小快照（只有身份四元组，`tokenVersion` 为 null 表示版本比对跳过，由角色清空与权限码口径兜底）；
- 与 `SnailPrincipal` 的分工：那个是 JWT 里的身份四元组（SecurityContext 主体），这个是补全后的人员/组织/租户/角色快照，只读不写、不参与判权。

`LoginUserContextHolder` 是快照的 ThreadLocal 持有处。**登录人快照是操作人信息的唯一来源，全平台不再另设操作人 ThreadLocal**：

| 方法 | 用途 | 消费方 |
| --- | --- | --- |
| `set(LoginUser)` | 认证过滤器在请求线程注入（只此一处写入） | — |
| `get()` | 取完整快照，未认证线程为 null，调用方自行判空 | 业务展示、操作日志切面 |
| `userId()` | 取登录人 ID，null 安全——审计填充与自助操作判定的统一口径 | `SnailAuditMetaObjectHandler` 填 createBy/updateBy |
| `clear()` | 请求收尾必须清理，防止线程复用串台 | 认证链 finally |

### 租户上下文：TenantContextHolder 与三类受控旁路

**类**：[`TenantContextHolder`](src/main/java/com/snail/platform/framework/core/context/TenantContextHolder.java)

功能最重的类：除了 `set / get / clear`（认证过滤器注入、db 租户拦截器读取、请求收尾清理），还提供三个**受控旁路/切换入口**——每个都限定了白名单场景，且都在 `finally` 恢复原状态：

| 方法 | 允许的路径 | 语义 | 护栏 |
| --- | --- | --- | --- |
| `withoutTenant(action)` | 登录按全局唯一键定位用户；新增/改名按 username 全表查重；平台面跨租户读侧（公告列表、平台文件列表等） | 关闭租户过滤的窄窗口 | 开窗必落 debug 日志（当前租户 + StackWalker 解析的调用点类名），误用可事后追溯 |
| `asTenant(tenantId, action)` | 租户开通播种（根组织/内置角色/管理员）、通知/公告按收件租户落库、跨租户人员摘要、租户级会话失效 | 临时切换为指定租户——拦截器注入与审计必须落在**目标租户**头上，而不是发起请求的平台管理员租户 | `finally` 精确还原：原本无值用 `remove` 而非 `set(null)` |
| `runAsEngineTenant(tenantId, action)` | 仅 `WorkflowTenantBridge`（ArchUnit 锁定调用点） | Flowable 定时器/异步作业线程不经过请求链，回调要替"流程实例所属租户"写库；租户 ID 只能由引擎反查，不接受调用方自选 | 租户 ID 为空直接抛 `IllegalStateException`——宁可失败也不让数据落错家 |

**约束**：异步线程（虚拟线程、日志落库线程、引擎作业线程）不会自动带值，必须在请求线程先捕获再显式恢复，或在受控窗口内执行。

### traceId：TraceFilter

**类**：[`TraceFilter`](src/main/java/com/snail/platform/framework/core/web/TraceFilter.java)

`@Component` + `@Order(HIGHEST_PRECEDENCE)` 的 `OncePerRequestFilter`——所有其他过滤器/切面之前就有 traceId 可用。

- 请求头 `X-Trace-Id` 带值且形如 `[A-Za-z0-9-]{8,64}` 才沿用，否则生成 `IdUtil.fastSimpleUUID()`；
- 写入 MDC 键 `traceId`（与 `logback-spring.xml` 的 `%X{traceId}` 对齐，两处只能一起改），并回写响应头；
- 请求结束 `finally` 必清 MDC，避免线程复用串号；
- 形状白名单挡住"把换行/控制字符写进日志行"的伪造日志攻击（头部是不可信输入），失败只换新 ID、不拒绝请求——追踪标识不值得为一个坏头拒绝请求。

### 异常翻译：GlobalExceptionHandler

**类**：[`GlobalExceptionHandler`](src/main/java/com/snail/platform/framework/core/web/GlobalExceptionHandler.java)

`@RestControllerAdvice`，HTTP 边界异常→R 的唯一翻译处。**核心契约：业务拒绝走 HTTP 200 + 非 0 code；只有传输层与鉴权层的失败才落到真实状态码**——前端拦截器用 HTTP 状态判断"接口是否挂上"，用 `code` 判断"业务是否被拒"。

| 异常 | 结果 |
| --- | --- |
| `BizException` | code 原样透传，HTTP 200；文案截断到 500 字符（框架不回显用户输入，但拦不住业务层把超长输入拼进文案——统一截断兜底，不信任上游自律）；code≥500 落 warn 便于观测尖刺，4xx 打 debug |
| `MethodArgumentNotValidException` | 400，只取第一条字段错误，文案带字段名 |
| `HandlerMethodValidationException` / `ConstraintViolationException` | 400，取第一条消息 |
| `HttpMessageNotReadableException` | 400，"请求体格式不正确"（不回显反序列化细节） |
| `MissingServletRequestParameterException` | 400，点名缺失参数 |
| `MethodArgumentTypeMismatchException` | 400，点名参数与类型问题 |
| `MaxUploadSizeExceededException` | **413**（业务码，HTTP 状态仍 200）——multipart 阈值先于业务存储配额生效，网关与监控可按 code 区分"大文件攻击"与普通参数错误 |
| `HttpRequestMethodNotSupportedException` | 真实 405 |
| `NoResourceFoundException` | 真实 404 |
| 其余 `Exception` | 真实 500，记 error 日志与堆栈，响应体只给"系统繁忙"，不暴露内部细节 |

`AccessDeniedException` 由 security 模块的 `SecurityExceptionHandler` 处理（core 不依赖 Spring Security）。

### 客户端 IP：ClientIpResolver

**类**：[`ClientIpResolver`](src/main/java/com/snail/platform/framework/core/web/ClientIpResolver.java)

客户端 IP 的唯一取法，是本模块安全密度最高的类。**核心规则：只在直连对端命中可信代理网段时才读转发头，否则一律用 remoteAddr。**

为什么不用 Hutool `JakartaServletUtil.getClientIP`：它无条件信任 X-Forwarded-For 等六个头，而认证侧的失败计数、验证码限流、登录留痕全按 IP 分桶（B1-03）——直连端口任何人都能每次换一个 `XFF: 1.1.1.1`，把"单 IP 连错 5 次锁定"变成永不到位的闸。

解析算法（`resolve(request)`）：

1. 取直连对端 `remoteAddr` 并归一化；可信网段为空（应用直接暴露）、对端解析不出或对端不可信——**转发头一个字都不读**，直接返回 remoteAddr；
2. 对端可信才展开 `X-Forwarded-For` 与 `X-Real-IP` 两个头（只认这两个，其余头一律不读）的全部跳；
3. 从右往左取**第一个不可信跳**作为真实客户端；整条链都可信（内网多层代理）时退到最左跳。

配套能力：

| 能力 | 说明 |
| --- | --- |
| `matches(ip)` | CIDR 网段判定，抓取闸门（B10-01）用它判"来源是否允许拉指标"——CIDR 解析全仓只此一份 |
| `remoteAddrOnly()` | 降级工厂：Bean 缺席时日志切面拿到合法实例而非 null，退化到只认 remoteAddr |
| 归一化 | 剥空白、IPv6 方括号、zone id；`unknown` 当取不到；主机名一律拒绝（防止被喂给 DNS 解析） |
| IPv4-mapped 折叠 | `::ffff:a.b.c.d` 折叠回 4 字节比对，与点分形态一致；`::` 全零因 mapped 标记不满足被正确排除 |
| 构造期 fail-fast | 非法 CIDR/前缀越界在应用启动时即抛 `IllegalArgumentException`，不带病运行 |

**Bean 装配**：类住 core、Bean 造在 security——`SnailSecurityConfig` 按 `snail.security.trusted-proxies` 配置构建（见[配置项](#配置项)）。

### 缓存总闸：SnailCacheConfig

**类**：[`SnailCacheConfig`](src/main/java/com/snail/platform/framework/core/config/SnailCacheConfig.java)

只做一件事：`@EnableCaching`。本类只开闸，**不建 CacheManager、不配缓存条目**——避免出现第二处配置来源。

- 缓存名单与分规格（容量/过期）：`snail-platform-start` 的 [`CacheSpecConfig`](../../snail-platform-start/src/main/java/com/snail/platform/config/CacheSpecConfig.java) 单点声明，新增缓存名必须去那里登记，业务侧不各自建缓存；
- 当前名单与规格：`userSession`（20000 / 写后 5m——会话态只当读放大保护，写后过期保证吊销最长 5 分钟生效，`expireAfterAccess` 会让被吊销的旧令牌每请求自己续命，B1-02）；`userPerms`（5000 / 写后 10m，主动失效交 `CacheEvictor`）；`dictItem / menuTree / tenantConfig / orgSubtree`（500 / 写后 10m，配置类小缓存）。

## 一次请求的完整生命周期

把上述功能串起来，一次典型请求在 core 定义的水道上流动：

```
① TraceFilter（最高优先级）
     校验/生成 traceId → 写 MDC → 回写 X-Trace-Id 响应头
② SnailAuthFilter（security）
     验 JWT → TenantContextHolder.set(tenantId)      ← 权限解析要读租户托管表
            → LoginUserProvider.load(principal) 补全快照（带缓存 userSession）
            → 比对 tokenVersion（吊销检测）
            → LoginUserContextHolder.set(snapshot) + SecurityContext
③ Controller
     读 LoginUserContextHolder.get() 做自助保护 → 校验入参（XxxQuery implements PageQuery）
④ Service
     分页查询走 PageAssembler.from(query)（读 pageNum/pageSize + 排序白名单）
     平台侧动作按需进入 asTenant / withoutTenant 受控窗口
     拒绝分支抛 BizException
     MyBatis-Plus 写库时 SnailTenantLineHandler 读 TenantContextHolder 追加租户条件
     insert/update 时 SnailAuditMetaObjectHandler 读 LoginUserContextHolder.userId() 填审计列
⑤ 出口
     正常：Controller 返回 R.ok(...)
     拒绝：GlobalExceptionHandler 把 BizException 翻成 R.fail（HTTP 200 + code）
     未知：翻成 500，error 日志含堆栈
⑥ 收尾
     认证链 finally 清两个 ThreadLocal；TraceFilter finally 清 MDC
```

## 使用方案

### 方案一：Controller 返回响应

```java
// 查询类端点:携带数据
@GetMapping("/{id}")
public R<UserVO> detail(@PathVariable Long id) {
    return R.ok(userService.detail(id));
}

// 写操作端点:无数据返回
@DeleteMapping("/{id}")
public R<Void> remove(@PathVariable Long id) {
    userService.remove(id);
    return R.ok();
}
```

### 方案二：Service 业务拒绝

```java
// 参数/操作被拒:400
throw BizException.badRequest("用户名已存在");
// 自助操作保护:403(操作人取上下文,不是入参)
if (Objects.equals(LoginUserContextHolder.userId(), targetUserId)) {
    throw BizException.forbidden("不能对自己执行该操作");
}
// 认证态异常:401
throw BizException.unauthorized("登录已过期,请重新登录");
```

### 方案三：分页查询(定义 Query → Service 装配 → 返回 PageResult)

```java
// ① 各域 Query:implements PageQuery,默认值与上限在紧凑构造器就地声明
public record UserQuery(Integer pageNum, Integer pageSize, String keyword) implements PageQuery {
    public UserQuery {
        pageNum = pageNum == null || pageNum < 1 ? 1 : pageNum;
        pageSize = pageSize == null ? 10 : Math.min(pageSize, 200);
    }
}

// ② Service:PageAssembler 是 MP Page 的唯一装配入口(白名单排序校验也在这里)
Page<UserDO> page = pageAssembler.from(query);
PageResult<UserVO> result = PageResult.of(rows, total);

// ③ Controller 出参:R.data 里带 rows/total,不回显页码
return R.ok(result);
```

### 方案四：业务代码取当前登录人

```java
// 只需 ID(审计、自助保护):null 安全快捷出口
Long userId = LoginUserContextHolder.userId();

// 需要富字段(展示、判角):取快照并判空——未认证线程为 null
LoginUser me = LoginUserContextHolder.get();
if (me != null) {
    boolean isAdmin = me.roles().stream().anyMatch(r -> "admin".equals(r.roleCode()));
}
```

### 方案五：平台侧替目标租户读写(仅限已登记路径)

```java
// 审计与拦截器注入落在目标租户头上,而不是平台管理员租户
TenantContextHolder.asTenant(targetTenantId, () ->
    notifyService.persistForTenant(notification));

// 跨租户读侧豁免(登录定位用户、username 查重、平台面检索)——开窗留 debug 痕迹
TenantContextHolder.withoutTenant(() ->
    userMapper.selectByUsername(username));
```

### 方案六：流程引擎回调(仅 framework-workflow 租户桥可用)

```java
// Flowable 异步作业线程无请求上下文;租户 ID 必须由引擎反查得到,为空即拒绝
TenantContextHolder.runAsEngineTenant(resolvedTenantId, () -> callback.execute(task));
```

### 方案七：新增一个缓存名

1. 业务代码直接写 `@Cacheable("newCache")`——core 的总闸已开，无需任何额外配置类；
2. **必须**到 start 的 `CacheSpecConfig` 登记规格(`registerCustomCache(name, Caffeine...)`),不登记则走默认规格;
3. 会话态类缓存一律写后过期(`expireAfterWrite`),禁止 `expireAfterAccess`(会让吊销失效,见 B1-02)。

### 方案八：部署时配置可信代理

```yaml
# 应用在 Nginx 之后:声明代理网段,client IP 才从转发头解析
snail:
  security:
    trusted-proxies: 10.0.0.0/8,127.0.0.0/8,::1/128
```

- 留空 = 应用直接暴露，永远只认 `remoteAddr`（安全默认，不是未配置）；
- 风控（登录失败计数、验证码限流）、操作日志 IP、指标抓取闸门全部自动生效同一口径。

## 装配方式：这些类如何进入应用

- 启动类 [`SnailPlatformApplication`](../../snail-platform-start/src/main/java/com/snail/platform/SnailPlatformApplication.java) 用 `@SpringBootApplication(scanBasePackages = "com.snail.platform")` 一次扫全 framework + function；
- `TraceFilter`（`@Component`）、`GlobalExceptionHandler`（`@RestControllerAdvice`）、`SnailCacheConfig`（`@Configuration`）随包扫描直接进入应用，无需 spring.factories/AutoConfiguration；
- `ClientIpResolver` 例外：core 里只是普通类，Bean 由 security 的 `SnailSecurityConfig` 按配置构建——**core 不认配置**；
- 本模块没有自己的 `@ConfigurationProperties`。

## 配置项

core 自身零配置。消费方需要知道的相关配置（由 start 模块声明）：

| 配置键 | 默认值 | 说明 |
| --- | --- | --- |
| `snail.security.trusted-proxies` | dev `127.0.0.0/8,::1/128`；prod 由 `SNAIL_SECURITY_TRUSTED_PROXIES` 提供，留空即只认 remoteAddr | `ClientIpResolver` 的可信代理网段（CIDR） |
| `spring.cache.type` | `caffeine` | 缓存实现（`CacheSpecConfig` 建的 `CaffeineCacheManager`） |
| 缓存名单与规格 | — | 不在 yml，在 start 的 `CacheSpecConfig` 按缓存名登记（见"缓存总闸"） |
| `snail.db.pagination.max-limit` | `500` | db 模块分页拦截器兜底夹紧（与 `PageQuery` 上限 200 两道闸） |

## 验证手段

- 本模块无独立单测；响应/异常/分页契约由 `snail-platform-start` 的流程测试间接覆盖
  （如 `QueryContractFlowTest`、`SysManagementFlowTest`）；
- 接口文档与端点清单由 `ApiDocsSmokeTest` 校验；
- 全量回归：在 `snail-platform-backend` 执行 `mvn test`。

## 已知边界与注意事项

- **没有事件信封**：平台当前不存在领域事件/消息信封构件，不要按旧描述去找；
- **业务拒绝不是 HTTP 错误**：业务失败是 200 + code，只有传输/鉴权层失败才是 4xx/5xx；
- **ThreadLocal 不跨线程**：虚拟线程、异步任务、日志落库线程都不会自动继承登录人与租户，
  必须先在请求线程捕获，再显式传参或在受控窗口内执行；
- **旁路窗口不是通用能力**：新增 `withoutTenant/asTenant` 调用点前先确认属于已登记的三类路径；
- **traceId 不自动传播到异步任务**：需要跨线程追踪时由调用方自行捕获 MDC 值再恢复；
- **`LoginUser` 不参与判权**：权限码每请求经 `UserAuthorityProvider` 解析，快照里的角色只用于展示与候选组匹配；
- **转发头默认不可信**：未配置可信代理网段时 `ClientIpResolver` 只认 remoteAddr，直连场景下风控分桶不可被伪造；
- **缓存规格不在本模块**：新增缓存名必须去 start 的 `CacheSpecConfig` 登记，core 只负责开闸。

## 如何结合源码读懂本模块与全项目

建议按"先水道后堤坝"的顺序，边读文档边对照源码：

**第一步：读懂本模块的契约（按依赖顺序）**

1. `R` → `PageResult` → `PageQuery`：三条纯数据契约，各看 10 分钟即可；
2. `BizException` + `GlobalExceptionHandler`：抛与接的两端对照读，理解"200 + code"契约；
3. `TraceFilter`：最短的类，看懂 MDC 生命周期；
4. `TenantContextHolder` + `LoginUserContextHolder` + `LoginUser`：本模块的心脏，逐条读 Javadoc 里的"口径"段；
5. `ClientIpResolver`：安全设计最密集，重点读类头 Javadoc 的"为什么不用 Hutool"。

**第二步：顺着数据流读消费方（理解全项目设计）**

| 读到什么 | 去哪读 |
| --- | --- |
| 上下文由谁注入 | `snail-framework-security` 的 `SnailAuthFilter`（先 set 租户 → 经 `LoginUserProvider` 补全快照 → set 登录人 → 比对 tokenVersion） |
| 租户上下文如何变成 SQL 条件 | `snail-framework-db` 的 `SnailTenantLineHandler`（getTenantId 读上下文、isBypassed 识别旁路、缺失即 fail-fast） |
| 登录人如何变成审计列 | `snail-framework-db` 的 `SnailAuditMetaObjectHandler`（`userId()` 填 createBy/updateBy） |
| PageQuery 如何变成 SQL 分页 | `snail-framework-db` 的 `PageAssembler`（装配 + 排序白名单） |
| traceId 如何落到操作日志 | `snail-framework-log` 的 `OperLogAspect`（快照 + `ClientIpResolver` + 异步落库） |
| 流程引擎无上下文线程怎么办 | `snail-framework-workflow` 的 `WorkflowTenantBridge`（`runAsEngineTenant` 唯一调用点） |
| 业务侧如何消费这一切 | `snail-function-system` 的 `UserController` / `UserService` / `UserQuery`（方案三的完整实例） |
| 三类旁路的真实调用点 | `snail-function-system` 的 `UserService` / `TenantService` / `FileStorageService` |

**第三步：回到分层视角**

读 `snail-platform-framework/pom.xml` 的 Enforcer 规则（framework 永不依赖 function）与 `snail-platform-backend/pom.xml` 的依赖管理，理解"core 是最小公约数、越上层的模块越不该重复造口径"的分层纪律。至此，文档、代码与全项目设计三者对齐。
