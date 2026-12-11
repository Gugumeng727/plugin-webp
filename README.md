# plugin-webp

Halo 插件：上传图片时自动转换为 WebP 后再写入存储策略。

## 说明

插件实现了 Halo 的 `AttachmentHandler` 扩展点，注册为最高优先级。所有经过 Halo 附件服务的上传（附件管理页、编辑器贴图、URL 导入、用户中心）都会先由本插件转换，再交给本地存储或 S3 等实际存储策略保存。不依赖其他插件。

- 支持 JPG、PNG、GIF、BMP、TIFF，按文件头识别真实格式，不认识的直接放行
- 已是 WebP 的不再处理；SVG、AVIF、HEIC 不处理，原样上传
- 按 EXIF Orientation 修正手机照片方向
- 可配置质量、无损模式、尺寸缩放、处理体积上下限
- 动图默认跳过，也可配置为取首帧（编码库不支持动画 WebP）
- 转换失败或转换后体积更大时回退上传原图，不会丢图
- 只保存 WebP，不额外保留原图

## 环境要求

- Halo >= 2.22.11（依赖 `UploadContext.group()`，该接口自 2.22.11 起提供）
- 构建需要 JDK 21，运行时跟随 Halo

## 安装

在 [Releases](https://github.com/Gugumeng727/plugin-webp/releases) 下载最新版 jar，后台「插件 → 安装」上传启用即可，无需其他依赖。

## 配置

安装后在插件设置页调整，修改即时生效：

| 配置项 | 默认值 | 说明 |
| --- | --- | --- |
| enabled | true | 转换总开关 |
| lossless | false | 无损模式，开启后忽略质量设置 |
| quality | 82 | 有损质量，1-100 |
| animatedStrategy | SKIP | 动图策略：SKIP 跳过，FIRST_FRAME 取首帧 |
| maxWidth / maxHeight | 0 | 超出则等比缩小，0 不限制 |
| minFileSizeKb | 0 | 小于该体积（KB）不处理 |
| maxFileSizeMb | 50 | 大于该体积（MB）不处理，防止内存溢出 |
| keepOriginalIfLarger | true | 转换后更大则保留原图 |

## 性能与资源占用

转换是 CPU 操作，跑在独立线程池（线程数为 CPU 核数的一半，最少 2），不占用 Web 请求线程。普通图片转换耗时几十到几百毫秒，大图可能 1~3 秒。超过 5000 万像素的图片直接跳过，防止像素炸弹。

插件注册了 `webp.conversion.success / failure / skip` 三个 Micrometer 计数器，Halo 开启 Actuator 时可在指标端点查看。

## 已知限制

- Halo 内置缩略图服务不支持 WebP 解码，WebP 附件没有独立缩略图文件，缩略图链接回退为原图，前台显示不受影响。
- 建议在 Halo 侧配置 multipart 上传大小上限，与本插件的 maxFileSizeMb 配合，防止无 Content-Length 的超大上传占用内存。

## 常见问题

### 编辑器内贴图报错 "Attachment system setting is not configured for console"

这不是插件问题，是 Halo 未配置控制台附件默认存储策略。Halo 2.22.0 及以上版本的新装实例默认不启用该设置，需手动配置：

1. 后台 → **设置** → **存储**（或附件设置）
2. 切到 **「控制台附件设置」** 标签
3. **默认存储策略** 选择「本地存储」（或你已有的存储策略）
4. 保存

配置后编辑器上传即可正常使用，插件会自动将图片转为 WebP。

> 说明：附件管理页上传可手动选择存储策略，不依赖此设置；编辑器内贴图（粘贴、拖拽）走的是控制台默认策略，因此必须先配置。

## 构建

```bash
./gradlew build
```

产物在 `build/libs/`。运行测试：`./gradlew test`。

## License

GPL-3.0，见 [LICENSE](LICENSE)。
