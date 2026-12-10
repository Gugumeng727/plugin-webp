package io.github.gugumeng727.webp;

/**
 * 插件配置，对应 extensions/settings.yaml 中 group 为 basic 的表单。
 */
public class WebpSetting {

    public static final String GROUP = "basic";

    /**
     * 动图（GIF 等）处理策略。
     */
    public enum AnimatedStrategy {
        /** 跳过动图，原样上传。 */
        SKIP,
        /** 仅取首帧转换为静态 WebP，丢失动画。 */
        FIRST_FRAME
    }

    /**
     * 是否启用 WebP 转换。
     */
    private boolean enabled = true;

    /**
     * 是否输出无损 WebP。
     */
    private boolean lossless = false;

    /**
     * 有损压缩质量，1-100。
     */
    private int quality = 82;

    /**
     * 动图处理策略。WebP 编码器不支持动画 WebP，因此动图只能跳过或取首帧。
     */
    private AnimatedStrategy animatedStrategy = AnimatedStrategy.SKIP;

    /**
     * 最大宽度，0 表示不限制。
     */
    private int maxWidth = 0;

    /**
     * 最大高度，0 表示不限制。
     */
    private int maxHeight = 0;

    /**
     * 小于该体积（KB）的图片不处理，0 表示不限制。
     */
    private int minFileSizeKb = 0;

    /**
     * 大于该体积（MB）的图片不转换，直接保存原图，避免内存溢出。0 表示不限制。
     */
    private int maxFileSizeMb = 50;

    /**
     * WebP 体积不小于原图时是否保留原图。
     */
    private boolean keepOriginalIfLarger = true;

    public static WebpSetting defaults() {
        return new WebpSetting();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public boolean isLossless() {
        return lossless;
    }

    public void setLossless(boolean lossless) {
        this.lossless = lossless;
    }

    public int getQuality() {
        return quality;
    }

    public void setQuality(int quality) {
        this.quality = quality;
    }

    public AnimatedStrategy getAnimatedStrategy() {
        return animatedStrategy;
    }

    public void setAnimatedStrategy(AnimatedStrategy animatedStrategy) {
        this.animatedStrategy = animatedStrategy;
    }

    public int getMaxWidth() {
        return maxWidth;
    }

    public void setMaxWidth(int maxWidth) {
        this.maxWidth = maxWidth;
    }

    public int getMaxHeight() {
        return maxHeight;
    }

    public void setMaxHeight(int maxHeight) {
        this.maxHeight = maxHeight;
    }

    public int getMinFileSizeKb() {
        return minFileSizeKb;
    }

    public void setMinFileSizeKb(int minFileSizeKb) {
        this.minFileSizeKb = minFileSizeKb;
    }

    public int getMaxFileSizeMb() {
        return maxFileSizeMb;
    }

    public void setMaxFileSizeMb(int maxFileSizeMb) {
        this.maxFileSizeMb = maxFileSizeMb;
    }

    public boolean isKeepOriginalIfLarger() {
        return keepOriginalIfLarger;
    }

    public void setKeepOriginalIfLarger(boolean keepOriginalIfLarger) {
        this.keepOriginalIfLarger = keepOriginalIfLarger;
    }
}
