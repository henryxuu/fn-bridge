# 源码、素材与第三方组件

程序代码沿用 [GNU GPL 第 3 版](LICENSE)。原始版权声明与变更日期见 [NOTICE.md](NOTICE.md)。独立组件及品牌适用各自条款。当前源码的构建步骤见[构建说明](docs/BUILD.md)。查看旧版源码及其随附组件时，请参阅 [V1.0 许可清单](https://github.com/henryxuu/fn-bridge/blob/V1.0/LICENSING.md)。

| 组件 | 来源与许可 |
|---|---|
| AndroidX Media3 1.7.1、OkHttp 4.12.0 | 由 Gradle 解析，附 [Apache-2.0](app/src/main/assets/licenses/Apache-2.0.txt) 许可文本 |
| PICO Spatial SDK 6.3.4 | 由 Gradle 解析，仅提供工程依赖声明。SDK、设备与服务适用各自的使用条件 |

## V1.0 历史组件

V1.0 随附下列超分辨率着色器。V1.0.1 已移除相关实现和着色器，保留原始署名与许可文本，便于追溯。

| 组件 | 来源与许可 |
|---|---|
| ArtCNN C4F16 与 C4F16-DS | [ArtCNN v1.6.2](https://github.com/Artoriuz/ArtCNN/releases/tag/v1.6.2)，适配为 OpenGL ES 多阶段计算着色器，保留文件级 [MIT 版权及许可](app/src/main/assets/licenses/ArtCNN-MIT.txt) |
| FSRCNNX x2 8-0-4-1 | [igv 1.1](https://github.com/igv/FSRCNN-TensorFlow/releases/tag/1.1)，适配为 OpenGL ES 计算和多渲染目标着色器。[原声明](app/src/main/assets/licenses/FSRCNNX-notice.txt)及 [LGPL-3.0-or-later](app/src/main/assets/licenses/LGPL-3.0.txt) |

## Jellyfin Media3 FFmpeg Decoder

依赖为 org.jellyfin.media3:media3-ffmpeg-decoder:1.6.1+1，使用 GPLv3。对应的[源码与构建脚本](https://github.com/jellyfin/jellyfin-androidx-media/tree/d1b37871a833298dc82a732302094a5b1fa7e87a)固定到 v1.6.1+1。其子模块为 [AndroidX Media](https://github.com/androidx/media/tree/ae9a2339679826f870690092509a135dffc0d7e4) 和 [FFmpeg](https://github.com/FFmpeg/FFmpeg/tree/b67a6631a27e63e1040ef8b484b20b657798b227)。

```sh
git clone --recurse-submodules --branch v1.6.1+1 https://github.com/jellyfin/jellyfin-androidx-media.git
```

## V1.1 原生音频桥接

[guarded_dts.c](app/src/main/cpp/guarded_dts.c) 与 [build_surround.py](tools/build_surround.py) 随本项目源码提供。默认构建使用上述 FFmpeg 固定提交的头文件，链接 Jellyfin AAR 内的 arm64 库，生成 `libguarded_dts.so`。使用的源码归档、工具版本、校验步骤及原解码对照构建见[构建说明](docs/BUILD.md#surround-build)。准备分发材料时保留对应版本的桥接源码、构建脚本、上游源码和构建参数。

## 再分发

若另行分发编译包，请核对各组件的适用条款，保留声明并提供与该构建匹配的应用及适用组件源码、子模块和构建资料，参阅 [GPLv3 第 6 条](https://www.gnu.org/licenses/gpl-3.0.html#section6)。请勿使用会变化的默认分支代替固定的版本标识。

新增的[《光环之外·近轨》](app/src/main/assets/showcase/orbit.mkv)由[随附程序](tools/orbit/README.md)独立生成。画面、仪表字形、合成语音、环境声和八路音轨均来自这些程序，未采录个人声音，未使用外部影片或音乐。成片及制作代码随本项目一并提供，适用项目 GPLv3 许可。

内置《光环之外》为项目方提供并确认可随本项目公开再分发的演示素材，包含片段、音轨、剧照及对应截图。项目未附带私人片库。飞牛、PICO 及其他标识归各自权利人所有。
