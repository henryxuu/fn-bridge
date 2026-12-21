# 构建与安装 FN Bridge

当前分支为 V1.0.2（开发构建 34），基于 V1.0.1（构建 30）。保留演示片、原生 3D、VR 和 FFmpeg 音频解码。已移除深度模型、推理运行库与 GPU 超分。

## 环境

准备 JDK 21、Android SDK Platform 35、Android SDK Build-Tools 35.0.0 和 Platform Tools。将 JAVA_HOME 指向 JDK，ANDROID_HOME 指向 Android SDK，或在本地 local.properties 配置 sdk.dir。Windows 下使用 gradlew.bat。

项目使用 Gradle Wrapper 8.13、Android Gradle Plugin 8.13.2、Kotlin 2.1.20 和 PICO Spatial SDK BOM 6.3.4。首次构建需要访问 Gradle、Google Maven、Maven Central 和项目声明的 PICO 依赖仓库。运行目标为支持 Spatial 应用和 ARM64 的 PICO Space Pro。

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

`check` 使用 `unzip` 检查应用包。若仍含已移除的模型、推理库或超分着色器，或缺少 FFmpeg、演示片、字幕和 GPL 文本中的任意一项，检查会失败。大小按字节输出。

## 从公开标签构建 V1.0.1

```sh
git clone --branch V1.0.1 --depth 1 https://github.com/henryxuu/fn-bridge.git
cd fn-bridge
./fnbridge check
```

下载 ZIP 时先解压并进入工程根目录。若解压后缺少脚本执行权限，在 macOS 或 Linux 执行 `chmod +x gradlew fnbridge`。V1.0.1 标签包含演示片、字幕和许可文本，无须安装 Python 或 Git LFS。使用 Windows 时可运行 `gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease`。请保留完整目录。可在工程根目录用 `shasum -a 256 -c docs/assets.sha256` 核对关键资源。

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
