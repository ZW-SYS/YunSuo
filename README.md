# 云梭 YunSuo

**作者：张云安**（GitHub [@ZW-SYS](https://github.com/ZW-SYS)）· 开源 · 免费 · GPL-3.0

云梭是一个原生安卓多线程下载器，用 Kotlin + Jetpack Compose（Material 3 / Material You）写成。目标是做到 1DM 的速度和功能，再往前走一步：**免费 32 线程，没有广告，界面清爽**。

> 初始版本 v0.1.0 实测速度已和 1DM 持平。APK 在 [Releases](https://github.com/ZW-SYS/YunSuo/releases) 下载。

## 为什么快
1. **高级下载法**：文件切成远多于线程数的小块排队，哪个线程跑完立刻领下一块，始终满速。
2. **末尾劈块**：快结束时，空闲线程把最慢那块的剩余部分对半劈走，消灭「最后 1% 卡半天」。
3. **自适应连接数**：服务器返回 429/503 限流时自动减少连接，安静一段时间后再加回去。
4. **每线程独立 TCP**：默认强制 HTTP/1.1，避免 HTTP/2 把 32 个线程挤进一条连接。
5. **预分配 + 大缓冲**：开始前一次性占好空间（posix_fallocate），512 KB 起的写缓冲。

## 功能（v0.1.0）
- 1–32 线程，可在下载中实时调整；同时下载任务数可调
- 断点续传、无限重试、卡住自动重连、刷新过期链接继续下载
- 全局 / 单任务限速，HTTP / SOCKS5 代理，自定义请求头和 User-Agent
- MD5 / SHA-1 / SHA-256 校验和，可从剪贴板直接比对
- 速度曲线、分块地图、每线程速度可视化
- 前台服务通知，Android 16 实时进度通知
- 接收分享链接、打开 http(s) 链接、从剪贴板批量导入

完整的 1DM 功能对照和路线图见 [docs/feature-inventory.md](docs/feature-inventory.md)，和 1DM 对比测速的方法见 [docs/speed-test.md](docs/speed-test.md)。

## 路线图
- **P2**：m3u8 / DASH / AES 解密与音视频合并、BT、剪贴板智能下载、接管其他应用的下载、批量下载、网站抓取、定时下载
- **P3**：内置浏览器（系统 WebView）、视频嗅探、广告拦截
- **P4**：悬浮播放器、用户脚本、翻译、密码管理、DoH

不支持 YouTube 下载。

## 构建
需要 JDK 17 和 Android SDK（compileSdk 36）。

```bash
cd android
./gradlew :engine:test        # 引擎单元测试（本地模拟限速服务器）
./gradlew :app:assembleRelease
```

发布签名需在 `android/keystore.properties` 提供自己的密钥（该文件和 `*.jks` 不入库）；没有时可用 debug 签名自行编译。

## 结构
- `android/engine` 纯 Kotlin 下载引擎（OkHttp + 协程），可在 JVM 上单测
- `android/app` Compose 界面、前台服务与通知

## 许可证
GPL-3.0，详见 [LICENSE](LICENSE)。
