package com.snail.platform.function.payment.support;

import com.snail.platform.function.payment.config.SnailPaymentProperties;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * 职责:支付回调业务有界线程池执行器——默认 8 线程 / 队列 200,等待上限 timeouts 毫秒(默认 4500ms)。
 * 口径:超时后不取消后台任务(可继续完成,由状态 CAS 与成功记录唯一键收敛);队列满抛 RejectedExecutionException;
 * 回调只做本地验签/解密/校验/CAS 更新,不做外部 HTTP 调用。
 */
@Component
public class PaymentCallbackExecutor implements DisposableBean {

    /** 有界线程池 */
    private final ThreadPoolExecutor executor;

    /** 等待上限毫秒 */
    private final long timeoutMs;

    /** 按配置创建有界线程池并固定等待上限。 */
    public PaymentCallbackExecutor(SnailPaymentProperties properties) {
        SnailPaymentProperties.Callback callback = properties.getCallback();
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory threadFactory = runnable -> {
            Thread thread = new Thread(runnable, "payment-callback-" + sequence.incrementAndGet());
            thread.setDaemon(false);
            return thread;
        };
        this.executor = new ThreadPoolExecutor(callback.getWorkerThreads(), callback.getWorkerThreads(),
                0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(callback.getQueueCapacity()),
                threadFactory, new ThreadPoolExecutor.AbortPolicy());
        this.timeoutMs = callback.getTimeoutMs();
    }

    /**
     * 提交回调任务并等待结果,超时抛 TimeoutException(后台任务继续运行)。
     *
     * @param task 回调处理任务
     * @param <T>  结果类型
     * @return 任务结果
     * @throws TimeoutException             等待超时
     * @throws RejectedExecutionException   线程池队列已满
     */
    public <T> T execute(Callable<T> task) throws TimeoutException {
        Future<T> future = executor.submit(task);
        try {
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待支付回调处理被中断");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException("支付回调处理失败", cause);
        }
    }

    /** 容器关闭时立即终止回调线程池,避免遗留非守护线程阻塞应用退出 */
    @Override
    public void destroy() {
        executor.shutdownNow();
    }
}
