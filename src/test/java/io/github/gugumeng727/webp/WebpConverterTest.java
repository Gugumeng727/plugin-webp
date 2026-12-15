package io.github.gugumeng727.webp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.luciad.imageio.webp.WebPImageReaderSpi;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

class WebpConverterTest {

    @BeforeAll
    static void registerWebpReader() {
        // 显式注册 WebP Reader SPI，保证测试环境中 ImageIO 能读取 WebP
        javax.imageio.spi.IIORegistry.getDefaultInstance()
            .registerServiceProvider(new WebPImageReaderSpi());
    }

    @Test
    void shouldConvertPngToWebp() throws Exception {
        var image = new BufferedImage(64, 48, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        graphics.setColor(Color.RED);
        graphics.fillRect(0, 0, 64, 48);
        graphics.dispose();

        var pngOutput = new ByteArrayOutputStream();
        ImageIO.write(image, "png", pngOutput);

        var setting = WebpSetting.defaults();
        setting.setKeepOriginalIfLarger(false);

        var result = new WebpConverter().convert(pngOutput.toByteArray(), "photo.png", setting);

        assertTrue(result.isPresent());
        var bytes = result.get().bytes();
        assertTrue(bytes.length > 12);
        assertEquals('R', (char) bytes[0]);
        assertEquals('I', (char) bytes[1]);
        assertEquals('F', (char) bytes[2]);
        assertEquals('F', (char) bytes[3]);
        assertEquals('W', (char) bytes[8]);
        assertEquals('E', (char) bytes[9]);
        assertEquals('B', (char) bytes[10]);
        assertEquals('P', (char) bytes[11]);
        assertEquals("photo.webp", result.get().filename());
    }

    @Test
    void shouldSkipNonImageContent() {
        var result = new WebpConverter().convert(new byte[] {1, 2, 3, 4}, "note.txt", WebpSetting.defaults());
        assertTrue(result.isEmpty());
    }

    @Test
    void convertShouldNotInvokeCanDecodeInputOfRegisteredSpis() throws Exception {
        // 回归测试：注册一个 canDecodeInput 被调用即抛错的 SPI，模拟运行环境中其他 SPI 异常。
        // 转换按格式名精确匹配 Reader，不应回调任何 SPI 的 canDecodeInput。
        var explodingSpi = new ImageReaderSpi("test", "1.0", new String[] {"exploding"}, null, null,
            "test.Reader", new Class<?>[] {javax.imageio.stream.ImageInputStream.class}, null,
            false, null, null, null, null, false, null, null, null, null) {
            @Override
            public String getDescription(java.util.Locale locale) {
                return "test spi";
            }

            @Override
            public boolean canDecodeInput(Object source) {
                throw new AssertionError("canDecodeInput must not be invoked");
            }

            @Override
            public ImageReader createReaderInstance(Object extension) {
                throw new UnsupportedOperationException();
            }
        };
        var registry = javax.imageio.spi.IIORegistry.getDefaultInstance();
        registry.registerServiceProvider(explodingSpi);
        try {
            var setting = WebpSetting.defaults();
            setting.setKeepOriginalIfLarger(false);
            var result = new WebpConverter().convert(toPng(new BufferedImage(32, 32, BufferedImage.TYPE_INT_RGB)),
                "photo.png", setting);
            assertTrue(result.isPresent());
        } finally {
            registry.deregisterServiceProvider(explodingSpi);
        }
    }

    @Test
    void shouldSkipAlreadyWebp() throws Exception {
        var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        var webp = new WebpConverter().convert(toPng(image), "x.png", WebpSetting.defaults());
        assertTrue(webp.isPresent());

        var result = new WebpConverter().convert(webp.get().bytes(), "x.webp", WebpSetting.defaults());
        assertTrue(result.isEmpty());
    }

    @Test
    void shouldDetectCandidateImages() {
        assertTrue(WebpConverter.isMaybeImage("a.jpg", null));
        assertTrue(WebpConverter.isMaybeImage("a", MediaType.IMAGE_PNG));
        assertTrue(WebpConverter.isMaybeImage("a.png", MediaType.APPLICATION_OCTET_STREAM));
        assertFalse(WebpConverter.isMaybeImage("a.svg", MediaType.parseMediaType("image/svg+xml")));
        assertFalse(WebpConverter.isMaybeImage("a.webp", MediaType.parseMediaType("image/webp")));
        assertFalse(WebpConverter.isMaybeImage("a.mp4", MediaType.parseMediaType("video/mp4")));
    }

    @Test
    void shouldResizeOversizedImage() throws Exception {
        var image = new BufferedImage(1000, 600, BufferedImage.TYPE_INT_RGB);
        var setting = WebpSetting.defaults();
        setting.setKeepOriginalIfLarger(false);
        setting.setMaxWidth(100);
        setting.setMaxHeight(100);

        var result = new WebpConverter().convert(toPng(image), "big.png", setting);

        assertTrue(result.isPresent());
        var decoded = ImageIO.read(new ByteArrayInputStream(result.get().bytes()));
        // 等比缩放：1000x600 -> 100x60
        assertEquals(100, decoded.getWidth());
        assertEquals(60, decoded.getHeight());
    }

    @Test
    void shouldKeepOriginalWhenWebpIsLarger() throws Exception {
        // 1x1 GIF 体积极小（~37 字节），而 WebP 有损编码有固定容器开销（~68 字节），
        // 因此 WebP 体积大于原图，触发 keepOriginalIfLarger 回退。
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        var gif = new ByteArrayOutputStream();
        ImageIO.write(image, "gif", gif);

        var setting = WebpSetting.defaults();
        setting.setKeepOriginalIfLarger(true);

        var result = new WebpConverter().convert(gif.toByteArray(), "tiny.gif", setting);
        assertTrue(result.isEmpty());
    }

    @Test
    void shouldSkipBelowMinFileSize() throws Exception {
        var image = new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB);
        var png = toPng(image);

        var setting = WebpSetting.defaults();
        setting.setMinFileSizeKb(1024); // 要求 > 1MB
        setting.setKeepOriginalIfLarger(false);

        var result = new WebpConverter().convert(png, "small.png", setting);
        assertTrue(result.isEmpty());
    }

    @Test
    void shouldSkipAnimatedGif() throws Exception {
        var gif = createAnimatedGif();
        var setting = WebpSetting.defaults();
        setting.setAnimatedStrategy(WebpSetting.AnimatedStrategy.SKIP);
        setting.setKeepOriginalIfLarger(false);

        var result = new WebpConverter().convert(gif, "anim.gif", setting);
        assertTrue(result.isEmpty());
    }

    @Test
    void shouldConvertAnimatedGifFirstFrame() throws Exception {
        var gif = createAnimatedGif();
        var setting = WebpSetting.defaults();
        setting.setAnimatedStrategy(WebpSetting.AnimatedStrategy.FIRST_FRAME);
        setting.setKeepOriginalIfLarger(false);

        var result = new WebpConverter().convert(gif, "anim.gif", setting);
        assertTrue(result.isPresent());
    }

    @Test
    void shouldTruncateLongFilename() throws Exception {
        var longName = "a".repeat(300) + ".png";
        var setting = WebpSetting.defaults();
        setting.setKeepOriginalIfLarger(false);

        var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        var result = new WebpConverter().convert(toPng(image), longName, setting);

        assertTrue(result.isPresent());
        var name = result.get().filename();
        assertTrue(name.endsWith(".webp"));
        assertTrue(name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 250);
    }

    @Test
    void shouldApplyExifOrientation6() throws Exception {
        // 构造一个宽 > 高的 JPEG，并写入 EXIF Orientation=6（顺时针旋转 90°）
        var image = new BufferedImage(80, 20, BufferedImage.TYPE_INT_RGB);
        var jpeg = toJpegWithOrientation(image, 6);

        var setting = WebpSetting.defaults();
        setting.setKeepOriginalIfLarger(false);

        var result = new WebpConverter().convert(jpeg, "orient.jpg", setting);
        assertTrue(result.isPresent());

        var decoded = ImageIO.read(new ByteArrayInputStream(result.get().bytes()));
        // Orientation=6 后，宽高应互换：80x20 -> 20x80
        assertEquals(20, decoded.getWidth());
        assertEquals(80, decoded.getHeight());
    }

    @Test
    void shouldApplyAllExifOrientations() throws Exception {
        // 覆盖 2-8 全部方向：验证输出尺寸、四个象限的落点以及结果不能是整幅黑图。
        int width = 64;
        int height = 32;

        for (int orientation = 2; orientation <= 8; orientation++) {
            var jpeg = toJpegWithOrientation(createQuadrantImage(width, height), orientation);

            var setting = WebpSetting.defaults();
            setting.setKeepOriginalIfLarger(false);
            // 无损编码，避免有损压缩影响颜色断言
            setting.setLossless(true);

            var result = new WebpConverter().convert(jpeg, "o" + orientation + ".jpg", setting);
            assertTrue(result.isPresent(), "orientation " + orientation + " 应当被转换");

            var decoded = ImageIO.read(new ByteArrayInputStream(result.get().bytes()));
            boolean swap = orientation >= 5;
            assertEquals(swap ? height : width, decoded.getWidth(), "orientation " + orientation + " 宽度");
            assertEquals(swap ? width : height, decoded.getHeight(), "orientation " + orientation + " 高度");

            assertNotBlank(decoded, orientation);

            assertQuadrantColor(decoded, orientation, width, height, width / 4, height / 4, Color.RED);
            assertQuadrantColor(decoded, orientation, width, height, width * 3 / 4, height / 4, Color.GREEN);
            assertQuadrantColor(decoded, orientation, width, height, width / 4, height * 3 / 4, Color.BLUE);
            assertQuadrantColor(decoded, orientation, width, height, width * 3 / 4, height * 3 / 4, Color.WHITE);
        }
    }

    /**
     * 构造四象限纯色图：左上红、右上绿、左下蓝、右下白。
     */
    private static BufferedImage createQuadrantImage(int width, int height) {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        int halfWidth = width / 2;
        int halfHeight = height / 2;
        graphics.setColor(Color.RED);
        graphics.fillRect(0, 0, halfWidth, halfHeight);
        graphics.setColor(Color.GREEN);
        graphics.fillRect(halfWidth, 0, width - halfWidth, halfHeight);
        graphics.setColor(Color.BLUE);
        graphics.fillRect(0, halfHeight, halfWidth, height - halfHeight);
        graphics.setColor(Color.WHITE);
        graphics.fillRect(halfWidth, halfHeight, width - halfWidth, height - halfHeight);
        graphics.dispose();
        return image;
    }

    /**
     * 断言源图某点在方向修正后的目标位置上的颜色符合预期。
     */
    private static void assertQuadrantColor(BufferedImage image, int orientation, int sourceWidth, int sourceHeight,
        int sourceX, int sourceY, Color expected) {
        int[] target = mapSourceToTarget(orientation, sourceX, sourceY, sourceWidth, sourceHeight);
        var actual = averageColor(image, target[0], target[1]);
        double distance = Math.sqrt(
            Math.pow(actual.getRed() - expected.getRed(), 2)
                + Math.pow(actual.getGreen() - expected.getGreen(), 2)
                + Math.pow(actual.getBlue() - expected.getBlue(), 2));
        assertTrue(distance < 90, "orientation " + orientation + " 在 (" + target[0] + "," + target[1]
            + ") 期望接近 " + expected + "，实际 " + actual);
    }

    /**
     * 断言图像不是整幅纯黑。方向变换把内容画到画布外时，输出会是一张全黑图。
     */
    private static void assertNotBlank(BufferedImage image, int orientation) {
        long bright = 0;
        long total = (long) image.getWidth() * image.getHeight();
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                var color = new Color(image.getRGB(x, y));
                if (color.getRed() + color.getGreen() + color.getBlue() > 30) {
                    bright++;
                }
            }
        }
        assertTrue(bright * 100 / total > 50,
            "orientation " + orientation + " 的输出大部分像素为黑色，方向变换可能越界");
    }

    /**
     * 按 EXIF 规范把源图坐标映射到方向修正后的目标坐标。
     * 与生产代码独立实现，用作测试基准。
     */
    private static int[] mapSourceToTarget(int orientation, int x, int y, int width, int height) {
        return switch (orientation) {
            case 2 -> new int[] {width - x, y};
            case 3 -> new int[] {width - x, height - y};
            case 4 -> new int[] {x, height - y};
            case 5 -> new int[] {y, x};
            case 6 -> new int[] {height - y, x};
            case 7 -> new int[] {height - y, width - x};
            case 8 -> new int[] {y, width - x};
            default -> new int[] {x, y};
        };
    }

    /**
     * 取指定点周围 3x3 区域的平均颜色，减少边缘压缩噪声影响。
     */
    private static Color averageColor(BufferedImage image, int centerX, int centerY) {
        int red = 0;
        int green = 0;
        int blue = 0;
        int count = 0;
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int x = Math.min(Math.max(centerX + dx, 0), image.getWidth() - 1);
                int y = Math.min(Math.max(centerY + dy, 0), image.getHeight() - 1);
                var color = new Color(image.getRGB(x, y));
                red += color.getRed();
                green += color.getGreen();
                blue += color.getBlue();
                count++;
            }
        }
        return new Color(red / count, green / count, blue / count);
    }

    private static byte[] toPng(BufferedImage image) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    /**
     * 生成一个两帧的动画 GIF 字节数组。
     */
    private static byte[] createAnimatedGif() throws Exception {
        var out = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("gif").next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.prepareWriteSequence(null);
            for (int i = 0; i < 2; i++) {
                var frame = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
                var g = frame.createGraphics();
                g.setColor(i == 0 ? Color.RED : Color.BLUE);
                g.fillRect(0, 0, 10, 10);
                g.dispose();
                writer.writeToSequence(new IIOImage(frame, null, null), writer.getDefaultWriteParam());
            }
            writer.endWriteSequence();
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    /**
     * 生成带指定 EXIF Orientation 的 JPEG 字节数组。
     */
    private static byte[] toJpegWithOrientation(BufferedImage image, int orientation) throws Exception {
        var out = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam param = writer.getDefaultWriteParam();
        IIOMetadata metadata = writer.getDefaultImageMetadata(
            ImageTypeSpecifier.createFromRenderedImage(image), param);
        setOrientation(metadata, orientation);
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.write(null, new IIOImage(image, null, metadata), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static void setOrientation(IIOMetadata metadata, int orientation) throws Exception {
        String format = "javax_imageio_jpeg_image_1.0";
        IIOMetadataNode root = (IIOMetadataNode) metadata.getAsTree(format);
        Node jpegVariety = root.getElementsByTagName("JPEGvariety").item(0);
        IIOMetadataNode app0JFIF;
        NodeList app0List = ((IIOMetadataNode) jpegVariety).getElementsByTagName("app0JFIF");
        if (app0List.getLength() > 0) {
            app0JFIF = (IIOMetadataNode) app0List.item(0);
        } else {
            app0JFIF = new IIOMetadataNode("app0JFIF");
            jpegVariety.appendChild(app0JFIF);
        }
        // 写入 markerSequence 以包含 EXIF（Orientation 通过额外 marker 表达）
        // 简化处理：直接构造最小 EXIF APP1 段
        IIOMetadataNode markerSequence;
        NodeList msList = root.getElementsByTagName("markerSequence");
        if (msList.getLength() > 0) {
            markerSequence = (IIOMetadataNode) msList.item(0);
        } else {
            markerSequence = new IIOMetadataNode("markerSequence");
            root.appendChild(markerSequence);
        }
        IIOMetadataNode exif = new IIOMetadataNode("unknown");
        exif.setAttribute("MarkerTag", "225"); // 0xE1 = APP1
        exif.setUserObject(buildExifApp1(orientation));
        markerSequence.appendChild(exif);
        metadata.setFromTree(format, root);
    }

    /**
     * 构造最小的 EXIF APP1 段数据，仅包含 Orientation 标签。
     */
    private static byte[] buildExifApp1(int orientation) {
        // "Exif\0\0" + TIFF header + IFD with one entry (Orientation)
        var out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {'E', 'x', 'i', 'f', 0, 0});
        // TIFF header: little-endian "II", magic 42, offset to IFD = 8
        out.writeBytes(new byte[] {'I', 'I', 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00});
        // IFD: 1 entry
        out.writeBytes(new byte[] {0x01, 0x00});
        // Entry: tag=0x0112 (Orientation), type=3 (SHORT), count=1, value=orientation
        out.writeBytes(new byte[] {0x12, 0x01, 0x03, 0x00, 0x01, 0x00, 0x00, 0x00});
        out.writeBytes(new byte[] {(byte) orientation, 0x00, 0x00, 0x00});
        // Next IFD offset = 0
        out.writeBytes(new byte[] {0x00, 0x00, 0x00, 0x00});
        return out.toByteArray();
    }
}
