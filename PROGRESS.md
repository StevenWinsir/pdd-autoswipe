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
