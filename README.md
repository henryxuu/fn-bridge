<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_spatial_launcher.png" alt="FN Bridge 卷幕标志" width="92">
  <h1>FN Bridge · PICO Space Pro 飞牛影院</h1>
  <p><strong>你坐哪儿，哪儿就是影院。</strong></p>
  <p><a href="https://github.com/henryxuu/fn-bridge/tree/V1.0.2">V1.0.2 源码</a>　·　<a href="docs/BUILD.md">构建与安装</a>　·　<a href="docs/TESTING.md">版本验证</a>　·　<a href="RELEASE_PLAN.md">V1.XX 计划</a></p>
</div>

在 PICO Space Pro 上打开家里的飞牛影视片库。先用窗口挑片，再把正在播放的电影送进私人影厅。出门前下载到头显，没网也能接着看。

FN Bridge 是独立的第三方客户端，与飞牛、PICO 及上游项目无官方隶属关系。除内置演示短片外，影片来自你有权访问的飞牛影视服务。

| 窗口播放 | 私人影厅 |
|:---:|:---:|
| [![窗口播放与底部控制条](docs/images/window.png)](docs/images/window.png) | [![私人影厅播放栏](docs/images/cinema.png)](docs/images/cinema.png) |

**V1.0.2（构建 34）**　头显里有缓存时，可以直接播放本地文件，联网后与飞牛同步观看进度。下载前也能看到当前片源的兼容性提示。详见[本版变化](CHANGELOG.md)和[验证记录](docs/TESTING.md)。

## 第一次使用

下载 [V1.0.2 源码压缩包](https://github.com/henryxuu/fn-bridge/archive/refs/tags/V1.0.2.zip) 或克隆仓库，按[构建指南](docs/BUILD.md)生成 APK 后安装到头显。源码压缩包不能直接安装。升级时请保留原应用，使用相同包名和签名覆盖安装。

**没有 NAS 也可以体验。** 在登录页点击「本机演示」播放《光环之外》。拖到 01:01，可看到第 05 / 12 段字幕。在「音轨与字幕」里试试立体声和单声道，再点「沉浸观影」。退出演示会清除本次演示进度，不会写入个人片库。

**连接自己的飞牛影视。** 输入服务器地址或 FN ID，按提示登录。优先使用 HTTPS。若服务启用了访问码或双重验证，请按页面提示分别完成。片库、下载与转码能力取决于账号权限、源文件及服务端配置。

## 在窗口与影院之间切换

1. 在窗口点「沉浸观影」。影院播放栏左侧可以「返回窗口」，也可以打开「影院调节」。
2. 在「暗场巨幕」和「私人影厅」里选择座位、平面或微曲银幕，调节大小与高度。换坐姿后点「回正」，保留已调好的银幕高度。
3. 暂停后切回窗口会保持暂停。想结束本次播放时，打开「更多 → 结束播放」，回到原页面。
4. 多文件影片先选择文件，再核对对应的音轨和字幕。需要手动校正画面时，在窗口或影院打开「更多 → 播放设置 → 画面格式」。全景播放时用「更多 → 画面格式」。

| 影院调节 | 音轨与字幕 | 更多 |
|:---:|:---:|:---:|
| [![调节座位和银幕](docs/images/screen.png)](docs/images/screen.png) | [![音轨与字幕](docs/images/tracks.png)](docs/images/tracks.png) | [![更多操作](docs/images/more.png)](docs/images/more.png) |

以上为 V1.0.1 在 PICO 模拟器中播放内置演示片的截图，点击可放大。双眼空间感需在头显上体验。

## 观影与片库

| 场景 | V1.0.2 支持 |
|---|---|
| 找片和续看 | 最近播放、最近添加、媒体库分类、搜索、剧集选集和续播 |
| 出门看电影 | 电影与选集缓存、断点续传、离线续播、缺失字幕补下 |
| 调整声音和字幕 | 查看音轨与声道信息，切换音轨，调整字幕大小、位置和延时，支持文本字幕和内嵌 PGS |
| 观看不同片源 | 2D、左右或上下 3D、MV-HEVC、VR180 和 VR360，支持部分片源的服务端转码 |
| 观影光效 | 窗口氛围光和影院映光。V1.0.1 已移除 GPU 超分，保留原生 3D 播放 |

**换设备继续看。** 在同一台飞牛上用同一账号打开同一份文件。头显离线时先记下进度，应用重新连上飞牛后自动核对。如果两边都看过且停在不同位置，下次在头显续播时可以选一个位置。取消会保留两边的记录。

**出发前检查缓存。** 确认头显无法离线播放的文件会显示原因并阻止下载。如果只提示风险，仍可确认下载。已有缓存无法播放时，可根据提示尝试备用音轨。联网并核实文件后，若出现「在线播放」，可从原位置尝试接续，缓存会保留。详见[验证范围与限制](docs/TESTING.md)。

## 反馈与许可

欢迎通过 [Issues](https://github.com/henryxuu/fn-bridge/issues) 提交设备系统版本、应用版本、片源格式和复现步骤。请移除账号、完整播放链接、服务器地址和可识别的私人画面。

基于明玄子的 [FNTV-PSP](https://github.com/mingxuanzi/FNTV-PSP) 及 [QiaoKes/fntv-electron](https://github.com/QiaoKes/fntv-electron)。Copyright (c) 2025 Tag mig hånden。程序代码沿用 [GPLv3](LICENSE)。[上游与修改记录](NOTICE.md) · [第三方许可](LICENSING.md) · [品牌设计](BRAND.md)
