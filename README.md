# TVBox（TVBoxOS 定制分支）

> 包名：`com.github.tvbox.osc.jun`　·　应用名：TVBox  
> 当前版本：`1.8.19`（versionCode `72`）  
> 最小 SDK：19（`java/java32/python*`）/ 21（`java64/python64`），编译 SDK 33，target SDK 28  
> 架构：Java + AndroidX，内置 QuickJS 与 Python（Chaquopy）脚本引擎，支持电视/机顶盒与手机

本仓库基于 CatVod 爬虫生态与 FongMi/TVBox OSC UI，针对电视盒子场景做了大量下载、投屏、缓存、列表可读性与界面定制改动。应用本身不内置任何片源，所有影视与直播内容由用户填写的"配置源"（JSON 地址）驱动。

详细功能与模块说明见 [功能说明.md](功能说明.md)。

---

## 1. 主要功能

- **点播**：多站点聚合搜索、详情页多线路/清晰度/分组、选集播放、历史续播、收藏。
- **直播**：多直播源（M3U / TXT）、频道分组、台标与 EPG 节目单、回看、换台。
- **播放器**：IJK / ExoPlayer / 外部播放器三选一，硬解/软解、渲染方式、缩放、窗口预览、IJK 缓存。
- **嗅探与解析**：WebView 嗅探（系统 WebView / XWalk）、聚合解析、规则配置。
- **下载与离线缓存**：
  - 直链按 Range 断点续传，大文件自动多连接分段并行下载；
  - HLS（m3u8）自动选最高码率、逐分片合并且支持 AES-128 解密；
  - 下载任务队列可暂停/继续/多选批量管理，"同时下载任务数""下载并发数"可调；
  - **手动下载优先调度**：手动任务永远排在自动缓存任务之前，切换剧集不会被暂停，支持断点续传；
  - **播放自动缓存**：开始播放时只把当前集加入自动缓存队列；换集/换源时暂停上一集的自动缓存（保留断点），只缓存当前集；手动下载任务不受影响；
  - 任务列表原子落盘（`.tmp` + 改名），进程被杀后可恢复任务与进度。
- **投屏（DLNA）**：局域网设备/另一台 TVBox 投屏，投屏地址统一经本机流服务中转（支持 Range、m3u8 分片改写、请求头转发），配套投屏控制面板、后台保活前台服务。
- **首页推荐排版**：推荐卡片固定网格自动换行（横屏 5 列 / 竖屏 2 列，可滚动），站点推荐卡片左上角显示电影/电视剧等分类标签；站点推荐无数据时保持空白，不回退豆瓣。
- **详情页定制**：进入详情页不自动播放；集名统一带真实集号；标题右侧显示当前集完整名字；字号按页面基准统一校正。
- **手机 / TV 自动横竖屏**：设置项"屏幕方向"默认"自动"（另可选横屏/竖屏）：自动检测到手机时用竖屏 UI（`layout-port`，系统栏显示并自动避让），检测到 TV/盒子时用横屏 UI（`layout`，沉浸式全屏），也可手动强制；设备类型检测综合 UiModeManager 电视模式、电视/Leanback 系统特性和"大屏且无电话功能"兜底。
- **其他**：弹幕、字幕自动搜索与渲染、后台音频播放、本地文件播放、外部推送、远程控制网页服务（默认端口 9978）、网页端安装 APK。

---

## 2. 目录结构

```
tvbox/
├── app/                         主应用模块（UI、数据源、下载、投屏、服务器等）
│   ├── src/main/assets/
│   │   ├── source_list.json     内置点播/直播源清单（离线可用）
│   │   ├── epg_data.json        预置台标/频道映射
│   │   ├── js/lib/              内置 JS 爬虫库（cat.js/cheerio/crypto-js 等）
│   │   └── ua.db                User-Agent 数据库
│   ├── src/main/java/...        Java 源码
│   ├── src/main/res/layout/     横屏布局（电视/平板）
│   ├── src/main/res/layout-port/竖屏布局（手机）
│   └── build.gradle             版本号、Flavor、签名配置
├── player/                      播放器封装（DKPlayer / IJK / Exo）
├── quickjs/                     QuickJS 脚本引擎封装
├── pyramid/                     Python 爬虫插件框架（Chaquopy）
├── gradle/                      Gradle Wrapper 配置
├── build.gradle                 工程级 Gradle 配置
├── build_apk.ps1                便携包构建脚本（按当前目录布局可能需要手动调整）
├── 功能说明.md                  详细功能与模块文档
├── 图标.txt
└── README.md
```

---

## 3. 构建与打包

### 3.1 依赖环境

| 组件 | 版本 | 说明 |
|------|------|------|
| JDK | 17 | `JAVA_HOME` 指向 JDK17 |
| Android SDK | platforms android-33（另有 30/31/34/35）、build-tools 30/31/34/35 | `ANDROID_HOME` / `local.properties` 的 `sdk.dir` |
| Gradle | 7.3.3（AGP 7.2.2） | 本工程使用 Gradle 7.3.x，Wrapper 配置为 7.5，若本地无 7.5 缓存请直接使用已安装的 7.3.3 |
| 依赖缓存 | Gradle 缓存目录（`GRADLE_USER_HOME`） | 首次构建需联网拉取依赖；GitHub/JitPack 等境外源可走本地代理 `127.0.0.1:7897` |

> 本机工具链位于 `E:\test\tools`，说明见 `E:\test\tools\readme.md`。  
> `local.properties` 中的 `sdk.dir` 需指向实际 SDK 路径（当前为 `E:/test/tools/android-sdk`）。

### 3.2 构建命令（PowerShell，release + 官方签名）

```powershell
$env:JAVA_HOME='E:\test\tools\jdk-17.0.1'
$env:ANDROID_HOME='E:\test\tools\android-sdk'
$env:ANDROID_SDK_ROOT=$env:ANDROID_HOME
$env:GRADLE_USER_HOME='E:\test\tools\gradle-cache'
$env:Path="$env:JAVA_HOME\bin;$env:Path"

Set-Location 'e:/test/cdbdy/tvbox'
& 'E:\test\tools\gradle-7.3.3\bin\gradle.bat' :app:assembleJavaRelease --console=plain `
  -PRELEASE_STORE_FILE=e:/test/cdbdy/tvbox/.github/workflows/TVBoxOSC.jks `
  -PRELEASE_KEY_ALIAS=TVBoxOSC `
  -PRELEASE_STORE_PASSWORD=TVBoxOSC `
  -PRELEASE_KEY_PASSWORD=TVBoxOSC
```

- 产物：`app/build/outputs/apk/java/release/TVBox_release-java.apk`
- 发布时复制/重命名到 `out/TVBox_v<versionName>_release_官方签名.apk`。
- 仅编译 Java 可运行 `:app:compileJavaReleaseJavaWithJavac`。
- 不传签名参数时 release 为未签名包，debug 使用默认调试签名。
- 其他 Flavor：`java32`、`java64`、`python`、`python32`、`python64`（`assemble<Flavor>Release`）。

### 3.3 签名

- 官方发布签名文件：`.github/workflows/TVBoxOSC.jks`（别名/口令均为 `TVBoxOSC`），CI 发布也使用它；
- 签名通过 Gradle 属性 `RELEASE_STORE_FILE/RELEASE_KEY_ALIAS/RELEASE_STORE_PASSWORD/RELEASE_KEY_PASSWORD` 注入。

### 3.4 版本号

版本定义在 `app/build.gradle` 的 `defaultConfig`：

```groovy
versionCode 72
versionName '1.8.19'
```

"关于"弹窗（设置 → 关于）读取 `BuildConfig.VERSION_NAME / VERSION_CODE` 自动显示，无需单独修改。

---

## 4. 内置源清单（`app/src/main/assets/source_list.json`）

内置点播/直播源清单随 APK 打包，离线即可在"设置 → 源订阅更新/数据源"中查看与切换。结构：

```json
{
  "version": 1,
  "updated": "2026-10-12",
  "vod": [
    { "name": "饭太硬", "url": "http://www.饭太硬.net/tv", "source": "内置" }
  ],
  "live": [
    { "name": "IPTV-API 全量", "url": "https://guovin.github.io/iptv-api/result.m3u", "source": "内置" }
  ]
}
```

- `vod`：点播配置地址；`live`：直播源地址；`name` 显示名、`url` 配置地址、`source` 标记来源。
- 运行时 `SourceStore` 会合并内置清单与 `filesDir/source_list.json`（手动刷新结果），按 URL 小写去重。
- 配置源加密格式支持：
  - 普通 JSON；
  - `[A-Za-z0-9]{8}**` 后接 Base64；
  - 以 `2423` 开头的旧式 AES-CBC（内含 `$#key#$` 与末尾 13 位 IV）；
  - 地址带 `;pk;<key>` 时用 AES-ECB 解密。
- 注意：部分第三方源使用"十六进制外壳 + `&%key%&` + AES-CBC"等私有加密格式，当前解析器不支持；且若配置中的 `spider`/站点指向 `assets://...` 本地路径，本 APK 未内置对应资源也无法使用。
- **启动自动选源与故障切换**（`util/SourceAutoSelector`）：首次安装点播默认"饭太硬"、直播默认"游魂"，探测(单源 8 秒超时)不通则按内置源列表顺序依次切换直到可用；第二次及以后开机优先上次成功使用的源；用户手动切换点播/直播源后记录为优先项(`SOURCE_VOD_MANUAL` / `SOURCE_LIVE_MANUAL`)，之后仅在手动项不可用时才自动切换，且不覆盖手动记录。候选顺序：手动选择 → 上次使用 → 内置默认 → 内置列表顺序；全部不可用时保留原值(原为空则写入默认首选)并提示网络错误。运行期直播配置拉取/解析失败时也会在后台按同序继续探测并自动切换(`ApiConfig.fallbackLiveConfig`)，切换成功后提示并重载。

---

## 5. 配置源示例

TVBox 配置 JSON 常用字段：

```json
{
  "spider": "./your.jar",
  "wallpaper": "./api/img",
  "sites": [],
  "parses": [],
  "hosts": [
    "cache.ott.ystenlive.itv.cmvideo.cn=base-v4-free-mghy.e.cdn.chinamobile.com",
    "cache.ott.bestlive.itv.cmvideo.cn=ip"
  ],
  "lives": [],
  "rules": [],
  "doh": [
    { "name": "腾讯", "url": "https://doh.pub/dns-query" },
    { "name": "阿里", "url": "https://dns.alidns.com/dns-query" },
    { "name": "360", "url": "https://doh.360.cn/dns-query" }
  ]
}
```

字段含义（详见 `功能说明.md` 第 9 节）：

- `sites`：站点源（`type` 0=XML / 1=JSON / 3=爬虫 jar/js/py / 4=播放接口）；
- `parses`：解析源；`flags`：需要 VIP 解析的线路标识；
- `lives`：直播源；`hosts`：域名映射；`doh`：DoH；`ads`：广告拦截域名；`danmaku`：弹幕 API。

其他直播配置示例：

```json
"lives": [
  {
    "name": "示例直播",
    "type": 0,
    "url": "http://example.com/live.m3u",
    "ua": "okhttp/3.12.11",
    "epg": "http://example.com/epg.php",
    "logo": "http://example.com/logo.png"
  }
]
```

---

## 6. 数据存储与下载目录

- 设置项：Hawk（加密 SharedPreferences），键名见 `util/HawkConfig.java`。
- 结构数据：Room 数据库（历史 `VodRecord`、收藏 `VodCollect`、缓存 `Cache`）。
- 配置缓存：`filesDir/<MD5(配置地址)>`；内置/刷新源清单：`filesDir/source_list.json`。
- 下载任务：`filesDir/download_tasks.json`（原子写 + `.tmp` 回退恢复）。
- 下载文件：优先公共 `Download/TVBox`；不可写时回退 `Android/data/<包名>/files/download` / 应用私有目录。
- 错误日志：设置 → 错误日志（访问/播放/下载失败记录，只保留最近若干条）。

---

## 7. 关键改动速览

1. 详情页不自动播放，点击选集才开始播；集名带真实集号（`util/EpisodeName`）。
2. **详情页标题右侧显示当前集完整名字**（横竖屏均支持，随选集/切线路/播放器切集更新）。
3. **播放自动缓存只跟随当前集**：开始播放时只把当前集加入自动缓存队列；换集时暂停上一集（保留断点），再缓存当前集；切回按断点续传。
4. **手动下载不停止并支持断点续传**：下载按钮/下载页添加的任务与自动缓存隔离，调度时优先于自动缓存，暂停/继续/重启后按 Range、分段偏移或 HLS 分片断点续传。
5. 下载引擎支持多连接分段、HLS AES-128 解密、任务原子落盘、自动换线/重解析恢复。
6. DLNA 投屏修复与增强：本机流服务中转、投屏前自测/投屏后校验、控制面板、后台保活服务。
7. 屏显网速改为每秒实时统计并以 `M/s` 显示；列表字号统一校正；网页端支持安装 APK。
8. 屏幕方向默认"自动"：自动识别手机/TV，手机竖屏 UI、TV/盒子横屏 UI（`ScreenUtils.isTv()` + `ScreenModeHelper`）。

---

## 8. 常见问题

- **某个点播源加载失败**：先用浏览器/curl 请求该地址，确认返回是否为合法 JSON、是否加密格式；若为未支持的加密或依赖 `assets://` 本地 jar，则 App 无法直接加载。
- **下载到一半暂停/退出后能否继续**：可以。手动下载任务保留断点，重新点击"继续"或重新选择该剧集加入下载即可续传；App 重启后任务标记为"上次下载被中断"，点击继续即按断点续传。
- **自动缓存怎么不缓存全集**：自动缓存设计为**逐集缓存**：只缓存当前正在播放的这一集，切换到下一集时上一集暂停保留断点、当前集开始缓存；若想一次性缓存多集，请使用详情页"下载"按钮勾选多集（手动下载任务不会因换集被暂停）。
- **"关于"显示版本号**：自动读取构建版本号；若显示与安装包不一致，确认设备是否真正覆盖安装了新包。
- **构建时依赖下载失败**：境外源（JitPack/GitHub）可配置代理 `-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7897` 等参数，或使用已缓存的 `GRADLE_USER_HOME`。

---

## 9. 免责声明

本软件只提供聚合展示与播放功能，所有影视/直播资源均来自用户配置的网络地址，软件本身不制作、上传、储存或分发任何内容。请于测试后 24 小时内删除，不得用于商业用途。
