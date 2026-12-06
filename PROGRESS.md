# PROGRESS

## 第 1 轮：项目骨架与权限引导（2026-11-22）

### 完成内容
- Kotlin + Compose 工程（Gradle 9.8.1 / AGP 9.4.1 / Kotlin 2.4.x 内置于 AGP / Compose BOM 2026.09.00），包名 `com.pddhelper.autoswipe`，minSdk 26，targetSdk 35，release 开启 R8 + 资源压缩（已验证 assembleRelease 通过，正式签名留到第 6 轮）。
- 按交接书 1.3 建好模块目录：`app/ui`、`service/accessibility`、`service/foreground`、`engine/{gesture,scheduler,random}`、`guard`、`overlay`、`data`、`state`（除已实现的外，均为 `ModulePlaceholder.kt` 空壳）。
- 无障碍服务声明：说明文字、订阅 windowStateChanged/windowContentChanged、包名限定拼多多+本 App、canPerformGestures、canRetrieveWindowContent。
- 前台服务（specialUse + 用途说明）空壳；清单声明悬浮窗、通知、前台服务权限；**无网络权限**（aapt2 核实）。
- 主界面：状态卡 + 四项权限清单（无障碍/悬浮窗/通知/电池优化），每项"去开启"跳对应系统页；停留前台时每秒刷新 + 返回时立即刷新；Android 13+ "允许受限设置"四步图文引导（Compose 绘制的编号步骤卡，无截图）。
- 状态机（`state/`）：RunState / RunEvent / 纯函数 `StateMachine.reduce` / 进程内 `RunStateHub`（CAS 并发安全）。无障碍 `onServiceConnected`→空闲，`onUnbind/onDestroy`→异常。

### 主要文件
`app/build.gradle.kts`、`AndroidManifest.xml`、`res/xml/accessibility_service_config.xml`、`state/*.kt`、`service/accessibility/SwipeAccessibilityService.kt`、`app/ui/{MainActivity,MainScreen,MainViewModel,PermissionChecker,SettingsNavigator}.kt`、测试 `StateMachineTest`（12 项）、`PermissionCheckerTest`（3 项）。

### 验收结果
测试环境：仅 Android 模拟器（Pixel 类 arm64，Android 16 / API 36）。**无真机可用，真机项均需验证。**

| 项 | 结果 |
|---|---|
| 两台真机安装打开无崩溃 | 需真机验证（模拟器 API 36 安装、启动、logcat 无崩溃） |
| 四项权限按钮跳到正确页面，2 秒内刷新 | 需真机验证（刷新逻辑：每秒轮询；模拟器上用 adb 改设置后状态刷新正确；跳转 Intent 未在真机逐个点验） |
| Android 13+ 按引导成功开启无障碍 | 需真机验证（引导 UI 已实现并显示） |
| 系统设置关闭无障碍→立即显示"异常：无障碍已断开" | 通过（模拟器，adb 关闭后 2 秒内界面切换）；真机需复核 |
| 清单无网络权限 | 通过 |
| 状态机单元测试 | 通过（15/15，含 8 状态×15 事件全组合：表内合法、表外全部拒绝；可达性；手动暂停不被自动恢复） |

### 设计选择 / 需要说明的点
1. **初始状态为"异常：无障碍已断开"**，连接后才进入空闲（"未确认就不运行"）。首次安装时会显示异常+"请先开启无障碍"提示。
2. **compileSdk 为 37**（非 36）：最新 AndroidX 依赖要求；targetSdk 仍为 35。
3. 电池优化用 `ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`（列表页），避免申请 `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 权限。
4. 异常恢复只回"空闲"，不自动恢复运行。额外定义了 `OverlayPermissionLost/Restored`、`AutoPause/Resume`、`Rest*`、`LimitReached` 事件，仅供后续轮次使用。
5. 无障碍 XML 的包名过滤是静态的（拼多多包名不可运行时配置）；若适配其他 App 需改 XML。
6. DataStore 依赖已加入但未使用。

### 已知问题
- 通知权限被拒后会直接跳通知设置页（无"解释再申请"环节）。
- "查看"按钮对已开启项仍跳系统页，便于核对。
- 用 `uiautomator dump` 会干扰无障碍服务连接，模拟器验证需用截图。

### 给下一轮的提醒
- 先在真机逐项过上表"需真机验证"项，尤其 Android 13+ 受限设置流程与各品牌 ROM 的跳转页。
- 第 2 轮需要在 `SwipeAccessibilityService` 暴露手势分发入口（如 companion 实例或 Hub），并把手势取消回调接到状态机的 `AutoPause(GESTURE_CANCELLED)`。
- 构建：`./gradlew :app:testDebugUnitTest :app:assembleDebug`（需联网拉依赖；缓存不全时 `--offline` 会失败）。

## 第 2 轮：手势引擎（2026-11-22）

### 完成内容
- **随机分布**（`engine/random/RandomSource`）：均匀、均匀整数、截断正态、截断对数正态、伯努利；支持固定种子。对数正态由"最短/平均/最长"反推参数：固定 σ=0.6，对数域数值积分（辛普森）+ 二分，使**截断后**均值等于设定平均值；超界样本重抽（不硬截断），重抽 1000 次仍失败退化为均匀（保证不越界）。反推结果按参数缓存。
- **手势参数与校验**（`GestureParams`/`GestureParamsValidator`）：1.5 全部位置/弯曲/时长参数（百分比）+ 左右手 + 5% 边缘留白；校验最小≤最大、范围在安全区内、起点在终点下方、最大可能距离达到下限（"过短组合直接拒绝"），错误带字段名。停留/概率/会话类参数属第 3、5 轮，未做。
- **手势生成**（`GestureGenerator`）：起点 X 截断正态（右手中心 55%，左手镜像）、起点 Y 先限制到"能保证距离下限"的子区间再抽终点 Y、横向偏移、二次贝塞尔（控制点偏向手势一侧：右手向右凸、左手向左凸）、时长（截断正态，与距离弱相关 + 独立随机）。路径 3～5 段，时间均分后经 smoothstep 映射到曲线参数 → 短-长-长-短，近似加速/匀速/减速。所有点钳制在安全区内。
- **安全区与禁区**：`ScreenArea`（显示器坐标系，left/top 可非 0，支持分屏/横屏）、`PixelRect`、`ExclusionZoneProvider`（第 5 轮悬浮窗实现）；路径与禁区相交则整体重抽，60 次仍避不开返回 null（调用方应暂停）。
- **手势分发**（`service/accessibility/GestureDispatcher`）：同一时刻只允许一个手势（原子标志，忙则返回 BUSY）；一次滑动由多段续接描边组成，**系统要求续接描边放在后续手势里**，故在上一段 onCompleted 里再分发下一段；分发过程 NonCancellable，避免描边悬在"按下"状态；onCancelled → 计入 `GestureStats` 并发 `AutoPause(GESTURE_CANCELLED)`（状态机仅在运行中接受）。服务暴露 `SwipeAccessibilityService.instance`。
- **可用区域**（`ScreenAreaResolver`）：活动应用窗口边界 ∩（显示器 − 状态栏/导航栏/挖孔）；取不到返回 null。
- **手势测试页**（`GestureTestActivity` + `TraceCanvasView`）：主界面新增入口；全屏画布绘制**实际收到**的触摸轨迹（绿点起点、红圈终点、取消的轨迹为红线）+ 起点散点 + 散点统计；按钮：执行一次、连续 50 次、停止、清空、"5 秒后在前台应用执行"（用于真机拼多多验证）；参数面板（左右手、双端滑块）实时调节并显示校验错误。

### 改动的前几轮文件（及原因）
- `SwipeAccessibilityService`：增加 `instance` 与 `gestureDispatcher`（第 1 轮提醒中已预告）。
- `accessibility_service_config.xml`：新增 `flagRetrieveInteractiveWindows`，仅用于读取活动窗口边界（分屏坐标换算），不读窗口内容。
- `MainScreen`/`MainActivity`/`AndroidManifest`：加测试页入口与 Activity 声明。
- 删除 `engine/gesture`、`engine/random` 的占位文件。

### 主要新增文件
`engine/random/RandomSource.kt`、`engine/gesture/{Geometry,GestureParams,SwipePlan,GestureGenerator,GestureStats,ScatterStats}.kt`、`service/accessibility/{GestureDispatcher,ScreenAreaResolver}.kt`、`app/ui/{GestureTestActivity,GestureTestScreen,GestureTestViewModel,TraceCanvasView}.kt`；测试 `engine/RandomSourceTest`（8 项）、`engine/GestureGeneratorTest`（13 项）。

### 验收结果
单元测试合计 36/36 通过（本轮 21 项）；`assembleDebug`、`assembleRelease`（R8）均通过。

测试环境：仅 Android 模拟器（asterlink-api36，Android 16 / API 36，1080×2400，竖屏）。**无真机，真机项均需验证。**

| 项 | 结果 |
|---|---|
| 单测：10000 次手势参数全在设定范围、安全区内，距离达下限 | 通过（4 种区域：全屏/扣系统栏/分屏偏移/横屏；另有左手、极端参数各 5000～10000 次） |
| 单测：对数正态 10000 次均值误差 ≤10%、不越界 | 通过（默认 3/9/45 及另外 5 组参数；边界处无扎堆） |
| 测试页"执行一次"出现曲线，方向与左右手一致 | 通过（模拟器截图：右手曲线向右凸；左手由单测断言控制点方向，UI 切换左手未截图） |
| "连续 50 次"起点呈团状、无明显重复 | 通过（模拟器：n=52，起点均值 X53%/Y73%，σ 6.3%/3.7%，不同位置 48/52；肉眼为团状） |
| 真机拼多多视频页手动触发一次并成功切到下一个视频 | 需真机验证（用测试页"5 秒后在前台应用执行"） |
| 手势执行中手指按住 → 收到"取消"并记录 | 需真机验证（取消处理与计数已实现；模拟器上用 `adb input swipe` 因时序未能稳定打断手势，未取得证据） |
| 横屏、分屏坐标换算正确不越界 | 部分通过：单测覆盖分屏偏移与横屏区域；`ScreenAreaResolver` 的真实窗口边界需真机/模拟器分屏验证 |

### 已知问题
- 测试页顶部"‹ 返回"栏在模拟器上不可见（系统返回键可用），待查（疑与 edge-to-edge 下主题/内容色有关）。
- 测试页参数只存内存，不持久化（方案管理属第 5 轮）。
- `GestureDispatcher` 的多段续接在每段之间有一次回调往返延迟，速度曲线在真机上的平滑度需用肉眼/日志确认；若段间出现明显顿挫，可减少段数。
- API 26–29 无可靠 insets 接口，只依赖 5% 边缘留白。
- 未实现禁区的真实提供者（悬浮窗是第 5 轮），只有接口与单测。

### 给下一轮的提醒
- 调度器调用 `SwipeAccessibilityService.instance?.gestureDispatcher.dispatch(plan)`；`null` 实例、`ScreenAreaResolver` 返回 null、`generate` 返回 null、结果 BUSY/REJECTED 都应当"暂停/不滑"。
- 取消回调已经发 `AutoPause(GESTURE_CANCELLED)`；第 3 轮要决定其恢复时机（交接书 2.4：8～15 s 后恢复，属第 4 轮守卫）。
- `RandomSource` 对数正态已内置参数缓存，停留抽样可直接用 `truncatedLogNormal(min, mean, max)`。
- 短滑补滑（第 3 轮）需要一个"较小 minDistance / 终点 Y"的参数副本，现有 `GestureParams` 可直接复用。

## 第 3 轮：调度器与随机节奏（2026-11-22）

### 完成内容
- **调度器**（`engine/scheduler/Scheduler`）：协程循环 "停留 → 滑动 → 停留"，受状态机控制——仅"运行中"动作，暂停挂起（暂停期间不计时、恢复后接着睡剩余部分），停止/空闲/异常时退出；状态变更全部经 `dispatch(RunEvent)`（`RestStarted/RestFinished/LimitReached/AutoPause`）。完全不依赖 Android，通过 `MonotonicClock`、`SwipeActuator` 注入，可用虚拟时间测试。
- **停留抽样**（`DwellSampler`）：截断对数正态（复用第 2 轮 `RandomSource`）；最近 3 个差值都 < 0.5 s（即连续 4 个停留彼此过近）时，下一次强制重抽到与上次相差 ≥ 0.5 s（重抽上限 100 次，范围窄于 0.5 s 时接受）。
- **三种偶发行为**：回看（下滑 → 1.5～4 s 停留 → 上滑）、长停留（停留 30～90 s）、短滑补滑（短于翻页阈值的滑动被弹回 → 0.5～1.5 s → 正常上滑）。**单次抽样 + 累计阈值**，固定顺序 回看→长停留→短滑，因此同一轮至多一种，且各自频率恰等于设定概率（顺序判断会让后者略偏低）。回看/补滑的短等待不会被会话/总上限打断，避免停在"半个动作"里。
- **计时**：剩余时间一律用单调时钟（Android 用 `SystemClock.elapsedRealtime`）重算，delay 只负责睡。会话时长只计"运行中"，总运行上限计"运行 + 休息"，暂停时间两者都不计（暂停时把截止时间顺延）。会话/休息时长每次重新随机；会话到点必进入休息，休息结束开新会话，总上限到点发 `LimitReached` → 已停止。
- **调试模式固定种子**：`SchedulerParams.debugSeed`；主界面有开关。
- **参数与校验**（`SchedulerParams`/`SchedulerParamsValidator`）：交接书 1.5 的停留/概率/会话/休息/总上限，校验"最短≤平均≤最长""概率总和 ≤ 20%"等；另含短滑距离（默认 8～13% 屏高，上限 19%）。
- **滑动方案**（`SwipePlanner`）：NEXT 复用第 2 轮生成器；BACK = 生成上滑后 `SwipePlan.reversed()`；SHORT = 收窄起点 Y、限定终点 Y 的参数副本（横向偏移缩到 30%）。横屏、参数非法、生成失败均返回 null。
- **真实执行器/控制器**：`AccessibilitySwipeActuator`（取服务实例 → `ScreenAreaResolver` → 方案 → `GestureDispatcher`，任一环失败返回 null）；`SchedulerController`（进程级单例，生命周期独立于 Activity）。
- **主界面临时控制**：开始/暂停/继续/停止按钮、状态文字、统计行（上滑/回看/长停留/补滑/会话/休息/最近停留）、"测试模式（会话 2 分钟、休息 1 分钟）"与"固定种子"开关。每次动作写 logcat（tag `PddScheduler`：停留毫秒数、行为、手势结果），用于对照停留分布。

### 改动的前几轮文件（及原因）
- `state/RunState.kt`：`AutoPauseReason` 新增 `GESTURE_UNAVAILABLE`。调度器遇到"没法发手势"（无服务/取不到区域/生成失败/BUSY/REJECTED）要暂停，原有原因都不贴切。状态机本身未改，12+3 项原测试仍通过。
- `engine/gesture/SwipePlan.kt`：新增 `reversed()`（回看下滑用）。
- `MainScreen/MainActivity/MainViewModel`：加临时运行控制。
- 删除 `engine/scheduler/ModulePlaceholder.kt`。

### 主要新增文件
`engine/scheduler/{Scheduler,SchedulerParams,DwellSampler,SwipePlanner}.kt`、`service/accessibility/AccessibilitySwipeActuator.kt`、`service/foreground/SchedulerController.kt`；测试 `scheduler/SchedulerTest`（12 项，虚拟时间）、`scheduler/SchedulerPartsTest`（14 项）。

### 验收结果
单元测试合计 62/62 通过（本轮新增 26）；`assembleDebug`、`assembleRelease`（R8）通过。
测试环境：**本轮没有可用的真机或模拟器**（`adb devices` 为空），所有真机项均未验证。

| 项 | 结果 |
|---|---|
| 单测：固定种子 1000 轮，偶发行为频率误差 ≤ ±1.5 个百分点，同一轮不出现两种 | 通过（seed=42；另有 20 万次抽样，误差 ≤ 0.15 点；检查动作序列中 BACK/SHORT 后必紧跟 NEXT） |
| 单测：会话到时必休息、休息后恢复、总上限到时已停止 | 通过（虚拟时间：2 分钟会话/1 分钟休息/10 分钟上限，转移时刻精确；随机时长始终落在设定范围；休息期间零手势） |
| 单测：暂停不计入总上限；停止后不再发手势；异常/空闲时退出；取消/不可用手势 → 自动暂停 | 通过 |
| 真机拼多多视频页连续 15 分钟，每次都成功切换，停留分布与设置相符 | 需真机验证（看 logcat `PddScheduler` 的 dwell 值；"最近停留"也显示在主界面） |
| 实际观察到至少一次回看、一次补滑，补滑后视频正常切换 | 需真机验证（可开"固定种子"复现；或临时调大概率） |
| 会话时长临时设为 2 分钟，能看到自动休息并按时恢复 | 需真机验证（主界面"测试模式"开关：会话 2 分钟、休息 1 分钟；逻辑已被虚拟时间单测覆盖） |
| 点击停止后 1 秒内不再有任何手势发出 | 逻辑通过（停止事件即刻唤醒，发手势前再确认"运行中"，协程取消；单测断言停止时刻之后无调用）；在途手势最多再走完当前一段（<1 s），需真机复核 |

### 设计选择 / 需要说明的点
1. **偶发行为用单次抽样 + 累计阈值**，而非三次独立伯努利，理由见上（频率更准，仍保持固定判断顺序、互斥）。
2. **会话/总上限的口径**：会话只计运行中；总上限计运行+休息；暂停都不计。交接书未明确，如需"总上限按墙上时间"请告知。
3. **休息中手动暂停再继续**：状态机规定继续回"运行中"，因此休息被提前结束并开新会话。
4. **手势被取消/不可用后无人自动恢复**：取消的自动恢复（8～15 s）属第 4 轮守卫；当前只能手动暂停→继续，或停止再开始。"不确定就暂停"优先。
5. **开始后 5 秒延迟**（`SchedulerController.START_DELAY_MS`）：给用户切到拼多多的时间；第 4 轮前台检测上线后应删除。当前**没有前台检测，开始后会在任何前台应用里滑**。
6. 短滑距离 8～13% 屏高是按交接书"阈值约 15%～20%"留余量的估计值；快速短滑可能因速度仍触发翻页，须真机标定并调整 `shortSwipeDistance`（滑动时长也可能需要拉长）。
7. 调度参数目前只在内存（默认值 + 两个调试开关），持久化与设置页属第 5 轮。

### 已知问题
- 前台应用/页面未检测（第 4 轮）；GESTURE_CANCELLED 暂停无自动恢复（见上）。
- 调试日志目前仅写 logcat，导出文件/7 天保留属第 5/6 轮。
- 前几轮遗留问题（测试页返回栏不可见等）未处理。
- 后台保活未做：目前靠无障碍服务进程存活；息屏/被杀行为第 6 轮处理。

### 给下一轮的提醒
- 第 4 轮守卫：直接发 `AutoPause(reason)` / `AutoResume`；调度器已能处理暂停与恢复（暂停期间计时冻结）。接入后删掉 `START_DELAY_MS`，并给 `GESTURE_CANCELLED` 加 8～15 s 自动恢复。
- `SwipePlanner` 已留 `ExclusionZoneProvider` 参数，第 5 轮悬浮窗接入时在 `SchedulerController.start` 里传入即可。
- 真机首测顺序建议：测试页"5 秒后在前台执行"→ 主界面"开始"跑 15 分钟（看 logcat tag `PddScheduler`）→ 标定短滑阈值 → 测试模式验证休息。

## 第 4 轮：前台检测与安全守卫（2026-11-22）

### 完成内容
- **守卫模块 `guard/`**（纯逻辑 + 可注入环境，可虚拟时间测试）：
  - `GuardEvaluator`：快照 → 裁决，优先级 灭屏/锁屏 > 离开拼多多 > 横屏 > 页面类型；任何"取不到"都当不确定 → 暂停。
  - `GuardController`：每 0.8 s 采样；运行中条件不满足 → `AutoPause(原因)`；自动暂停中条件**连续 2 次**满足且介入暂停期已过 → `AutoResume`（≈1.6 s，满足"3 秒内恢复"）。手动暂停/休息中不采样、不干预（状态机也拒绝对它们的自动事件）。`GESTURE_UNAVAILABLE` 暂停不自动恢复（那是"不确定"，交给用户）。
  - **发前最终确认** `preSwipeCheck()`：每次手势（含回看/补滑的每一下）发出前重新采样，不通过立即暂停并不滑。
  - **用户介入**（2.4 三种手段）：① 触摸交互开始事件；② 拼多多内非自己手势引起的滚动事件；③ 自己手势被取消（`GESTURE_CANCELLED`）。统一暂停 8～15 s（`interventionHoldS`，可配置），期间再次介入会顺延。`InterventionFilter` 过滤自己手势期间/刚结束后的事件（触摸 0.6 s、滚动 2 s）。
- **页面识别 `PageClassifier`**：特征打分 + 否决类别，规则全在 `PageRules` 数据里（不写控件 ID）。否决类别按序：支付、弹窗（类名含 Dialog/Popup/BottomSheet 或关键词）、搜索（输入框+“搜索”）、商品、直播；否则 全屏竖向可滚动容器 +2、右侧竖排点赞/评论/分享按钮组 +3、有输入框 −3，≥3 才算视频页，否则"未识别"→暂停。
- **暂停原因入状态**：`AutoPauseReason` 新增 `LIVE_ROOM/PRODUCT_PAGE/SEARCH_PAGE/PAYMENT_PAGE/DIALOG`（`NOT_VIDEO_PAGE` 作"未识别页面"）。页面类暂停会**震动提醒**（`VibrateAlert`，新增普通权限 `VIBRATE`；悬浮窗变色属第 5 轮）。**不点击任何控件**，只读节点做本地匹配，文字不记录不上传。
- **Android 环境采样 `AccessibilityGuardEnvironment`**：亮屏（`isInteractive`）、锁屏（`isKeyguardLocked`）、横屏、前台包名双重确认（最近窗口状态事件包名 与 活动窗口根节点包名一致才确认，不一致按"离开"）、页面节点树（深度 ≤14、节点 ≤600、仅可见节点、用完回收）。
- **事件订阅收窄**：`windowStateChanged | viewScrolled | touchInteractionStart`，包名仍限拼多多+本 App；去掉了 `windowContentChanged`（页面识别改为低频主动采样）。
- 删除第 3 轮临时的 5 秒开始延迟；点"开始"后若不在拼多多，立即自动暂停"已离开拼多多"，切到拼多多视频页后自动开始。

### 改动的前几轮文件（及原因）
- `engine/scheduler/Scheduler.kt`：手势返回 null/BUSY/REJECTED 时，**仅当状态仍是"运行中"才发 `GESTURE_UNAVAILABLE`**。否则守卫发前确认刚发的具体原因会被覆盖，失去自动恢复。原 12+14 项调度器测试不变且通过。
- `state/RunState.kt`：只新增枚举值，状态机/转移表未改。
- `GestureDispatcher`：记录 `lastFinishedAtMs`（过滤自身事件）。`AccessibilitySwipeActuator`：新增发前闸门参数。`SwipeAccessibilityService`、`SchedulerController`、`accessibility_service_config.xml`、`AndroidManifest.xml`：接线。删除 `guard/ModulePlaceholder.kt`。

### 主要新增文件
`guard/{PageClassifier,GuardEvaluator,GuardController}.kt`、`service/accessibility/{AccessibilityGuardEnvironment,VibrateAlert}.kt`；测试 `guard/PageClassifierTest`（14 项）、`guard/GuardTest`（18 项）。

### 验收结果
单元测试合计 94/94 通过（本轮新增 32）；`assembleDebug`、`assembleRelease`（R8）通过；清单仍无网络权限（仅新增 VIBRATE）。
测试环境：**本轮没有真机，也没有运行模拟器**，所有涉及真实拼多多/系统行为的项均未验证。

| 项 | 结果 |
|---|---|
| Home 回桌面 → 不再滑、"自动暂停：已离开拼多多"、回视频页 3 秒内恢复 | 逻辑通过（虚拟时间单测：离开后下个采样即暂停；恢复 ≤2.4 s）；**需真机验证**（尤其包名过滤下 `rootInActiveWindow` 在桌面的返回值） |
| 切到微信/桌面/本 App 各 5 次均不滑 | 逻辑通过（单测含 5 种前台 + 发前最终确认）；需真机验证 |
| 商品详情/直播间/搜索页自动暂停，返回视频流后恢复 | 逻辑通过（合成节点树）；**需真机验证并标定 `PageRules`**（真实节点特征未采集） |
| 弹窗自动暂停+提醒，不点任何按钮 | 暂停/震动逻辑通过；代码中无任何 `performAction` 调用；需真机验证 |
| 手指手动上滑 → 暂停约 10 s 后恢复 | 逻辑通过（20 个种子，恢复在 8～17 s）；**需真机验证**触摸/滚动事件在包名过滤下能否送达 |
| 手动暂停后切出再切回仍保持手动暂停 | 通过（单测 + 状态机拒绝） |
| 灭屏后不再发手势；亮屏解锁回视频页后恢复 | 逻辑通过；需真机验证 |
| 30 分钟 CPU 均值 < 3% | 未测（需真机+性能分析器）；设计：0.8 s 采样，仅运行/自动暂停时采样，节点树限深限量 |

### 设计选择 / 需要说明的点
1. **"离开 App"靠主动采样而非事件**：包名过滤只订阅拼多多+本 App，切到桌面/微信不产生事件，所以用根节点包名判断；取不到根节点即视为离开（不确定就暂停）。
2. **前台双重确认的口径**：事件包名（最近一次）与根节点包名必须一致，否则按不确定暂停；从本 App 切回拼多多时会晚一个事件才确认。
3. **页面规则默认值是猜测**：真实拼多多节点特征需用真机导出标定（任务 2 要求），目前只有关键词与结构特征的占位值；若误判为"未识别"，会一直暂停——安全但不可用，需标定。
4. **弹窗**：若弹窗是独立窗口并成为活动窗口，其根节点没有视频特征 → "未识别"暂停（也安全）；仅类名/关键词命中时显示为"出现弹窗"。未遍历其他窗口。
5. 页面类暂停才震动；离开/灭屏不震动（用户自己造成的）。
6. 守卫配置（包名、介入时长、规则）为内存默认值，持久化/设置页属第 5 轮。拼多多包名在无障碍 XML 里仍是静态的。

### 已知问题
- `TYPE_TOUCH_INTERACTION_START` 事件无包名，在设置了包名过滤时是否送达因系统而异；若收不到，用户触摸只能靠"拼多多内滚动事件"和"手势被取消"兜底（交接书风险表已预告）。
- 用户上滑后若拼多多恰好在 2 s 内回传滚动事件，会被当成自己手势的余波而漏判（取舍：宁可少误判自己）。
- 前几轮遗留（测试页返回栏、短滑阈值标定等）未处理。

### 给下一轮的提醒
- **真机第一件事：导出拼多多视频页/直播/商品/搜索/弹窗的节点树，标定 `PageRules`**（`guard/PageClassifier.kt`），并确认桌面/微信时 `rootInActiveWindow` 的行为，再过上表"需真机验证"项。
- 第 5 轮：悬浮窗接入 `ExclusionZoneProvider`；颜色/文案读 `RunState`（`AutoPaused.reason` 已含具体原因）；`SchedulerController.guardConfig`/`PageRules` 接设置与 DataStore；把页面类暂停的悬浮窗变色与现有震动合并。
- 第 6 轮保活：守卫循环跑在 `SchedulerController` 的进程级协程里，前台服务接管后应由它持有。

## 第 5 轮：悬浮窗、通知与配置管理（2026-11-22）

### 完成内容
- **悬浮球与面板**（`overlay/OverlayController`，纯 View）：可拖动、松手吸附左右边缘、位置按（边, 纵向比例）存入 DataStore（重启进程后位置不变，模拟器已验证）；点击展开面板（状态、已滑次数、运行时长、下次滑动倒计时、方案名、开始/暂停(继续)/停止），8 秒自动收起；颜色：绿运行/黄自动暂停/灰手动暂停/蓝休息/红异常（空闲、已停止为浅灰蓝）。窗口 `NOT_FOCUSABLE|NOT_TOUCH_MODAL`，窗口只有球/面板大小，不拦截其余区域触摸。
- **手势禁区**：悬浮窗占用矩形实时写入 `OverlayZones`（外加 24px 余量），`SchedulerController` 把它传给 `SwipePlanner`；手势测试页也用它。避不开时按第 2 轮约定返回 null → 暂停。
- **保持亮屏 / 隐藏**：运行期间窗口带 `FLAG_KEEP_SCREEN_ON`（无需唤醒锁权限）；"运行时隐藏悬浮球"只把 View 设为 GONE，窗口保留，亮屏仍有效。关闭悬浮窗时，主界面与通知都提示"屏幕可能熄灭"。
- **前台服务与通知**（`RunForegroundService`，specialUse）：常驻通知显示状态、方案、已上滑次数，按钮 暂停/继续、停止；服务持有悬浮窗；悬浮球开启或运行进行中才存活。悬浮窗权限被收回 → 发 `OverlayPermissionLost`（异常），恢复 → `OverlayPermissionRestored`。到定时/总上限自动停止时发一条普通通知。
- **三处同步**：主界面、悬浮窗、通知都只订阅 `RunStateHub.state`/统计 StateFlow，只发意图事件，更新为一次 StateFlow 发射内（毫秒级）。
- **配置方案**（`data/`）：内置「快速」「佛系」「沉浸」三套只读（「佛系」= 交接书 1.5 默认值，为默认方案）；复制、重命名、删除、设为默认；纯逻辑 `ProfileOps` + `ProfileValidator`（字段级错误）+ `ProfileCodec`（文本序列化，损坏字段回落默认）。`AppData`（DataStore）保存方案与设置，`PddApp` 在进程启动时加载。
- **运行中切换方案**：`SchedulerController` 订阅方案变化 → `SwipePlanner.update` + `Scheduler.updateParams`，下一次滑动/下一轮抽样起生效；日志（tag `PddScheduler`）每行带 `[方案名]`，切换时打印 `profile switched`。会话/休息/总上限的截止时间不重算。
- **设置页**（`SettingsActivity`/`SettingsScreen`，Compose）：1.5 全部参数，用双端滑块/滑块 + 当前数值 + 简短说明；字段级错误实时标红，保存时列出所有错误并拒绝保存；内置模板只读。
- **定时停止**（`StopSchedule`）：不定时 / 运行 X 分钟 / 到某时间点（已过则指次日）；开始时换算时长，之后每秒按单调时钟检查，到点停止并通知。

### 改动的前几轮文件（及原因）
- `Scheduler`：`params` 改为可更新（`updateParams`）、新增 `nextSwipeAtMs` 流（倒计时用）；`DwellSampler.p` 改为可变；`SwipePlanner` 增加 `update`。原有调度器测试全部不变且通过。
- `SchedulerController`：`start` 增加停止原因/定时/方案切换/禁区；新增 `startWithActiveProfile`；调试开关（测试模式/固定种子）从 ViewModel 移到控制器，使悬浮窗开始按钮行为一致。
- `RunForegroundService`（原空壳）重写；`MainViewModel/MainScreen/MainActivity` 接入方案、悬浮球选项、定时；`GestureTestViewModel` 接入禁区；清单加 `PddApp` 与 `SettingsActivity`。删除 `overlay`/`data` 占位文件。

### 主要新增文件
`data/{ParamProfile,StopSchedule,AppData}.kt`、`overlay/{OverlayController,OverlayLogic}.kt`、`service/foreground/NotificationModel.kt`、`app/ui/{SettingsActivity,SettingsScreen,SettingsViewModel,RunOptionsCard}.kt`、`PddApp.kt`、`res/drawable/ic_notification.xml`；测试 `data/ProfileTest`(12)、`data/StopScheduleTest`(4)、`overlay/OverlayLogicTest`(6)、`service/NotificationModelTest`(4)、`SchedulerTest` +1。

### 验收结果
单元测试 121/121 通过（本轮新增 27）；`assembleDebug`、`assembleRelease`（R8）通过；清单无网络权限。
测试环境：**无真机**；仅 Android 模拟器 asterlink-api36（Android 16 / API 36，1080×2400）上做了冒烟：安装、授权、无障碍连接、悬浮球显示、展开面板、拖动吸附到左边缘并记忆、面板点"开始"后球变黄/面板与主界面同步显示"自动暂停：已离开拼多多"、常驻通知含 2 个按钮、强杀进程重启后位置保持、无崩溃。

| 项 | 结果 |
|---|---|
| 悬浮球拖到任意位置、吸附边缘；重启后位置不变 | 通过（模拟器） |
| 五种状态颜色切换正确 | 逻辑通过（单测）；模拟器目视确认 黄/红/浅灰蓝；绿/灰/蓝需真机 |
| 悬浮球任意位置，100 次路径不经过 | 通过（单测：全屏 42 个位置 × 左右手 × 100 次，无一穿过；测试页同样接入） |
| 悬浮窗存在时手动操作拼多多不被拦截 | 需真机验证（设计：窗口仅球/面板大小、不抢焦点） |
| 悬浮窗/通知栏/主界面任一处暂停，其余 1 秒内同步 | 通过（同一状态源；模拟器悬浮窗与主界面同步已见）；通知栏按钮需真机点验 |
| 非法参数无法保存并提示具体项 | 通过（单测 + 设置页逻辑）；设置页界面未做模拟器截图 |
| 运行中切换方案下一次滑动按新参数 | 通过（单测 `updateParams`）；真机看日志 `profile switched` 确认 |
| 定时 5 分钟到点自动停止并发通知 | 逻辑通过（`StopSchedule` 单测）；到点通知需真机/模拟器实跑 |
| 运行期间屏幕不熄灭；关闭悬浮窗有提示 | 提示已实现（主界面+通知）；亮屏标志需真机长时验证 |

### 设计选择 / 需要说明的点
1. 「佛系」模板 = 交接书 1.5 默认值；快速/沉浸为估计值，按使用感受调整。
2. 定时"运行 X 分钟"按墙上经过时间计（含暂停），与方案里"总运行上限"（不含暂停）独立，先到者生效；定时只能在未运行时修改。
3. "本次运行时长"为开始后经过的时间（含暂停）。
4. 重启手机后悬浮球不会自动出现，需打开一次 App（后台启动前台服务受系统限制）。
5. 悬浮窗权限未授予时，"显示悬浮球"开关会引导去授权；服务运行中权限被收回才进入"异常"。
6. 展开面板时会成为手势禁区的一部分（8 秒自动收起），避不开则暂停。
7. `AppData.init` 在 `Application.onCreate` 同步读一次 DataStore（小文件），保证初值即真实数据。

### 已知问题
- 通知"自动停止"提醒依赖通知权限；未授权时静默。
- 设置页、通知栏按钮、定时到点未在真机验证；前几轮遗留（测试页返回栏、短滑阈值标定、PageRules 真机标定）仍未处理。
- 方案切换不重算已定的会话/休息/总上限截止时间。

### 给下一轮的提醒
- 第 6 轮保活：服务已是前台服务并持有悬浮窗/通知，可在此基础上做厂商引导、断开提醒；`StopCause` 可复用于统计页。
- 真机首测建议：权限→悬浮球拖动→测试页 100 次→主界面开始→通知栏暂停/继续→切换方案看日志→定时 5 分钟。

## 第 6 轮：兼容、保活、统计与发布（2026-11-22）

### 完成内容
1. **厂商保活引导**（`compat/`）：`VendorDetector` 按 `MANUFACTURER/BRAND` 识别 小米/红米/POCO、华为/荣耀、OPPO/一加/realme、vivo/iQOO、三星，其他归通用；`VendorGuides` 引导表（自启动 / 电池 / 最近任务锁定，每步带文字路径 + 直达组件候选）；`VendorNavigator` 依次尝试候选，失败退回 电池优化列表 / 应用详情页，绝不抛异常。界面 `KeepAliveActivity`（可手动改选品牌）。
2. **断线检测与提醒**（`monitor/`）：运行开始 `RunGuardian.arm`（持久化标记 + 每 15 s 的 `setAndAllowWhileIdle` 闹钟，进程被杀后闹钟仍在）；无障碍 `onUnbind/onDestroy` 运行期间**立即**发高优先级通知（点击直达无障碍设置）；闹钟接收器 `WatchdogReceiver` 用纯逻辑 `WatchdogLogic` 判定（无障碍被关 / 运行被中断）；服务重连 → 状态机 `Error→Idle`（原有），并通知“已重连，**不会自动继续**”。正常停止即解除守护；不申请精确闹钟权限。
3. **统计页**（`stats/` + `StatsActivity`）：每次运行一条记录（起止时间、上滑/回看/长停留/补滑、节奏会话、休息、手动暂停、自动暂停次数与**原因分布**、手势取消、结束原因）。每 30 s 落盘，进程被杀留下的“进行中”记录下次启动转为“被系统终止”。文本文件 `sessions.txt`，临时文件+改名写入，最多 200 条。
4. **调试日志**（`data/DebugLog`、`LogExporter`）：开关（持久化）、按天分文件、保留 7 天（启动与每次开始时清理）、单线程异步写、导出到“下载”（Android 10+ MediaStore 无需权限；8/9 导出到应用专属目录并提示路径）。记录每次滑动的起终点（%）、时长、停留；每次运行 `[RUN 开始时间] START … END`，END 行计数与统计页同源。
5. **异常路径**：进程被杀（统计补记 + 通知，见 2/3）；权限中途收回（悬浮窗沿用第 5 轮，无障碍见 2）；低内存（`onTrimMemory` 记日志，本应用无大缓存，无可释放物）；**深色模式**（`AppTheme` + `values-night`，用 `Surface` 铺底色）；**字体放大**（悬浮窗字号按最多 1.3 倍计、按钮高度自适应；模拟器 1.8 倍字体下主界面与悬浮窗均可读）；分辨率/刷新率：手势用区域百分比与毫秒时长，与刷新率无关，未改动；targetSdk 35 边到边：新页面与主页加了 `navigationBarsPadding`。
6. **首次启动说明与风险提示**（`data/Disclaimer`、`DisclaimerScreen`）：未确认只能看到确认页（需勾选，无跳过出口）；`StartGate` 在所有开始入口（主界面/悬浮窗/通知）统一拦截；主界面可随时回看。
7. **发布**：版本规范（`1.0.0`，`versionCode=主*10000+次*100+补丁`）；`signingConfigs.release` 从环境变量/`keystore.properties` 读取（不进仓库），v2+v3 签名；R8 开启，keep 规则只保留枚举成员与行号；`dependenciesInfo` 不嵌入；CI 增加可选签名（仓库 Secrets）、签名校验与 APK 上传。已在本地生成发布密钥库（**仅在本机 `~/.pdd-autoswipe-signing/`，请自行备份**），`apksigner verify` 通过。
8. **README**：安装、权限、常见问题（无障碍被关/开不了无障碍/滑动不生效）、构建与签名。

### 改动的前几轮文件（及原因）
- `SchedulerController`：接入统计/守护/日志/开始闸门（`startWithActiveProfile` 开头）；`AccessibilitySwipeActuator` 增加 `planLog` 参数；`SwipeAccessibilityService` 增加 3 行守护回调；`PddApp` 初始化日志/统计、记录 `instance`、`onTrimMemory`；`AppSettings`/`AppData` 增加 2 个字段；`MainActivity/MainScreen/MainViewModel` 增加入口与确认页；`OverlayController` 字号/按钮高度；三个 Activity 改用 `AppTheme`；清单加 2 个 Activity 与接收器。状态机、调度器、守卫、手势引擎**未改**。

### 验收结果
单元测试 **153/153 通过**（本轮新增 32：厂商 6、看门狗 7、统计 10、日志 5、首启闸门 4）；`assembleDebug`、`assembleRelease`（R8 + 签名）、`lintRelease` 通过；清单仍无网络权限。
测试环境：**无真机**；Android 模拟器 asterlink-api36（Android 16 / API 36，1080×2400）上用**签名的 R8 release 包**做了冒烟。

| 项 | 结果 |
|---|---|
| 三台不同品牌手机各连续 2 小时（含小米/红米、OPPO/vivo/华为之一、一台 Android 14+） | **需真机验证**（未做） |
| 2 小时内存曲线平稳、耗电无异常 | **需真机验证**（设计上无新增常驻对象；未测） |
| 手动清理后台后无障碍被关，30 秒内提醒 | 部分通过：模拟器关闭无障碍 → 立即出现“无障碍服务已断开”通知，重开 → “已重新连接”且回到空闲不自动运行；**进程被杀后由闹钟提醒的路径逻辑单测通过，但需真机验证**（各厂商清理/强停会不会连闹钟一起清掉未知） |
| 统计页与调试日志一致（抽查 3 个会话） | 部分通过：模拟器上 1 个会话对照（日志 END 行与统计同源）；真机多会话抽查待做 |
| 日志导出文件可在电脑上打开阅读 | 通过（模拟器 `adb` 取出为 UTF-8 文本，含头部与 START/END）；API 26–28 路径未测 |
| 正式签名 APK 全新设备 5 分钟内完成到首次成功运行 | 部分通过：签名校验通过、全新安装可启动；完整计时需真机+真实拼多多 |
| 混淆版本完整回归第 1～5 轮核心项 | 部分通过：R8 包上验证 启动/确认页/权限/无障碍连接/悬浮球/开始-暂停/统计/导出/断线/深色/大字体、无崩溃；依赖拼多多真实页面的项**需真机验证** |
| 首次启动必须展示风险提示，未确认时不能开始 | 通过（模拟器确认页；`StartGate` 单测；开始入口统一拦截） |

### 设计选择 / 需要说明
1. 厂商设置页组件名来自常见安全中心页面，**未逐一真机验证**；失败有三级退回 + 文字路径兜底。
2. 闹钟用非精确 `setAndAllowWhileIdle`（避免精确闹钟权限，不增加安装时权限项）；运行期间亮屏，通常准点，Doze 下可能延后，且强停会清闹钟——所以无障碍断开优先走进程内即时通知。
3. 自动暂停“按次”计：从非自动暂停进入算 1 次，记首个原因。
4. 统计记录无独立的“手势取消”计数，取自原因分布里的 `GESTURE_CANCELLED`。
5. 签名密钥为本机新生成（RSA 4096，约 27 年）；证书 SHA-256 写入 README。尚未上传 GitHub Secrets，也未创建 Release（见 PR 说明）。

### 已知问题
- 真机项（多品牌 2 小时稳定性、内存/耗电、保活跳转有效性、PageRules 标定）全部未做，沿用前几轮遗留（测试页返回栏、短滑阈值标定）。
- 侧载安装时的“未经 Play 保护认证”提示无法由代码消除，只能做到：正式固定签名、targetSdk 35、v2/v3、无多余权限。
- 若用户在“进行中”记录写入后被杀且无 30 s 内落盘，统计会少最后一小段。

### 给下一轮/维护者的提醒
- **务必备份 `~/.pdd-autoswipe-signing/release.jks` 与 `keystore.properties`**；丢失后无法覆盖升级。
- 真机第一件事：标定 `PageRules`、跑 2 小时稳定性、实测各品牌保活跳转与断线提醒。

## 第 6 轮补丁（v1.0.1）：页面校准（2026-11-22）

**背景**：红米 R70 真机上，拼多多视频页被误判为“自动暂停：当前不是视频页”。原因是 `PageRules` 的识别特征（大滚动容器 + 右侧带“点赞/评论/分享”文字的竖排按钮）是未标定的猜测值，真实页面拿不到分。

**做法（不再需要用户把数据传给开发者再改代码）**：
- `guard/PageFeatures.kt`：纯结构特征（滚动容器占比、右侧可点击小控件行数、右侧小控件行数、视频画面层 Surface/Texture/Player、是否有输入框），**不含文字**；`VideoRuleLearner` 从“视频页”样本学出 `LearnedRule`（只取所有样本都具备的特征，AND），用“非视频页”样本检验；学不出区分度就**拒绝**（只有 1 个特征且无负样本也拒绝）。
- `PageClassifier`：否决类别（支付/弹窗/搜索/商品/直播）优先；存在学到的规则时**视频页只认它**（严格），否则用内置打分。
- `service/accessibility/PageCalibrator` + `CalibrationActivity`：8 秒倒计时（切到拼多多）→ 震动 → 连采 3 份 → 学习 → 保存（DataStore，含样本）。运行中不允许校准；前台不是拼多多/取不到窗口会明确提示。
- **诊断文件**：每次采集记录控件结构（类名、控件资源名、位置百分比、可点击/滚动/编辑标记、文字长度、是否被截断），**不含文字内容**，可导出到“下载”交给开发者，作为学习失败时的兜底。
- 抽出 `NodeCapture`（守卫与校准共用同一套限深限量），`NodeLite` 增加 `clickable`；主界面“页面校准”入口，且在“当前不是视频页”暂停时提示“去校准”。
- 版本 1.0.1（versionCode 10001）。

**验证**：单元测试 165/165（新增 12：特征提取/学习/拒绝弱规则/编码/与分类器集成）；模拟器上校准页渲染与“前台不是拼多多”失败路径通过。**学习成功路径需在装有拼多多的真机验证**；真实拼多多节点是否足以学出区分特征未知（若自绘导致结构信息不足，会提示导出诊断文件）。

### v1.0.2：校准采集时前台识别修复（2026-11-22）
- **现象**（Redmi R70）：在拼多多视频页采集，却报“采集时前台不是拼多多（是 com.miui.home）”。原因未确认——可能是切换时序（采集时拼多多尚未成为活动窗口）、MIUI/HyperOS 桌面/手势层让“活动窗口”停在桌面、或拼多多窗口的特殊性。
- **修复**：采集不再只看 `rootInActiveWindow`。新增纯逻辑 `guard/WindowPicker`：在 `service.windows` 里按层级找“包名=拼多多的应用窗口”，找不到再退回活动窗口；并**轮询等待最多 20 秒**让拼多多出现在前台。失败信息列出系统看到的窗口（类型:包名，*=活动窗口），诊断文件记录取窗方式（windows/active）。
- **未改**：运行时守卫仍用“活动窗口”判定前台（遇到通知栏/系统层覆盖时更安全：宁可暂停）。
- 测试 171/171（新增 6）；模拟器上窗口列表可读、失败信息正确；**真机（Redmi R70）上的成功路径待验证**。

### v1.0.3：“自动暂停：无法执行手势”排查与修复（2026-11-23）
- **来自 Redmi R70（Android 16，720×1600）的真实诊断文件**：校准采集成功（视频页：滚动容器 100%×98%，右侧可点击按钮 6～7 行，无 Surface 层；非视频页：右侧可点击仅 3 行，可区分），说明页面识别已不是问题。此后提示“无法执行手势”，即发手势这一步失败。
- **无法从现有数据判定具体原因**（调试日志里的 `swipe … -> null/REJECTED` 才能区分），所以本版做三件事：
  1. **失败原因可见**：`AccessibilitySwipeActuator` 给出分阶段原因（服务为空 / 发前确认未通过 / 取不到可用区域(含数值) / 无法生成路径(区域、横屏、禁区数) / 分段手势被拒绝(含异常信息) / BUSY），写入 logcat 与调试日志，并显示在主界面状态卡（“原因：…”）。
  2. **单段手势退路**：分段（续接描边）手势被系统拒绝时，改用整条路径单段分发重试一次（变速退化为匀速，路径与总时长不变）。
  3. **修复真实隐患**：`GuardController.preSwipeCheck` 在“用户介入暂停期内”返回 false 却不改状态，调度器会把它误记为“无法执行手势”且不会自动恢复；现在会真正进入“自动暂停：用户操作”（新增单测）。
- 测试 172/172；模拟器冒烟无崩溃。**真机成功与否待验证**；若仍失败，主界面会直接显示原因文字，请反馈。

### v1.0.4：上滑不翻页 + 偶发“无法执行手势”（2026-11-23，Redmi R70 实测反馈）
**问题 1：每次上滑只滑一小半、不翻页，弹回原页**
- 根因（高置信，来自代码与现象吻合，未在真机抓到速度数据）：第 2 轮的时间映射用了 smoothstep，**速度曲线两头为 0**，抬手瞬间速度趋近 0。系统速度跟踪器据最后约 100 ms 的移动算甩动速度≈0，视频页翻页控件（ViewPager/RecyclerView 吸附）不触发 fling，只按位移判断，未过半就弹回。第 2 轮的单测甚至断言“末段应慢于中段”，把这个缺陷固化了。
- 修复：`GestureGenerator.ease`——起步线性加速（占 45% 时间），之后**保持速度直到抬手**，抬手速度≈平均速度的 1.29 倍；路径、时长、起终点分布不变。单测改为“末段速度 ≥ 平均速度×0.95”，并新增曲线单调/末端速度测试。模拟器 50 次连续手势：完成 43（跑到中途截图）/取消 0/拒绝 0。**翻页效果需真机验证。**

**问题 2：偶发“自动暂停：无法执行手势”**
- 未能抓到现场原因（v1.0.3 的“原因：…”文字需要切回主界面才看得到）。代码里能产生这个暂停的路径与已处理的缺陷：
  1. **一次瞬时失败就永久暂停**（`Scheduler.act`）：页面切换瞬间取不到窗口/上一个手势刚收尾（BUSY）等瞬时情况，原先立刻暂停且不自动恢复。→ 现在最多尝试 3 次、间隔 600 ms，仍失败才暂停；重试期间状态已被守卫改成更具体原因则立即放弃、不覆盖。
  2. **可用区域取错**（`ScreenAreaResolver`）：原先照“活动应用窗口”的边界算，PDD 弹出子窗口/小窗成为活动窗口时区域很小（甚至“横屏”），导致无法生成路径。→ 新增纯逻辑 `AreaChooser`：活动窗口任一边不足可用区域的 60% 就退回整个可用显示区域（守卫已确认前台是拼多多且竖屏）。
  3. **v1.0.3 引入的缺陷**：分段手势的**中途**（第 2 段起）被拒绝时也会触发“整条重试”，可能连滑两个视频。→ 中途失败一律按“手势被取消”处理，只有第 1 段被拒才用单段手势重试。
  4. **看不到原因**：现在“原因：…”同时显示在**悬浮窗面板与通知**里，不用切回应用。
- 测试 180/180（新增 8：重试成功不暂停、重试间隔、守卫已改状态不覆盖、AreaChooser 5 项、速度曲线）。**真机上是否根治待验证**；若仍出现，请看悬浮窗/通知里的“原因：…”。

### v1.0.5：新页面频繁“自动暂停：当前不是视频页”（2026-11-23）
- **根因**：校准学到的是“所有样本都具备的特征”的 AND，门槛取样本**最小值**（如右侧可点击按钮 ≥ 样本里最少的 6 行）。换一个视频（广告、按钮更少、翻页动画中途）就差一两项，被判“未识别”→ 暂停；而守卫每 0.8 s 采样，**一次**认不出就暂停。
- **修复（三层）**：
  1. **宽松模式（用户开关，默认关）**：`AppSettings.lenientPageCheck`。开启后“认不出页面类型”（UNKNOWN）不再暂停；**仍然暂停**：离开拼多多、灭屏/锁屏、横屏、用户介入、手势失败，以及**明确识别**为支付/弹窗/搜索/商品/直播页。主界面运行选项里有开关；出现该暂停时状态卡有“开启宽松模式”按钮。
  2. **防抖**：运行中“认不出”需**连续 3 次采样**（≈2.4 s）才暂停，翻页动画/加载瞬间的一次性误判不再打断（其他原因仍立即暂停）。
  3. **校准更宽容**：右侧按钮行数门槛比样本最小值低 2 行（不低于 3），仅当宽容版不会误中“非视频页”样本时采用，否则退回严格版；升级后用已保存样本自动重算，不必重新校准。
- 测试 185/185（新增 5：宽松模式裁决、防抖、其他原因即时、宽容门槛、回退严格）。模拟器上开关渲染正常；**真机待验证**。

### v1.0.6：快速方案 1～3 秒 + 自定义参数更好用（2026-11-23）
- **快速方案**（内置）停留改为 最短 1 / 平均 2 / 最长 3 秒，长停留概率改为 0（长停留会破坏 1～3 秒节奏）；回看 2%、补滑 3% 仍保留（本身都很短）。单测：5000 次抽样全在 1～3 s、均值≈2 s、仍有随机性。
- **自定义上滑间隔（主界面快捷设置）**：`DwellOverride`——开关 + 最短/最长（秒，0.3～600），覆盖**当前方案**的停留设置（平均取中点），运行中修改下一轮起生效；非法值不生效并红字提示；持久化。
- **设置页更易自定义**：每个滑块下增加**精确数值输入框**（可填 1、2.5 等，输入过程不被格式化打断，逗号小数点也能识别）；停留滑块范围放宽到 0.3～60 s、精度 0.1；选中内置模板时给出显眼的“复制为我的方案并自定义”按钮。
- 测试 192/192（新增 7）；模拟器上验证：输入框可改、开启后首个停留 2.75 s（原方案是 3～45 s）。真机体感待验证。
- 提醒：间隔很短时，拼多多在我们手势之后 2 s 以上才回传的滚动事件仍可能被当成“用户操作”而暂停 8～15 s（守卫的既有取舍），若频繁出现需再调。

### v1.0.7：忽略页面类型——不论直播间/商品/弹窗，一律上滑（2026-11-23）
- **问题**：滑着滑着进入直播间会“自动暂停：直播间”，实际上滑完全可继续；页面类型的各类否决（直播/商品/搜索/支付/弹窗/未识别）本质是同一类误伤。
- **统一修复**：把 v1.0.5 的“宽松模式”扩展为**“忽略页面类型”**（沿用同一存储键，已开启的用户升级后自动是新语义）：开启后**页面类型完全不参与判断**——视频页、直播间、商品、搜索、支付、弹窗、未识别一律上滑；并且**不再遍历节点树**（省电，也彻底避开识别误判）。
- **仍然暂停**（这些不是“页面类型”）：离开拼多多、灭屏/锁屏、横屏、用户真实触摸、手势发不出去/被取消。
- **同时处理一个同源隐患**：直播间弹幕、轮播、自动播放等页面自身的滚动事件会被当成“用户在滑”而触发“用户手动操作”暂停。开启本选项时不再用拼多多内的**滚动事件**推断用户操作（真实触摸事件与手势被取消仍然让位）。取舍：若设备收不到触摸交互事件，则手动滑动不会被自动检测到。
- 主界面：开关改名“忽略页面类型：一律上滑”；任何页面类暂停时状态卡出现“忽略页面类型”按钮（暂停中打开会在约 1.6 s 内自动恢复）。默认仍为关闭。
- 提醒：支付页等页面也会继续上滑（只滑动，从不点击任何控件）。
- 测试 194/194（新增/改写：各类页面开关前后裁决、离开/横屏/灭屏仍暂停、直播间暂停后打开开关自动恢复）。真机待验证。

### v1.1.0：支持任意视频 App（抖音、快手、B 站、小红书、视频号……）（2026-11-24）
- **问题**：只支持拼多多；切到抖音等会“自动暂停：已离开拼多多”。
- **改动**：
  1. 无障碍配置去掉 `packageNames` 限定（仍只订阅窗口状态/滚动/触摸交互三类事件，只用事件包名，不读取其他 App 内容）。
  2. 守卫由“前台必须是拼多多”改为“前台必须是**视频 App**”：取不到包名（不确定）、本应用、系统界面、桌面/启动器（内置名单 + 通过 PackageManager 解析设备默认桌面，manifest 加 `<queries>` HOME 意图）视为“已离开”→ 暂停，其余任何 App 都照常上滑。暂停文案改为“已离开视频应用”。
  3. **页面识别仍只针对拼多多**（规则/校准都是按拼多多做的）；其他 App 不做页面识别、不遍历节点树，也不用滚动事件推断用户操作（只认真实触摸）。
  4. 使用说明/隐私文案同步更新，`Disclaimer.VERSION` 升到 2，升级后需重新确认一次（因为服务现在能收到所有 App 的事件通知）。
- 取舍：仍暂停的情况不变（灭屏/锁屏、横屏、用户真实触摸、手势失败）；在非视频 App（如微信聊天页）开始运行也会上滑——用户自己决定在哪个 App 开始。输入法在前台时包名是输入法本身，会被当作“视频 App”，但一般不会在刷视频时弹键盘。
- 测试：新增“任意视频 App 放行/桌面与系统界面算离开”，旧用例中把微信包名当“其他 App”的改为桌面包名。真机上抖音/快手等待验证。

## 第 7 轮：引擎骨架重构（行为不变，v1.2.0，2026-12-05）

**目标**（`handoff_unified.md` 第 5 节）：搭好“引擎 + 规则”的骨架，用新引擎跑出与 v1.1.0 完全一致的上滑行为；不加任何点击能力。

**新增模块**
- `rules/`：规则数据模型（Schema v1）、`RuleParser`（解析 + 校验）、`RuleRepository`（读取 `assets/rules/`，按前台包名选规则）。解析用 kotlinx-serialization-json 的 `JsonElement` 树**手工遍历**（不用编译器插件/反射）：所有错误一次性列出并带字段路径（如 `scenes[1].match.any[1].exists.textRegex`），R8 不需要额外规则。校验覆盖 2.4 的全部检查项（schema、id 唯一、场景/方案引用存在、正则可编译、空选择器、任务至少一个场景、包名非空且不含系统界面/桌面/本应用）；本轮不支持的动作/条件/字段（tap、popups、counter、region、budget……）**明确报“暂不支持（第 N 轮）”**，不静默忽略；以 `_` 开头的键视为注释。
- `automation/perception/`：`UiNode`（新增 viewId、可见、路径，文字上限 120）、`UiWindow`、`ScreenSnapshot`（前台包名、Activity、屏幕尺寸；**节点树按需采集并缓存**）、`CaptureLimits`（默认 30 层/1500 节点，可在规则 `defaults.capture` 调整）、`SnapshotFingerprint`（文字集合 + 可点击边界的 FNV 哈希，与节点顺序无关）、`SnapshotJson`（夹具/第 10 轮采样导出共用的格式）。
- `automation/selector/`、`automation/scene/`：选择器求值（id 后缀匹配 `*:id/x`、text/textAny/textContains/textRegex、desc/descRegex、cls 后缀、布尔标记）、`learned:pdd_video` 预设（= v1 `PageClassifier` + 校准规则，作用于主窗口根节点）、`SceneMatcher`（优先级从高到低、短路求值、同级歧义报告）。
- `automation/action/`：`Actuator`（`SwipeActuator` 泛化，本轮 swipe + back）、`SwipeFeed`（v1 停留/偶发行为/手势重试逻辑**原样搬入**）、`ActionExecutor`（swipeFeed / wait / back）。
- `automation/runner/`：`RunBudget`（v1 会话/休息/总上限/“只在运行中计时”逻辑**原样拆出**）、`AppRunner`（按 2.2 的顺序循环：闸门 → 快照 → 前台/选规则 → 弹窗（空实现）→ 场景 → 动作 → 看门狗（空实现）；暴露 `RunContext`）。`automation/popup/`、`automation/recovery/` 为空实现接口。

**改造**
- `Scheduler` 变成 `RunBudget + SwipeFeed` 的薄组合（v1 单测原样通过）；`SchedulerController` 改为加载内置规则并启动 `AppRunner`（规则加载/校验失败时不能开始，并显示原因）。
- `NodeCapture` 统一输出 `UiNode`，旧 `toLite` 改为“按 v1 限量采集后转换”（遍历顺序、计数、40 字截断与 v1 完全一致），守卫与页面校准行为不变。
- 无障碍配置加 `flagReportViewIds`；`SwipeAccessibilityService` 记录最近窗口状态事件的类名（Activity）。新增 `AccessibilitySnapshotProvider`（只遍历前台 App 自己的窗口，活动窗口优先）；`AccessibilitySwipeActuator` → `AccessibilityActuator`（加返回键，同样先过守卫发前确认）。桌面包名解析抽成 `HomePackages`（守卫与快照共用、进程内缓存）。
- 内置规则：`builtin.any_video`（`*`，无条件 `swipeFeed`，不遍历节点树）、`builtin.pdd_video`（`any_page`=开启“忽略页面类型”时一律上滑且不遍历节点树 → `video_feed`=`learned:pdd_video` → `other_page` 兜底；采集限量沿用 v1 的 14/600）。

**为什么“行为不变”成立**
1. **上滑节奏逐毫秒一致**：`AppRunner` 执行完动作立即进入下一轮（swipeFeed 的停留就是节奏），只有空转（前台不是任何规则的目标）时才等 `tickMs`；空转与 `wait` 用**单独的随机流**，不消耗上滑的随机数。快照/场景识别不消耗随机数。
2. **暂停仍完全由守卫负责**：页面类型（直播间/商品/支付/弹窗/未识别）、离开视频 App、横屏、灭屏、用户触摸的裁决代码一行未改；拼多多规则在非视频页命中 `other_page`（同样进入停留），滑动前由守卫最终确认，与 v1 的 `preSwipeCheck` 完全相同。第 9 轮再把页面类型移交场景识别。
3. **规则逐轮按前台包名选取**：运行中从抖音切到拼多多，下一轮即换规则；swipeFeed 实例（停留历史、随机流）全程同一份。

**测试**：233/233（旧 196 项**一项未改**，新增 37 项）。
- `EngineEquivalenceTest`：测试源码里放了一份**逐字冻结**的 v1.1.0 `Scheduler`（`LegacySchedulerV1`）作参照，与“`AppRunner` + 真实内置规则文件”在同一虚拟时间轴上完整跑一次运行（多次会话/休息、到达总上限、手动暂停 70 s、手势取不到/忙/被取消后的重试与自动暂停恢复），逐项比较手势时刻与种类、每轮停留时长与偶发行为、会话/休息日志、最终统计与状态：任意视频规则 × 2 组参数 × 3 个种子、拼多多规则（视频页/直播间交替、忽略页面类型）、运行中在抖音与拼多多之间切换，**全部完全一致**。做过反向验证：故意让引擎每轮多等一次，3 项全部失败。
- `RuleParserTest`（16）：合法样例；内置规则合法；缺字段/正则错误/引用不存在的场景/多处错误一次列出（带路径）；暂不支持的字段；系统包名；id 重复；空选择器/未知预设；方案引用；数值范围。
- `SceneFixtureTest`：夹具框架 `src/test/resources/fixtures/<规则id>/<场景>_<序号>.json`（`none_<n>` = 应为未知）；拼多多夹具上 `learned:pdd_video` 与 v1 守卫的页面识别结论一致；忽略页面类型/任意视频规则**不遍历节点树**；选择器各字段正反例；快照 JSON 往返；指纹。
- `AppRunnerTest`：前台无规则只空转（500～900 ms）、逐轮选规则与日志格式、wait/back 顺序与返回失败暂停、空转中到达总上限、暂停时不采样。

**调试日志**：每轮一行 `tick rule=<规则> scene=<场景> capture=<采集耗时>ms nodes=<节点数>[+=被截断] match=<本轮识别耗时>ms`；节点树未采集时为 `capture=- nodes=-`（任意视频规则、忽略页面类型）；采集超过 150 ms 带 `SLOW`。前台无规则时为 `tick fg=<包名> rule=- scene=-`。

**未做/待验证**
- **真机验收待做**：抖音/快手/拼多多视频页各跑 15 分钟、暂停/恢复/休息/定时停止；采集耗时 90% < 100 ms（看日志里 `capture=`，只有拼多多且未开“忽略页面类型”时才采集）。本地模拟器上装的是正式签名的 v1.0.7，debug 包签名不同无法覆盖安装，本轮未做模拟器冒烟。
- `windowStateChanged` 提前唤醒下一轮（2.2）未做：本轮空转只发生在前台不是视频 App 时（此时守卫已暂停），没有必要。
- `swipeFeed` 的内联停留区间（`dwellS`）报“暂不支持”，只支持引用方案名。
- 显示名称、`Disclaimer.VERSION`、无障碍服务描述未改（第 8 轮开始点击时再改）。


---

## 第 8 轮：点击能力、安全闸门与弹窗拦截（v1.3.0，2026-12-06）

**目标**（`handoff_unified.md` 第 5 节）：引擎能安全地点击，并能自动处理常见弹窗。

**新增模块**
- `automation/safety/ClickSafety`（2.8，规则无法关闭）：前台包名必须属于当前规则且不是系统界面/桌面/本应用（与规则校验共用 `RuleParser.isSystemPackage`），通配规则一律不点；目标必须在前台 App 的**应用窗口**里（系统窗口、其他包的窗口不点）；禁点词（43 个，去空白、不分大小写）检查目标子树 + 最近的可点击祖先及其子树；频率上限任意 10 s 最多 8 次。被拦截返回 `Blocked(reason, detail, log)`：`detail` 给用户看（“已拦截：立即支付”，只在内存），`log` 只有被拒词与节点路径（调试日志不落页面文字）。
- **不可绕过**：`Actuator.tap` 只接受 `ApprovedTap`，其构造器带 `@RequiresOptIn(level = ERROR)` 标记 `ClickSafetyInternal`，只有 `ClickSafety` 能签发；`NoBypassTest` 扫描 main 源码，确认 `ACTION_CLICK` / `performAction(` 只在 `AccessibilityActuator` 出现一次、`ApprovedTap(` 与 opt-in 只在 `ClickSafety`、`dispatchGesture(` 只在 `GestureDispatcher`。
- `automation/action/Clicker`：点击的唯一入口（场景 tap 与弹窗拦截共用）：运行中确认 → 安全闸门 → 执行器；拦截时写日志、把文字交给悬浮窗/通知、自动暂停。
- `automation/perception/NodeIndex`：快照节点的先序扁平索引（父节点、子树范围、最近可点击祖先、坐标处最深节点），由 `ScreenSnapshot.index()` 按需建立并缓存。
- 选择器全部字段（`SelectorEvaluator`）：`region`（中心点落在百分比区域）、`sizeMaxPct`、`inside`（祖先）、`hasChild`（任意层后代）、`nearest`（按离参照控件距离排序，参照不存在 = 不命中）、`index`（负数从末尾数）、`point`（只能用于 tap、不能组合、校验器警告）、`any`（依次尝试的备选，只能单独使用）、`preset: closeIcon`。
- `automation/popup/PopupDetector`：弹窗形态 = 独立的较小应用窗口（WINDOW）→ 类名含 Dialog/PopupWindow/BottomSheet（CLASS）→ 盖在全屏内容之上、水平居中、占屏 20%～80% 的卡片（CARD）。记录卡片范围（在里面找按钮）与弹窗层（被它遮住的页面节点不算关闭按钮）。
- `automation/selector/CloseIcon`（“×”启发式）：可点击（或小的可点击父节点）+ 无文字或“×/X/关闭/close” + 宽高 ≤ 屏宽 12% + 卡片右上角/卡片正下方/屏幕右上 30%；检测到弹窗时只看弹窗层上的节点；卡片内优先，再按离卡片右上角距离排序。
- `automation/popup/PopupHandler`（三层，2.6）：① 规则 `popups`（场景识别前，命中即处理，可 `tap` 或 `back`）；② 全局弹窗库 `_global_popups.json`（只在检测到弹窗时、只在卡片范围内找按钮，初版 6 组 36 条按钮文字/描述）；③ “×”启发式；都没命中且是“确定的”弹窗（WINDOW/CLASS）→ 按一次返回键，下一轮仍在则保存一份采样（同一画面只存一次），不再反复按返回。
- `engine/gesture/TapPlanner`：控件中心区域（宽高各取中间 40%）随机取点、避开悬浮窗禁区、按下 60～120 ms；点按转成起点=终点的单段 `SwipePlan`，走 `GestureDispatcher` 同一个互斥出口。
- `data/PopupSamples`：未知弹窗采样存 `files/samples/`（最多 30 份，格式与测试夹具相同）；统计页新增“未知弹窗采样”卡片，可逐个导出为 `.json` 到“下载”目录（提示含页面文字）。
- 内置“点击测试页”（`ClickTestActivity`，主界面入口）：普通按钮、无文字图标（只有描述）、“立即支付”、两种假弹窗（“以后再说 / 立即下载”的升级弹窗；只有“×”的活动弹窗）。“自动测试”用与运行时相同的 `Clicker → ClickSafety → AccessibilityActuator` 与 `PopupHandler` 依次验证 6 项并显示通过/失败。为此 `ClickSafety` 有一个只能在代码里打开的 `selfTestPackage`（仅测试页构造时传入，允许点本应用自己的页面；禁点词等其余检查照常），规则无法打开它。

**改造**
- 规则：`tap`（+ `optional`）/ `home` / `launch` 动作、`popups`、选择器全部字段、`defaults.globalPopups`（默认开）。通配规则写 `tap`/`launch`/`popups` 直接校验失败。`entry` 改为“第 9 轮”（与恢复阶梯 L3 一起做）。`RuleRepository` 读取 `_global_popups.json`（`RuleParser.parseGlobalPopups`），出错时不能开始运行。
- `AppRunner` 一轮的顺序：闸门 → 快照 → 前台/选规则 → **App 专属弹窗** → 场景识别 → **全局弹窗库/×/未知弹窗** → 场景动作。处理了弹窗后等一个 `tickMs` 再看（让关闭动画走完）；tap 找不到目标时空转一个 `tickMs`（不忙等）。
- 场景与弹窗的分工：场景要点的按钮**就在弹窗里**（如“奖励弹窗”场景点“开心收下”）时全局层让路；场景要点的按钮**被弹窗盖住**时先关弹窗，关不掉就按未知弹窗处理（不盲点下面的按钮）；认出了**不点击**的场景（如等广告倒计时）时不按返回，避免把广告页当弹窗退出去。
- `ActionExecutor`：`ExecContext`（规则 + 本轮快照 + 重新采样入口）：序列里第一个看屏幕的动作用本轮快照，之后每个动作重新采样。新增 `ActionOutcome.NOT_FOUND`。
- `Actuator` 加 `home` / `tap(ApprovedTap)` / `launch(packages)`；`AccessibilityActuator` 实现：按“窗口 id + 节点路径”找回实时节点、核对类名与边界仍是同一个控件后 `ACTION_CLICK`，失败/失效/变化时手势点按兜底；`launch` 用 `getLaunchIntentForPackage` + `FLAG_ACTIVITY_NEW_TASK` 从无障碍服务上下文启动（`<queries>` 增加 `MAIN`+`LAUNCHER`）。
- 状态：`AutoPauseReason` 新增 `SAFETY_BLOCKED`（安全闸门已拦截点击）、`CLICK_RATE`（点击过于频繁），与 `GESTURE_UNAVAILABLE` 同属 `sticky`：守卫**不自动恢复**、不被别的原因覆盖（否则 1.6 s 后自动恢复会反复撞闸门）。悬浮窗、通知、主界面显示被拦截的文字。
- `Disclaimer.VERSION` 升到 3（新风险提示、会点击、会在内存读取目标 App 页面文字、未知弹窗采样）；无障碍服务描述同步更新。内置规则 `globalPopups: false`，版本号 1.3.0。

**比交接书 2.8 更严的一处（需要知道）**
- 禁点词除了“目标 + 可点击祖先及其子树”，还检查**带文字的操作按钮所在那一行的说明文字**（可点击节点的父节点下、不可点击的兄弟子树，跳过其他按钮）。原因：任务列表常见“下载App领金币 [去完成]”，按钮与说明是兄弟，只按 2.8 会点下去。关闭类按钮（`ClickSafety.DISMISS_WORDS`：以后再说/关闭/取消/跳过/我知道了/×…）与无文字图标不做这一项，否则正文里有“下载/安装”的升级/广告弹窗永远关不掉；全局弹窗库的按钮文字必须都在 `DISMISS_WORDS` 里（有单测）。

**测试**：294/294（旧 233 项中 3 项是第 7 轮“第 8 轮功能暂不支持”的断言，按第 8 轮语义改写；其余一项未改；新增 61 项）。
- `ClickSafetyTest`：词表**逐词**（文字与描述各一次）拦截且日志不含原文；空白/大小写；常见无害按钮放行、点击落到可点击父节点、取点在中心区域；禁点词在可点击祖先子树/目标子树里；行内说明（“下载App领金币 [去完成]”）拦截、其他按钮不算说明、关闭类按钮与无文字图标豁免；系统包名/桌面/本应用/其他 App/前台不确定/通配规则；系统窗口里的目标；**10 秒内第 9 次**点击 → `CLICK_RATE`，窗口滑动后恢复；坐标兜底按坐标处节点检查；测试页口子只在构造时打开。
- `SelectorFieldsTest`：选择器**每个字段 ≥ 2 正例 + ≥ 2 反例**（id、text、textAny、textContains、textRegex、desc、descRegex、cls、三个布尔标记、region、sizeMaxPct、inside、hasChild、nearest、index、point、any、closeIcon）。
- `CloseIconFixtureTest`：`fixtures/_popups/close_icon_1..5.json` **5 份不同弹窗**（独立对话框窗口、遮罩层居中卡片 + 下方关闭圆钮、Dialog 类名 + “关闭”描述、BottomSheet、整卡可点 + “×”文字在小父容器里），每份都放了干扰项（被遮住的右上角图标、头像、位置不对的小图标），全部选中正确按钮；无弹窗的视频流与真机采样夹具都不被判为弹窗。
- `PopupHandlerTest`：全局库只在弹窗里找、选“以后再说”不选“立即下载”；App 专属弹窗优先、可按返回；场景点弹窗里/弹窗下的两种分工；关闭全局库/通配规则时不遍历节点树；“×”是第 3 层；未知弹窗只按一次返回、只存一份采样；居中卡片的推测不会触发返回键；弹窗按钮被闸门拦截 → 暂停。
- `AppRunnerTapTest`：`nearest` 定位后点击、之后 home/launch 依次执行、日志不含页面文字；optional 跳过、必需目标找不到 → 不执行后续动作且按 tickMs 空转；“下载App领金币”的“去完成”被拦截并显示文字；写错的规则连点被频率上限在第 9 次停下；弹窗先于场景处理、处理后等一个间隔。
- `RuleParserRound8Test`、`TapPlannerTest`、`NoBypassTest`、`GuardTest`（新原因不自动恢复）、`NotificationModelTest`（通知显示被拦截文字）。
- v1 等价性测试（`EngineEquivalenceTest`）原样通过：内置规则关闭全局弹窗库、没有专属弹窗，引擎多出的两步不遍历节点树、不消耗随机数。

**未做/待验证（真机）**
- 第 8 轮真机验收全部待做：① 点击测试页“自动测试” 6 项全部通过（节点点击、手势点按、假弹窗 A/B 被关闭、“立即支付”被拦截并显示“已拦截：立即支付”）；② 任选目标 App 人为触发 3 种弹窗（升级、活动、权限说明），至少 2 种被自动关闭，没关掉的在统计页能导出采样；③ 系统权限弹窗出现时不被点击。本地没有可覆盖安装的测试机（同第 7 轮），未做模拟器冒烟。
- 目前还没有任何带 `tap` 的真实 App 规则（第 9 轮写），所以运行时的点击只会来自将来导入/内置的规则；现有两份内置规则行为与 v1.2 相同。
- 已知限制（第 9 轮处理）：点击前同样过守卫的发前确认（`preSwipeCheck`）——横屏时会暂停（激励广告常横屏，第 9 轮的 `allowLandscape` 解决）；拼多多在未开“忽略页面类型”时非视频页也会被守卫暂停（第 9 轮页面类型移交场景识别）。`launch` 在各品牌的后台启动限制需真机逐个验证。


---

## 第 9 轮：场景状态机、等待动作、恢复阶梯，三类玩法各适配一个 App（v2.0.0，2026-12-06）

**目标**（`handoff_unified.md` 第 5 节）：用真实 App 证明“引擎 + 规则”的抽象成立。

**三类玩法选用的 App（可替换，规则是数据）**
- A 定时上滑：拼多多视频（`builtin.pdd_video`，已有）。
- B 看广告领奖：抖音极速版 `com.ss.android.ugc.aweme.lite`（`builtin.douyin_lite`）——赚钱页点“看广告赚金币”的按钮 → 倒计时 → “奖励已领取”后关闭 → `count ad_reward`；今日上限 10 次、40 分钟左右。
- C 任务中心：快手极速版 `com.kuaishou.nebula`（`builtin.kuaishou_lite`）——任务 1 签到（每天 1 次）；任务 2 浏览类任务（“去浏览”→ 上滑浏览到“任务完成”→ 返回），每天 3 个。
- **B、C 是草稿**：本地没有可用的测试机与这两个 App 的采样，选择器全部按文字/结构写（没有控件 id、没有坐标），夹具是按交接书样例手写的**合成夹具**（文件里注明了）。真机首轮请打开调试日志核对场景识别，用第 8 轮的采样导出补真实夹具后再改规则。会点击的规则**默认停用**（主界面“任务规则”开关），停用时这两个 App 仍走 `builtin.any_video` 上滑，v1.x 用户的行为不变。

**新增**
- 动作：`swipe`（方向滑动，`DirectionalSwipe` 生成路径，走同一个 `GestureDispatcher`）、`waitUntil`（每 0.5～0.9 s 看一次，`timeoutS` 必填，`onTimeout` = recover/continue/finishTask）、`waitCountdown`（`CountdownParser` 解析剩余秒数，等“剩余 + extraS”，最长 `maxS`；读不到倒计时就退化为“等到离开当前场景”）、`count`、`ifExists`、`repeat`（`times` 或 `until`，内部上限 50）、`finishTask`；`tap.expect` + `timeoutS`（点后在超时内没进入期望场景 → 重新定位再点一次 → 仍不行交给恢复阶梯）。长等待期间每次看屏幕：前台离开目标 App 交回运行层（L2），先看等的条件、再处理弹窗（期望的场景本身可能是弹窗形态，见下）。
- 条件：`counter`（`{name, lt?, gte?}`，今日值）、`elapsedS`（在场景 match 里 = 该场景连续命中了多久；在动作里 = 当前场景）。场景优先级与歧义日志沿用第 7 轮。
- 任务：`entry`（任务开始与 L3 重启后执行；入口里不能用 swipeFeed/finishTask/waitCountdown）、`budget`（`minutes` 只计运行中时间、开始时在区间里随机取；`counter` + `dailyMax`，开始前已满则跳过）。一条规则的多个任务按顺序执行，全部完成后结束运行（`StopCause/EndCause.TASKS_DONE`，通知“任务已全部完成”）。
- 场景字段 `popups: false`：该场景不做全局弹窗库/“×”/未知弹窗处理（激励广告页的“×”多半是“跳过”）。App 专属弹窗不受影响。
- `automation/recovery/`：`ProgressWatchdog`（只统计会点击的场景：同一场景 + 指纹不变连续超过 `sameSceneMaxRepeat` 次 = 无效循环）与 `RecoveryLadder`（纯逻辑，时间由调用方传入）：L0 等 2～4 s；L1 未知超过 `unknownSceneMaxS` 一半按返回（每段最多 2 次、间隔 ≥ 3 s），无效循环/expect 落空/waitUntil 超时也是 L1；L2 前台是别的 App → 返回 2 次 → 拉起 → 6 s 内没回来升 L3；L3 = 回桌面 → 2 s → 拉起 → 重新执行入口，触发条件是未知超过 `unknownSceneMaxS` 且已返回 2 次、拉起无效、或连续 3 段 L1/L2 没有进展；L4 = 同一任务 10 分钟内第 3 次 L3 → 结束任务、日志与悬浮窗记“规则可能失效”，没有下一个任务就暂停 `RULE_STALE`（新增，sticky：不自动恢复）。“必需的 tap 目标找不到”按未知场景计时，但 L0 是普通空转（目标稍后出现时反应不变慢）。
- `DailyCounters`（键 = 日期|规则|计数器，跨天自然归零，保留 7 天）+ `data/CounterPrefs`（私有 SharedPreferences）。
- `RunContext` 增加任务名、今日进度（如 `3/10`）、等待结束时刻、恢复级别；悬浮窗逐秒显示“抖音极速版 · 看广告领奖励 3/10 · ad_playing 12s”，通知显示同一行（不带秒数，避免每秒刷新通知）。
- 主界面“任务规则（会自动点击）”卡片：列出会点击的内置规则、任务与今日进度，逐条启用/停用（`AppSettings.enabledRules`，DataStore 持久化）。

**改造**
- `AppRunner`：一轮的顺序变为 闸门 → 快照 → 前台/选规则（**会点击的规则开始后锁定目标 App**：前台变成别的 App → L2；只上滑的规则仍按前台逐轮选取）→ 任务开始/入口/预算 → App 专属弹窗 → 场景识别（横屏只认 allowLandscape 的场景）→ 全局弹窗 → 动作 → 看门狗/恢复阶梯。用户回到桌面/本应用（守卫 `LEFT_APP` 暂停）时解除锁定。
- 守卫：横屏在前台规则有 `allowLandscape` 场景时不暂停（由场景识别决定）；新增 `expectLeave`——L3 回桌面重启的几秒内前台是桌面不算“离开 App”。跳到其他 App 本来就不暂停（v1.1 起），现在由恢复阶梯处理；回到桌面/本应用、灭屏、用户触摸仍暂停。
- `RunBudget` 增加“运行中累计时长”（扣除暂停与休息），任务分钟预算用它。
- 内置上滑规则没有入口、预算、点击：新增步骤不遍历节点树、不消耗随机数，`EngineEquivalenceTest`（与逐字冻结的 v1.1 `Scheduler` 逐毫秒比较）**原样通过**；调试日志的 `tick …` 行对上滑规则与第 8 轮完全相同（只有任务规则在行尾加 `task=<id>`）。

**比交接书更具体/不同的几处（需要知道）**
- 页面类型判定（直播间/商品页等）**仍留在守卫里**，只对拼多多旧规则生效：移到场景识别会改变 v1 拼多多行为、破坏等价性测试，收益不大；新规则一律靠场景识别，不受影响。
- 锁定目标 App 只针对“会点击”的规则。上滑规则保留 v1.1 的“跟着前台换规则”（运行中从抖音切到拼多多照常工作）。
- `ad_done` 先等关闭成功（`expect` 回到赚钱页或奖励弹窗）再计数：关不掉时宁可少计一次，也不重复计数。达到 `dailyMax` 后立即结束任务，最后一次的“恭喜获得”弹窗不再处理。
- `waitUntil` 必须给 `timeoutS`（校验器强制），对象写法：`{ "waitUntil": { "cond": 条件, "timeoutS": 30, "onTimeout": "recover" } }`；`ifExists` 为 `{ "cond", "then", "else" }`；`repeat` 为 `{ "times" | "until", "do" }`。
- 校验器新增：被引用的计数器必须有 `count` 动作产生；`expect` 引用的场景必须存在；`timeoutS` 只能跟 `expect`；通配规则的 `entry` 也不能点击。

**测试**：333/333（旧 294 项中 4 项改写，其余一项未改；新增 39 项）。
- 改写的旧测试：`RuleParserTest` 的“暂不支持”断言改为第 10/12 轮功能、“内置规则只有 swipeFeed”限定为上滑规则；`RuleParserRound8Test` 的“内置规则关闭全局弹窗库”限定为上滑规则；`SceneFixtureTest` 支持多任务规则（按文件名里的场景找所属任务）。
- `CountdownParserTest`：27 种写法（`15s`/`15 秒`/`15″`/`00:15`/`1:05`/`00:02:03`/`15秒后可领取`/`还剩15秒`/`倒计时：12`/`1分30秒`/`1m30s`/全角数字……）、9 种非倒计时文字、超过 1 小时拒绝、规则正则的捕获组。
- `RecoveryLadderTest`：L0、L1（一半时长、最多 2 次、间隔）、L3（超时/连续 3 段）、L2（返回 ×2 → 拉起 → 6 s 后 L3）、进展清零、L4（10 分钟内第 3 次）、10 分钟窗口外不计、换任务重新计；看门狗（会点击的场景、画面不变才算）。
- `RewardFlowTest`（真实规则 `builtin.douyin_lite` + 脚本化假 App，虚拟时间）：**“赚钱页 → 广告 → 结束 → 奖励弹窗 → 赚钱页”×3，中途每 7～17 s 随机弹“发现新版本”**：点击序列、计数器 7→10、每次等待“剩余 + 1～3 s”全部断言，`dailyMax` 达到后任务结束、运行停止，从未点“立即下载/下载App领金币/跳过广告”；今日已满时任务直接跳过；**广告 5 s 时跳到应用商店 → 返回 ×2 → 拉起，30 s 内回到目标 App 并完成剩余次数**；认不出的页面 → L1 ×3 → L3（回桌面、拉起、重新执行入口）后恢复；一直坏 → 两次 L3 后第三次 L4、暂停 `RULE_STALE`；横屏广告只被 allowLandscape 场景认出、没有倒计时文字时退化等待、广告页不点“×”。
- `TaskCenterFlowTest`（真实规则 `builtin.kuaishou_lite`）：签到 → 浏览任务 ×2（各上滑 3 次）→ 今日 3/3 → 结束，任务顺序与日志；已签到则跳过签到、列表里没有浏览任务时结束任务。这个测试抓到一个真问题：`tap.expect` 等待期间先处理弹窗会把期望的“签到成功”弹窗当普通弹窗关掉 → 改为先判断条件再处理弹窗。
- `RuleParserRound9Test`、`SceneConditionsTest`（counter/elapsedS/横屏/歧义）、`DailyCountersTest`（跨午夜、7 天、持久化编码）、`GuardRound9Test`（其他 App 不暂停而桌面/本应用暂停、横屏放行、L3 窗口）。

**未做/待验证（真机）**
- 第 9 轮真机验收全部待做：B 类连续 5 次领奖励且计数器 = 5、`dailyMax` 到后自动结束；C 类签到 + 至少 2 个浏览任务；广告时点开广告跳到应用商店，30 秒内回到目标 App；三个 App 各跑 30 分钟，L3 ≤ 2 次、没有 L4；检查调试日志全部 tap 记录没有落在禁点控件上。**在此之前需要先用采样导出核对并修改 B、C 规则的文字**（目前是按常见文字写的草稿）。
- `launch` 在各品牌的后台启动限制仍需真机验证（L2/L3 依赖它）。
- `swipeFeed.dwellS`（内联停留区间）仍未支持（报“第 10 轮”）。


---

## 第 10 轮：规则生产工具（v2.1.0，2026-12-06）

**目标**（`handoff_unified.md` 第 5 节）：把"适配一个新 App"从"读节点 dump 手写 JSON 一天"降到"示教一遍 + 微调一小时"。

**新增：纯逻辑（`tools/`，JVM 可测）**
- `SelectorSuggester`：给定快照里的一个控件，生成能**唯一命中它**的选择器，按稳定性排序：控件 id（写成 `*:id/x` 后缀匹配）→ 文字 / 描述（带数字的文字写成正则，数字部分 `\d+`）→ id + 文字 → 文字 + 同行参照 `nearest`（任务列表里重复的"去完成"）→ 类名 + 唯一父容器 `inside` → 序号 `index`（只在没有稳定候选时给）→ 坐标 `point`（永远最后）。按钮是无文字容器时用里面的文字。**每个候选都在同一快照上回验**：第一个命中的控件点下去必须落在同一个可点击控件上，不通过的丢弃。
- `SelectorJson`：选择器/条件写回规则 JSON（与 `RuleParser` 互逆，有往返单测）。
- `InspectorModel`：检查器要画的框（前台 App 应用窗口里的可点击控件；可选显示文字节点）、按触摸点选最里层的框、信息卡（类名、viewId、文字、描述、边界百分比、标记、路径）。
- `TeachRecorder`（示教状态机）：喂三种事件——每秒一张页面快照、用户开始触摸、`TYPE_VIEW_CLICKED`（带被点控件的 id/文字/描述/边界 + 点击时立刻采的快照）。点击前的页面：优先用点击时的快照（事件到达时页面通常还没切），在里面找不回被点控件就用上一张周期快照。**漏录**：触摸后 2.5 s 内页面明显变化（Activity 变了或文字集合重合度 < 0.5，数字归一，倒计时跳动不算）却没有点击事件 → 记一步 MISSED。只录目标 App（第一次有效点击所在的包），本应用/系统界面/其他 App 的点击忽略；可撤销最后一步。
- `RuleDraftBuilder`：每一步 = 一个场景（`match` = 该页面**独有**的短文字或 id，没有就用独有的 Activity，再没有用占位文字——宁可认不出也不无条件命中）+ `tap`（推荐选择器的第一个）；两步间隔 > 10 s 时在前一步 tap 后加 `waitUntil`（等下一步的页面，超时 = 间隔 × 2，30～180 s）；MISSED 与找不回控件的步骤只生成骨架并用 `_todo` 标出"请手动补规则"；同页面同控件的重复步骤只留一次。草稿一定能通过校验（有单测），默认 `budget.minutes [20, 30]`，计数器/`dailyMax` 由人补。
- `RuleLibrary`：导入前校验（错误一次全部列出、带字段路径）、同 id 判断（导入的 / 内置的）、版本比较（逐段数值比较，`1.10 > 1.9`）、覆盖说明文字。
- `TryMatch`（"用当前屏幕试匹配"）：所选场景 match 是否成立、引擎在该任务全部场景里会认成哪个（含歧义）、每个 tap 命中哪个控件（及其边界，用于高亮）、安全闸门会不会拦（独立实例，只取结论，不点击）。
- `SampleNaming` / `SampleCheck`：采样的目录与文件名直接对应夹具约定 `fixtures/<规则id>/<场景>_<序号>.json`；`SampleCheck` 与 `SceneFixtureTest` 同一判断，采样管理页用它预先显示"放进测试目录能否通过"。

**新增：Android**
- `ToolsOverlay`（规则工具条）：`TYPE_ACCESSIBILITY_OVERLAY` 窗口（盖住整个屏幕、坐标与节点边界一致、不需要额外权限），可拖动；"检查 / 采样 / 录制"都有 3 秒倒计时（切到目标 App）。前台是本应用、系统界面、桌面或未确认时不采集。检查器 = 全屏画框层 + 信息卡（候选选择器各带"复制"）；试匹配结果 = 高亮框 + 结果卡。**工具里没有任何点击目标 App 的代码**（`NoBypassTest` 照常通过）。入口：主界面"规则工具"卡片、悬浮球面板新增的"工具"按钮。
- 示教录制：`SwipeAccessibilityService.setClickEventsEnabled` 在录制期间临时加订 `TYPE_VIEW_CLICKED`、录完即取消（静态配置不变）；触摸开始事件同时转给录制器。运行中不能录制（引擎的自动点击会被录进去）。录完生成草稿存 `files/drafts/`，自动打开规则编辑页并显示需要手动补的步骤。
- `SceneSamples`：采样存 `files/scene_samples/<分组>/<场景>_<n>.json`（最多 200 份），改名/删除/批量导出到"下载/pdd-autoswipe/fixtures/<分组>/"（Android 8/9 写到本应用外部目录）；导出前提示含页面文字。
- `UserRuleStore` + `RuleRepository.parseLayered/loadAll`：导入规则存 `files/rules/<id>.json`；规则库 = 导入的（排前面，同一包名优先）+ 内置的；同 id 的导入规则**遮住**内置规则（删除后恢复）；导入规则校验失败只跳过那一份并写日志，不影响开始运行。
- 页面：`RuleManagerActivity`（列表：名称、版本、包名、来源、会不会点击、启用开关、健康度占位；从文件选择器/剪贴板导入、导出、编辑、删除）、`RuleEditorActivity`（JSON 文本 + 400 ms 防抖实时校验 + 场景下拉 + "试匹配" + 保存；新建时给模板）、`SamplesActivity`。
- `SchedulerController`：改用 `loadAll`；`reloadRules()`（导入/删除后）；`matchEnv(rule)`（引擎与试匹配共用）；**导入的规则一律需要手动启用**（包括只上滑的），内置只上滑规则仍始终启用。

**顺带完成（第 9 轮遗留）**：`swipeFeed.dwellS`（内联停留区间 `[最短, 最长]` 秒，0.3～600）= 方案参数 + 与"自定义上滑间隔"相同的停留覆盖；同一（方案, 区间）复用同一实例。`ActionExecutor` 新增可选的 `dwellFeeds`，不传时行为不变。

**验收对照**
- [x] 单测：检查器生成的选择器"粘进规则后能命中同一控件"——`SelectorSuggesterTest` 在全部夹具（抖音极速版、快手极速版、拼多多、任意视频、5 种弹窗，≥ 3 个不同 App）上，对**每一个**可点击控件的**每一个**候选：写成 JSON → 粘进一条规则用 `RuleParser` 读回 → 在同一页面求值，点到的都是同一个控件；≥ 70% 的控件第一候选是稳定的（id/文字/结构）。
- [x] 单测：采样文件放进测试资源目录后，夹具测试直接读取——每份现有夹具按采样器的写法（`SnapshotJson.encode`）重写到 `fixtures/<规则id>/<场景>_<n>.json`，`EngineTestKit.loadFixture` 读回后指纹/前台/Activity 一致，并被识别为文件名里的场景。
- [x] 单测（示教的 JVM 版本）：一个**新的** B 类假 App（福利中心 → 20 s 广告 → 奖励到账点"关闭"图标），按真实节奏喂事件录一遍 → 草稿通过校验、2 个场景、`waitUntil` 跨过广告 → **人工修改**（关闭后加 `count`、`dailyMax: 3`）→ 交给真正的引擎（`AppRunner` + `Clicker` + `ClickSafety`）跑：**连续 3 次领奖**，点击序列正好是 立即观看/关闭 ×3，没碰"跳过"和"下载App领金币"，没有触发恢复阶梯，任务完成后停止。
- [x] 单测：导入一份有 3 处错误的规则（缺 version、包名是系统界面、引用不存在的场景），错误清单一次列出 3 处并带字段路径。
- [x] 单测：试匹配报告命中/未命中、引擎会认成的场景、tap 命中的控件；"去领取"在"下载App领金币"那一行时报告"安全闸门会拦截"。
- [ ] 真机：检查器在 3 个不同 App 中框出可点击控件，复制的选择器粘进规则后命中同一控件。
- [ ] 真机：用示教录制为一个新的 B 类 App 生成草稿，人工修改后连续完成 3 次领奖；**记录从开始录制到跑通所用的时间**。
- [ ] 真机：导入 3 处错误的规则文件（文件选择器 + 剪贴板各一次），错误清单显示正确；"试匹配"在真机上报告正确。

**测试**：355/355（旧 333 项中 1 项按第 10 轮语义改写：`RuleParserTest` 里 `swipeFeed.dwellS` 从"暂不支持（第 10 轮）"改为"已支持"，第 12 轮的 `ocr:` 仍报暂不支持；其余一项未改；新增 22 项：`SelectorSuggesterTest` 8、`TeachDraftTest` 5、`RuleLibraryTest` 6、`SampleAndTryMatchTest` 3）。测试工具 `RuleRig` 加了可选参数 `extraRules`（不影响已有调用）。`assembleDebug` / `assembleRelease`（R8）通过，仍无网络权限。

**设计选择 / 需要知道的点**
- 工具条用无障碍覆盖层而不是应用悬浮窗：节点边界是屏幕坐标，覆盖层从 (0,0) 开始、盖住状态栏，画框不用换算；也不依赖悬浮窗权限。代价是只有无障碍服务连接时才能用。
- 检查器框出的是"可点击"控件（选择器点下去落在可点击控件上）；要写场景的 `match`，打开"文字节点"看普通文字。
- 漏录检测依赖 `TYPE_TOUCH_INTERACTION_START`（第 4 轮起已订阅）；如果某机型不发这个事件，漏录的步骤不会被自动发现——录制条上每一步都会显示录到了什么，看到少了就手动补。
- 草稿只是起点：match 只保证在"录到的几页"之间独有，没录到的页面（如广告播放页）可能也有同样的文字，保存前用"试匹配"逐个场景核对。
- 导入的规则即使只上滑也默认停用（来源不受控，先看过再开）。

**给下一轮的提醒（第 11 轮：多 App 编排与统计）**
- 规则管理页已有"健康度"占位，第 11 轮按 2.10 填上（场景命中率、expect 失败、L3/L4、未知弹窗）。
- 每日计划需要选"规则 + 任务"：`SchedulerController.ruleSet()` 已包含导入规则，启用状态在 `AppSettings.enabledRules`。
- 真机验收第 7～10 轮仍待做；建议先用本轮的采样工具给抖音极速版/快手极速版采真实夹具，替换第 9 轮的合成夹具。


---

## 第 11 轮：多 App 编排与统计（v2.2.0，2026-12-06）

**目标**（`handoff_unified.md` 第 5 节）：一次开始，按计划依次跑完多个 App 的多个任务；按 App / 按任务统计；规则健康度。

**新增：纯逻辑（JVM 可测）**
- `automation/plan/DayPlan`：`PlanItem`（规则 + **一个**任务 + 本项预算：`minutes` 时长区间、`maxCount` 今日次数上限，均可省略以沿用任务自带的）、`DayPlan`（项、项间等待 `gapS` 默认 5～20 s、`skipUnhealthy` 默认开；增删/上下移/新 id）、`PlanCheck`（规则不存在/未启用/通配规则/任务不存在/范围非法/没有计数器却设次数/**既没有时长也没有次数上限**——会一直跑、后面的项轮不到）、`PlanCheck.derive`（派生规则：只含本项任务、预算按本项覆盖、时长扣掉今天已用的，至少留半分钟收尾）、`DayPlanCodec`（DataStore 里的一行文本，损坏的项丢弃）。
- `automation/plan/PlanProgress`：每项今天的结果（完成/失败/跳过）与已用运行时长，键 = 日期|项id，保留 7 天（单独的 SharedPreferences 文件）。
- `automation/plan/DayPlanRunner`（2.11）：整个计划共用一份 `RunBudget`（会话/休息/总上限/定时停止照常）。每项：今日已完成 → 跳过；检查不过 → 跳过并说明原因；健康度有警告且设置了跳过 → 跳过；今日次数已满/时长已用完 → 记完成、不打开 App；否则（不是第一个打开的 App 时先回桌面、随机等 `gapS`，只在运行中计时、到会话时长照常休息）→ 拉起（失败时提示"请手动打开"，打开后自动继续）→ 新的 `AppRunner.runItem(派生规则)` → 完成记 DONE、**L4 记 FAILED 并接着下一项**、运行结束（停止/上限/异常）保存已用时长后退出。全部处理完：回桌面 → `onPlanDone` → 结束运行。`checkpoint()` 每 30 s 保存当前项已用时长。
- `AppRunner.runItem(rule)`：单项模式——不调用 `budget.start()`；从第一轮起锁定目标 App（前台是别的 App → L2，桌面 → 空转等守卫）；任务全部完成返回 `COMPLETED`（不发"任务完成"、不结束运行）；L4 返回 `FAILED`（不暂停 `RULE_STALE`）；`releasePin()` 在单项模式下不解除锁定（用户切走再切回接着跑）。原 `run()` 路径一行未改。
- `RunObserver`（引擎事件：每轮场景 + 运行中累计时长、恢复级别、`tap.expect` 结果、计数、任务结束、未知弹窗），`AppRunner` 新增可选参数 `observer` / 共享的 `_context` 流 / `planLabel`（悬浮窗/通知最前面显示"计划 2/3"）。`ExecHooks.expectResult` 由 `ActionExecutor` 在 expect 成功/最终失败时调用。
- `stats/AppStats`：`AppStatsTracker`（运行时长按两轮之间"运行中累计时长"的增量记到上一轮的（规则, 任务）名下，项间等待用 `cut()` 排除；自动暂停记到当时的（规则, 任务）；计划项结果）、`AppStatsAggregate.byApp`（统计页汇总）、`AppStatCodec`。`SessionRecord` 增加 `apps` 与 `planned`，`SessionCodec` v2 = v1 + 第 14 个字段；**没有明细的记录仍写 v1**（旧版本能读），v1 行照常解码。新结束原因 `PLAN_DONE`（计划全部完成）。
- `stats/RuleHealth`（2.10）：`DailyMetrics`（按天/规则的整数指标，运行中只改内存、每 30 s 与结束时落盘，保留 7 天）、`HealthRecorder`（命中/未命中轮数、expect 成功/失败、L3、L4、未知弹窗）、`RuleHealth`（警告：expect 失败率 > 30% 且 ≥ 5 次；命中率 < 60% 且 ≥ 50 轮；L4 ≥ 2 次。未知弹窗只提示不判不健康）、`AppVersionCheck`（逐段版本比较；`appVersionHint` 支持 `≥ x` / `>=x` / `x+`；与已确认版本不同或低于最低版本时提示，第一次见到的 App 直接记下不提示）。
- `RunBudget.runningMs()` 扣掉正在进行中的暂停/休息（别的协程定时读取时不把暂停算进去）；对引擎自身的计时没有影响（只在恢复运行后才读）。

**新增：Android**
- `SchedulerController.startPlan()`（"按计划运行"：计划为空/全部不能跑/今天都完成了时给出原因）与 `start(..., plan)`；`RunMode`（按计划 / 当前 App）；`planReports`；`health(rule)`；`versionNotices(rules)` / `acknowledgeVersion(pkg)`（`PackageManager` 读 versionName，确认过的版本存 DataStore）。观察者 = 统计 + 健康度；未知弹窗采样同时计入健康度。运行结束的调试日志新增 `END app=<规则>/<任务> runningMs=… counts=… recoveries=… pauses=… result=…` 每项一行，与统计页逐项对照。
- 通知：计划结束"已自动停止：今日计划已全部执行完，完成 N 项，失败 M 项（App · 任务），跳过 K 项"。
- `PlanEditorActivity`（每日计划页）：列表（标题、预算、今日状态与进度、不能运行的原因（红）、健康度警告（黄））、启用开关、上移/下移/编辑/删除、添加/编辑对话框（选规则 → 选任务（显示规则自带预算）→ 可选时长区间、可选次数上限，保存前检查；未启用的规则可以先加，提示去启用）、项间等待、跳过不健康规则、重新开始今天的计划。拖动排序用上移/下移代替。
- 主界面改版：顶部"今日进度"卡片（计划每一项的计数器/目标与状态、警告、App 版本变化提示 +"知道了"；没有计划时显示任务规则的今日进度与"创建每日计划"）→ 运行控制（**按计划运行** / **只跑当前 App** / 暂停 / 停止）→ 方案与选项 → 权限清单 → 任务规则 → 规则工具 → 更多。
- 统计页：新增"按 App（近 7 天）"卡片（每个 App 运行时长、计数器增加、恢复阶梯各级次数、自动暂停次数、多任务时逐任务、健康度摘要与警告）；每条运行记录展开后显示各项明细。规则管理页的"健康度占位"换成真实健康度与版本变化提示。
- `CounterPrefs` 可指定文件名（`plan_progress`、`rule_health`）；`AppData` 新增 `plan`（`day_plan`）与 `appVersions`（`app_versions_ack`）。

**设计选择 / 与交接书不同或更具体的地方**
- **一项 = 一个任务**（交接书"App + 任务 + 预算"）：多个任务就加多项，排序更灵活（如 快手签到 → 抖音看广告 → 快手浏览）。
- 计划项的结果按"结束那一刻的日期"记录。跨午夜时：按天计数器在午夜自然归零，次数型任务在新的一天继续领到上限，然后记为新一天"已完成"。
- 已完成的项当天不重跑；**失败/跳过的项再次开始时会重试**（用户可能刚修好规则、打开了开关）。
- 计划的第一项前面不等待，也不回桌面；项间先回桌面再等（交接书"每项结束后回桌面，等待随机 5～20 秒，再拉起下一项"）。任务入口里自己也有 `launch` 的规则会被拉起两次（已在前台时只是带到前台，无副作用）。
- 健康度只用于"按计划运行"的默认跳过与界面警告；"只跑当前 App"不受影响（用户明确选了这个 App）。
- 健康度低于阈值的判断需要最少样本（expect ≥ 5 次、识别 ≥ 50 轮），避免新规则跑了几轮就被跳过。

**测试**：376/376（旧 355 项**一项未改**，新增 21 项）。
- `DayPlanRunnerTest`（8，真实内置规则 + 多 App 假手机 `FakeDevice` + 虚拟时间）：
  - **验收**：计划 3 项（抖音极速版看广告 → 快手极速版浏览任务（假 App 一直是认不出的空白页）→ 拼多多上滑 1 分钟），结果第 1、3 项完成、第 2 项 L4 记为失败（两次 L3 后第三次放弃），整体正常结束（已停止，没有 `RULE_STALE` 暂停）；拉起顺序、项间回桌面与 5～20 s 等待、最后回桌面、今日进度、按 App 统计（计数、L3/L4、拼多多约 1 分钟）、健康度 L4 计数。
  - **验收**：23:59:50 开始的计划跨过午夜——12 月 6 日的计数保持 2，12 月 7 日从 0 领到本项上限 3，"已完成"记在 12 月 7 日。
  - 昨天的"已完成"不影响今天；**进程被杀后重开**（同一份持久化数据）：已完成的项不再打开、做到一半的项只跑剩下的时长、今日计数器保留；手动暂停 2 分钟（期间切到桌面再切回）后继续，不重新拉起、不重跑入口、暂停不计入运行时长；不能运行的项逐条说明原因跳过（通配、没有预算、规则不存在、健康度低、未启用），一个都没打开时不回桌面；今日次数已满的项不打开 App；关闭"跳过不健康规则"时照常运行；拉起失败 → 提示手动打开 → 用户打开后继续。
- `PlanAndStatsTest`（13）：计划编码往返/损坏行/重复 id；编辑操作；`PlanCheck` 各条；`derive`（覆盖、沿用、扣除已用、至少半分钟、用完）；计划进度（按天、重开、7 天、重置今天不影响昨天）；结束通知摘要；"计划 2/3"上下文；统计归属（时长增量、项间等待排除、暂停/恢复/计数）；SessionCodec v2 往返 + v1 兼容 + 无明细仍写 v1；按 App 汇总；健康度阈值、样本下限、7 天窗口、落盘；版本提示；今日进度行。
- `assembleDebug` / `assembleRelease`（R8）通过，仍无网络权限。

**未做/待验证（真机）**
- [ ] 计划包含第 9 轮的 3 个 App（拼多多、抖音极速版、快手极速版），一次开始后无人工介入跑完全部预算（**前提**：B、C 两条规则先用采样工具核对真实文字，见第 9、10 轮）。
- [ ] 运行中手动暂停、切走、切回、继续，计划进度不丢；进程被杀后重开，当天计数器与计划进度保留（单测已覆盖逻辑，真机确认 SharedPreferences 落盘时机）。
- [ ] 统计页数据与调试日志一致（抽查 3 项：统计页"按 App"/运行记录明细 ↔ 日志 `END app=` 行）。
- [ ] 各品牌后台拉起 App 的限制（项间切换依赖 `launch`，失败时会提示手动打开）。

**给下一轮的提醒（第 12 轮：视觉兜底）**
- OCR 命中的点击同样要计入 `RunObserver`（expect/恢复）与健康度；`ocr:` 选择器在计划项里与节点选择器一视同仁。
- 计划里如果有横屏广告的 App，守卫的横屏放行仍按"前台 App 的规则"判断，计划项的派生规则与原规则同 id，行为一致。

## 第 12 轮：视觉兜底（Android 11+，v2.3.0，2026-12-06）

**目标**（`handoff_unified.md` 第 5 节 / 2.12）：覆盖节点树里拿不到内容的页面（WebView 活动页、自绘广告）。

**新增：纯逻辑（JVM 可测，`vision/` 与引擎接入）**
- `vision/VisionModel`：`OcrLine`（文字 + 屏幕像素框 + 词块）、`OcrResult`、`GrayImage`（缩小灰度图 + 换算比例）、`VisionFrame`（一帧截图：灰度图截图时算好，**OCR 按需执行并在帧内缓存**）、`VisionSource`（截图来源接口）、`VisionThrottle`（两次截图 ≥ 1 s；连续失败 3 次冷却 1 min）、`VisionStats`（截图次数/失败、OCR 次数与平均/最大耗时、模板比对命中、内存峰值 → 运行结束一行 `VISION …` 日志，不含任何文字）。
- `vision/OcrSelector`：`preset: "ocr:<文字>"`（包含）与 `preset: "ocr"` + `text` / `textAny` / `textContains` / `textRegex`（OCR 版本）+ `region` / `index`。比较前去空白；`textRegex` 先原文后去空白；整行/词块全等取其框，包含/正则把点击框**收窄到命中的几个字**（有词块按词块，否则按字宽比例）；命中按阅读顺序排序。
- `vision/CloseIconTemplate`："×"灰度模板比对（不引入 OpenCV）：候选区域 = 弹窗卡片右上角 / 卡片正下方（与节点版 `closeIcon` 位置条件一致），没有弹窗时屏幕右上 30%；6 种尺寸 × 2 种笔画粗细的二值对角线模板，NCC 用积分图 + 只累加笔画像素。判定：整体 |NCC| ≥ 0.55、两条对角线各自 ≥ 0.35 且符号一致（排除"/"）、窗口对比度足够、左右隔一格的窗口都"安静"（排除一行文字里形似"文""义"的字，同时放过圆圈里的"×"）。
- `ScreenSnapshot`：新增 `vision` 来源（构造参数放在 `loader` 之前，旧代码的尾随 lambda 写法不受影响）、`visionFrame()`（**同一快照至多截一次图**）、`loadedFrame`、`ocrLines()`、`textSparse()`（带文字节点 < 3 个）；`ScreenSnapshot.of(frame = …)` 给测试用。`SnapshotFingerprint.of(snapshot, limits)`：快照已做过 OCR 时把识别文字算进指纹（自绘页面节点不变、画面在变时看门狗不误判），不会为了算指纹去截图。
- `SelectorEvaluator`：`TapTarget.Visual`（框 + 来源 OCR/TEMPLATE + 命中行）；`ocr:` 选择器走 OCR（视觉不可用 = 不命中）；`ocrFallback`（规则 `defaults.ocrFallback`，默认关）且节点树几乎没有文字时，只含文字字段的选择器改用 OCR（`exists` 与 `tap` 都生效，经 `MatchEnv.ocrFallback`）；`target()` 里的 `closeIcon` 节点找不到时走模板兜底（**只在要点击时**，条件判断里不截图）；OCR 行落在本应用悬浮窗/无障碍覆盖层里的一律剔除（悬浮窗上"看广告 · 广告播放中"不能被 `ocr:看广告` 当成目标）。
- `ClickSafety.checkVisual`（视觉目标的安全闸门，比节点更保守）：前台包名；目标中心处**最上层窗口**必须是前台 App 的应用窗口（取不到窗口信息就不点）；禁点词检查 OCR 命中的**整行**、与目标框相交的 OCR 行、与目标框相交的节点自身文字、中心处可点击控件（不是整页容器时）的整棵子树；非关闭类目标再看目标框四周放大一半的 OCR 行与**同一水平带**上的其他 OCR 行（"下载XX领金币 …… 去完成"不点）；关闭类（模板"×"、"以后再说/关闭/跳过…"）不看邻居（升级弹窗里"以后再说"旁边就是"立即下载"），同一 OCR 行里有别的词时只看命中的词；频率上限照常。`ApprovedTap` 仍只有**一处**签发（节点与视觉两条路径共用私有 `approve()`，`NoBypassTest` 不变）。视觉点击没有节点：`nodePath = null`，执行器走手势点按（悬浮窗禁区、守卫发前确认照常）。
- `PopupHandler` 第 3 层：节点"×"找不到时，**只对"确定的"弹窗形态**（独立窗口/Dialog 类名）做模板兜底；"居中卡片"只是几何推测，不为它截图。
- `RuleParser`：`ocr` / `ocr:<文字>` 预设的校验（只能与文字字段 + region/index 组合、不能作参照控件、`ocr:` 后不能为空、单独的 `ocr` 至少一个文字字段）；`defaults.ocrFallback`；用到视觉时警告一次"需要 Android 11+"。`Rule.allSelectors()` / `Rule.usesVision`。
- `SnapshotJson`：可选字段 `ocr`（行 + 框 + 词块）。采样附带截图时写入，夹具里有它时快照就带 OCR 结果；格式号不变，旧版本读到会忽略。

**新增：Android**
- 依赖 `com.google.mlkit:text-recognition-chinese:16.0.1`（内置模型，离线，不依赖 Play 服务）。清单用 `tools:node="remove"` 去掉它传递带进来的 `INTERNET` / `ACCESS_NETWORK_STATE`（已核对 datatransport 2.2.6 字节码：调度与上传都在 `SafeLoggingExecutor` / `DefaultScheduler` 的 `catch (Exception)` 里，排不上任务不会崩）；`abiFilters` 只保留 `arm64-v8a` / `armeabi-v7a`。
- 无障碍配置 `canTakeScreenshot="true"`；服务描述补充"Android 11+ 找不到目标时临时截屏、本机离线识别、不保存截图"。
- `vision/Screenshots`（`takeScreenshot` 同步封装，后台线程、超时 2.5 s、错误码转中文说明，`NO_ACCESSIBILITY_ACCESS` 提示"关闭再重新开启一次无障碍服务"）、`vision/ScreenshotVisionSource`（频率控制、方向不一致时不用、同一时间只持有一张全尺寸位图：OCR 后立即回收，否则下次截图/结束时回收；每次截图/OCR 写 `vision shot` / `vision ocr lines=… ms heapMb=…` 日志）、`vision/MlKitOcr`（识别器按需创建、运行结束释放；初始化/ABI 失败不崩溃，记原因）、`vision/RunVision`（一次运行一个；服务重连换实例）、`VisionSupport`（状态与降级提示）。
- `SchedulerController`：运行时快照带视觉来源；结束时写 `VISION shots=… fails=… shotAvgMs=… ocr=… ocrAvgMs=… ocrMaxMs=… template=命中/次数 heapPeakMb=…` 并释放。
- 规则工具：工具条"采样+截图"（API 30+；先藏起工具条再截，json 写入 OCR、同名 `.png` 另存；改名/删除/导出跟着走）；"试匹配"带视觉（能检查 `ocr:` 选择器与模板兜底）；采样管理页显示"含截图"，导出确认框与结果提示"截图可能包含昵称、头像、余额等个人信息"。
- 主界面权限清单下新增"视觉兜底"状态卡片（Android 8～10：不可用的降级提示；11+：可用或最近一次截图/OCR 的问题）；规则管理页对用到视觉的规则标注，Android 8～10 上黄字提示。
- 点击测试页：新增两块 Canvas 自绘按钮（`clearAndSetSemantics`，节点树里没有文字）；自动测试第 7 项 `ocr:领取奖励` 截图识别并点中（计数 +1）、第 8 项 `ocr:立即下载` 被安全闸门拦截并暂停；结束时显示本次的 `VISION` 统计行。
- CI：无网络权限检查改为检查**最终 APK**（debug + release，`aapt2 dump permissions`），源清单只允许 `tools:node="remove"` 形式；新增 APK 体积输出。

**APK 体积**（release，R8，本机构建）：v2.2.0 = 1.78 MB → v2.3.0 = **22.18 MB（+20.4 MB）**：OCR 原生库 17.0 MB（arm64-v8a 11.1 + armeabi-v7a 6.8，不压缩存放）、模型 1.8 MB、dex +0.3 MB。不加 ABI 过滤时为 45.3 MB。已写进 README。

**设计选择 / 与交接书不同或更具体的地方**
- `textRegex` 的 OCR 版本写成 `{ "preset": "ocr", "textRegex": … }`（文字字段 + `preset: "ocr"`），`ocr:<文字>` 是"包含"的简写；比单独再造一套 `ocrRegex` 字段少。
- `ocrFallback` 默认关：交接书"节点树为空/极少时触发"做成规则级开关，避免老规则在空白加载页上每轮截图。显式 `ocr:` 选择器不受开关影响。
- 模板兜底不在条件（`exists`）里做，只在要点击时；全局弹窗拦截只对强弹窗形态做。
- "×"模板命中的点击视为关闭类（不看邻居），但仍检查目标框里的 OCR 文字与节点文字。
- 采样截图存 PNG（无损，夹具可再加工），每份约几百 KB～1 MB；采样总数上限 200 不变。

**测试**：426/426（旧 376 项中只有 `RuleParserTest` 里 2 处"`ocr:` 必须报暂不支持（第 12 轮）"的断言随功能落地改为"已接受/组合非法时报错"，其余一项未改；新增 50 项）。
- `CloseIconTemplateTest`（12，合成截图）：卡片右上角深色细"×"、遮罩上浅色粗"×"、卡片下方圆圈"×"、浅灰低对比"×"、无弹窗只搜屏幕右上角（左上角的不找）、空卡片、一行形似"×"的字、单条斜线、"+"号、区域优先级、区域位置、耗时上限。
- `OcrSelectorTest`（9）：包含/阅读顺序、包含收窄点击框、整行与词块全等、去空白、`textRegex`（原文/去空白/整行）、组合、`region` / `index`、词块收窄、辅助函数。
- `VisionThrottleTest`（4）：最小间隔、失败冷却与成功清零、统计日志格式、帧内 OCR 只跑一次。
- `VisionEngineTest`（20，含夹具 `fixtures/_vision/`）：节点树里没有的"领取"用 `ocr:` 找到并放行（手势点按、日志不含文字）；**夹具验收：OCR 认出"立即下载"被拦截**；同一行说明含"下载"的"去完成"被拦截；悬浮窗文字不当目标；升级弹窗"以后再说 立即下载"同一 OCR 行——"以后再说"放行、"立即下载"拦截；目标在系统窗口下/没有窗口信息时拦截；目标处节点含禁点词时拦截；频率上限；普通选择器一张图都不截；一个快照至多截一次；没有视觉时 `ocr:` 不命中；`ocrFallback` 的触发条件（开关、只含文字字段、节点稀疏、场景条件）；`closeIcon` 模板兜底定位与放行；`PopupHandler` 对强弹窗模板兜底直接点、不按返回；模板命中处 OCR 有"下载"时拦截；场景用 OCR 识别、没有截图时落到下一个场景；指纹含 OCR；json 往返与旧夹具兼容；内置规则不用视觉。
- `RuleParserRound12Test`（5）：各种合法写法与 Android 11+ 提示只出现一次；非法组合/空文字/参照控件/未知预设；`ocrFallback`；`closeIcon` 不算用到视觉；内置规则。
- `assembleDebug` / `assembleRelease`（R8）通过；两个 APK 的 `aapt2 dump permissions` 都没有网络权限。

**未做/待验证（真机）**
- [ ] 找一个节点树里看不到"领取"按钮文字的真实页面，用 `ocr:领取` 规则成功点击（**可先用点击测试页第 7 项**：Canvas 自绘、节点里没有文字，同一条截图 → OCR → 安全闸门 → 手势点按路径）。
- [ ] 单轮 OCR 耗时、内存峰值：看调试日志 `vision ocr … ms heapMb=…` 与结束行 `VISION … ocrAvgMs ocrMaxMs heapPeakMb`；连续运行 30 分钟（规则里放一个每轮都要 OCR 的场景）确认 `heapMb` 没有持续上涨。
- [ ] OCR 识别到"立即下载"时被拦截：点击测试页第 8 项（单测已用夹具覆盖）。
- [ ] 从 v2.2 覆盖升级后截图能力是否需要重开无障碍服务（Redmi R70 与一台 Android 14+ 各试一次；若报 `NO_ACCESSIBILITY_ACCESS`，主界面会提示）。
- [ ] 横屏激励广告上的截图方向（`ScreenshotResult` 的缓冲区方向）：方向不一致时引擎不用这张图（日志 `orientation mismatch`），需真机确认横屏下是否能正常 OCR。
- [ ] 去掉网络权限后 ML Kit 首次初始化、长时间运行没有异常日志（datatransport 遥测排不上任务应被库内部吞掉）。
- [ ] "×"模板在真实弹窗上的命中率与误点：先在"试匹配"里看高亮位置，再开启运行。

**给下一轮的提醒（第 13 轮：长稳与收尾）**
- 长稳测试时打开调试日志，关注 `VISION` 行的 `heapPeakMb` 与 `ocrMaxMs`；OCR 很慢（> 1.5 s）的机型可考虑把 OCR 输入缩到短边 1080 再识别。
- 混淆版本回归时务必实测一次 OCR（ML Kit 自带 consumer 规则，本轮 R8 构建通过，但未在真机上验证混淆包的 OCR）。
- 《规则格式 v1 参考》要写进 `ocr` / `ocr:` 预设、`defaults.ocrFallback`、`closeIcon` 的模板兜底与快照 json 的 `ocr` 字段。

## 第 13 轮：长稳与收尾（v2.3.1，2026-12-06）

**目标**（`handoff_unified.md` 第 5 节）：多 App 连续 2 小时稳定、耗电可量化、被系统杀后有通知；README 与《规则格式 v1 参考》；混淆版本回归核心验收项。

**新增：纯逻辑（JVM 可测，`monitor/`）**
- `DeviceHealth`：`DeviceSample`（Java 堆、原生堆、PSS、线程数、文件句柄数、电量、充电、电池温度）、`DeviceGuardConfig`（低电量停止默认 15%、过热暂停默认 45 ℃，0 = 关闭）、`DeviceProtection`（过热：运行中或非 sticky 自动暂停 → `OVERHEAT`；降到阈值 -3 ℃ 且已暂停 ≥ 3 分钟 → 自动恢复，只有它能恢复 `OVERHEAT`；低电量：未充电、连续 2 次采样 → 停止；读不到温度/电量不动作）、`LongRunReport`（预热 10 分钟后的内存线性回归斜率、未充电时段的每小时耗电、线程/句柄上涨、最高温度、过热次数、低电量停止 → 结论列表；`LONGRUN …` 日志行）、`LongRunCodec`（一行一份，保留 20 份）、`SampleBuffer`（最多 1440 个样本，超出隔一个丢一个，保留最后一个）。
- `ExitHistory`：`ExitReasons`（`ApplicationExitInfo.REASON_*` → 中文原因、是否异常、处理建议）、`ExitHistoryLogic`（只取上次看过之后的新记录、合并保留 10 条）、`CrashRecorder.summarize`（线程名 + 异常类型链 + 本应用前 12 帧，消息截断 120 字）。
- `SelfTest`：本机自检的 10 项纯逻辑检查（内置规则与全局弹窗库、规则解析与错误清单、场景匹配与 `nearest`、安全闸门逐词/放行/系统界面/频率、快照 json 往返、统计/计划/长稳报告编码往返、按名字持久化的枚举、倒计时 6 种写法、合成图上的"×"模板、设备保护），单测里用真实内置规则整套跑一遍。
- `AutoPauseReason.OVERHEAT`（sticky：守卫不恢复、不覆盖）、`EndCause.LOW_BATTERY`、`StopCause.BATTERY`。

**新增：Android**
- `DeviceProbe`（电池粘性广播、`Debug.getPss`、`/proc/self/task`、`/proc/self/fd`）；`SchedulerController.runDeviceMonitor`：每 30 s 采样、每 5 分钟写 `HEALTH` 日志、执行设备保护（过热暂停的说明显示在主界面/悬浮窗/通知，低电量停止发"已自动停止"通知）；运行结束 `finishLongRun` 写 `LONGRUN` 并保存（≥ 1 分钟的运行）。
- `PddApp`：最先安装 `CrashRecorder`（同步写 SharedPreferences + `DebugLog.writeSync`，再交还系统默认处理）；启动时 `ExitHistory.check`（Android 11+，第一次只记时间点，之后每条新记录写 `exit reason=…` 日志，异常的保存）；`onTrimMemory` 日志带内存。
- `RunGuardian`：断线/进程被杀提醒追加"系统记录的原因：…。建议：…"或"原因：应用崩溃"（只看本次运行开始之后的记录）。
- 统计页新增"长稳与设备保护"卡片（`StabilityCard`）：阈值编辑、运行中实时电量/温度/内存、最近 5 份长稳报告、异常退出与崩溃记录、清除、"运行自检"。
- `SelfTestActivity`：10 项纯逻辑检查 + 离线 OCR（Canvas 画"领取奖励 / 立即下载"→ ML Kit 识别 → 禁点词命中）；结果写 logcat（`PddSelfTest`）与调试日志。
- 主界面：过热暂停显示"降温后会自动继续"而不是"这类暂停不会自动继续"。

**混淆版回归（重要发现）**
- 在模拟器（Android 16 / API 36，arm64）上安装 **release（R8）APK** 跑自检：10 项逻辑检查全部通过，但**离线 OCR 失败**：`NullPointerException … in method 'zz3 zv3.b(rn)'`（映射：`com.google.mlkit.vision.text.internal.zzn` 读 `zzo/zzp` 的字段为 null）。同一台机器上 debug APK 的 OCR 正常（150 ms）。即 **v2.3.0 正式版的 OCR 在真机上不可用**（`ocr:` 选择器、点击测试页第 7/8 项都会失败），第 12 轮只验证了 R8 构建通过、没在真机上跑混淆包。
- 原因：AGP 9 默认 R8 full mode，ML Kit 的组件注册（清单 meta-data + 反射）与 visionkit 原生库（JNI 按名字访问字段）被优化/改名。修复：`proguard-rules.pro` 保留 `com.google.mlkit.**`、`com.google.android.libraries.vision.**`、`com.google.android.gms.internal.mlkit_vision_**`、`com.google.android.gms.dynamite.descriptors.**`、`com.google.firebase.components.**`。修复后 release 自检 **11/11 通过**（OCR 68 ms），APK 22.21 → 22.37 MB（+0.16 MB）。
- kotlinx.serialization：只用 `JsonElement` 树、不用编译器插件与反射，混淆后规则解析/快照 json 自检通过，不需要额外规则（与第 7 轮判断一致）。

**模拟器实测（release 包）**
- 过热：开始运行后 `dumpsys battery set temp 470` → 30 秒内"自动暂停：手机温度过高 · 电池温度 47.0 ℃，已暂停降温……"（主界面与通知）；`set temp 380` 后约 3 分钟自动恢复（随后守卫因前台是本应用改为"已离开视频应用"，符合预期）。
- 低电量：`dumpsys battery unplug; set level 10` → 开始运行 31 秒后停止，通知"已自动停止：电量低于 15% 且未充电……"。**实测发现**：模拟器拔电后 `EXTRA_STATUS` 仍报"充电中"，最初按 status 判断充电导致低电量保护不生效；改为只看 `EXTRA_PLUGGED`（AC/USB/无线）后通过。
- 统计页"长稳与设备保护"卡片显示正常；release 包自检 11/11。
- 其余见下方"未做/待验证"。

**文档**
- 新增 `docs/RULE_FORMAT_v1.md`《规则格式 v1 参考》：与 `RuleParser` 逐字段对齐（顶层、defaults、任务、场景、8 种条件、13 种动作与修饰字段、选择器全部字段与取值范围、`closeIcon` / `learned:` / `ocr` / `ocr:` 预设、弹窗、恢复、安全闸门、快照 json 含 `flags` 与 `ocr`、校验项）。
  - **与交接书 2.4 不同**：`nearest` 的方向——选择器本身是要点的目标，`nearest` 是参照物。交接书样例 `{ "textRegex": "^看广告…", "nearest": { "text": "去完成" } }` 点到的是说明文字；正确写法是 `{ "text": "去完成", "nearest": { "textRegex": "^看广告…" } }`（内置规则本来就是这样写的，自检样例一开始照交接书写反了，被自检抓到）。
- README：长稳与设备保护、长稳测试做法、适配新 App 的完整流程、常见问题（规则失效怎么办、未知弹窗怎么补、被系统杀、正式版 OCR）、APK 体积表。

**测试**：442/442（旧 426 项一项未改，新增 `LongRunTest` 16 项：过热暂停/恢复（阈值、3 分钟、读不到温度、中途关闭保护）、低电量（连续两次、回升重计、充电、关闭、读不到）、配置校验、平稳 2 小时、泄漏（含预热排除、线程上涨）、充电时段排除与样本不足、报告编码与保留 20 份、样本缓冲上限、日志格式、退出原因、新记录筛选与合并、崩溃摘要、自检通过/失败不抛出）。`assembleDebug` / `assembleRelease` 通过；release APK 仍无任何网络权限，签名证书不变。

**未做/待验证（真机）**
- [ ] 两台真机（Redmi R70 + 一台 Android 14+）各按完整计划连续运行 2 小时：无崩溃；统计页长稳报告"平稳"（内存斜率 < 20 MB/时、线程/句柄不上涨）；被系统杀后通知里有原因。
- [ ] 耗电：记录长稳报告的每小时耗电（不充电），对照系统电池统计里本应用的排名。
- [ ] 真机 release 包"运行自检"11/11（重点：离线 OCR），并复跑点击测试页第 7、8 项。
- [ ] 混淆包回归第 7～12 轮核心验收：上滑行为、点击 + 安全闸门（点击测试页 1～8 项）、弹窗拦截、恢复阶梯、按计划运行、规则导入/试匹配。
- [ ] 真机上过热（游戏后/充电中运行）与低电量停止各触发一次，看提醒文字与自动恢复。

**给后续的提醒**
- 以后任何新依赖（尤其带原生库或反射的）都要在**正式版**上跑一次"运行自检"；自检失败比单测更早暴露混淆问题。
- `uiautomator dump` 会挂起其他无障碍服务：自动化测试本应用时请用截图 + 坐标，否则状态会变成"无障碍已断开"。
