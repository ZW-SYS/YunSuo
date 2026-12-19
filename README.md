# 云梭 YunSuo

**作者：张云安**（GitHub [@ZW-SYS](https://github.com/ZW-SYS)）· 开源 · 免费 · GPL-3.0

云梭是一个原生安卓多线程下载器，用 Kotlin + Jetpack Compose（Material 3 / Material You）写成。目标是做到 1DM 的速度和功能，再往前走一步：**免费 32 线程，没有广告，界面清爽**。

> v0.4.2：抖音等直播直链可以下了（放开 http 明文 + 「直播录制」断线自动续录、FLV 时间戳接续、停止并保存）；BT 详情「可续传」修正、BT 最大连接数可调；浏览器新增本地翻译成中文、一键清除、去链接追踪参数、加密 DNS、画中画、后台播放开关（参考众多开源浏览器，见「致谢」）。未经实机测试。
>
> v0.4.1：修复火狐扩展装不上（云梭自己下载 .xpi、安装前列出权限、失败说清原因）和部分视频站第二次嗅探不到；新增「不记录浏览历史」、追踪器拦截（Obscura 列表）、防指纹、网页截图、分享面板「云梭浏览器」入口、浏览器常驻「下载」按钮。APK 在 [Releases](https://github.com/ZW-SYS/YunSuo/releases) 下载（约 100 MB，仅 arm64）。v0.4.1 未经实机测试。

## 为什么快
1. **高级下载法**：文件切成远多于线程数的小块排队，哪个线程跑完立刻领下一块，始终满速。
2. **末尾劈块**：快结束时，空闲线程把最慢那块的剩余部分对半劈走，消灭「最后 1% 卡半天」。
3. **自适应连接数**：服务器返回 429/503 限流时自动减少连接，安静一段时间后再加回去。
4. **每线程独立 TCP**：默认强制 HTTP/1.1，避免 HTTP/2 把 32 个线程挤进一条连接。
5. **预分配 + 大缓冲**：开始前一次性占好空间（posix_fallocate），512 KB 起的写缓冲。

## 功能（v0.4.1）
- 1–32 线程，可在下载中实时调整；按域名单独设线程数；同时下载任务数可调
- 断点续传、无限重试、卡住自动重连、刷新过期链接继续下载
- **m3u8 / DASH**：选清晰度、AES-128 解密、音视频分离自动合并、无损转 MP4
- **BT**：种子文件和磁力链接，下载前选文件
- 全局 / 单任务限速、每日流量上限，HTTP / SOCKS5 代理，自定义请求头和 User-Agent
- MD5 / SHA-1 / SHA-256 校验和，可从剪贴板直接比对
- 速度曲线、分块地图、每线程速度可视化、诊断日志
- 获取链接：分享（分享面板有「用云梭下载」「云梭浏览器」两个入口）、打开链接、接管其他 App 的下载（兼容 1DM 的 extras）、剪贴板智能下载、快捷设置磁贴、批量通配、网站抓取器
- 定时器（星期、仅充电、仅 Wi-Fi）、下完自动分类 / 重命名 / 解压 / 移动、全部完成后退出
- 备份恢复、导出导入未完成任务、设置搜索、Tasker 广播
- 前台服务通知，Android 16 实时进度通知
- **内置浏览器（GeckoView 内核）**：Edge 风格底部地址栏，Material You 配色；起始页可换壁纸，快捷方式用网站真实图标、可改名换图标排序；多标签（缩略图网格）/ 无痕 / 书签（导入导出 HTML）/ 历史；下载自动交给云梭（带真实 Cookie、Referer、UA）；视频嗅探（m3u8 / DASH / MP4 / 音频，不做 YouTube）；查看页面资源批量下载；阅读模式、朗读、页内查找、源码、打印、保存网页（HTML / PDF）、网页截图、离线网页；导入 Cookies、扫码、添加到桌面、站点设置、网站权限；底部常驻「下载」按钮一键回下载列表
- **隐私**：无痕标签（独立隐私会话，什么都不留）、普通标签「不记录浏览历史」、追踪器拦截（3520 个域名，来自 Obscura）、防指纹（GeckoView 指纹保护 + 隐藏 navigator.webdriver）、严格跟踪保护、GPC、仅 HTTPS
- **广告拦截**：云梭自己的规则体系（内置 + 订阅 + 自定义 + 白名单），内置「成人网站弹窗广告」规则组（popunder、点击劫持跳转、透明遮罩、挽留对话框），点选隐藏元素，拦截计数
- **火狐扩展**：从 addons.mozilla.org 链接、AMO 页面「添加到 Firefox」或本地 .xpi 安装（云梭自己下载，走代理，安装前列出权限），启用 / 停用 / 卸载
- **左侧抽屉（对齐 1DM）**：文件分类（视频 / 音乐 / 图片 / 文档 / 压缩包 / 应用 / BT / 种子 / 字幕 / 其他）带数量；下载、选项、通知、应用四个区可直接调：同时下载数、线程数、限速、电量低停止、优先下载、代理、禁用 BT、顺序下载、出错重试、唤醒锁 / Wi-Fi 锁、声音 / 振动 / 悬浮通知、全部完成关 Wi-Fi 等
- **文件分类页**：排序、搜索、缩略图、多选分享删除，安装包一键安装

### 让其他 App / 网页调用云梭
- 网页：`yunsuo://download?url=<编码后的链接>`
- Intent：action `com.cranecloud.yunsuo.DOWNLOAD`，data 为链接，可带 extras `headers`（Bundle）、`cookies`、`referer`、`useragent`、`filename`、`url_list`、`m3u8_key_base64`
- 广播（Tasker / adb）：`com.cranecloud.yunsuo.action.START_ALL`、`PAUSE_ALL`、`ADD`（extra `url`、`filename`、`dir`）

完整的 1DM 功能对照和路线图见 [docs/feature-inventory.md](docs/feature-inventory.md)，和 1DM 对比测速的方法见 [docs/speed-test.md](docs/speed-test.md)。

## 实机测试记录（Benchmarks）

> 以下数据来自真实 Android 设备无线网络环境，仅用于说明基础链路可用性与参考性能，不代表所有网络环境下的固定速度。

### 测试设备与环境
- 设备：vivo V2318A（arm64）
- 系统：Android 13（API 33）
- 网络：家庭 Wi-Fi（千兆光猫无线环境，未使用 USB 有线网卡）
- 测试时间：2026-12

### 1. HTTP 多线程下载
- 测试文件：Ubuntu 24.04.3 live-server amd64 ISO
- 文件大小：3.08 GB
- SHA-256 校验：与官方一致
- 落盘路径：`/storage/emulated/0/Download/云梭`

同一文件在家里两个位置各测一次：

| 位置 | 用时 | 平均速度 | 峰值速度 | 备注 |
|---|---|---|---|---|
| 客厅 | 1 分 50 秒 | 28.7 MB/s | 41.5 MB/s | 2026-12-19 晚 7 点多，单次测试 |
| 房间 | 3 分 3 秒 | 17.1 MB/s | 29.7 MB/s | 32 线程，重试 0 次，后台同时跑 1DM 直播流下载 |

> 两处差别应主要来自 Wi-Fi 信号强弱；客厅只测了这一个文件。

### 2. BT 磁力下载
- 测试资源：Arch Linux 2026.12.01 x86_64 ISO
- 方式：纯磁力链接（DHT / Tracker 获取元数据）
- 文件大小：1.24 GB
- 用时：2 分 24 秒
- 平均速度：8.79 MB/s
- 峰值速度：18.7 MB/s
- 连接用户数：最高 310+
- 重试次数：0
- SHA-256 校验：与官方一致

### 测试结论
- HTTP 分段并发、动态分块、末尾劈块写入正常；
- BT 磁力元数据解析、多 Peer 并发、分片校验正常；
- 大文件下载后 SHA-256 校验一致，未出现分片错位或损坏；
- 当前版本支持范围：Android 8+ / arm64。

### 已知限制与后续优化
- ~~BT 连接数较高时对手机 CPU、发热和 Socket 资源压力较大，后续将增加最大连接数限制~~（v0.4.2 已加，默认 200，可选 50～400）；
- ~~BT 任务详情中的“可续传”字段将针对 BT 场景单独显示与保存分片状态~~（v0.4.2 已修）；
- 后续计划继续优化冷启动节点发现提示、README 截图与 Release APK 分发。

## 路线图
- ~~P2~~：v0.2.0 已完成大部分（BT 优先级 / 做种、Google Drive / MEGA 待做）
- ~~P3~~：v0.3.0 已完成浏览器、嗅探、广告拦截、元素隐藏
- ~~v0.4~~：GeckoView 内核、界面重做、1DM 式菜单与抽屉、火狐扩展（v0.4.1 修复安装）
- ~~v0.4.2~~：直播录制（断线续录）、BT 连接数、网页翻译、一键清除、去追踪参数、DoH、画中画
- **v0.5**：油猴脚本、密码管理、容器标签、安全级别；之后：悬浮播放器

不支持 YouTube 下载。

## 致谢：开源浏览器

云梭浏览器的不少功能参考了下面这些开源项目，感谢原作者：

| 项目 | 作者 | 许可证 | 云梭借鉴了什么 |
|---|---|---|---|
| [Fennec F-Droid](https://gitlab.com/relan/fennecbuild) | relan | MPL-2.0 / AGPL-3.0 | 本地网页翻译、火狐扩展 |
| [IronFox](https://gitlab.com/ironfox-oss/IronFox) | ironfox-oss | MPL-2.0 / AGPL-3.0 | 本地翻译、DoH、隐私加固思路 |
| [Mull](https://gitlab.com/divested-mobile/mull-fenix)（已停更） | Divested Computing | AGPL-3.0 | 防指纹思路 |
| [Cromite](https://github.com/uazo/cromite) | uazo | GPL-3.0 | 自定义广告规则、用户脚本（规划中） |
| [Bromite](https://github.com/bromite/bromite)（已停更） | csagan5 | GPL-3.0 | DoH、自定义拦截订阅 |
| [Privacy Browser](https://gitweb.stoutner.com/?p=PrivacyBrowserAndroid.git) | Soren Stoutner | GPL-3.0 | 站点设置、查看源码 |
| [FOSS Browser](https://codeberg.org/Gaukler_Faun/FOSS_Browser) | Gaukler Faun | GPL-3.0 | 后台播放、画中画、按站点配置 |
| [Lightning Browser](https://github.com/anthonycr/Lightning-Browser) | Anthony Restaino | MPL-2.0 | 阅读模式、多搜索引擎 |
| [Fulguris](https://github.com/Slion/Fulguris) | Stéphane Lenclud (Slion) | MPL-2.0 | 标签会话（规划中） |
| [Jelly](https://github.com/LineageOS/android_packages_apps_Jelly) | LineageOS | Apache-2.0 | 添加到桌面、桌面版切换 |
| [Tor Browser](https://gitlab.torproject.org/tpo/applications/tor-browser) | Tor Project | MPL-2.0 | 一键「新身份」、安全级别（规划中） |
| [DuckDuckGo](https://github.com/duckduckgo/Android) | DuckDuckGo | Apache-2.0 | 一键清除（Fire）、去追踪参数 |
| [Brave](https://github.com/brave/brave-browser) | Brave Software | MPL-2.0 | 去追踪参数、后台播放 |
| [Firefox Focus](https://github.com/mozilla-mobile/focus-android) | Mozilla | MPL-2.0 | 退出清除数据 |
| [Iceraven](https://github.com/fork-maintainers/iceraven-browser) | fork-maintainers | MPL-2.0 | 扩展目录 |
| [SmartCookieWeb Preview](https://github.com/CookieJarApps/SmartCookieWeb-Preview) | CookieJarApps | MPL-2.0 | GeckoView 浏览器壳参考 |
| [Native Alpha](https://github.com/cylonid/NativeAlphaForAndroid) | cylonid | GPL-3.0 | 网页 App（规划中） |
| [Reference Browser](https://github.com/mozilla-mobile/reference-browser) | Mozilla | MPL-2.0 | GeckoView 用法参考 |
| [Obscura](https://github.com/h4ckf0r0day/obscura) | h4ckf0r0day | Apache-2.0 | 追踪器域名列表 |

云梭只借鉴功能设计和公开的 GeckoView 接口用法，没有复制以上项目的源代码。

## 构建
需要 JDK 17 和 Android SDK（compileSdk 37，GeckoView 要求）。GeckoView 从 Mozilla 的 Maven 仓库下载。

```bash
cd android
./gradlew :engine:test        # 引擎单元测试（本地模拟限速服务器）
./gradlew :app:assembleRelease
```

发布签名需在 `android/keystore.properties` 提供自己的密钥（该文件和 `*.jks` 不入库）；没有时可用 debug 签名自行编译。

## 结构
- `android/engine` 纯 Kotlin 下载引擎（OkHttp + 协程），可在 JVM 上单测
- `android/app` Compose 界面、前台服务与通知、BT（libtorrent4j）、音视频封装（MediaMuxer）、定时器与自动处理
- `android/app/src/main/java/.../browser` GeckoView 浏览器（标签、下载接管、对话框与权限、扩展管理）、AdBlock 规则
- `android/app/src/main/assets/yunsuo-ext` 内置 WebExtension：webRequest 广告拦截与嗅探、页面脚本（元素隐藏、暗色、长按、成人弹窗防护）、与原生通信

## 许可证
GPL-3.0，详见 [LICENSE](LICENSE)。

### 第三方内容
- 「追踪器拦截」规则组的域名列表来自 [Obscura](https://github.com/h4ckf0r0day/obscura)（`crates/obscura-net/src/pgl_domains.txt`），Copyright (c) the Obscura authors，按 [Apache License 2.0](android/app/src/main/assets/adblock/LICENSE-obscura.txt) 授权，原样收录未做修改。云梭只借用了这份列表，没有使用 Obscura 的浏览器引擎。详见 [NOTICE](NOTICE)。
