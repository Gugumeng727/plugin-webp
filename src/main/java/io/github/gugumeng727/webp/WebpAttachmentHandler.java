package io.github.gugumeng727.webp;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import run.halo.app.core.attachment.ThumbnailSize;
import run.halo.app.core.extension.attachment.Attachment;
import run.halo.app.core.extension.attachment.Policy;
import run.halo.app.core.extension.attachment.endpoint.AttachmentHandler;
import run.halo.app.core.extension.attachment.endpoint.SimpleFilePart;
import run.halo.app.core.extension.attachment.endpoint.UploadOption;
import run.halo.app.extension.ConfigMap;
import run.halo.app.plugin.PluginConfigUpdatedEvent;
import run.halo.app.plugin.ReactiveSettingFetcher;
import run.halo.app.plugin.extensionpoint.ExtensionGetter;

/**
 * 接管全局图片上传：先把图片转换为 WebP，再交给其它 AttachmentHandler（本地存储、S3 等）保存。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class WebpAttachmentHandler implements AttachmentHandler {

    private static final Logger log = LoggerFactory.getLogger(WebpAttachmentHandler.class);

    /**
     * 设置缓存的有效期，避免每次上传都读取 ConfigMap。
     */
    private static final Duration SETTING_CACHE_TTL = Duration.ofSeconds(30);

    private final ReactiveSettingFetcher settingFetcher;

    private final ExtensionGetter extensionGetter;

    private final WebpConversionScheduler conversionScheduler;

    private final WebpMetrics metrics;

    private final WebpConverter converter = new WebpConverter();

    private volatile CachedSetting cachedSetting;

    public WebpAttachmentHandler(ReactiveSettingFetcher settingFetcher, ExtensionGetter extensionGetter,
        WebpConversionScheduler conversionScheduler, WebpMetrics metrics) {
        this.settingFetcher = settingFetcher;
        this.extensionGetter = extensionGetter;
        this.conversionScheduler = conversionScheduler;
        this.metrics = metrics;
    }

    @Override
    public Mono<Attachment> upload(UploadContext context) {
        return fetchSetting()
            .flatMap(setting -> {
                var file = context.file();
                var contentType = file.headers().getContentType();
                if (!setting.isEnabled() || !WebpConverter.isMaybeImage(file.filename(), contentType)) {
                    return Mono.empty();
                }
                // 优先用 Content-Length 预检，超限直接跳过且不消耗流，让后续 Handler 保存原图
                var contentLength = file.headers().getContentLength();
                long maxBytes = setting.getMaxFileSizeMb() > 0
                    ? setting.getMaxFileSizeMb() * 1024L * 1024L : Long.MAX_VALUE;
                if (contentLength > 0 && contentLength > maxBytes) {
                    log.debug("Skip [{}]: content-length {} exceeds maxFileSizeMb={}.",
                        file.filename(), contentLength, setting.getMaxFileSizeMb());
                    return Mono.empty();
                }
                return readAll(file.content())
                    .flatMap(bytes -> {
                        // 无 Content-Length 时缓冲后再判断体积，超限则上传原图（此时 bytes 已在内存中）
                        if (bytes.length > maxBytes) {
                            log.debug("Skip [{}]: buffered size {} exceeds maxFileSizeMb={}.",
                                file.filename(), bytes.length, setting.getMaxFileSizeMb());
                            return delegateOriginal(context, file, bytes);
                        }
                        return convert(bytes, file.filename(), setting)
                            .flatMap(converted -> delegate(context, file, bytes, converted));
                    });
            });
    }

    @Override
    public Mono<Attachment> delete(DeleteContext context) {
        return Mono.empty();
    }

    @Override
    public Mono<Map<ThumbnailSize, URI>> getThumbnailLinks(Attachment attachment, Policy policy,
        ConfigMap configMap) {
        // WebP 缩略图：先委托给实际存储策略的 Handler（本地/S3），若其不支持（返回空），
        // 则回退到原图 permalink，确保主题中的 <img> 始终有图可显示。
        return extensionGetter.getExtensions(AttachmentHandler.class)
            .filter(handler -> handler != this && !handler.getClass().equals(getClass()))
            .concatMap(handler -> handler.getThumbnailLinks(attachment, policy, configMap))
            .filter(map -> map != null && !map.isEmpty())
            .next()
            .switchIfEmpty(Mono.fromCallable(() -> fallbackThumbnailLinks(attachment)));
    }

    private Map<ThumbnailSize, URI> fallbackThumbnailLinks(Attachment attachment) {
        Map<ThumbnailSize, URI> links = new EnumMap<>(ThumbnailSize.class);
        if (attachment.getStatus() != null && attachment.getStatus().getPermalink() != null) {
            URI permalink = URI.create(attachment.getStatus().getPermalink());
            for (ThumbnailSize size : ThumbnailSize.values()) {
                links.put(size, permalink);
            }
        }
        return links;
    }

    /**
     * 获取设置，带内存缓存与 TTL。
     */
    private Mono<WebpSetting> fetchSetting() {
        var cached = cachedSetting;
        if (cached != null && cached.isValid()) {
            return Mono.just(cached.setting());
        }
        return settingFetcher.fetch(WebpSetting.GROUP, WebpSetting.class)
            .defaultIfEmpty(WebpSetting.defaults())
            .doOnNext(setting -> cachedSetting = new CachedSetting(setting, Instant.now().plus(SETTING_CACHE_TTL)));
    }

    /**
     * 配置变更时立即失效缓存。
     */
    @EventListener(PluginConfigUpdatedEvent.class)
    public void onConfigUpdated(PluginConfigUpdatedEvent event) {
        cachedSetting = null;
        log.debug("Plugin config updated, setting cache invalidated.");
    }

    private Mono<Optional<WebpConverter.ConvertedImage>> convert(byte[] bytes, String filename,
        WebpSetting setting) {
        return Mono.fromCallable(() -> converter.convert(bytes, filename, setting))
            .subscribeOn(conversionScheduler.get())
            .doOnNext(result -> {
                if (result.isPresent()) {
                    metrics.recordSuccess();
                } else {
                    metrics.recordSkip();
                }
            })
            .onErrorResume(error -> {
                log.warn("Failed to convert image [{}] to WebP, upload the original file instead.", filename, error);
                metrics.recordFailure();
                return Mono.just(Optional.empty());
            });
    }

    private Mono<Attachment> delegate(UploadContext context, FilePart original, byte[] bytes,
        Optional<WebpConverter.ConvertedImage> converted) {
        FilePart filePart;
        if (converted.isPresent()) {
            var image = converted.get();
            int ratio = bytes.length > 0 ? (int) (image.bytes().length * 100L / bytes.length) : 100;
            log.info("Converted image [{}] to WebP: {} -> {} bytes ({}%).",
                original.filename(), bytes.length, image.bytes().length, ratio);
            filePart = new SimpleFilePart(
                image.filename(),
                Flux.defer(() -> Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(image.bytes()))),
                WebpConverter.WEBP_MEDIA_TYPE
            );
        } else {
            filePart = new SimpleFilePart(
                original.filename(),
                Flux.defer(() -> Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(bytes))),
                original.headers().getContentType()
            );
        }
        return doDelegate(context, filePart);
    }

    private Mono<Attachment> delegateOriginal(UploadContext context, FilePart original, byte[] bytes) {
        var filePart = new SimpleFilePart(
            original.filename(),
            Flux.defer(() -> Flux.just(DefaultDataBufferFactory.sharedInstance.wrap(bytes))),
            original.headers().getContentType()
        );
        return doDelegate(context, filePart);
    }

    private Mono<Attachment> doDelegate(UploadContext context, FilePart filePart) {
        var newContext = new UploadOption(filePart, context.policy(), context.configMap(), context.group());
        return extensionGetter.getExtensions(AttachmentHandler.class)
            .filter(handler -> handler != this && !handler.getClass().equals(getClass()))
            .concatMap(handler -> handler.upload(newContext))
            .next()
            .switchIfEmpty(Mono.error(() -> new IllegalStateException(
                "No attachment handler available to store the uploaded file")));
    }

    private static Mono<byte[]> readAll(Flux<DataBuffer> content) {
        return DataBufferUtils.join(content)
            .map(buffer -> {
                try {
                    var bytes = new byte[buffer.readableByteCount()];
                    buffer.read(bytes);
                    return bytes;
                } finally {
                    DataBufferUtils.release(buffer);
                }
            });
    }

    private record CachedSetting(WebpSetting setting, Instant expireAt) {
        boolean isValid() {
            return Instant.now().isBefore(expireAt);
        }
    }
}
