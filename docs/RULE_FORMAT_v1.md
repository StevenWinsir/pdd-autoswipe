# 规则格式 v1 参考

> 适用版本：pdd-autoswipe v2.3.1 起（`schema: 1`）。本文与 `rules/RuleParser.kt` 的实际实现逐字段对齐，取代 `handoff_unified.md` 第 2.4 节里"字段名为建议"的样例。
> 规则只能本地导入（文件选择器 / 剪贴板），应用没有网络权限。
> 以 `_` 开头的字段（如 `_comment`）在任何层级都会被忽略，可以用来写注释。

---

## 1. 文件结构

一个 App 一份 JSON 文件。内置规则在 APK 的 `assets/rules/`，导入的规则在应用私有目录 `files/rules/`。同 id 时导入的规则覆盖内置规则；同一个包名有多份规则时，导入的优先。

```json
{
  "schema": 1,
  "id": "example.video.lite",
  "name": "示例视频极速版",
  "version": "2026.12.06",
  "packages": ["com.example.video.lite"],
  "appVersionHint": "≥ 12.3",
  "defaults": { "tickMs": [500, 900], "allowLandscape": false, "globalPopups": true, "ocrFallback": false,
                "capture": { "maxDepth": 30, "maxNodes": 1500 } },
  "tasks":   [ ... ],
  "scenes":  [ ... ],
  "popups":  [ ... ],
  "recovery": { "unknownSceneMaxS": 20, "sameSceneMaxRepeat": 6 }
}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `schema` | ✓ | 固定为 `1` |
| `id` | ✓ | 只能用字母、数字、`.` `_` `-`；全库唯一 |
| `name` | ✓ | 界面显示名，不能为空 |
| `version` | ✓ | 任意非空字符串；导入同 id 规则时用来提示覆盖 |
| `packages` | ✓ | 目标包名数组，至少一个；不能是系统界面/桌面/本应用；`"*"` = 任意视频 App（只有内置 `builtin.any_video` 这样用） |
| `appVersionHint` |  | 适配的 App 版本，支持 `≥ x`、`>=x`、`x+`；App 低于该版本或版本变化时主界面提示 |
| `defaults` |  | 见下表 |
| `tasks` | ✓ | 任务数组，见第 2 节 |
| `scenes` | ✓ | 场景数组，见第 3 节 |
| `popups` |  | App 专属弹窗，见第 6 节 |
| `recovery` |  | 恢复阶梯参数，见第 7 节 |

`defaults`：

| 字段 | 默认 | 范围 | 说明 |
|---|---|---|---|
| `tickMs` | `[500, 900]` | 100～10000 | 两轮"看一眼屏幕"之间的随机间隔（毫秒） |
| `allowLandscape` | `false` |  | 横屏时不暂停（场景可单独覆盖） |
| `globalPopups` | `true` |  | 是否启用全局弹窗库 `_global_popups.json` |
| `ocrFallback` | `false` |  | 节点树几乎没有文字（带文字节点 < 3 个）时，只含文字字段的选择器改用截图 OCR（Android 11+） |
| `capture.maxDepth` | 30 | 1～100 | 节点树采集深度上限 |
| `capture.maxNodes` | 1500 | 10～5000 | 节点数上限 |

区间写法：凡是"区间"的字段都可以写 `[最小, 最大]` 或单个数（最小 = 最大）。

---

## 2. 任务（tasks）

```json
{ "id": "reward_ads", "name": "看广告领奖励",
  "entry": [ { "launch": true }, { "tap": { "text": "赚钱" }, "optional": true } ],
  "budget": { "counter": "ad_reward", "dailyMax": 10, "minutes": [30, 40] },
  "scenes": ["task_center", "ad_playing", "ad_done", "reward_dialog"] }
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `id` | ✓ | 规则内唯一 |
| `name` |  | 默认 = id |
| `scenes` | ✓ | 本任务用到的场景 id，至少一个 |
| `entry` |  | 进入任务起点的动作序列（任务开始和 L3 重启后执行）；**不能**用 `swipeFeed` / `finishTask` / `waitCountdown` |
| `budget.minutes` |  | 本任务运行时长区间（分钟，0.5～1440） |
| `budget.counter` + `budget.dailyMax` |  | 今日计数上限（1～10000），两者必须同时给出；计数器必须由某个 `count` 动作产生 |

`budget` 至少要有 `minutes` 或 `counter + dailyMax`。一份规则多个任务时按顺序执行。

---

## 3. 场景（scenes）

```json
{ "id": "ad_playing", "priority": 30, "allowLandscape": true, "popups": true,
  "match": { "any": [ { "activity": "*RewardVideoActivity" }, { "exists": { "textRegex": "\\d+\\s*[sS秒]" } } ] },
  "actions": [ { "waitCountdown": { "textRegex": "(\\d+)\\s*[sS秒]", "extraS": [1, 3], "maxS": 90 } } ] }
```

| 字段 | 必填 | 默认 | 说明 |
|---|---|---|---|
| `id` | ✓ |  | 规则内唯一 |
| `priority` |  | 0 | 多个场景同时命中时取最大的；同优先级取先出现的并记"歧义"日志 |
| `allowLandscape` |  | 沿用 `defaults` | 横屏不暂停（激励广告常横屏） |
| `popups` |  | `true` | 是否在本场景先做弹窗拦截 |
| `match` |  | 总是命中 | 条件，见第 4 节 |
| `actions` | ✓ |  | 动作序列，至少一个，见第 5 节 |

每一轮的顺序：闸门 → 采集快照 → 前台检查 → **弹窗拦截** → 场景识别 → 执行动作 → 看门狗记录。

---

## 4. 条件（match / cond / until）

每个条件对象**只能有一种**类型：

| 条件 | 写法 | 说明 |
|---|---|---|
| `all` | `{ "all": [条件, …] }` | 全部满足 |
| `any` | `{ "any": [条件, …] }` | 任一满足 |
| `not` | `{ "not": 条件 }` | 取反 |
| `exists` | `{ "exists": 选择器 }` | 页面上存在命中选择器的控件（`ocr:` 选择器则看截图文字） |
| `activity` | `{ "activity": "*RewardVideoActivity" }` | 最近一次窗口状态事件的类名，`*` 通配 |
| `counter` | `{ "counter": { "name": "ad", "lt": 10 } }` | 今日计数器，`lt` / `gte` 至少一个 |
| `elapsedS` | `{ "elapsedS": { "gte": 20 } }` | 当前场景已连续命中的秒数（0～3600） |
| `setting` | `{ "setting": "ignorePageType" }` | 本应用的布尔设置（目前只有 `ignorePageType`，内置规则用） |

---

## 5. 动作（actions）

每个动作对象**只能有一种**动作类型；`optional`、`expect`、`timeoutS` 是修饰字段，只能用在 `tap` 上。

| 动作 | 写法 | 说明 |
|---|---|---|
| `swipeFeed` | `{ "swipeFeed": {} }` / `{ "swipeFeed": { "profile": "快速" } }` / `{ "swipeFeed": { "dwellS": [3, 8] } }` | 拟人上滑 + 停留节奏（v1 行为）。`profile` = 已保存的方案名（不写 = 当前方案）；`dwellS` = 内联停留区间（0.3～600 秒） |
| `swipe` | `{ "swipe": { "dir": "up", "distancePct": 40 } }` | 单次滑动；`dir` = up/down/left/right；距离 5～90%，默认 40 |
| `tap` | `{ "tap": 选择器, "optional": true, "expect": ["ad_playing"], "timeoutS": 8 }` | 点击（**必经安全闸门**）。`optional` = 找不到就跳过；`expect` = 点后 `timeoutS`（1～120，默认 8）秒内应进入的场景，失败重试一次再交给恢复阶梯 |
| `wait` | `{ "wait": [0.8, 2.0] }` | 随机等待（秒，> 0，≤ 3600） |
| `waitUntil` | `{ "waitUntil": { "cond": 条件, "timeoutS": 30, "onTimeout": "recover" } }` | 等到条件成立；`timeoutS` 必填（1～600）；`onTimeout` = `recover`（默认，交给恢复阶梯）/ `continue` / `finishTask` |
| `waitCountdown` | `{ "waitCountdown": { "textRegex": "(\\d+)\\s*[sS秒]", "extraS": [1, 3], "maxS": 90 } }` | 从页面文字解析剩余秒数，等"秒数 + extraS"，最长 `maxS`（必填，1～600）；`textRegex` 可省略（用内置写法：`15s`、`15 秒`、`00:15`、`15秒后可领取` 等）；解析不到时退化为等下一个场景 |
| `back` / `home` / `launch` | `{ "back": true }` | 返回 / 回桌面 / 拉起本规则的 App（值写 `true` 或 `{}`） |
| `count` | `{ "count": "ad_reward" }` | 今日计数器 +1（按天持久化，保留 7 天） |
| `ifExists` | `{ "ifExists": { "cond": 条件, "then": [...], "else": [...] } }` | 分支 |
| `repeat` | `{ "repeat": { "times": 3, "do": [...] } }` 或 `{ "repeat": { "until": 条件, "do": [...] } }` | `times` 与 `until` 二选一；内部最多 50 次 |
| `finishTask` | `{ "finishTask": true }` | 结束当前任务（如出现"今日已领完"） |

---

## 6. 选择器（Selector）

一个选择器里的字段**全部满足**才算命中：

| 字段 | 说明 |
|---|---|
| `id` | viewId；`*:id/xxx` 后缀匹配（不同版本包名前缀会变） |
| `text` / `textAny` / `textContains` / `textRegex` | 文字：精确 / 任一（非空数组） / 包含 / 正则 |
| `desc` / `descRegex` | contentDescription 精确 / 正则 |
| `cls` | 类名后缀，如 `ImageView` |
| `clickable` / `editable` / `scrollable` | 布尔标记 |
| `region` | 占屏百分比 `[左, 上, 右, 下]`，如 `[60, 0, 100, 30]` = 右上角 |
| `sizeMaxPct` | 宽高都不超过屏宽的该百分比（找小图标） |
| `inside` / `hasChild` | 祖先 / 子孙约束，值是另一个选择器（参照选择器） |
| `nearest` | 见下方说明 |
| `index` | 多个命中时取第几个（-50～50，`-1` = 最后一个） |
| `any` | `{ "any": [选择器, …] }` 依次尝试的备选，**只能单独使用** |
| `preset` | 内置复合选择器，见 6.2 |
| `point` | 百分比坐标 `[x, y]`，**最后兜底**：只能用在 `tap`、不能与其他字段组合，校验时给警告 |

### 6.1 `nearest` 的方向（与交接书样例相反，务必注意）

**选择器本身是要点的目标，`nearest` 是参照物**：在所有命中目标的控件里，取离参照控件最近的那个。

要点"看广告领金币"这一行右边的"去完成"按钮，应写：

```json
{ "tap": { "text": "去完成", "nearest": { "textRegex": "^看广告.*金币$" } } }
```

交接书 2.4 样例写成了 `{ "textRegex": "^看广告…", "nearest": { "text": "去完成" } }`，那样点的是说明文字本身，不是按钮（文字不可点击时会点到它的可点击祖先，结果不确定）。内置规则 `builtin.douyin_lite`、`builtin.kuaishou_lite` 都已按正确方向编写。

### 6.2 预设（preset）

| 预设 | 说明 |
|---|---|
| `closeIcon` | "×"关闭按钮启发式：可点击（或父节点可点击）、无文字或文字为 ×/X/关闭、宽高 ≤ 屏宽 12%，位于弹窗卡片右上角/正下方或屏幕右上 30%。**节点里找不到时**（Android 11+）在同样的候选区域里截图做"×"灰度模板比对兜底（只在要点击时做，条件判断里不截图）。不能用作参照选择器 |
| `learned:pdd_video` | 页面级判断（复用"页面校准"学到的拼多多视频页规则），**只能**单独用在 `exists` 条件里 |
| `ocr:<文字>` | 截图 OCR 里**包含**该文字的位置，如 `"ocr:领取"`（Android 11+） |
| `ocr` | 配合文字字段使用 OCR 版本：`{ "preset": "ocr", "textRegex": "^领取.*金币$" }`；可组合 `text` / `textAny` / `textContains` / `textRegex` / `region` / `index`，不能与其他字段组合、不能作参照 |

OCR 说明：比较前去掉空白；包含/正则匹配时点击框收窄到命中的那几个字；命中按阅读顺序排序；本应用悬浮窗上的文字不算。OCR 命中的点击同样过安全闸门（检查整行文字、目标处的节点与同一水平带上的其他文字），Android 8～10 上一律视为不命中。

---

## 7. 弹窗（popups）与恢复（recovery）

App 专属弹窗：

```json
{ "id": "upgrade", "match": { "exists": { "text": "发现新版本" } }, "tap": { "textAny": ["以后再说", "暂不更新"] } }
{ "id": "teen_mode", "match": { "exists": { "text": "青少年模式" } }, "back": true }
```

`match` 必填；`tap` 与 `back` 二选一。拦截顺序：App 专属 → 全局弹窗库（只在检测到弹窗形态时、只在弹窗范围内找按钮；`match` 可省略）→ `closeIcon`。都没命中但是弹窗形态：按一次返回；仍在则保存"未知弹窗采样"并交给恢复阶梯。

`recovery`：`unknownSceneMaxS`（2～600，默认 20）= 认不出场景多久后开始自救；`sameSceneMaxRepeat`（1～100，默认 6）= 同一场景、画面不变连续执行多少次视为无效循环。

恢复阶梯：L0 等待 → L1 返回（最多 2 次）→ L2 跳出（前台是别的 App：返回 2 次，仍不是则拉回）→ L3 重启（回桌面 → 拉起 → 重跑 `entry`）→ L4 放弃（同一任务 10 分钟内 3 次 L3：结束该任务，计划里记"失败"）。

---

## 8. 安全闸门（规则无法改变）

- 前台包名必须是本规则的 `packages`；系统界面、安装器、设置、桌面一律不点。
- 禁点词（目标、其可点击祖先及祖先子树的全部文字/描述）：支付、付款、购买、下单、充值、提现、开通、续费、订阅、授权、绑定、下载、安装、打开 App、立即体验、去看看、了解详情、查看详情 等（完整词表见 `ClickSafety.FORBIDDEN_WORDS`，只能加不能删）。
- 任意 10 秒内最多 8 次点击。
- 被拦截：不点、自动暂停（"安全闸门已拦截点击" / "点击过于频繁"），显示被拦的文字，**只能由你确认后手动继续**。

---

## 9. 快照 JSON（采样 / 测试夹具）

"场景采样"导出的文件就是单测夹具，格式：

```json
{ "format": 1, "foregroundPackage": "com.example.video.lite", "activity": "com.example.MainActivity",
  "screen": [1080, 2400],
  "windows": [ { "id": 1, "type": 1, "layer": 0, "pkg": "com.example.video.lite", "active": true, "bounds": [0, 0, 1080, 2400],
                 "root": { "cls": "android.widget.FrameLayout", "bounds": [0, 0, 1080, 2400],
                           "children": [ { "cls": "android.widget.TextView", "id": "com.example:id/title", "text": "日常任务", "bounds": [40, 200, 400, 260], "flags": "C" } ] } } ],
  "ocr": [ { "text": "领取奖励", "bounds": [100, 1000, 500, 1100], "elements": [ ... ] } ] }
```

节点 `flags`：`C` 可点击、`S` 可滚动、`E` 可编辑、`H` 不可见（缺省 = 都没有）；没有的字段省略。以 `_` 开头的字段（如夹具里的 `_expect`）读取时忽略。

`ocr` 只在"采样 + 截图"时写入（同名 `.png` 另存）；旧版本读到会忽略。放进 `app/src/test/resources/fixtures/<规则id>/` 即可被夹具测试直接读取。

---

## 10. 校验器会检查什么

schema 版本；id/计数器名字符集与唯一；未知字段（`_` 开头除外）；所有被引用的场景（`tasks[].scenes`、`expect`）、计数器（预算、`counter` 条件需有 `count` 产生）、方案名存在；正则可编译；`tap` 不是空选择器；`point` 警告；`repeat` 有上限；`waitUntil` / `waitCountdown` 有超时；每个任务至少一个场景；包名非空、不是系统包；用到视觉时提示"需要 Android 11+"。

错误一次性全部列出，每条带字段路径，例如 `scenes[2].actions[0].tap.textRegex：正则表达式无法编译：…`。
