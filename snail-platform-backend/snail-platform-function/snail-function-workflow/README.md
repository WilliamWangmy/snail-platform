# snail-function-workflow

审批流业务模块：流程模板目录（平台面）、租户私有模型与发布、发起/待办/办理/撤回、审批台账与轨迹，
以及对其他业务模块暴露的唯一接入入口 `WorkflowApi`。引擎侧（Flowable）的接入、BPMN 白名单校验、
租户桥与网关全部在 `snail-framework-workflow`，本模块是它的业务面。

它只负责"把一单业务接到一张流程图上，并把每一步记进台账"；流程怎么走、节点长什么样，归模板与模型；
通知怎么发，经 `snail-function-notify` 的 `NotifyApi`。

- 所属工程：[`snail-platform-backend`](../../pom.xml)（Maven 三层：framework / function / start）
- 基础包名：`com.snail.platform.function.workflow`
- 版本：`0.0.1` ｜ License：[MIT](../../../LICENSE)

## 目录

- [这个模块负责什么](#这个模块负责什么)
- [在平台中的位置](#在平台中的位置)
- [包结构](#包结构)
- [整体设计](#整体设计)
  - [跨模块契约 WorkflowApi](#跨模块契约-workflowapi)
  - [模板 → 模型 → 定义的部署链](#模板--模型--定义的部署链)
  - [办理与办理权](#办理与办理权)
  - [审批台账与引擎表的分工](#审批台账与引擎表的分工)
  - [通知链](#通知链)
  - [结果回写与租户口径](#结果回写与租户口径)
- [端点与权限码](#端点与权限码)
- [存储](#存储)
- [使用方式](#使用方式)
- [验证手段](#验证手段)
- [已知边界与注意事项](#已知边界与注意事项)

## 这个模块负责什么

**负责**：

- 流程模板目录：平台维护一份全局模板（全局目录表，租户 ignore 清单内），租户只读上架项并预览原文；
- 模型生命周期：从模板建私有副本 → 设计器草稿（刻意不过白名单，半成品可存，2MB 上限）→
  发布（BPMN 白名单校验 + 引擎带租户部署 + 同事务回写定义指针）→ 挂起/激活（坏版本收口，不回滚部署）；
- 流程实例：发起（裸流程入口 + 业务单据发起两形态）、我发起的分页、详情、轨迹（台账快照 + 引擎在途两套口径同屏）、撤销；
- 任务中心：待办/已办、签收、通过（含并行支路整单驳回）、驳回（可直达任意已过节点）、转办、提交前下一节点预测；
- 审批台账 `sys_workflow_task_record`：平台视角"谁在什么时候对这单做了什么"，只增不改不删；
- 节点通知：新待办提醒、抄送、转办提醒、发起人结果告知、撤销/整单驳回告知，全部经 `NotifyApi`；
- 结果回写端口：`WorkflowOutcomeDispatcher` 按 businessType 分发给业务侧的 `WorkflowOutcomeListener`。

**不负责**：

| 事情 | 归谁 |
| --- | --- |
| 引擎接入、BPMN 白名单校验、下一节点推演、并行支路识别、租户桥 | `snail-framework-workflow`（`WorkflowEngineGateway`/`BpmnSecurityValidator` 等） |
| 通知投递、出站通道、地址过滤 | `snail-function-notify` + `snail-function-external` |
| 收件人是否存在/启用、用户档案 | `snail-function-system` 的 `UserBriefPort`（只读边） |
| `@PreAuthorize` 判定、401/403 输出 | `snail-framework-security` |
| 租户行级过滤、审计填充、分页装配 | `snail-framework-db` |
| 操作日志采集 | `snail-framework-log`（本模块动作端点刻意不标 `@OperLog`，台账即审计） |

## 在平台中的位置

```
业务模块(将来接审批的单据域)
   │  WorkflowApi.start/withdraw/status      ← 跨模块只准 import workflow.api 包(评审纪律)
   ▼
WorkflowInstanceService ──▶ WorkflowEngineGateway(framework-workflow)
   │                              └─▶ Flowable 引擎(ACT_*,与平台共用 DataSource/事务)
   ├─▶ WorkflowTaskRecordService ──▶ sys_workflow_task_record(审批台账,同事务)
   ├─▶ WorkflowNotifyService ──▶ NotifyApi.send(notify)──▶ 站内信/邮件/短信
   └─▶ WorkflowOutcomeDispatcher ──afterCommit──▶ WorkflowOutcomeListener(业务单据回写)

平台管理员 ──/platform/workflow/template/**──▶ WorkflowTemplatePlatformController(模板目录)
租户用户   ──/workflow/model/**──▶ WorkflowModelController(建模型/草稿/发布)
           ──/workflow/task/**──▶ WorkflowTaskController(办理)
           ──/workflow/instance/**──▶ WorkflowInstanceController(发起/轨迹/撤回)
```

跨模块依赖三条：`workflow → framework-workflow`（引擎网关与校验器）、`workflow → notify`
（只经 `notify.api` 包取 `NotifyApi`）、`workflow → system`（只经 `system.api` 包取 `UserBriefPort`）。
`api` 包是本模块对外的唯一出口（`WorkflowApi`/`WorkflowOutcomeListener`/`WorkflowHealthPort` 等）；
`WorkflowHealthPort` 已有真实跨模块消费方（monitor 的引擎健康诊断），`WorkflowApi` 与
`WorkflowOutcomeListener` 暂无外部业务消费方——契约先行，等业务单据域接入。

## 包结构

```
com.snail.platform.function.workflow
├── api/                                  跨模块契约（唯一对外出口）
│   ├── WorkflowApi.java                  start/withdraw/status 三方法 + StartResult
│   ├── WorkflowStartCommand.java         发起命令 record
│   ├── WorkflowStatus.java               业务侧状态枚举 NONE/RUNNING/APPROVED/REJECTED/WITHDRAWN
│   ├── WorkflowOutcome.java              结果回写 record（businessType/businessKey/instanceId/status）
│   ├── WorkflowOutcomeListener.java      业务侧结果监听端口（按 businessType 认领）
│   └── WorkflowHealthPort.java           引擎健康只读出口（monitor 消费）
├── support/
│   └── WorkflowOutcomeDispatcher.java    结果分发单点（同 businessType 重复注册启动即拒）
├── template/                             流程模板目录（平台面）
│   ├── controller/  WorkflowTemplatePlatformController(6 端点) + WorkflowTemplateController(租户只读 2 端点)
│   ├── service/     WorkflowTemplateService（目录读写 + BPMN 白名单闸门）
│   └── entity/mapper/dto
├── model/                                租户私有模型与发布
│   ├── controller/  WorkflowModelController(11 端点) + WorkflowDefinitionController(定义原文 1 端点)
│   ├── service/     WorkflowModelService(建/改/发/挂起全链) + WorkflowHealthService
│   └── entity/mapper/dto
├── instance/                             流程实例
│   ├── controller/  WorkflowInstanceController(5 端点,不标 @OperLog)
│   ├── service/     WorkflowInstanceService(发起/轨迹/撤回/状态判定 + WorkflowApi 实现)
│   └── dto/
└── task/                                 任务中心与台账
    ├── controller/  WorkflowTaskController(7 端点)
    ├── service/     WorkflowTaskService(办理链) + WorkflowTaskRecordService(台账) + WorkflowNotifyService(通知链)
    └── entity/mapper/dto
```

## 整体设计

### 跨模块契约 WorkflowApi

业务模块接入流程的唯一入口，三方法：`start(WorkflowStartCommand)`（发起，同事务）、
`withdraw(businessType, businessKey)`（按业务键撤销）、`status(...)`（查业务侧状态，只读）。
变量只收标量与会签名单列表（网关拒绝对象型）；自带 initiator 直接报错——发起人由网关按登录人写入。
目前尚无外部业务消费方：发起链已按"单据域直调"设计好，接入即用。

### 模板 → 模型 → 定义的部署链

```
平台模板目录 sys_workflow_template(全局一份,template_key 建后不可改)
   │ 租户"从模板建模型":拷 XML + BpmnKeyRewriter 对齐 process id 到 model_key
   ▼
租户私有模型 sys_workflow_model(草稿 + 发布指针)──草稿刻意不过白名单(半成品可存,2MB 上限)
   │ 发布:validate(白名单) → processKey 必须 == model_key → engineGateway.deploy 带租户部署
   ▼
Flowable 定义(同事务回写 deploymentId/processDefinitionId/version/publishedBy/publishTime)
```

- 模板改动**不回溯**已建模型（目录 → 租户私有副本）；删除模板只删目录行；
- `model_key` = BPMN process id，建后不可改、租户内终身占用（含已删记录）；
- 引擎侧定义与历史永不删除，坏版本靠挂起/激活收口（挂起定义不影响在途实例）；
- 发布整体一个事务（引擎与平台共用 DataSource + 事务管理器）。

### 办理与办理权

办理权只在引擎网关判（function 层不重复判）：assignee 本人 → 放行；已被他人签收 → 403；
未签收且在 `candidateUsers`（抢签候选人员）→ 放行；未签收且启用角色与 `candidateGroups` 有交集 → 放行。
未签收直接 complete 时"办理即签收"（网关补 assignee，保证已办与轨迹口径）。
会签（multiInstance）已开放；并行支路上的驳回是**整单动作**（`rejectWholeInstance` 终止实例，
兄弟支线待办逐人收"被并行驳回"通知）；驳回可经 `changeActivityState` 直达任意已过节点。

### 审批台账与引擎表的分工

流转/办理/历史的事实源在引擎 ACT_* 表；`sys_workflow_task_record` 是平台视角的审批台账
（动作 start/claim/approve/reject/transfer/withdraw，操作人五列 + 目标人两列为动作时刻快照，
只增不改不删、不继承审计基类）：轨迹页时间轴、按单/按实例查询、以及**已结束实例的业务结果反推**
（引擎历史变量明细不入表，最后一个定局动作即最终结果）。台账写入与引擎动作同事务，
操作人与时刻由服务层钉死，调用方无权自报——这也是办理动作不标 `@OperLog` 的原因：
同一事实两处记会把审计表刷成业务流水。

### 通知链

`WorkflowNotifyService` 四个触发点：新待办提醒（按已开待办差集只发新节点）、抄送（ccUsers/ccGroups）、
转办提醒、发起人结果告知与撤销/整单驳回告知（跨任务去重）。全部经 `NotifyApi.send`，
`bizType = "workflow"`，通道白名单 `inner/mail/sms` 由节点扩展属性 `notifyType` 决定（未配置回落 `inner`），
抄送固定 `inner`。发送在 `afterCommit` 登记；用户展开在**登记时**完成（afterCommit 线程上下文正在清理，
届时查角色会撞"无租户上下文"）；发送用自建 `REQUIRES_NEW` 事务模板——外层事务已提交但资源未清，
REQUIRED 会挂靠导致 notify 侧自己的出站入队永不触发。失败只落日志，不回滚审批。

### 结果回写与租户口径

`WorkflowOutcomeDispatcher` 按 `businessType` 分发（重复注册启动即拒）：有活跃事务时 afterCommit 派发，
否则就地派发；监听器异常只 WARN（单据状态停在旧值，由业务侧补偿），不重试。
发起判重依据是**审批台账**而非引擎 businessKey（引擎不认识业务类型）；状态判定在途 = RUNNING，
已结束按台账最后一个定局动作反推。service 层不查 `tenant_id`——跨租户读取由网关租户过滤兜底为"不存在"。

## 端点与权限码

路径前缀 `/workflow`（租户面）与 `/platform/workflow`（平台面）；全模块动作端点**不标 `@OperLog`**
（台账即审计，模板目录写动作除外）；响应信封与全平台一致。

| 子域 | 方法 路径 | 权限码 | 说明 |
| --- | --- | --- | --- |
| 模板(平台) | `GET/POST/PUT/DELETE /platform/workflow/template/**` | `platform:workflow-template:list/create/update/delete` | 目录 6 端点，写动作挂 `@OperLog` |
| 模板(租户) | `GET /workflow/template/options` · `/{templateId}/xml` | `system:workflow-model:list` | 上架列表与原文预览（只读） |
| 模型 | `GET /workflow/model/page` · `/{id}` · `/{id}/draft` · `/{id}/definitions` | `system:workflow-model:list` | 分页/详情/设计器草稿/版本列表 |
| | `POST /workflow/model` · `PUT /{id}` · `DELETE /{id}` | `system:workflow-model:create/update/delete` | 建/改/删（挂 `@OperLog`） |
| | `PUT /{id}/draft` | `system:workflow-model:update` | 设计器自动保存（高频，不挂日志） |
| | `POST /{id}/publish` · `/{id}/suspend` · `/{id}/activate` | `system:workflow-model:publish` | 发布/挂起/激活 |
| 定义 | `GET /workflow/definition/{definitionId}/xml` | `system:workflow-model:list` | 已发布版本 BPMN 原文只读回显 |
| 实例 | `POST /workflow/instance` | `system:workflow-instance:start` | 发起（裸流程入口） |
| | `GET /workflow/instance/started` · `/{instanceId}` · `/{instanceId}/trace` | `system:workflow-instance:list` | 我发起的/详情/轨迹（trace 支持可选 diagram） |
| | `POST /workflow/instance/{instanceId}/withdraw` | `system:workflow-instance:withdraw` | 撤销（只认发起人） |
| 任务 | `GET /workflow/task/todo` · `/done` | `system:workflow-task:list` / `done` | 待办/已办分页 |
| | `POST /workflow/task/{taskId}/claim` · `/{taskId}/approve` · `/{taskId}/reject` · `/{taskId}/transfer` | `system:workflow-task:handle` | 签收/通过/驳回/转办 |
| | `POST /workflow/task/{taskId}/next-nodes` | `system:workflow-task:handle` | 提交前下一节点预测（只读） |

## 存储

- `sys_workflow_template`（平台目录，ignore 清单，`template_key` 全局唯一含已删）与
  `sys_workflow_model`（租户托管，草稿 + 发布指针）的 DDL 与种子在
  [`V3__init_workflow.sql`](../../snail-platform-start/src/main/resources/db/migration/workflow/V3__init_workflow.sql)；
- `sys_workflow_task_record`（审批台账，只增不改）同在 V3；
- 引擎 ACT_* 表同由 V3 建（`flowable.database-schema-update=false`，建表归 Flyway）；
- 模型删除只删元数据行，引擎部署与历史保留——`model_key` 终身占用。

## 使用方式

### 构建与启动

```bash
cd snail-platform-backend
mvn -q -pl snail-platform-function/snail-function-workflow -am -DskipTests compile   # 本模块编译
mvn -pl snail-platform-start spring-boot:run                                          # dev 联调
```

### 业务模块接入（Java）

```java
WorkflowStartResult result = workflowApi.start(new WorkflowStartCommand(
        "expense-approval",            // 定义标识 = BPMN process id
        "expense",                     // 业务域标签
        "EXP-2026-001",                // 业务单据号
        "张三的差旅报销",                // 标题
        Map.of("amount", 3200,         // 标量变量;会签名单用 List<String>
               "approvers", List.of("u1", "u2"))));
```

- 在事务里调用是安全的：发起与业务写入原子提交；发起成功即派发 `RUNNING` 结果；
- 结果监听：实现 `WorkflowOutcomeListener` 并声明 `businessType()`，审批通过/驳回/撤销后
  收到 `WorkflowOutcome`（afterCommit 派发，失败只留日志需业务侧补偿）；
- 收件人/通知面：BPMN 节点上配 `assignee/candidateGroups/notifyType/ccUsers`，通知自动发出。

### 手工验证（curl）

```bash
TOKEN=<登录令牌>

# 发起(裸流程)
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"definitionKey":"expense-approval","title":"测试流程","variables":{"amount":1}}' \
  "http://localhost:8080/workflow/instance"

# 我的待办 → 办理
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:8080/workflow/task/todo"
curl -s -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"comment":"同意"}' "http://localhost:8080/workflow/task/<taskId>/approve"

# 轨迹(台账快照 + 引擎在途)
curl -s -H "Authorization: Bearer $TOKEN" \
  "http://localhost:8080/workflow/instance/<instanceId>/trace"
```

## 验证手段

- **本模块无独立单测**；端到端流程测试（发起→办理→结果回写→整单驳回→通知落库）与
  架构纪律测试（api 包边界）规划中、尚未入仓（start 无 src/test）；
- 模块编译：`mvn -q -pl snail-platform-function/snail-function-workflow -am -DskipTests compile`；
- 全量回归：`mvn -pl snail-platform-start test`（测试落地后生效；需本机 MySQL + Valkey）；
- 引擎与 BPMN 校验的单测已在 framework 侧落地：`WorkflowNextNodePredictorTest`
  （分支推演/并行扇出）与 `WorkflowParallelJoinTest`（支路识别）；
- 手工链路按上文 curl 清单；轨迹页核对台账与引擎两侧口径是否同屏。

## 已知边界与注意事项

1. **`WorkflowApi` 尚无外部消费方**：契约与实现已就绪，首个单据域接入前接口稳定性以本 README 为准；
2. **台账即审计，动作端点不标 `@OperLog`**（模板目录写动作除外）：不要往任务办理端点上补 `@OperLog`，
   同一事实两处记；
3. **发起判重按台账**：同 businessType+businessKey 在途即拒；引擎侧 businessKey 不参与判重；
4. **撤销只认发起人**：`startUserId` 解析失败即无人可撤；已结束实例撤销 400；
5. **通知失败不影响审批**：afterCommit 登记失败或发送失败只落日志，站内信靠收件行兜底；
6. **并行驳回是整单动作**：并行支路上驳回会终止整个实例，兄弟支线待办逐人收通知——不要当单支线驳回用；
7. **草稿不过 BPMN 白名单**：半成品可存（仅 2MB 上限），发布才校验——从草稿到发布之间没有中间态拦截；
8. **引擎表与历史永不删除**：模型删除后 `model_key` 仍被引擎占用，重建同名模型需换 key；
9. **`WorkflowOutcomeListener` 异常不重试**：监听器抛错只 WARN，单据状态可能停在旧值，
   业务侧要自备补偿（对账或重放）；
10. **通知用户展开在登记时完成**：afterCommit 线程不再查库——调用方在事务里改角色后立即发起，
    收件人以发起事务提交前的授权为准。
