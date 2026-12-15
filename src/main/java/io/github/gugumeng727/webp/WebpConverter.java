package io.github.gugumeng727.webp;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.luciad.imageio.webp.CompressionType;
import com.luciad.imageio.webp.WebPImageWriterSpi;
import com.luciad.imageio.webp.WebPWriteParam;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;

/**
 * 将常见格式的图片转换为 WebP。
 */
public class WebpConverter {

    private static final Logger log = LoggerFactory.getLogger(WebpConverter.class);

    public static final MediaType WEBP_MEDIA_TYPE = MediaType.parseMediaType("image/webp");

    /**
     * Halo 附件名最大字节数。
     */
    private static final int MAX_FILENAME_BYTES = 250;

    /**
     * 防止解压炸弹，超过该像素数的图片不做处理。
     */
    private static final long MAX_PIXELS = 50_000_000L;

    private static final Set<String> SUPPORTED_CONTENT_TYPES = Set.of(
        "image/jpeg",
        "image/jpg",
        "image/pjpeg",
        "image/png",
        "image/gif",
        "image/bmp",
        "image/x-ms-bmp",
        "image/tiff"
    );

    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of(
        "jpg", "jpeg", "jpe", "png", "gif", "bmp", "dib", "tif", "tiff"
    );

    /**
     * 根据文件名和 Content-Type 粗略判断是否可能是需要转换的图片，用于避免缓冲非图片文件。
     */
    public static boolean isMaybeImage(String filename, MediaType mediaType) {
        if (mediaType != null) {
            var value = mediaType.getType().toLowerCase(Locale.ROOT)
                + "/" + mediaType.getSubtype().toLowerCase(Locale.ROOT);
            if (SUPPORTED_CONTENT_TYPES.contains(value)) {
                return true;
            }
            // image/svg+xml、image/avif、image/heic 等暂不支持
            if ("image".equalsIgnoreCase(mediaType.getType())) {
                return false;
            }
        }
        var extension = extensionOf(filename);
        return extension != null && SUPPORTED_EXTENSIONS.contains(extension);
    }

    /**
     * 尝试转换为 WebP。返回 empty 表示不处理，继续使用原文件。
     */
    public Optional<ConvertedImage> convert(byte[] bytes, String filename, WebpSetting setting) {
        if (bytes == null || bytes.length == 0) {
            log.debug("Skip [{}]: empty content.", filename);
            return Optional.empty();
        }
        var format = sniff(bytes);
        if (format == null) {
            log.debug("Skip [{}]: unsupported image format (magic number not recognized).", filename);
            return Optional.empty();
        }
        if (format == ImageFormat.WEBP) {
            log.debug("Skip [{}]: already WebP.", filename);
            return Optional.empty();
        }
        if (setting.getMinFileSizeKb() > 0 && bytes.length < setting.getMinFileSizeKb() * 1024L) {
            log.debug("Skip [{}]: file size {} bytes below minFileSizeKb={}.", filename, bytes.length,
                setting.getMinFileSizeKb());
            return Optional.empty();
        }

        var image = readImage(bytes, format, setting);
        if (image == null) {
            log.debug("Skip [{}]: failed to decode image or animated image skipped.", filename);
            return Optional.empty();
        }
        image = normalize(image);
        image = applyOrientation(image, readOrientation(bytes));
        image = resize(image, setting.getMaxWidth(), setting.getMaxHeight());

        byte[] webp;
        try {
            webp = encode(image, setting);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to encode image to WebP", e);
        }
        if (webp.length == 0) {
            log.debug("Skip [{}]: encoded WebP is empty.", filename);
            return Optional.empty();
        }
        if (setting.isKeepOriginalIfLarger() && webp.length >= bytes.length) {
            log.debug("Skip [{}]: WebP size {} >= original {} bytes, keep original.",
                filename, webp.length, bytes.length);
            return Optional.empty();
        }
        return Optional.of(new ConvertedImage(webp, webpFilename(filename)));
    }

    private static BufferedImage readImage(byte[] bytes, ImageFormat format, WebpSetting setting) {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                return null;
            }
            // 按格式名精确匹配 Reader，不用 ImageIO.getImageReaders(input)：
            // 后者会回调所有已注册 SPI 的 canDecodeInput，其他插件注册的 SPI 异常会波及本插件。
            Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format.formatName);
            if (!readers.hasNext()) {
                return null;
            }
            var reader = readers.next();
            try {
                reader.setInput(input, false, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || (long) width * height > MAX_PIXELS) {
                    return null;
                }
                if (setting.getAnimatedStrategy() == WebpSetting.AnimatedStrategy.SKIP
                    && reader.getNumImages(true) > 1) {
                    return null;
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static BufferedImage normalize(BufferedImage source) {
        int width = source.getWidth();
        int height = source.getHeight();
        int type = source.getColorModel().hasAlpha()
            ? BufferedImage.TYPE_INT_ARGB
            : BufferedImage.TYPE_INT_RGB;
        var target = new BufferedImage(width, height, type);
        var graphics = target.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.Src);
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private static BufferedImage resize(BufferedImage source, int maxWidth, int maxHeight) {
        int width = source.getWidth();
        int height = source.getHeight();
        double scale = 1.0;
        if (maxWidth > 0 && width > maxWidth) {
            scale = Math.min(scale, (double) maxWidth / width);
        }
        if (maxHeight > 0 && height > maxHeight) {
            scale = Math.min(scale, (double) maxHeight / height);
        }
        if (scale >= 1.0) {
            return source;
        }
        int targetWidth = Math.max(1, (int) Math.round(width * scale));
        int targetHeight = Math.max(1, (int) Math.round(height * scale));
        var target = new BufferedImage(
            targetWidth,
            targetHeight,
            source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB
        );
        var graphics = target.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.drawImage(source, 0, 0, targetWidth, targetHeight, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private static int readOrientation(byte[] bytes) {
        try {
            Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(bytes));
            var directory = metadata.getFirstDirectoryOfType(ExifIFD0Directory.class);
            if (directory != null && directory.containsTag(ExifIFD0Directory.TAG_ORIENTATION)) {
                return directory.getInt(ExifIFD0Directory.TAG_ORIENTATION);
            }
        } catch (Exception ignored) {
            // 没有 EXIF 信息时按正常方向处理
        }
        return 1;
    }

    /**
     * 按 EXIF Orientation 修正图片方向。
     *
     * <p>方向定义：1 正常、2 水平镜像、3 旋转 180°、4 垂直镜像、
     * 5 主对角线翻转、6 顺时针旋转 90°、7 副对角线翻转、8 逆时针旋转 90°。
     *
     * <p>这里用源图左上、右上、左下三个角在目标图中的落点构造仿射变换，
     * 而不是手工拼接 rotate/scale。手工拼接时方向 5、7 的平移量容易算错，
     * 会把整幅图画到画布之外，输出一张全黑图。
     */
    private static BufferedImage applyOrientation(BufferedImage source, int orientation) {
        if (orientation <= 1 || orientation > 8) {
            return source;
        }
        int width = source.getWidth();
        int height = source.getHeight();
        boolean swap = orientation >= 5;
        int targetWidth = swap ? height : width;
        int targetHeight = swap ? width : height;

        // 源图 (0,0)、(width,0)、(0,height) 三点在目标图中的坐标
        double p0x;
        double p0y;
        double p1x;
        double p1y;
        double p2x;
        double p2y;
        switch (orientation) {
            case 2 -> {
                p0x = width;
                p0y = 0;
                p1x = 0;
                p1y = 0;
                p2x = width;
                p2y = height;
            }
            case 3 -> {
                p0x = width;
                p0y = height;
                p1x = 0;
                p1y = height;
                p2x = width;
                p2y = 0;
            }
            case 4 -> {
                p0x = 0;
                p0y = height;
                p1x = width;
                p1y = height;
                p2x = 0;
                p2y = 0;
            }
            case 5 -> {
                p0x = 0;
                p0y = 0;
                p1x = 0;
                p1y = width;
                p2x = height;
                p2y = 0;
            }
            case 6 -> {
                p0x = height;
                p0y = 0;
                p1x = height;
                p1y = width;
                p2x = 0;
                p2y = 0;
            }
            case 7 -> {
                p0x = height;
                p0y = width;
                p1x = height;
                p1y = 0;
                p2x = 0;
                p2y = width;
            }
            case 8 -> {
                p0x = 0;
                p0y = width;
                p1x = 0;
                p1y = 0;
                p2x = height;
                p2y = width;
            }
            default -> throw new IllegalArgumentException("Unsupported EXIF orientation: " + orientation);
        }
        var transform = new AffineTransform(
            (p1x - p0x) / width, (p1y - p0y) / width,
            (p2x - p0x) / height, (p2y - p0y) / height,
            p0x, p0y
        );

        var target = new BufferedImage(
            targetWidth,
            targetHeight,
            source.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB
        );
        var graphics = target.createGraphics();
        try {
            graphics.setComposite(AlphaComposite.Src);
            graphics.setTransform(transform);
            graphics.drawImage(source, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return target;
    }

    private static byte[] encode(BufferedImage image, WebpSetting setting) throws IOException {
        ImageWriter writer = new WebPImageWriterSpi().createWriterInstance(null);
        try {
            var param = (WebPWriteParam) writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            if (setting.isLossless()) {
                param.setCompressionType(CompressionType.Lossless);
            } else {
                param.setCompressionType(CompressionType.Lossy);
                int quality = Math.max(1, Math.min(100, setting.getQuality()));
                param.setCompressionQuality(quality / 100f);
            }

            var output = new ByteArrayOutputStream(estimateSize(image));
            try (ImageOutputStream imageOutput = ImageIO.createImageOutputStream(output)) {
                if (imageOutput == null) {
                    throw new IOException("Unable to create image output stream");
                }
                writer.setOutput(imageOutput);
                writer.write(null, new IIOImage(image, null, null), param);
            }
            return output.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    private static int estimateSize(BufferedImage image) {
        return Math.max(1024, image.getWidth() * image.getHeight() / 8);
    }

    private static String webpFilename(String filename) {
        if (filename == null || filename.isBlank()) {
            return "image.webp";
        }
        int slash = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
        int dot = filename.lastIndexOf('.');
        String base;
        if (dot > slash + 1) {
            base = filename.substring(0, dot);
        } else {
            base = filename;
        }
        String candidate = base + ".webp";
        // Halo 附件名有字节数限制，过长时截断 base 部分
        if (candidate.getBytes(StandardCharsets.UTF_8).length > MAX_FILENAME_BYTES) {
            int budget = MAX_FILENAME_BYTES - ".webp".getBytes(StandardCharsets.UTF_8).length;
            StringBuilder trimmed = new StringBuilder();
            int used = 0;
            for (int i = 0; i < base.length() && used < budget; i++) {
                char c = base.charAt(i);
                int charBytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8).length;
                if (used + charBytes > budget) {
                    break;
                }
                trimmed.append(c);
                used += charBytes;
            }
            candidate = trimmed + ".webp";
        }
        return candidate;
    }

    private static String extensionOf(String filename) {
        if (filename == null) {
            return null;
        }
        int slash = Math.max(filename.lastIndexOf('/'), filename.lastIndexOf('\\'));
        int dot = filename.lastIndexOf('.');
        if (dot <= slash + 1 || dot == filename.length() - 1) {
            return null;
        }
        return filename.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static ImageFormat sniff(byte[] bytes) {
        if (bytes.length >= 12
            && bytes[0] == 'R' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == 'F'
            && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P') {
            return ImageFormat.WEBP;
        }
        if (bytes.length >= 3
            && (bytes[0] & 0xFF) == 0xFF
            && (bytes[1] & 0xFF) == 0xD8
            && (bytes[2] & 0xFF) == 0xFF) {
            return ImageFormat.JPEG;
        }
        if (bytes.length >= 8
            && (bytes[0] & 0xFF) == 0x89
            && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') {
            return ImageFormat.PNG;
        }
        if (bytes.length >= 6
            && bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F' && bytes[3] == '8') {
            return ImageFormat.GIF;
        }
        if (bytes.length >= 2 && bytes[0] == 'B' && bytes[1] == 'M') {
            return ImageFormat.BMP;
        }
        if (bytes.length >= 4
            && ((bytes[0] == 'I' && bytes[1] == 'I' && bytes[2] == 0x2A && bytes[3] == 0)
                || (bytes[0] == 'M' && bytes[1] == 'M' && bytes[2] == 0 && bytes[3] == 0x2A))) {
            return ImageFormat.TIFF;
        }
        return null;
    }

    private enum ImageFormat {
        JPEG("jpeg"), PNG("png"), GIF("gif"), BMP("bmp"), TIFF("tiff"), WEBP("webp");

        private final String formatName;

        ImageFormat(String formatName) {
            this.formatName = formatName;
        }
    }

    public record ConvertedImage(byte[] bytes, String filename) {
    }
}
