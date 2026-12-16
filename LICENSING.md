# 源码、素材与第三方组件

程序代码沿用 [GNU GPL 第 3 版](LICENSE)。本仓库提供 [V1.0 固定标签](https://github.com/henryxuu/fn-bridge/tree/V1.0)和[构建说明](docs/BUILD.md)。原始版权声明与变更日期见 [NOTICE.md](NOTICE.md)。独立组件及品牌适用各自条款。

| 组件 | 来源与许可 |
|---|---|
| EdgePad、ZipDepth | [模型来源、工具与校验](tools/depth-models.md)，保留 [EdgePad MIT](app/src/main/assets/models/edgepad/LICENSE) 和 [ZipDepth MIT](app/src/main/assets/models/zipdepth/LICENSE) |
| DA3 Small | [Depth Anything 3](https://huggingface.co/depth-anything/DA3-SMALL)，[Qualcomm AI Hub](https://aihub.qualcomm.com/compute/models/depth_anything_v3) 导出版本，附 [Apache-2.0](app/src/main/assets/licenses/Apache-2.0.txt) |
| ArtCNN C4F16 与 C4F16-DS | [ArtCNN v1.6.2](https://github.com/Artoriuz/ArtCNN/releases/tag/v1.6.2)，适配为 OpenGL ES 多阶段计算着色器，保留文件级 [MIT 版权及许可](app/src/main/assets/licenses/ArtCNN-MIT.txt) |
| FSRCNNX x2 8-0-4-1 | [igv 1.1](https://github.com/igv/FSRCNN-TensorFlow/releases/tag/1.1)，适配为 OpenGL ES 计算和多渲染目标着色器。[原声明](app/src/main/assets/licenses/FSRCNNX-notice.txt)及 [LGPL-3.0-or-later](app/src/main/assets/licenses/LGPL-3.0.txt) |
| ONNX Runtime Android QNN 1.29.0 | [上游](https://github.com/microsoft/onnxruntime/tree/v1.29.0)、[MIT](app/src/main/assets/licenses/ONNXRuntime-MIT.txt)及[第三方通知](app/src/main/assets/licenses/ONNXRuntime-ThirdPartyNotices.txt) |
| Qualcomm QNN Runtime 2.52.0 | Gradle 解析的运行时适用随 AAR 提供的条款，保留[第三方通知](app/src/main/assets/licenses/QNN-NOTICE.txt) |
| PICO Spatial SDK 6.3.4 | 由 Gradle 解析，仅提供工程依赖声明。SDK、设备与服务适用各自的使用条件 |

## Jellyfin Media3 FFmpeg Decoder

依赖为 org.jellyfin.media3:media3-ffmpeg-decoder:1.6.1+1，使用 GPLv3。对应的[源码与构建脚本](https://github.com/jellyfin/jellyfin-androidx-media/tree/d1b37871a833298dc82a732302094a5b1fa7e87a)固定到 v1.6.1+1。其子模块为 [AndroidX Media](https://github.com/androidx/media/tree/ae9a2339679826f870690092509a135dffc0d7e4) 和 [FFmpeg](https://github.com/FFmpeg/FFmpeg/tree/b67a6631a27e63e1040ef8b484b20b657798b227)。

```sh
git clone --recurse-submodules --branch v1.6.1+1 https://github.com/jellyfin/jellyfin-androidx-media.git
```

## 再分发

若另行分发编译包，请核对各组件的适用条款，保留声明并提供与该构建匹配的应用及适用组件源码、子模块和构建资料，参阅 [GPLv3 第 6 条](https://www.gnu.org/licenses/gpl-3.0.html#section6)。请勿使用会变化的默认分支代替固定的版本标识。

内置《光环之外》为项目方提供并确认可随本项目公开再分发的演示素材，包含片段、音轨、剧照及对应截图。项目未附带私人片库。飞牛、PICO 及其他标识归各自权利人所有。
