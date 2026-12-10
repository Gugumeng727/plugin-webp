package io.github.gugumeng727.webp;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * WebP 转换指标收集。
 *
 * <p>Micrometer 由 Halo（Spring Boot Actuator）运行时提供，通过 {@link ObjectProvider}
 * 可选注入，避免在缺少 Actuator 的环境下导致插件启动失败。</p>
 */
@Component
public class WebpMetrics {

    private final Counter successCounter;

    private final Counter failureCounter;

    private final Counter skipCounter;

    public WebpMetrics(ObjectProvider<MeterRegistry> registryProvider) {
        MeterRegistry registry = registryProvider.getIfAvailable();
        if (registry != null) {
            this.successCounter = Counter.builder("webp.conversion.success")
                .description("Number of images successfully converted to WebP")
                .register(registry);
            this.failureCounter = Counter.builder("webp.conversion.failure")
                .description("Number of image conversions that failed")
                .register(registry);
            this.skipCounter = Counter.builder("webp.conversion.skip")
                .description("Number of images skipped (not converted)")
                .register(registry);
        } else {
            this.successCounter = null;
            this.failureCounter = null;
            this.skipCounter = null;
        }
    }

    public void recordSuccess() {
        if (successCounter != null) {
            successCounter.increment();
        }
    }

    public void recordFailure() {
        if (failureCounter != null) {
            failureCounter.increment();
        }
    }

    public void recordSkip() {
        if (skipCounter != null) {
            skipCounter.increment();
        }
    }
}
