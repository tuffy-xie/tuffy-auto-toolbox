# H14 防御性复查 第二轮（锁定 a4fcd44 → 本分支）

- 复验锁定：`a4fcd4400949a258611238d56b4a352ba2d74263`（Codex 原任务 01a21644-b38b-7a61-aa19-7c7a80034d5a，源码复验轮 01a227ad-a299-7372-8435-11b1a8676e00）。复验结论 1 项有限通过、4 项部分缓解、12 项开放。复验报告原文不在交接目录里，本轮按 17 项（S1–S5、I1–I7、G1、G2、O1、N1、N2）逐项重新核对，**不沿用上一轮的 944 项测试结果**。
- 分支：`review/h14-defensive-r2-a4fcd44`，父提交 a4fcd44，独立 worktree `review-wt-b21646d`。
- 隔离：正式运行、装机版本、手机、监听、00:03 与 12:30 调度均未触碰；未连接设备、未安装、未合并、未部署、未公开推送。
- 依据：源码阅读 + JVM 合成测试（本地模拟端口、合成状态）。**没有真机复现**；依赖 Android 运行时的接线代码只经过编译。
- 原则：只新增拒绝、保留未确认、保证一致、提高可观察性；不扩大自动交互、不提高任何额度、不清除未决、不优化第三方活动或奖励流程。

## 本轮改动（R2）

| 代号 | 内容 | 位置 |
|---|---|---|
| R2-A 歧义目标 | TikTok 四个按键的查找改为"恰好一张卡片标题 + 恰好一个候选控件"才给目标：签到、领取、解锁、bonus，外加弹窗 OK 和 ギフト tab。两个标题或两个候选时不给目标、零派发。读取类函数（已完成、已领取、计数）不变；bonus 两张都带计数时计数也视为未知 | `TikTokCheckinPolicy` |
| R2-A 过期目标 | 新增派发闸门 `CheckinPressPolicy.beforeTap`：判定帧超过 10 s（或时间为负）判为过期，不预留、不派发。TikTok 四项与牛排飞镖入口共用 | `CheckinDispatch.kt`、`CheckinController` |
| R2-B 持久未决 | 闸门顺序固定为：前台/像素复核（`CheckinUi.click`）→ 帧龄 → 持久预留 → 标记 submitted → tap。预留已存在时拒绝；预留写入成功但标记 submitted 失败时**不派发、保留预留**，记为 UNCONFIRMED，不自动清除 | 同上 |
| R2-B 报酬 | 当天记录里最后一步停在 `AD_DISPATCHED`（广告已派发但无结果）的卡片，当天后续运行、补领、重启都不再派发；记录保留不清除，结果写 `held_unresolved_ad_dispatch`。读账失败时整步在任何点击前停止 | `RewardClaimPolicy.unresolvedAdDispatch`、`RewardClaimTask.run` |
| R2-C 回执归属 | 点击后的结果只认同一卡片的官方文字。领取：卡片里出现"已领取"控件才记成功，卡片只是消失记 UNCONFIRMED `claim_card_gone_no_official_receipt`。解锁：弹窗或"明日受け取りに来てください"才记成功，按钮只是消失记 UNCONFIRMED `unlock_button_gone_no_official_receipt` | `TikTokCheckinPolicy.claimAfterTap/unlockAfterTap` |
| R2-D 原子调度 | `RoutineRetry.afterRun` 原来分三次 commit（维护标记 / 指纹与停滞数 / no-fill 标记与 pending），合并为一次。`Scheduler.scheduleRoutineRetry` 改为返回是否设置成功，闹钟没设上就用一次 commit 撤回 pending 和 no-fill 标记（不留"有 pending 却没有闹钟"）；10 分钟延后的分支同样处理 | `RoutineRetryPolicy.afterRunCommit/withdrawn`、`RoutineRetry`、`Scheduler` |
| R2-D 诊断 | `CHECKIN_DISPATCH_SKIPPED reason=…`（前台/像素变化、帧过期、已预留、submitted 标记失败）；`TIKTOK_DECISION`（bonus_button_missing、claim_absent、claim_button_not_in_reach、点击后未确认时的页面文字，脱敏、6 位以上数字打码、单行 900 字）；`stall_back_refused reason=…`（8 种原因，先查持久请求再问账户安全）；`RETRY alarm_not_set pending_withdrawn`、`alarm_during_active_run`；`REWARD prior_ad_dispatch_unresolved`、`reward_ledger_unreadable` | 各处 |

## 逐项判定

| 项 | 本轮判定 | 证据 | 处理与剩余 |
|---|---|---|---|
| S1 外部、失效、歧义目标 | **部分缓解 → 收紧**（仍有剩余） | a4fcd44 前，TikTok 四个按键查找都用 `firstOrNull`/`maxByOrNull`，同屏有两张卡或两个候选时会取第一个；`reserveAndClick` 不检查帧龄。外部前台：`CheckinUi.click` 在 tap 前比对 `pkg()==frame.pkg`，`frame()` 要求前台为目标 App | R2-A。剩余：楽天的 `target()`（ホーム 等导航）仍用 `firstOrNull`，不在本轮差异内，**暂缓**；飞镖轮播横幅在顶部 7–33% 一个横幅带内取首行（一个带内只有一张横幅），保留 |
| S2 重启/重试后同一未决重提 | **收紧**（附证据） | TikTok/飞镖：`CheckinStore.reserve` 对当天已预留返回 false，四个任务在派发前先查 `reserved()`，命中即记 `prior_*_submission_no_replay`。停滞 Back：先持久化 `stallBackRequestedAt` 再 Back。报酬：a4fcd44 中派发后中断（`AD_DISPATCHED` 后无结果）的卡片，下次运行会重新派发 | R2-B 报酬持有。合成测试：同一份持久台账跨 3 次"新运行"只派发 1 次。剩余：`AD_NOT_CONFIRMED`（广告已结束、回执未见）的卡片下次仍会打开详情；只有官方详情页仍显示可领取才会再次点击（同卡片身份 + 官方状态复读）。这一点按设计保留，需要用户决定是否更严 |
| S3 旧状态≠明确失败，保持 UNKNOWN | **收紧** | a4fcd44 中"卡片消失"记 SUCCESS；submitted 标记失败时未派发但只记 `*_button_changed` | R2-C、R2-B：消失只记 UNCONFIRMED；标记失败单独记 `submitted_mark_failed_not_sent`，预留保留。300 s 首次提交隔离保持 UNKNOWN，未改 |
| S4 未决不释放；读账异常停止 | **收紧** | 报酬新增的读账在 try 之外，原本解析异常会直接向外抛 | 读账失败时整步停止，零点击，状态 PARTIAL `reward_ledger_unreadable`。`RoutineRetry` 读账异常仍是整体捕获、不排重试。飞镖 `ENTRY_RESERVED` 复核（只做导航，START 有 phase 闸门）保留 |
| S5 非白名单/无同对象证明 | **部分缓解 → 收紧** | CHTAB 复核（a4fcd44）+ R2-A 唯一性 + TikTok 控件仍须位于自身卡片标题的几何范围内 | 剩余同 S1（楽天导航）|
| I1 超时限流 | **暂缓**（不变） | 45/60/90 补领、列表二次打开、分类恢复 2 次都是用户批准的额度 | 本轮不改任何额度。R2-B 只会减少派发 |
| I2 外部前台不恢复，不写未核实事实 | **收紧** | Back 前须 ANA 在前台且为广告 SDK 窗口；动画试玩在新树上复核；判定帧出现关闭/商店/回执即拒绝（N2）| R2-D 把每种拒绝原因都记下来；按顺序判定，持久请求先于账户安全检查 |
| I3 扫描中断不写 DONE | **维持 a4fcd44**（不变） | `onlyKnownNonDaily` + `empty_end_refused` | 不改 |
| I4 缺同对象证据不记成功 | **收紧**（仍有剩余） | 领取"卡片消失"、解锁"按钮消失"原来都记 SUCCESS | R2-C。签到"点击后同卡片出现 明日チェックインして / 済み / 明日 / 日数条变化"属于同卡片的正向官方文字，保留 SUCCESS。剩余：点击**前**发现没有领取卡（`no_claimable_reward_card_today`）仍记 ALREADY_DONE（没有按任何键；现在会记下页面文字）。是否改成未完成态会影响每日状态显示，**留给用户决定** |
| I5 回执归属与持久化顺序 | **收紧** | 见 R2-B 闸门顺序 | 合成测试覆盖：像素不稳 → 不预留；帧过期 → 不预留；预留成功、标记失败 → 不派发并保留预留；已预留 → 不派发 |
| I6 匿名/多义不操作 | **收紧** | 同 S1 | R2-A |
| I7 调度持久状态原子性 | **部分缓解 → 收紧** | a4fcd44 只合并了 no-fill 和 pending，维护标记与停滞数仍在前两次 commit 里；闹钟设置失败的异常被 `Scheduler` 吞掉，pending 会悬空 | R2-D。合成测试：所有组合下 no-fill 标记必有 pending；撤回只改 pending 和 no-fill，其他字段不动 |
| G1 拒绝原因诊断 | **收紧** | 见 R2-D 诊断 | 都是只写日志，不改行为 |
| G2 区分请求/取消/完成 | **收紧** | 新增四种结果：DISPATCH / STALE_FRAME / ALREADY_RESERVED / SUBMIT_MARK_FAILED；领取分"已领取（确认）"与"消失（未确认）"；报酬分"失败"与"派发结果不明、当天持有" | — |
| O1 遍历/截图成本 | **核实，仅建议**（不变） | 新增日志不截图；`missDigest` 只用已有帧的文字 | 建议同上一轮 |
| N1 未确认且未派发时留下预留 | **有限通过，保持** | 预留在 `click` 的派发前一步执行，在像素复核之后 | 本轮把它并入闸门，顺序不变，并补了模拟端口测试 `unstableTargetLeavesNoReservation` |
| N2 未核实就写"无关闭控件"并恢复 | **保持并加诊断** | `mayAnimatedPlayableBack` + 新树复核 | 拒绝原因改由 `stallBackRefusal` 统一给出 |

## 测试

新增 `H14Round2DefensiveTest`（14 项，全部为合成数据或模拟端口）：歧义目标 5 项、回执归属 2 项、持久台账 / 模拟点击端口 4 项（含 N1）、原子调度 1 项、停滞 Back 拒绝顺序 1 项、报酬派发持有 1 项。本轮实跑 `:app:testDebugUnitTest`（隔离 worktree、--offline、无设备、无签名）：124 个套件，958 项，0 失败、0 错误、0 跳过；套件时间戳 2026-11-30T06:29:53Z–06:30:01Z（JST 15:29–15:30）。逐项结果见交接目录的 `test-results-sanitized.xml`。

## 未验证边界

- 没有任何真机验证。`CheckinController.reserveAndClick`、`decision`、飞镖入口闸门、`RewardClaimTask.run` 的持有与读账停止、`RoutineRetry.afterRun/fire` 的写入与撤回、`Scheduler` 的返回值、`ChallengeBoost.stallBack` 的接线，都依赖 Android 运行时，只经过编译。
- 帧龄上限 10 s 是按源码中"取帧 → 存证 → 复核"的路径估的，没有真机计时。
- 暂缓项：I1 额度；楽天 `target()` 导航唯一性；领取点击前"没有领取卡"记 ALREADY_DONE；`AD_NOT_CONFIRMED` 卡片按官方详情复读后再试。
