# H14 防御性复查 第三轮（44f22e8 → 本分支）

- 起点：`44f22e89639bc563d9c457549afe52d6c22a2115`（第二轮）。Codex 对 44f22e8 的独立复核结论为部分通过、整体未通过，并指出 958 项离线测试没有覆盖全部运行时接线。复核报告原文不在交接目录里，本轮按用户转述的三类问题重新核对：目标不明确或证据失效时不动作；重启后不自动重复未确认的动作；没有和当前项目明确绑定的确认时，不记成功或完成。另外核对持久状态一致性和失败时的安全停止。
- 分支：`review/h14-defensive-r3-44f22e8`，父提交 44f22e8，独立 worktree `review-wt-b21646d`。
- 隔离：没碰正式运行、装机版本、手机、既有监听、00:03 与 12:30 调度；没连设备、没安装、没合并、没部署、没推送。额度问题和报酬列表打不开的问题按要求本轮不做。
- 依据：源码阅读，加上 JVM 合成测试（本地模拟端口、合成状态）。没有真机复现。
- 原则：只新增拒绝、保留未确认、保证一致、提高可观察性。不扩大自动交互，不提高任何额度，不清除未决状态，不优化第三方活动或奖励流程。

## 本轮改动（R3）

| 代号 | 内容 | 位置 |
|---|---|---|
| R3-W 接线可测 | TikTok 四个按键和牛排飞镖入口的整段点击接线抽成 `CheckinPressPolicy.press`，控制器在设备上调用的就是这个函数：点击端口先做前台和像素复核，再执行派发前一步（帧龄 → 持久预留 → 标记已提交），最后才点击。测试用模拟点击端口驱动同一函数，不是复制一份逻辑来测。端口没经过闸门却报告已点击，记为接线故障并抛出，不当作正常点击记录 | `CheckinPressGate.kt`、`CheckinController.reserveAndClick` 与飞镖入口 |
| R3-A 歧义目标 | 只要一个动作会提交，目标就必须恰好一个：楽天 SPS 卡（按 view id）、抽奖和飞镖的 スタート/start、bonus 的 ストップ（`CheckinUi.nativeControl`，同一位置的多个节点算一个控件，两个位置就都不按）；PICKUP 的 次へ 和 そこまで；导航用的 `target()`（ホーム、さっそく探す）。报酬领取：同一页上出现两张身份键相同的卡，两张都跳过，当天记 PARTIAL `ambiguous_cards=N`，不记 DONE；详情里的 報酬を受け取る、动画领取、直接领取三个控件，任一出现两份就不按，用标题栏 × 关闭 | `CheckinTargetPolicy`、`CheckinUi.node/nativeControl`、`CheckinController`、`RewardClaimPolicy.ambiguousControls/ambiguousKeys` |
| R3-C 确认要绑定当前项目 | TikTok 签到：收据弹窗必须是点击后新出现的，而且「おめでとう」和「獲得しました」在同一个弹窗里（一处「おめでとう」加上另一处领取卡自己的「獲得しました」不算）；卡片变成已完成，只在页面上恰好有一张 14 日卡时才算。领取：已领取状态必须是点击后新出现的，而且页面上只有一张领取卡。解锁：只认点击后新出现的解锁专属文字，单独一个「リマインドする」不再算确认。报酬：只认本卡自己的详情页（状态为 報酬受け取り済み，且名称和受取期限都与本卡一致） | `TikTokCheckinPolicy.checkinAfterTap/claimAfterTap/unlockAfterTap/checkinReceipt/claimClaimed`、`RewardClaimPolicy.ownedReceipt` |
| R3-C 推断不记完成 | 页面上没有领取卡（原先记 ALREADY_DONE `no_claimable_reward_card_today`），以及"领取卡还在、没见解锁卡"（原先记 ALREADY_DONE，状态栏写"官方今日未提供"），都是从卡片不在推出来的，不是官方说法。现在两种都记 UNCONFIRMED（待核对），什么都不按，状态栏改为"未见领取卡（待核对）"和"未见解锁卡（待核对）"，原因码里也不再带 official | `CheckinController.tiktokClaim/tiktokUnlock`、`CheckinStore.summary` |
| R3-D 一致性 | 签到预留原来分两次 commit：先写 reserved=true，再写 phase=ENTRY_RESERVED。现在合成一次（`CheckinReservation.entryFields`），不会再有"已预留但没有 phase"的半截状态。commit 失败会在任何点击之前抛出 | `CheckinStore.reserve/update` |
| R3-G 诊断 | `CHECKIN_TARGET_AMBIGUOUS`（view id、标签、导航文字；记数量，不派发）；`TIKTOK_DECISION checkin_after_tap / unlock_not_offered`；`REWARD ambiguous_card_identity`、`claimed_status_not_owned_by_card` | 各处 |

## 逐项核对

| 主题 | 本轮结论 | 证据 | 剩余 |
|---|---|---|---|
| 目标不明确或证据失效时不动作 | **收紧** | 44f22e8 中，以下提交类按键仍按 `firstOrNull` 取第一个：view id 节点（`node`）、`nativeLabel`（スタート/start/ストップ）、PICKUP 的 次へ/そこまで、导航用的 `target()`、报酬详情的三个控件和身份键重复的卡。现在都要求唯一，否则零派发并写日志。真机存证里这些控件各只有一个：2026-11 的楽天 SPS 存证 3 份各 1 个 `sps_osusume_card_view`，抽奖 start 4 份各 1 个，飞镖与 bonus スタート 各 3 份各 1 个，所以按现有页面推断，唯一性要求不会挡住正常流程 | 过期帧（10 s）闸门仍只用于 TikTok 四项和飞镖入口。Rakuten 的入口、`submitNative` 和 PICKUP 在点击前都会现取一帧，再加点击自身的像素复核，没有另加帧龄上限。飞镖横幅在顶部 7–33% 的横幅带里取首行（一个带内只有一张横幅），保留 |
| 重启后不自动重复未确认的动作 | **保持并补接线测试** | 签到：持久预留（每天、每个任务一份）先于点击；死进程的 RUNNING 由 `recover` 改成 UNCONFIRMED，预留保留。合成测试走同一个 `press` 函数：重试、重启、手动三次新运行都是 0 次点击；"已提交"标记失败的那条在恢复后同样不再点击。报酬：`AD_DISPATCHED` 后没有结果的卡当天持有（R2） | 报酬 `AD_NOT_CONFIRMED`（广告结束但没见回执）和 `ad_stuck_restarted` 的卡，下一次运行会重新打开详情，只有本卡官方详情（名称和期限一致）仍显示 報酬を受け取る 时才再领；官方页面显示已领取就记 ALREADY。这属于"用当前官方状态对账后的新动作"，不是盲目重放；是否改得更严，或给跨运行设上限，属于额度问题，本轮按要求不改 |
| 没有和当前项目绑定的确认，不记成功或完成 | **收紧** | 见 R3-C 两行 | 签到点击前读到"今日已完成"（卡片旁出现 済み/明日 等），仍记 ALREADY_DONE：这是读同一张卡自己的状态，不涉及点击 |
| 持久状态一致性 | **收紧** | R3-D；R2 的重试状态一次 commit、闹钟设置失败时撤回，均保持 | `pickupStep` 进度栅栏仍写在点击之前：点击被像素复核拒绝时会留下栅栏，偏保守（那一步当天不再点），没有改成 N1 那种写法，因为改了会让未发出的那一步可以再点 |
| 失败时安全停止 | **保持并补测试** | 预留 commit 失败时在点击前抛出，测试验证 0 次点击、没有写出半截状态；端口没过闸门就点击，抛出 `press_sent_without_gate` | — |
| N1 保护 | **保持** | 像素复核在预留之前；测试 `everyRefusalIsNamedSendsNothingAndStopsTheTask` 用模拟端口走同一个 `press` 函数验证 | — |

## 测试

新增 `H14Round3DefensiveTest`，13 项，全部是合成数据或模拟端口：
- 接线：用模拟点击端口和模拟持久台账驱动设备上用的 `CheckinPressPolicy.press`，共 6 项——一次点击时预留和已提交一起写入；每种拒绝都写日志、零点击、停止原因准确；跨重试、重启、进程死亡不重放；commit 失败时在点击前停下、不留半截状态；没过闸门的点击当作接线故障；飞镖复核路径。
- 歧义：2 项。
- 确认归属：5 项。

`H14Round2DefensiveTest` 里点击后判定的 2 项改成新签名，其中"单独一个 リマインドする"的预期从"确认"改为"不确认"。

本轮实跑 `:app:testDebugUnitTest`（隔离 worktree、--offline、无设备、无签名）两次：
- 第一次：971 项中 1 项失败（`unlockNeedsItsOwnNewText`）。失败的是测试预期，不是代码：点击前就已经有"明日受け取りに来てください"时，代码返回"未确认（没有本次点击的官方回执）"，而不是"继续等待"。两种结果都不会记成功，前者正是期望的行为，所以修正了断言。
- 第二次：125 个套件、971 项全部通过，0 失败、0 错误、0 跳过；套件时间戳 2026-11-30T09:44:54Z–09:45:01Z（JST 18:44–18:45）。

逐项结果见交接目录的 `test-results-sanitized.xml` 和 `test-summary.json`。不沿用 958、944 等以前的数字。

## 未验证边界

- 没有任何真机验证。`CheckinUi.node/nativeControl` 的节点收集、`RewardClaimTask` 里的唯一性检查和 `ownedReceipt` 读取、`CheckinStore` 的 SharedPreferences 提交，都依赖 Android 运行时，只经过编译。可测的判定逻辑已经抽成纯函数测过（`CheckinTargetPolicy`、`RewardClaimPolicy.*`、`TikTokCheckinPolicy.*AfterTap`）。
- 点击接线 `CheckinPressPolicy.press` 在 JVM 上测的是设备上用的同一个函数，但真实的 `CheckinUi.click` 端口（截图、像素比对、手势）只在模拟端口里体现。
- 报酬卡身份重复只按同一页检测，翻页后出现的同键卡不在检测范围内。
- 把"没见领取卡/没见解锁卡"改成 UNCONFIRMED 后，当天通知会变成"需人工处理"（`CheckinNoticePolicy`），日报会列出"待核对"。这是有意让推断出来的结果可见，不会触发任何自动重试或点击（这两个任务都没有预留）。
- 帧龄上限 10 s 仍是按源码路径估的，没在真机上计时。
