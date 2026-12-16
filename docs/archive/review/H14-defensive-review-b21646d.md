# H14 防御性复查核实（基线 b21646dc → 本分支）

- 基线：`b21646dcebd923d537816a2e66b4cf84bc446faa`，旧版 `cdd194c`，`git diff --stat cdd194c b21646d` = 22 files, +445/−58（已核对）。
- 分支：`review/h14-defensive-b21646d`，独立 worktree `review-wt-b21646d`；运行中的 `development` 工作目录、手机、调度、监听均未触碰。
- 判定依据：源码阅读 + JVM 合成测试。**没有真机复现**；Android 绑定代码只做了编译级验证（见文末缺口）。
- 原则：只新增拒绝、保留未确认、保证一致、提高可观察性；不扩大自动交互、不提高重试额度、不清除未决。

## 核实表

| 项 | 核实结论 | 证据（基线代码） | 处理 |
|---|---|---|---|
| S1 外部页面/失效边界/歧义目标获准 | **部分成立** | `homeDartsEntry` 用 `firstOrNull` 选目标，两块不同横幅同屏时不拒绝；TikTok 截断标题 `^[0-9]+日間連` 会进入 `checkinButton` → `receiveBeside` 产生可按目标 | 已修：两块分离横幅→不选（零派发）；截断标题只用于读取完成状态，按键只认完整 `連続チェックイン` 标题 |
| S2 重启/再调度后未决重提 | **diff 内不成立**；发现相关缺陷 N1 | `stallBack` 先持久化 `stallBackRequestedAt` 再 Back；TikTok `reserve→submitted` 在 tap 前落盘；`nofill_count` 在闹钟启动时落盘 | N1 已修（见下） |
| S3 旧状态≠明确失败，保持 UNKNOWN | **部分成立** | 筛选扫描把"列表里有任何原生卡片"当作完整空列表证明（`signature.isNotEmpty()`）→ 读错日期格式时会记成"无可接取" | 已修（同 I3）。AD_NO_FILL 只驱动暂停，条目仍写 `AD_NOT_CONFIRMED`；300s 首次提交隔离保持 UNKNOWN，未改 |
| S4 未决不释放同基线新尝试；读账异常停止 | **diff 内不成立** | `RoutineRetry.schedule` 整体 try/catch，读账异常→不排重试；奖励状态缺失→`rewardNoFillDelay` 返回 null | 不改。预存的 darts `ENTRY_RESERVED` 复核会再点入口（仅导航，START 另有 phase 闸门），不在本 diff，列暂缓 |
| S5 非白名单/无同对象证明的目标 | **部分成立** | `selectNativeChallengeTab` 第二次用坐标 tap，tap 前不复核该坐标仍是同一 tab | 已修：新树上仍有且仅有一个同名 tab 且边界相同才 tap，否则零派发并记录 |
| I1 超时限流 | **同意"部分缓解"** | no-fill 连续 8 次暂停是收紧；但 45/60/90 补领、列表二次打开、分类恢复重试是额外次数（均为用户 11/27–11/28 批准的策略） | **暂缓**：额度属用户决策，本分支不改任何额度；AD_NO_FILL 与 AD_FAILED 共用 `adAttempts`，未因超时增加单卡次数 |
| I2 外部前台不恢复；不写未核实事实 | **成立（新路径）** | 动画试玩的 65s Back 位于 95s 超时分支，早于关闭处理，**不检查** `closeAvailable/storeOverlay/receipt`，证据却写 "no close" | 已修（N2）；前台闸门（ANA 包 + 广告 SDK 窗口）原本就有 |
| I3 扫描中断不得写 DONE | **成立** | 同 S3 | 已修：只有屏上**全部**原生标题都明确是周/月挑战（`1週間/毎週/1ヶ月/毎月`）才算空列表；否则继续扫描直至预算失败（SCAN_FAILED），并记一次 `empty_end_refused` |
| I4 缺同对象证据不记成功 | **部分成立** | TikTok 截断标题 + 其下 650px 内「明日チェックインして」→ ALREADY_DONE（同卡片几何证据）；claim "卡片消失即成功"为预存弱证据 | 截断标题保留读取用途；claim 判定属预存逻辑，**暂缓**（需真机样本） |
| I5 回执归属与持久化顺序 | **部分成立** | TikTok/darts 先 reserve，再在 `click` 内做稳定性复核；复核失败会留下 RESERVED 而未派发 | 已修（N1）：reserve+submitted 移入 `click` 的派发前一步；claim 归属证据不足项暂缓 |
| I6 匿名/多义不操作，不放宽门槛 | **成立** | 同 S1 两处 | 已修。bonus 计数 `1[0oO]` 只放宽分母读法，目标仍需 bonus 标题 + 计数 + 右侧 受け取る，未扩大目标集合，保留 |
| I7 调度持久状态去重/原子性 | **成立** | `nofill_$date` 与 `pending_$date` 分两次 commit，进程中途死亡会留下无对应重试的 no-fill 标记（使当天其他重试不被丢弃） | 已修：合并为一次 commit；运行设备与 00:03 时间不变 |
| G1 拒绝原因诊断 | **成立** | 拒绝路径多无日志；`TIKTOK_SEEK_MISS` 写原文 900 字 | 已加：`DARTS_ENTRY_SKIPPED`、`TIKTOK_DISPATCH_SKIPPED`、`CHTAB tap_refused`、`CHPLAN empty_end_refused`（仅计数、每次扫描一次）、`stall_back_refused`；SEEK_MISS 改为 `DiagnosticPrivacy.redact` + 6 位以上数字打码 + 单行 900 字上限 |
| G2 区分请求/取消/完成 | **不成立（计数偏保守）** | `stallBackRequestedAt` 记的是请求；`nofill_count` 在启动时计入（先占额度，不会多给）；`claims++` 只在结果后 | 不改 |
| O1 遍历/截图成本 | **核实，仅建议** | `tiktokSeek` 最多 2×18 次滑动、每次 OCR；unlock 不稳时最多再 3 次完整 seek（受 180s 任务超时截断） | 不改。建议：unlock 复读只重拍当前帧、不重新整页 seek |
| N1 稳定未确认且未派发时留下未决预留 | **成立** | darts、TikTok 四项均先 `store.reserve` 再 `ui.click`；`click` 内二次稳定性失败会返回 false，预留已留下 | 已修：`reserve` 与 `submitted` 在 `click` 的 `beforeDispatch` 中执行（稳定性复核之后、tap 之前）；复核失败→无预留、记 `*_SKIPPED`；预留后任何失败仍保持 UNCONFIRMED，不清除、不重放 |
| N2 未核实前写入"无可用关闭控件"并执行恢复 | **成立** | 见 I2 | 已修：判定帧出现关闭/商店层/回执即拒绝；`stallBack` 在新树上复核动画试玩形态，否则不持久化、不 Back；证据文本改为"判定帧无关闭/商店/回执" |

保留：首次提交 300s 超时仍为 UNKNOWN 的隔离改进未改动；未加入任何自动清除未决的逻辑；未提高任何重试或操作额度。

## 测试

见提交信息中的实跑结果。新增合成测试：
- `StallSingleBackTest.animatedPlayableWithACloseShownIsNeverSentBack`、`animatedPlayableShapeIsTheObservedOneOnly`（N2）
- `AcquisitionPlanTest.emptyDailyListNeedsEveryTitlePositivelyNonDaily`（I3）
- `HomeDartsBannerTest.twoSeparateDartsBannersAreAmbiguous`（S1/I6）
- `TikTokCheckinPolicyTest.cutCheckinTitleNeverYieldsAPressTarget`（S5/I6）、`missDigestIsMaskedAndBounded`（G1）

## 缺口（未覆盖）

- 无真机验证。`CheckinController.reserveAndClick`、darts 入口、`RoutineRetry.schedule` 单次 commit、`AutomationEngine` tab 复核、`ChallengeBoost.stallBack` 复核依赖 Android 运行时，只经过编译，没有 JVM 单测。
- I1（额度）、S4 预存 darts 复核路径、I4 claim 弱证据：暂缓，需用户决策或真机样本。
