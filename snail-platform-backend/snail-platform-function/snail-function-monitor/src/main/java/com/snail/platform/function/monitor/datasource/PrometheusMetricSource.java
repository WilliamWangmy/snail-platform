package com.snail.platform.function.monitor.datasource;

import com.snail.platform.function.monitor.config.MonitorProperties;
import com.snail.platform.function.monitor.metric.MetricKey;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 职责:Prometheus 指标源——按 queries 映射逐键查 /api/v1/query,虚拟并行总预算内收集(DD-06);
 * 空结果/非 success/超时的键缺席(采样器回退内置),baseUrl 为空 fetch 直接返回空。
 * 上游:MetricSampler(按 metrics.source 取用);下游:Prometheus HTTP API。
 * 口径:地址只来自 monitor.yml(SSRF 收口);凭据 basic auth 只进请求头不回吐;
 * 失败不抛出、不逐键打日志——每 tick 聚合一条 warn,连续整 tick 零取回按 FAILURE_LOG_EVERY 退避(B8-07);
 * 线程池与 HttpClient 一样常驻复用,停机由 destroy 收口(B8-07:每 tick 新建 cached pool 会持续起停线程)。
 */
@Component
public class PrometheusMetricSource implements MetricSource, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(PrometheusMetricSource.class);

    /** 整 tick 零取回时聚合日志的退避间隔(次):首打一次,之后每 N 个 tick 一次 */
    static final int FAILURE_LOG_EVERY = 10;

    /** 单条聚合日志里最多列出的失败键数 */
    private static final int MAX_LISTED_FAILURES = 6;

    private final MonitorProperties properties;
    private final ObjectMapper objectMapper;

    /** 连接层复用(切 prometheus 源后每 tick ~23 键并发查询,HttpClient 每键新建会耗尽端口/句柄);
     *  connect 超时取配置值,请求级超时仍按 timeout-ms 每次设置 */
    private final java.net.http.HttpClient client;

    /** 查询线程池:与 client 同生命周期常驻,大小即并发上限,避免每 tick 起停一批线程 */
    private final ExecutorService executor;

    /** 连续整 tick 零取回的次数,用于日志退避 */
    private final AtomicInteger consecutiveEmptyTicks = new AtomicInteger();

    public PrometheusMetricSource(MonitorProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.client = java.net.http.HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getMetrics().getPrometheus().getTimeoutMs()))
                .build();
        int concurrency = Math.max(1, properties.getMetrics().getPrometheus().getQueryConcurrency());
        this.executor = Executors.newFixedThreadPool(concurrency, runnable -> {
            Thread thread = new Thread(runnable, "monitor-prometheus-query");
            thread.setDaemon(true);
            return thread;
        });
    }

    @Override
    public void destroy() {
        executor.shutdownNow();
    }

    @Override
    public String name() {
        return "prometheus";
    }

    @Override
    public Map<String, Double> fetch(Set<String> keys) {
        Map<String, String> queries = properties.getMetrics().getPrometheus().getQueries();
        if (properties.getMetrics().getPrometheus().getBaseUrl() == null
                || properties.getMetrics().getPrometheus().getBaseUrl().isBlank()) {
            return Map.of();
        }
        // 停机窗口里调度线程可能还有一 tick 未走完:池已关即放弃外部源,由采样器回退内置,不抛出
        if (executor.isShutdown()) {
            return Map.of();
        }
        // 请求键 ∩ 映射键:未映射的键回退内置(DD-06)
        List<String> mapped = keys.stream().filter(queries::containsKey).toList();
        if (mapped.isEmpty()) {
            return Map.of();
        }
        Map<String, Double> result = new LinkedHashMap<>();
        Map<String, String> failures = new ConcurrentHashMap<>();
        try {
            List<Future<Void>> futures = new ArrayList<>();
            for (String key : mapped) {
                futures.add(executor.submit(() -> {
                    Outcome outcome = queryOne(queries.get(key));
                    if (outcome.value() != null) {
                        synchronized (result) {
                            result.put(key, outcome.value());
                        }
                    } else {
                        failures.put(key, outcome.reason());
                    }
                    return null;
                }));
            }
            long deadline = System.currentTimeMillis() + properties.getMetrics().getPrometheus().getTotalTimeoutMs();
            for (int i = 0; i < futures.size(); i++) {
                Future<Void> future = futures.get(i);
                try {
                    future.get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                } catch (Exception e) {
                    // 超时/取消:同 tick 的逐键异常只累积原因,日志留到末尾聚合一条
                    future.cancel(true);
                    failures.put(mapped.get(i), "超总预算未返回");
                }
            }
        } finally {
            logTick(mapped.size(), result.size(), failures);
        }
        return result;
    }

    /**
     * 每 tick 一条聚合日志(B8-07):Prometheus 不可达时逐键 warn 会写 ~45 行/分钟,这里压成一行并列出失败键。
     * 部分成功(取回 > 0)每 tick 都报——情况会变且量有界;整 tick 零取回按 FAILURE_LOG_EVERY 退避,其余降 debug。
     */
    private void logTick(int requested, int fetched, Map<String, String> failures) {
        if (failures.isEmpty()) {
            consecutiveEmptyTicks.set(0);
            return;
        }
        List<String> keys = new ArrayList<>(failures.keySet());
        StringBuilder detail = new StringBuilder();
        for (int i = 0; i < Math.min(keys.size(), MAX_LISTED_FAILURES); i++) {
            if (i > 0) {
                detail.append(", ");
            }
            detail.append(keys.get(i)).append('=').append(failures.get(keys.get(i)));
        }
        if (keys.size() > MAX_LISTED_FAILURES) {
            detail.append(" …另有 ").append(keys.size() - MAX_LISTED_FAILURES).append(" 个失败键未列出");
        }
        String message = "monitor prometheus 本 tick 取回 {}/{} 键,失败: {}";
        if (fetched > 0) {
            log.warn(message, fetched, requested, detail);
            consecutiveEmptyTicks.set(0);
            return;
        }
        int streak = consecutiveEmptyTicks.incrementAndGet();
        if (streak == 1 || streak % FAILURE_LOG_EVERY == 0) {
            log.warn(message + "(连续 {} 个 tick 全失败)", fetched, requested, detail, streak);
        } else if (log.isDebugEnabled()) {
            log.debug(message, fetched, requested, detail);
        }
    }

    /**
     * 单键查询结果:取到值即 value,否则 reason 说明失败原因(交 fetch 聚合,不在这里落日志)。
     */
    private record Outcome(Double value, String reason) {

        static Outcome of(Double value) {
            return new Outcome(value, null);
        }

        static Outcome failed(String reason) {
            return new Outcome(null, reason);
        }
    }

    /** 单键查询:GET /api/v1/query?query=...;空结果/非 success 返回失败原因 */
    private Outcome queryOne(String promql) {
        try {
            String url = properties.getMetrics().getPrometheus().getBaseUrl()
                    + "/api/v1/query?query=" + URLEncoder.encode(promql, StandardCharsets.UTF_8);
            java.net.http.HttpRequest.Builder request = java.net.http.HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofMillis(properties.getMetrics().getPrometheus().getTimeoutMs()))
                    .GET();
            String username = properties.getMetrics().getPrometheus().getUsername();
            String password = properties.getMetrics().getPrometheus().getPassword();
            if (username != null && !username.isBlank()) {
                String auth = java.util.Base64.getEncoder().encodeToString(
                        (username + ":" + password).getBytes(StandardCharsets.UTF_8));
                request.header("Authorization", "Basic " + auth);
            }
            java.net.http.HttpResponse<String> response =
                    client.send(request.build(), java.net.http.HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return Outcome.failed("HTTP " + response.statusCode());
            }
            JsonNode root = objectMapper.readTree(response.body());
            String status = root.path("status").asText("");
            if (!"success".equals(status)) {
                return Outcome.failed("status=" + (status.isBlank() ? "无" : status));
            }
            JsonNode first = root.path("data").path("result").path(0);
            if (first.isMissingNode() || first.path("value").path(1).isMissingNode()) {
                return Outcome.failed("空结果");
            }
            String raw = first.path("value").path(1).asText();
            try {
                double parsed = Double.parseDouble(raw);
                // PromQL 的 0/0 会原样回 "NaN"/"+Inf"(比率型查询无流量时必然如此):写进 DOUBLE 列要么报错要么静默变 0,
                // 批量落库后一条脏值会带走整 tick,所以按失败键处理,交内置补采(B8-05 的连带口径)
                if (!Double.isFinite(parsed)) {
                    return Outcome.failed("非有限值:" + raw);
                }
                return Outcome.of(parsed);
            } catch (NumberFormatException e) {
                return Outcome.failed("非数值:" + truncate(raw));
            }
        } catch (Exception e) {
            return Outcome.failed(e.getClass().getSimpleName() + ":" + truncate(e.getMessage()));
        }
    }

    /** 失败原因截断:聚合日志一行可读,不放大底层堆栈式长消息 */
    private static String truncate(String text) {
        if (text == null || text.isBlank()) {
            return "无原因";
        }
        String oneLine = text.replace('\n', ' ').replace('\r', ' ');
        return oneLine.length() <= 80 ? oneLine : oneLine.substring(0, 80) + "…";
    }

    /** 映射键数(状态端点 mappedKeys 出参):queries ∩ MetricKey.all() */
    public int mappedKeyCount() {
        Set<String> all = MetricKey.all();
        return (int) properties.getMetrics().getPrometheus().getQueries().keySet().stream()
                .filter(all::contains).count();
    }

    /** 总键数(状态端点 totalKeys 出参) */
    public int totalKeyCount() {
        return MetricKey.all().size();
    }
}
