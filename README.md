<div align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_spatial_launcher.png" alt="FN Bridge 卷幕标志" width="92">
  <h1>FN Bridge · PICO Space Pro 飞牛影院</h1>
  <p><strong>你坐哪儿，哪儿就是影院。</strong></p>
  <p><a href="https://github.com/henryxuu/fn-bridge/releases/tag/V1.0">V1.0 正式发布</a>　·　<a href="docs/BUILD.md">构建与安装</a>　·　<a href="docs/TESTING.md">版本验证</a>　·　<a href="RELEASE_PLAN.md">V1.XX 计划</a></p>
</div>

在 PICO Space Pro 上打开家里的飞牛影视片库。先用窗口挑片，再把正在播放的电影送进私人影厅。出门前下载到头显，没网也能接着看。

FN Bridge 是独立的第三方客户端，与飞牛、PICO 及上游项目无官方隶属关系。除内置演示短片外，影片来自你有权访问的飞牛影视服务。

| 窗口播放 | 私人影厅 |
|:---:|:---:|
| [![窗口播放与底部控制条](docs/images/window.png)](docs/images/window.png) | [![阶梯座椅和右侧菜单](docs/images/cinema.png)](docs/images/cinema.png) |

## 第一次使用

[V1.0](CHANGELOG.md) 是正式源码发行版。下载 [V1.0 源码压缩包](https://github.com/henryxuu/fn-bridge/archive/refs/tags/V1.0.zip) 或克隆仓库，按[构建指南](docs/BUILD.md)生成 APK 后安装到头显。源码压缩包不能直接安装。

**没有 NAS 也可以体验。** 在登录页点击「本机演示」播放《光环之外》。拖到 01:01，可看到第 05 / 12 段字幕。在「音轨与字幕」里试试立体声和单声道，再点「沉浸观影」。退出演示会清除本次演示进度，不会写入个人片库。

**连接自己的飞牛影视。** 输入服务器地址或 FN ID，按提示登录。优先使用 HTTPS。若服务启用了访问码或双重验证，请按页面提示分别完成。片库、下载与转码能力取决于账号权限、源文件及服务端配置。

## 把影院调到合适的位置

1. 保持自然坐姿，点击「沉浸观影」。默认银幕按水平方向定位。换了坐姿或朝向后，点「回正」。
2. 选择「暗场巨幕」或「私人影厅」。前排更有包围感，后排方便看全画面。私人影厅有三层错排的 32 个座位。
3. 打开「银幕调节」，选择平面或微曲，大小可调至 80%～120%，高度可调至 −3°～+15°。回正会清零高度，保留大小和幕形。
4. 侧栏默认在右边。「左右换边」可把它移到左边。锁定后只保留一个解锁钮，约 5 秒后隐藏。轻点画面找回图标，再点锁解锁。
5. 「返回窗口」继续当前播放，「结束播放」退出影片。

| 本机演示 | 银幕调节 | 左侧解锁按钮 |
|:---:|:---:|:---:|
| [![本机演示详情](docs/images/detail.png)](docs/images/detail.png) | [![银幕调节](docs/images/screen.png)](docs/images/screen.png) | [![锁定状态](docs/images/lock.png)](docs/images/lock.png) |

以上为 PICO 模拟器截图，点击可放大。双眼空间感需在头显上体验。

## 观影与片库

| 场景 | V1.0 支持 |
|---|---|
| 找片和续看 | 最近播放、最近添加、媒体库分类、搜索、剧集选集和续播 |
| 出门看电影 | 电影与选集缓存、断点续传、离线媒体库和本机续播 |
| 调整声音和字幕 | 切换音轨，调整字幕大小、位置和延时，支持文本字幕和内嵌 PGS |
| 观看不同片源 | 2D、左右或上下 3D、MV-HEVC、VR180 和 VR360，支持部分片源的服务端转码 |
| 画质选项 | 可开启影片氛围光和超分辨率，效果受设备与片源影响。V1.0 支持原生 3D 片源，未开放 2D 转 3D |

前排放大时侧栏可能盖住画面边缘。可换边或收起。当前回正针对水平观看，暂未提供躺卧姿态校正。详见[验证范围与限制](docs/TESTING.md)。

## 反馈与许可

欢迎通过 [Issues](https://github.com/henryxuu/fn-bridge/issues) 提交设备系统版本、应用版本、片源格式和复现步骤。请移除账号、完整播放链接、服务器地址和可识别的私人画面。

基于明玄子的 [FNTV-PSP](https://github.com/mingxuanzi/FNTV-PSP) 及 [QiaoKes/fntv-electron](https://github.com/QiaoKes/fntv-electron)。Copyright (c) 2025 Tag mig hånden。程序代码沿用 [GPLv3](LICENSE)。[上游与修改记录](NOTICE.md) · [第三方许可](LICENSING.md) · [品牌设计](BRAND.md)
