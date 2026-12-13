# snail-framework-job

定时任务公共基建：xxl-job（分布式调度）与 Spring `@Scheduled`（轻量本地任务）双引擎的公共配置与公共代码单点，业务模块引本模块即用。

## 装配

| Bean | 条件 | 职责 |
|---|---|---|
| `SnailJobConfig` | `snail.job.enabled=true` | 配置绑定 + 总开关一致性校验（双引擎全关拒绝启动）+ Redis 锁面条件装配 |
| `SnailJobSchedulingConfig` | `snail.job.scheduling.enabled=true` | `@EnableScheduling` + 按 `snail.job.scheduling` 参数自建 `taskScheduler`（Boot 自动配置退避） |
| `SnailXxlJobConfig` | `snail.job.xxl.enabled=true` | `XxlJobSpringExecutor`（随容器 start/destroy，向调度中心注册/反注册） |
| `JobLockAspect` | 类路径存在 `StringRedisTemplate` | `@JobLock` 的 Redis SETNX 抢锁/原子释放 |

配置住 `snail-platform-start` 的 `config/job.yml`（经 `spring.config.import` 导入），凭据（access-token）一律环境变量注入。

## 业务侧使用

```java
// 分布式任务:调度中心配 cron + 路由策略;分片广播下按序号取模切数据
@XxlJob("orderTimeoutScan")
public void orderTimeoutScan() {
    // belongsToShard(seq) 见 JobShardSupport
}

// 本地轻量任务:多实例防重复靠 @JobLock,抢不到锁的实例直接跳过本次触发
@JobLock(key = "sessionCleanup", lease = "30m")
@Scheduled(cron = "0 0 3 * * ?")
public void sessionCleanup() { ... }
```

## 口径

- **xxl-job-core 收敛**：xxl API 只准本模块感知，业务侧分片语义一律走 `JobShardSupport`（非 xxl 上下文按单分片降级，handler 代码两条链路行为一致）。
- **防重复执行分层**：xxl 任务由调度中心路由策略负责；Spring 任务由 `@JobLock` 负责，`lease` 必须大于任务最长执行时间，释放走 Lua 比对锁值防误删。
- **拒绝启动而非静默降级**：引擎开启但必填参数缺失、总开关开着但双引擎全关，启动即失败（对齐 storage/JWT 校验姿势）。
- **调度池单口径**：池参数只有 `snail.job.scheduling.*`，不再走 `spring.task.scheduling.*` 第二来源。

## 上游 / 下游

- 上游：`config/job.yml`；调度中心（xxl-job-admin，版本须与 xxl-job-core 配套 3.4.x）。
- 下游：持有定时任务的业务/function 模块；`snail-framework-redis`（optional，仅为锁面）。
