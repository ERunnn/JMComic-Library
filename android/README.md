# JM Library · Android

把桌面版的能力搬到手机上，**核心是追更提醒**：关注的漫画有新章节时，系统通知你。
界面全部用 Jetpack Compose（Material 3）原生组件，没有 WebView。

## 和桌面版的关系

两边共用一套 JM 接口逻辑，但实现是独立的：

| | 桌面版 | 安卓版 |
|---|---|---|
| 语言 | Python + Web 前端 | Kotlin + Compose |
| 网络 | jmcomic 库 | 自己移植的接口层 |
| 书库 | 扫本地目录 | 不落地，直接在线阅读 |
| 追更 | 启动检查 + 自动下载 | 定时检查 + 系统通知 |

桌面版是「下载下来攒着看」，安卓版是「追更提醒 + 随手看」。

**两端数据不互通**：追更列表、阅读进度各存各的，没有同步。想追同一本，两边各点一次。这是有意的——同步要么依赖账号/服务器（违背「不联网不上传」的定位），要么依赖同一 WiFi 直连（出门就断），收益不足以抵消复杂度。

## 和电脑端怎么协调

两端不是同一个 App 的两个壳，是**同一套视觉语言、两种交互形态**。对齐的目标是「看起来像一家」，不是「长得一模一样」。

### 统一的部分（改一边要同步另一边）

| 项 | 值 | 电脑端 | 安卓端 |
|---|---|---|---|
| 背景 | `#000000` | `--bg` | `Bg` |
| 面板 | `#0e0e10` | `--panel` | `Surface1` |
| 卡片 | `#16161a` | `--card-hover` | `Surface2` |
| 分隔线 | `#1e1e22` | `--line` | `Line` |
| 主色（青） | `#8ac6df` | `--accent` | `Accent` |
| 强调（橙） | `#ff9762` | `--accent-orange` | `AccentOrange` |
| 更新气泡（红） | `#e5484d` | `.card-upd` | `RedDot` |
| 正文 | `#f2f1f6` | `--text` | `TextMain` |
| 次要文字 | `#8a8796` | `--muted` | `TextDim` |
| 卡片圆角 | 10px | `--radius` | `RCard` |
| 胶囊圆角 | 18px | 分类 / 下拉 | `RPill` |
| 按钮圆角 | 8px | `.btn` | `RBtn` |

**同一条语义规则**：红色气泡只在「有新章节」时出现，平时不占位。电脑端在封面右上角，安卓端在追更行右侧——位置跟着布局走，含义不变。

### 刻意不同的部分

| 项 | 电脑端 | 安卓端 | 为什么 |
|---|---|---|---|
| 导航 | 左侧图标栏 | 底部文字 tab | 手机拇指够不到左上角 |
| 触控目标 | 32–40px | ≥48dp | 手指比鼠标粗 |
| 书库 | 扫本地目录 | 不落地，在线读 | 手机存储和流量都紧 |
| 追更 | 检查 + 自动下载 | 检查 + 系统通知 | 后台下载容易被 ROM 杀掉 |
| 阅读 | 键盘 / 滚轮 | 点左右 1/3 | 没有键盘 |

### 维护方式

**颜色和圆角只在一处定义**：电脑端是 `web/style.css` 的 `:root`，安卓端是 `Ui.kt` 的常量。改配色只改这两个地方，页面里不写死色值。

判断标准：新增界面元素时，先问「它在电脑端对应哪个 CSS 变量」。找得到就复用同名 token；找不到说明这是手机独有的东西，才允许新造。


## 已实现

**追更（重点）**
- 详情页一键追更，书库列表显示封面、作者、已知章节数、上次检查时间
- 有更新时封面右侧显示红色 `+N` 气泡
- 手动「检查更新」，检查完给出结果提示
- 定时后台检查：3 / 6 / 12 / 24 小时可选，或关闭
- 有新章节发系统通知，点击直接进追更页
- 开机自动恢复定时任务（`BOOT_COMPLETED`）
- 启动时若已过检查周期，自动补一次

**浏览**
- 月 / 周 / 日榜，已在追更的会打「追更中」标
- 关键词搜索，支持直接输 JM 号
- 详情页：封面、作者、标签、话数、页数、章节列表

**阅读**
- 左右翻页 / 竖向滚动两种模式（设置里切）
- 点屏幕左 1/3 上一页、右 1/3 下一页、中间切顶部栏
- 阅读进度按本记忆，下次接着看
- 图片自动还原切割打乱（这是 JM 的图源特性，不还原会错位）

## 技术要点

**接口层是照着 jmcomic 的算法移植的**，没有引三方网络库：

- `token = md5(ts + "185Hcomic3PAPP7R")`，`tokenparam = "ts,2.1.14"`
- 响应 `data` 字段：base64 → AES-ECB（密钥 `md5(ts + secret)`）→ 去 PKCS7
- API 域名从三个 tos 域名服务拉取，解密后自动切换；拉不到就用内置的四个
- **必须带 Cookie**：`/setting` 的 `Set-Cookie`（`ipcountry` / `ipm5`），不带会被跳到「禁漫娘」
- 图片切割：`md5(章节ID + 文件名)` 末位取模决定分割数，横切后倒序拼接

**图片加载**自己写的：内存 LRU + 磁盘缓存，没引 Coil。因为要处理切割还原，自己控制更直接。

**没引 Room / Navigation / WorkManager**，用 SharedPreferences + 状态驱动导航 + AlarmManager，把依赖压到只剩 Compose 和 lifecycle，APK 小、构建快。

## 构建

工具链（已装好，换机器要重装）：

- JDK 21：`E:\jdk21\jdk-21.0.13.1+2`
- Android SDK：`E:\android-sdk`（platform 37.2 / build-tools 37.0.0）
- Gradle 9.8.1（用 `~/.gradle/wrapper/dists` 里已有的发行版）
- AGP 9.4.1 + Kotlin 2.4.21 + Compose BOM 2026.09.00

注意：**AGP 9 内置了 Kotlin 支持，不要再加 `org.jetbrains.kotlin.android` 插件**，加了会直接报错。

双击 `构建APK.bat`，或：

```
gradle assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

### 冒烟测试

`app/src/test/.../ApiSmokeTest.kt` 会真连 JM 接口，验证加解密、域名、解析、图片下载、切割参数。
跑之前确保本机 `127.0.0.1:7890` 代理可用：

```
gradle testDebugUnitTest --tests "com.jmlib.app.ApiSmokeTest"
```

## 已知限制

- **定时检查不保证准时**。用的是 `setInexactRepeating`，系统省电策略（尤其国产 ROM）会推迟甚至杀掉。打开 App 会立刻补一次检查。
- **没有下载/离线**。所有内容在线读，没网就看不了。
- **接口变了要跟着改**。加解密和域名规则是硬编码移植的，JM 换算法就得更新 `JmApi.kt`。
- 榜单和搜索的网格用占位色块代替封面——每张封面要额外两次请求（本子→章节→首图），列表里做会很慢。详情页和追更列表是有真封面的。
- 仅竖屏优化，横屏没专门适配。

## 文件

```
app/src/main/java/com/jmlib/app/
├── JmApi.kt            接口层：加解密、域名、请求、实体、切割参数
├── Scramble.kt         图片切割还原
├── Store.kt            追更列表 / 设置 / 阅读进度持久化
├── FollowCheck.kt      追更检查、通知、定时调度
├── FollowAlarmReceiver.kt / BootReceiver.kt
├── ImageLoader.kt      图片加载 + Compose 异步图片
├── Ui.kt               主题与通用组件
├── MainActivity.kt     导航壳
├── ScreenFollow.kt     追更页
├── ScreenDiscover.kt   发现 / 搜索
├── ScreenDetail.kt     详情
├── ScreenReader.kt     阅读器
└── ScreenSettings.kt   设置
```

## 免责

内容来自网络，本应用不存储、不分发任何内容。仅供技术学习，请确认已满 18 岁并遵守所在地法律。
