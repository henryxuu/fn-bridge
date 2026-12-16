# FN Bridge · 上游与修改说明

> Copyright (c) 2025 Tag mig hånden

上游桌面项目为 [QiaoKes/fntv-electron](https://github.com/QiaoKes/fntv-electron)，参考版本 [d7f246f](https://github.com/QiaoKes/fntv-electron/commit/d7f246f122946c16084d1cdf5c97f444a60129d9)。明玄子于 2026-12-12 整理并发布了 AI 辅助移植的 [FNTV-PSP](https://github.com/mingxuanzi/FNTV-PSP/tree/102835b9b0a25a2c04810fdde6b2583cc1e24b99)，将账号、片库和播放适配至 Android、Kotlin 与 PICO Spatial SDK。感谢原作者、移植作者与贡献者。

## FN Bridge 维护者的修改

- 2026-12-15　调整品牌、登录、选中状态、播放控制、媒体缓存保护和许可展示，移除上游演示模块与样片。
- 2026-12-16　更新账号恢复、FN Connect 登录与连接诊断，增加片库分类、最近添加、海报缓存、选集缓存、网络恢复和离线媒体库。
- 2026-12-16　更新窗口播放、进度定位、音轨与字幕操作，加入《光环之外》演示和三层卷幕图标。
- 2026-12-16　重构沉浸影院的视线定位、侧边菜单、座椅与银幕调节。统一锁定按钮风格，补充测试、日志脱敏和第三方许可。以 V1.0 首次公开发布 FN Bridge 源码。

程序代码沿用 [GPLv3](LICENSE)，不提供任何担保。请保留本声明和相应版权、许可说明。详见[组件和分发说明](LICENSING.md)。FN Bridge 与飞牛、PICO 以及上游项目均无官方隶属关系。
