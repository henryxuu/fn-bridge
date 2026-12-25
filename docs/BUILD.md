# 构建与安装 FN Bridge

V1.1.1 构建 56 基于 [V1.1 构建 46](https://github.com/henryxuu/fn-bridge/commit/8b847efc497bbc70d23187f2d7fc64b087af5b72)，沿用原有构建方式。默认给 Debug 与未签名 Release 打入相同的[受控解码库](#surround-build)。构建旧标签时以对应版本的说明为准。

## 环境

准备 JDK 21、Android SDK Platform 35、Android SDK Build-Tools 35.0.0 和 Platform Tools。将 JAVA_HOME 指向 JDK，ANDROID_HOME 指向 Android SDK，或在本地 local.properties 配置 sdk.dir。Windows 下使用 gradlew.bat。V1.1 默认启用增强解码，普通打包无需 Python、NDK 或 FFmpeg 源码包。

项目使用 Gradle Wrapper 8.13、Android Gradle Plugin 8.13.2、Kotlin 2.1.20 和 PICO Spatial SDK BOM 6.3.4。首次构建需要访问 Gradle、Google Maven、Maven Central 和项目声明的 PICO 依赖仓库。运行目标为支持 Spatial 应用和 ARM64 的 PICO Space Pro。

<a id="development-11"></a>

## 构建 V1.1.1

使用 [V1.1.1 标签](https://github.com/henryxuu/fn-bridge/tree/V1.1.1) 的源码，核对 [app/build.gradle.kts](../app/build.gradle.kts) 中的 `versionName = "1.1.1"`、`versionCode = 56`。正式应用名称为「FN Bridge」，包名为 `com.yingqiao.bridge`。旧 V1.1 标签仍指向构建 45。

首次构建执行 `./fnbridge build`，依赖缓存齐全后可离线构建。

```sh
./fnbridge build --offline
```

上面的命令只构建本地 APK。「本机演示」只包含《光环之外》。飞牛上的电影与专项测试片不随源码分发。设备用例 `GuardedDtsNativeTest` 中依赖可选合成片的测试在缺少样片时会跳过。

## 项目内开发入口

在 macOS 上从仓库根目录运行 `./fnbridge`。构建历史版本时，按对应标签的构建说明操作。

构建命令将 Gradle 发行包、依赖和守护进程数据保存在本项目的 `.gradle/user-home/`。首次运行或依赖变化时先联网执行 `./fnbridge check`，缓存齐全后可追加 `--offline`。

| 命令 | 用途 |
|---|---|
| `./fnbridge build` | 构建 Debug 和未签名 Release |
| `./fnbridge check` | 校验资源、执行单元测试和 Lint，构建上述两个包和 Android 设备测试包，检查两个应用包的内容与大小 |
| `./fnbridge gradle :app:testDebugUnitTest` | 通过同一入口执行指定 Gradle 任务 |
| `./fnbridge review` | 仅查询中国区 Vibe Lab 应用状态，返回 PICO CLI 的 JSON 结果 |

仅维护者查询审核时需要 `pico-cli`、可用的中国区发布工具和 `jq`。把创作者后台的数字应用编号单独写入本机 `.vibelab/fnbridge-app-id`。提示 `NOT_LOGGED_IN` 时，可按命令返回的链接在已登录的创作者后台核对作品编号，也可由本人运行 `./fnbridge login` 完成浏览器授权。登录状态由 PICO CLI 与系统钥匙串管理。不要在项目中保存令牌或密码。普通构建无需 PICO 账号。

`check` 使用 `unzip` 检查应用包。若仍含已移除的模型、推理库或超分着色器，或缺少 FFmpeg、演示片、字幕和 GPL 文本中的任意一项，检查会失败。大小按字节输出。两个应用包的 assemble 任务还会核对桥接库及 FFmpeg 二进制内容。

## 从公开标签构建 V1.0.2

```sh
git clone --branch V1.0.2 --depth 1 https://github.com/henryxuu/fn-bridge.git
cd fn-bridge
./fnbridge check
```

下载 ZIP 时先解压并进入工程根目录。若解压后缺少脚本执行权限，在 macOS 或 Linux 执行 `chmod +x gradlew fnbridge`。V1.0.2 标签包含演示片、字幕和许可文本，无须安装 Python 或 Git LFS。使用 Windows 时可运行 `gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease`。请保留完整目录。可在工程根目录用 `shasum -a 256 -c docs/assets.sha256` 核对关键资源。

## 构建产物

| 产物 | 路径 | 用法 |
|---|---|---|
| 调试包 | `app/build/outputs/apk/debug/app-debug.apk` | 本地测试，包名 com.yingqiao.bridge.debug |
| 设备测试包 | `app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` | 配合调试包运行仪器测试 |
| Release | `app/build/outputs/apk/release/app-release-unsigned.apk` | 包名 com.yingqiao.bridge，安装前需自行签名 |

## 安装到头显

启用设备调试，连接并授权计算机。把下面的 SERIAL 换成自己设备列表中的序列号。

```sh
adb devices
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
```

保留下载、登录和观看进度时，请用同包名、同签名的构建覆盖安装。若签名不同，停止升级并保留原应用。卸载会删除应用专用目录中的影片。

如需在开发设备上使用独立数据目录，可选用预览包。

```sh
./fnbridge gradle -PfnBridgePreview=true :app:assembleDebug
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
```

独立包为 com.yingqiao.bridge.preview，使用单独的数据目录。在应用库打开 FN Bridge，点击「本机演示」。正式发行包应使用维护者自有、妥善保存的发布密钥签名。请勿将密钥、密码或账号写进仓库。

## 进一步阅读

[设备与功能验证](TESTING.md) · [第三方组件与分发](../LICENSING.md)

<a id="surround-build"></a>

## V1.1 影院环绕构建

普通构建直接执行 `./fnbridge check`。构建环境与依赖缓存齐全后用 `./fnbridge check --offline`，只构建 APK 时用 `./fnbridge build --offline`。两种应用包沿用各自包名和签名流程。生成 Release 包不等于完成真机验收或发布。

### 默认打包与云端构建

在仓库根目录执行 `./gradlew assembleRelease`，本机用 `./fnbridge gradle assembleRelease`。默认任务 `verifyBundledSurround` 核对[项目自有的 arm64 桥接库](../app/src/surround/jniLibs/arm64-v8a/libguarded_dts.so)、C 源码、重建脚本及解码 AAR 中 JNI 库的 SHA-256。任何一项不符都会停止构建。默认路径不注册下载头文件和编译桥接库的任务。Vibe Lab 可在构建时覆盖 versionCode，提交来源以 Git SHA 和 versionName 核对。

### 可选的源码重建

在已准备好下列工具的环境运行 `./fnbridge gradle -PfnBridgeRebuildSurround=true :app:buildSurround`。要直接打包本轮生成的桥接库，将任务换成 `:app:assembleRelease`。重建使用独立输出目录，保留仓库中的副本。

- **编译器**　准备 Python 3.9 或更新版本，从 Android SDK 安装 NDK `27.2.12479018`。路径优先级为 `-PfnBridgeNdk=/path/to/ndk`、原本机参数 `-PpreviewNdk`、项目内 `.scratch/ndk`、Android SDK 的 `ndk/27.2.12479018`。Python 命令默认为 `python3`，可通过 `-PfnBridgePython=python` 或解释器绝对路径指定。
- **FFmpeg 头文件**　首次联网重建自动获取[固定提交的源码包](https://codeload.github.com/FFmpeg/FFmpeg/tar.gz/b67a6631a27e63e1040ef8b484b20b657798b227)到项目内忽略目录 `.scratch/ffmpeg.tar.gz`。离线环境可预先准备该包，或用 `-PfnBridgeFfmpegArchive=/path/to/ffmpeg.tar.gz` 指定。使用显式路径或 `--offline` 时不自动下载。无需安装系统 FFmpeg。
- **版本核对**　[原生构建脚本](../tools/build_surround.py)验证源码包与 Jellyfin AAR 中 `arm64-v8a/libffmpegJNI.so` 的 SHA-256。[桥接源码](../app/src/main/cpp/guarded_dts.c)校验头文件 ABI，使用对应的解码库链接生成 `libguarded_dts.so`。缺件、版本错误或摘要不符均停止增强构建。升级依赖时按[组件清单](../LICENSING.md)重新核对头文件、接口、帧结构和实际音轨行为。

核对本次重建结果可在 macOS 执行以下命令。

```sh
cmp app/build/generated/surround/arm64-v8a/libguarded_dts.so app/src/surround/jniLibs/arm64-v8a/libguarded_dts.so
```

修改桥接源码、脚本或解码依赖后，先用重建模式验证新库及实际解码，再将验证过的库、对应源码、脚本和 Gradle 中匹配的摘要一起提交。不得单独改摘要来绕过检查。

### 两种构建的对照

| 用途 | 命令 | 成品校验 |
|---|---|---|
| V1.1 默认 | `./fnbridge check --offline` | Debug 和 Release 中的桥接库必须与仓库中经校验的桥接库逐字节一致，FFmpeg 库必须与已校验的 AAR 一致 |
| 原解码对照 | `./fnbridge check --offline -PfnBridgeSurround=false` | 两个应用包都保留原 FFmpeg 库，不包含增强桥接库。用于复核 V1.0.2 的原有解码路径 |

兼容原参数 `-PfnBridgeDtsPreview=true`，新参数 `fnBridgeSurround` 优先。历史构建 35～41 只有显式启用的 Debug 含试听库，当前构建默认对两个包启用。设置中的「关闭」只切换声音处理，可以保留完整解码开销。对照解码成本时要使用上表的原解码构建。两次构建使用相同输出路径，分别记录构建参数和 APK 校验值，完成对照后重建默认包。

如只需复核应用包，可用 `./fnbridge gradle --offline :app:verifyDebugSurroundApk :app:verifyReleaseSurroundApk`，参数与构建时保持一致。检查通过只能说明库已正确打包。另核实设备上的加载与自检、真实选轨、布局、效果处理、失败回退和 4K 长播。普通客户端不含专项测试工具、私人片源、服务器配置或设备标识。

## V1.1 S1 内部试听构建

此节只适用于历史构建 35～41。原始命令为 `./fnbridge check --offline -PfnBridgeDtsPreview=true`。当时只有 Debug 包含独立的解码桥接，构建 37 起同时提供 DTS 与 TrueHD 试听。新版本采用[默认构建](#surround-build)。

## V1.1 构建 39–40 · 动态光影体验版

保留构建 38 的手势精调和虚拟环绕调试库，沿用上节所述的本机 NDK 和 FFmpeg 源码准备步骤。使用 `./fnbridge check --offline -PfnBridgeDtsPreview=true` 核验资源、单元测试、Lint 和构建产物。只构建安装包时用 `./fnbridge build --offline -PfnBridgeDtsPreview=true`。

在原调试客户端上核对包名、签名和版本后覆盖安装。常规包内不加入片源、服务器信息或专项真机测试工具。构建 39～40 的未签名 Release 不含环绕调试库，当时使用同签名 Debug 联测。窗口在「更多 → 亮度」切换氛围光，影院在「影院调节 → 映光」选择档位。以 `CinemaAmbient` 的取色状态、`FnCinema` 的房间与光层提交、`Cinema4KRenderer` 的真实绑定尺寸分别核验，单一日志不代表佩戴体验通过。

构建 40 起，窗口首次绘制非空光色时，`FnCinema` 输出 `Window light submitted` 和方向、尺寸。复查上沿缺失时，在亮色画面确认 TOP、LEFT、RIGHT 是否都有提交，再佩戴检查系统合成可见性。

## V1.1 构建 41 · 仅两种影院映光

沿用构建 40 的构建和升级方式。窗口「更多 → 亮度」仅保留亮度调节，旧氛围光偏好不再读取。窗口不应出现光层、点光、聚光或光效取色。进入影院后仍从「影院调节 → 映光」选择关闭、柔和或标准。返回窗口时确认 `CinemaAmbient` 停止提交采样，再进影院应按两厅共用档位恢复。

### 构建 46 的原演示素材

Debug 和未签名 Release 的 `assets/showcase/` 仅包含 `halo.mp4` 和 `halo.zh.srt`。详情页保留播放、续播和从头播放。普通影片的 5.1 和 7.1 环绕仍要求核对实际解码布局。
