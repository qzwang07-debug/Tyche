# Tyche

**Tyche** 是一款面向 Android（Android 11+）的轻量级本地抖音直播间福袋倒计时提醒与快捷跳转工具。通过端侧中文 OCR 读取直播间倒计时、结合单调时钟调度与防抢跳排班机制，帮助你同时跟进多个直播间的福袋开奖节奏，并在临近开奖时通过通知、顶部柔光横幅或自动跳转快速切回对应直播间。

> **使用边界与合规声明**
> - 本项目仅为**本地倒计时记录、提醒与直播间快捷入口**工具，**绝不自动点击任何福袋参与、点赞、评论或关注按钮**，所有互动与参与行为均由用户手动操作。
> - 核心识别、计时、队列存储与提醒逻辑全部在设备**本地离线完成**；仅在用户主动开启「失效直达主播主页」可选开关时，才会对已保存的抖音短链发送一次轻量 `HEAD` 请求（仅解析 `302 Location` 中的主播 `sec_user_id`）。

---

## 下载安装

无需自行编译，直接前往 **[GitHub Releases](https://github.com/qzwang07-debug/Tyche/releases/latest)** 下载最新签名安装包（支持 **Android 11+**）：

- **`Tyche-v*-arm64-v8a.apk`**（推荐）：体积更小，适用于绝大多数主流 64 位 Android 真机。
- **`Tyche-v*-universal.apk`**：全架构通用包，适用于 32 位旧设备或 PC Android 模拟器。

> 安装完成后，建议先在 App 内 **「设置 → 系统权限」** 开启所需权限；若首次开启无障碍被 Android 13+「受限制的设置」拦截，在系统应用详情页右上角选择「允许受限制的设置」即可。

---

## 核心特性

### 1. 免弹窗极速采集与智能去重
- **免录屏弹窗截屏**：基于 Android 11+ 官方 `AccessibilityService.takeScreenshot` 采集单帧，无需每次确认录屏权限（未开启无障碍时自动回退至 `MediaProjection`）。
- **两阶段本地 OCR 校验**：使用 Google ML Kit 中文文字识别，对超级福袋弹窗区域做精准 ROI 锁定，并通过多帧递减校验过滤误识别，支持自定义 OCR 识别框并随时恢复默认。
- **同场免分享 / 跨场自动更新 & 防串房保护**：同一场直播连续采集自动复用原链接并原地更新倒计时；跨场次自动等待抖音确认「链接已复制成功」后再读取剪贴板，严格校验时间戳与直播间名称，绝不把残留的旧剪贴板链接串绑到当前直播间。

### 2. 精准计时、防抢跳排班与双保险触发
- **抗系统延迟闹钟**：基于单调时钟（`elapsedRealtime`）计算开奖点，优先使用 `AlarmManager.setAlarmClock` 避开 Doze 与厂商后台对齐批处理；悬浮球开启时附带 200ms 进程内兜底触发器（互斥锁防重入）。
- **防抢跳策略（策略 B：排班接力）**：
  - 强制跳转进入直播间 A 后，自动保护至 **A 开奖后 + 6 秒**（留出系统开奖结算与弹窗时间）。
  - 若直播间 B 在保护期内到点且距 A 过近（A 保护结束后 B 剩余不足 4 秒，如 5 秒间隔），**仅发通知与顶部提醒横幅，绝不抢跳也不补跳**。
  - 若 B 剩余时间充足（≥ 4 秒），先发提醒横幅并将 B 置为接力等待，待 A 开奖结算完成后**自动接力跳转 B**（支持多场连续排班；手动提前进房会自动核销同场闹钟）。
- **迟到防乱跳守卫**：若系统延迟唤醒且已超过开奖时间 15 秒以上，不再打断当前页面切去已结束的场次。

### 3. 下播链接自动失效与主播主页直达
- **实时下播检测**：跳转进入抖音后的短窗口内自动检测「直播已结束 / 主播已下播」等下播页节点，命中后立即取消残留闹钟并将该条目切换为琥珀黄 **「已失效」** 状态与圆形刷新球（已失效再次点击跳过检测，零额外开销）。
- **可选「失效直达主播主页」与「每日定时失效」**：开启「失效直达主播主页」后后台静默缓存主播 `sec_user_id`，点击已失效房间的琥珀黄刷新球即可直接跳转主播个人主页查看最新开播状态；搭配可选的 **「每日定时失效」**（如默认凌晨 `02:00`，支持自定义任意小时与分钟，零后台唤醒耗电且不打断进行中倒计时），次日打开即可免检测一键直达主播主页。

### 4. 悬浮球与柔光液态玻璃 UI
- **120 FPS 悬浮球与放射状子球**：表盘外环动态指示秒数、中心显示剩余分钟/秒数，支持可配置的 1/3/5/10 秒/不隐藏贴边动画与上下/向内快捷手势；长按展开悬浮直播间队列。
- **AGSL 液态玻璃组件**：在 Android 13+ 上使用 `RuntimeShader` 渲染带真实折光高光的液态玻璃底栏、功能球（跳转 / 刷新 / 编辑 / 删除）与顶部柔光提醒横幅（低版本自动回退多层 Canvas 渲染），支持浅色 / 深色 / 跟随系统主题与直播间模糊搜索。
- **多品牌权限一键引导**：内置小米 HyperOS、华为/荣耀、OPPO/一加/真我、vivo/iQOO、魅族、三星等系统的自启动、后台弹出与省电策略快捷入口。
- **内置实景图文新手引导与帮助**：首次打开自动弹出 5 页交互式图文教程（含实时权限状态清单、悬浮球手势、超级福袋 OCR 识图、队列失效标黄与防抢跳排班说明），后续可随时在 **「设置」** 右上角 `?` 图标或底部「使用帮助」重新查看。

---

## 技术栈

- **语言与框架**：Kotlin 2.5.0、JetBrains Compose 1.13.0、Android Gradle Plugin 9.5.3
- **UI 与图形**：[Miuix](https://github.com/compose-miuix-ui/miuix) (`0.9.5-rc06`)、Android 13+ AGSL `RuntimeShader`、Per-Window Backdrop Blur
- **端侧 OCR**：Google ML Kit Chinese Text Recognition (`16.0.1`)
- **持久化与调度**：SQLite (WAL 模式)、`AlarmManager.setAlarmClock`、`AccessibilityService`、Quick Settings Tile

---

## 项目结构

```text
app/src/main/java/com/example/giftbag/
├── MainActivity.kt                  # 主页面框架、HorizontalPager 切换与搜索浮层
├── automation/
│   └── GiftAccessibilityService.kt  # 免弹窗单帧截屏、自动取链与下播页检测
├── capture/
│   ├── AccessibilityQuickCaptureRunner.kt  # 无障碍极速 OCR 采集主循环
│   ├── ScreenCaptureService.kt             # MediaProjection 回退采集服务
│   ├── FloatingTriggerService.kt           # 120 FPS 悬浮球、子浮球、悬浮队列与顶部柔光提醒横幅
│   ├── FloatingOrbLogic.kt                 # 悬浮球表盘状态与手势判定
│   ├── ClipboardBridgeActivity.kt          # 前台焦点剪贴板安全读取桥接
│   └── QuickCaptureTileService.kt          # 下拉快捷磁贴入口
├── ocr/                             # 倒计时解析、行合并、多帧递减稳定器与 ROI 预处理
├── data/                            # SQLite 数据库、设置存储、同名去重与模糊搜索匹配
├── scheduler/                       # 单调时钟闹钟调度、防抢跳排班接力与通知/强跳接收器
├── launcher/                        # 抖音跳转、302 主播主页解析与多 OEM 权限导航
└── ui/
    ├── components/                  # AGSL 液态玻璃球、柔光底栏与通用组件
    └── screens/                     # 监控页、搜索页、设置页、OCR 区域与手势配置页
```

---

## 本地构建与测试

### 环境要求
- **JDK**：17
- **Gradle**：9.x（项目使用 Android Gradle Plugin `9.5.3`）
- **Android SDK**：`compileSdk = 37.2`、`minSdk = 30`（Android 11+）、`targetSdk = 35`

### 构建与运行单元测试

```bash
# 运行全部 JVM 单元测试
gradle :app:testDebugUnitTest

# 构建 Debug APK
gradle :app:assembleDebug

# 构建 Release APK（按架构拆包 + 通用包；配置本地 keystore.properties 后自动签名）
gradle :app:assembleRelease -PenableAbiSplits=true

# 安装到已连接的 Android 设备
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

---

## 推荐权限配置

首次安装后，可在 App 内 **「设置 → 系统权限」** 按需开启：
- **通知权限**：用于开奖高优先级横幅、声音与振动提醒（部分国产系统需在通知通道中手动开启「悬浮通知」）。
- **悬浮窗权限**：用于显示悬浮球、悬浮直播间队列与顶部柔光提醒横幅。
- **无障碍服务**：用于免录屏弹窗快速识别倒计时、自动复制新直播间分享链接及检测直播已结束。
- **后台无限制 / 精确闹钟 / 自启动 / 后台弹出与链式启动**：确保到点准时唤醒并在开启「到点强制跳转」时正常拉起抖音。
