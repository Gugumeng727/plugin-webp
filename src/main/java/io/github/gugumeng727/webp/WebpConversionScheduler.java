package io.github.gugumeng727.webp;

import jakarta.annotation.PreDestroy;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * WebP 转换专用调度器。
 *
 * <p>图片编解码是 CPU 密集型阻塞操作，使用独立的有界线程池可以避免与应用其它
 * {@code boundedElastic} 任务互相挤占，同时限制最大并发数防止转换压垮服务器。</p>
 */
@Component
public class WebpConversionScheduler implements DisposableBean {

    private final Scheduler scheduler;

    private final ScheduledThreadPoolExecutor executor;

    public WebpConversionScheduler() {
        int threads = Math.max(2, Runtime.getRuntime().availableProcessors() / 2);
        this.executor = new ScheduledThreadPoolExecutor(threads, new NamedThreadFactory());
        this.executor.setRemoveOnCancelPolicy(true);
        this.scheduler = Schedulers.fromExecutor(executor);
    }

    public Scheduler get() {
        return scheduler;
    }

    @PreDestroy
    @Override
    public void destroy() {
        scheduler.dispose();
        executor.shutdownNow();
    }

    private static final class NamedThreadFactory implements ThreadFactory {

        private final AtomicInteger counter = new AtomicInteger();

        @Override
        public Thread newThread(Runnable r) {
            var thread = new Thread(r, "webp-conversion-" + counter.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        }
    }
}
