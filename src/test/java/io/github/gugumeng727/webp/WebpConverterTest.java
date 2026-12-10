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
