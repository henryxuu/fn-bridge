# 构建与安装 FN Bridge V1.0

## 环境

准备 JDK 21、Android SDK Platform 35、Android SDK Build-Tools 35.0.0 和 Platform Tools。将 JAVA_HOME 指向 JDK，ANDROID_HOME 指向 Android SDK，或在本地 local.properties 配置 sdk.dir。Windows 下使用 gradlew.bat。

项目使用 Gradle Wrapper 8.13、Android Gradle Plugin 8.13.2、Kotlin 2.1.20 和 PICO Spatial SDK BOM 6.3.4。首次构建需要访问 Gradle、Google Maven、Maven Central 和项目声明的 PICO 依赖仓库。运行目标为支持 Spatial 应用和 ARM64 的 PICO Space Pro。

## 获取源码与构建

```sh
git clone --branch V1.0 --depth 1 https://github.com/henryxuu/fn-bridge.git
cd fn-bridge
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
```

下载 ZIP 时先解压并进入工程根目录。若解压后缺少脚本执行权限，在 macOS 或 Linux 执行 `chmod +x gradlew`。模型分片、演示片和许可文本已随仓库提供，无须安装 Python 或 Git LFS。请保留完整目录。可在工程根目录用 `shasum -a 256 -c docs/assets.sha256` 核对关键资源。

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

若同一包名的旧应用来自其他签名，覆盖会失败。保留原应用，使用独立调试包名进行测试。

```sh
./gradlew -PfnBridgePreview=true :app:assembleDebug
adb -s SERIAL install -r app/build/outputs/apk/debug/app-debug.apk
```

独立包为 com.yingqiao.bridge.preview，使用单独的数据目录。在应用库打开 FN Bridge，点击「本机演示」。正式发行包应使用维护者自有、妥善保存的发布密钥签名。请勿将密钥、密码或账号写进仓库。

## 进一步阅读

[设备与功能验证](TESTING.md) · [模型说明](../tools/depth-models.md) · [第三方组件与分发](../LICENSING.md)
