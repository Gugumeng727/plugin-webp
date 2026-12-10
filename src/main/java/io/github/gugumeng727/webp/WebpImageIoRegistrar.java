package io.github.gugumeng727.webp;

import com.luciad.imageio.webp.WebPImageReaderSpi;
import com.luciad.imageio.webp.WebPImageWriterSpi;
import javax.imageio.spi.IIORegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.stereotype.Component;

/**
 * 将 webp-imageio 的 Reader/Writer SPI 注册到全局 IIORegistry。
 *
 * <p>插件类加载器与 Halo 主程序类加载器相互隔离，仅依赖 META-INF/services 自动注册
 * 可能对主程序的 ImageIO 不可见。显式注册到默认 IIORegistry 后，Halo 内置的缩略图服务
 * 等基于 ImageIO 的组件即可读取/写入 WebP 图片。</p>
 */
@Component
public class WebpImageIoRegistrar implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(WebpImageIoRegistrar.class);

    @Override
    public void afterPropertiesSet() {
        var registry = IIORegistry.getDefaultInstance();
        try {
            registry.registerServiceProvider(new WebPImageReaderSpi());
            log.info("Registered WebP ImageReader SPI into global IIORegistry.");
        } catch (Throwable t) {
            log.warn("Failed to register WebP ImageReader SPI; built-in WebP thumbnail may not work.", t);
        }
        try {
            registry.registerServiceProvider(new WebPImageWriterSpi());
            log.info("Registered WebP ImageWriter SPI into global IIORegistry.");
        } catch (Throwable t) {
            log.warn("Failed to register WebP ImageWriter SPI.", t);
        }
    }
}
