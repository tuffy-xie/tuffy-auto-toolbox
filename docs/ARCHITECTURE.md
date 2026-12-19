# 代码怎么组织

Kotlin 编写的 Android 无障碍应用，包名 `com.anapocket.auto`，操作 `us.ana_pocket.ANAPocket` 等 App。没有服务器。
构建：JDK 17、Gradle 8.9、AGP 8.5.2、compileSdk 34、minSdk 30。主代码都在 `app/src/main/java/com/anapocket/auto/`。

## 一次主任务怎么走

```
闹钟 AlarmReceiver / 手动按钮 MainActivity / 自动重试 RoutineRetry
        ↓
AutoAccessibilityService   无障碍服务；保证同一时间只有一个任务在跑，180 分钟看门狗
        ↓
DailyRoutine → RoutineSequence   按顺序执行下面五步
        ├─ STARTUP     StartupFlow、MedalVideo        登录奖励、徽章视频
        ├─ CHALLENGES  AutomationEngine、ChallengeBoost、MaxBoostCoordinator   出行接取与 Boost
        ├─ LIMITED     LimitedTask、LimitedTaskStep   限定任务
        ├─ ADS         DailyAdTask → DailyViewing     每日广告
        └─ REWARDS     RewardClaim                    领取报酬
        ↓
RoutineRetry 决定是否再试；Notifier、DailyDigest、TelegramNotify 报告；锁屏
```

明日预约由独立闹钟启动，走 `TomorrowReserveStep`，接取和 Boost 复用 `ChallengeBoost`。
签到走 `CheckinScheduler → CheckinController`，有自己的闹钟和记录，不进入 ANA 主任务。

## 改什么看哪里

| 想改 | 文件 |
|---|---|
| 每日广告的规则 | `DailyViewing.kt`（纯逻辑，约 150 行）、`DailyAdTask.kt`（操作手机）、`DailyViewingStore.kt`（当天记录） |
| 出行列表、分类、滚动、日期 | `AutomationEngine.kt`、`ChallengeScanPolicy.kt`、`ChallengeScanStore.kt` |
| 接取、看 Boost 广告、「再開する」 | `ChallengeBoost.kt`、`ChallengeRecoveryPolicy.kt` |
| Boost 满级后回到列表 | `MaxBoostCoordinator.kt`、`MaxBoostCompletion.kt` |
| 各家广告的关闭按钮 | `AdUiClose.kt`、`AdInteraction.kt`，以及 `*ClosePolicy.kt` |
| 重启 ANA、清理最近任务 | `ManagedAppCleanup.kt`、`StalledAdRestart.kt`、`AnaProcessRecovery.kt` |
| 明日预约 | `TomorrowReserve.kt`（规则）、`TomorrowReserveStep.kt`（执行）、`ReserveHandover.kt`（第二天接续） |
| 签到 | `CheckinController.kt`、`CheckinRuntime.kt`、`TikTokCheckinPolicy.kt`、`SteakSlotPolicy.kt`、`Rakuten*Policy.kt` |
| 闹钟和重试 | `Scheduler.kt`、`RoutineRetry.kt`、`CheckinScheduler.kt` |
| 当天是否完成 | `DayCompletion.kt`，首页、记录页、汇总共用这一个判断 |
| 设置项 | `Settings.kt` |
| 账号风险停机 | `AccountSafety.kt`、`AccountRiskPolicy.kt` |

命名习惯：`*Policy` 是不碰 Android 的纯判断，容易测试；`*Store` 负责保存；`*Step`、`*Controller`、`*Coordinator` 负责操作手机。

## 数据保存在哪

- 设置：DataStore `ana_settings_v9`。签到设置和 Telegram 设置各自独立，Token 经 AndroidKeyStore 加密。
- 任务记录：SharedPreferences 的当天视图，加上 SQLite 日志 `ReliableLedger`。点按钮前先落盘，进程被杀后能看出点过没有。
- 所有记录按**日本日期**分开。明日预约的记录写在目标日期名下，第二天由 `ReserveHandover` 接续。
- 日志、故障截图、导出包在手机的 `/sdcard/Android/data/com.anapocket.auto/files/` 下，含个人使用记录，不得上传。日志到 24 MB 换新文件，只留一份旧的；`evidence/`、`faults_h14/`、`faults/` 留 14 天，`exports/` 留最新 30 个，由 `StorageJanitor` 每天清一次。

## 系统闹钟编号

`1001` 主任务，`1002` 定时自检，`1003` 调度重试，`1004` 锁屏检查，`1005` 主任务自动重试，`1006` 明日预约，`1007` 日报，`1008` 每日广告恢复。签到使用单独的编号。
另有 WorkManager：每小时一次的 `DigestWorker`（日报判断、重新挂闹钟、每天一次的存储清理 `StorageJanitor`），以及 24 小时一次的兜底 `DailyWorker`。
覆盖安装后闹钟应保留，但**强行停止 App 会清掉全部闹钟**，必须重新打开 Tuffy 才会重建。

## 已知的结构问题

- `ChallengeBoost.kt`（约 220 KB）和 `AutomationEngine.kt`（约 170 KB）太大。只在修相关问题时顺手拆小，不要为了好看整体重写。
- 恢复机制有三套，各有闹钟和计数：整轮自动重试（`RoutineRetry`）、领报酬没广告的重试、每日广告恢复（`DailyAdRetry`）。没做完的运行会保留现场，下一次重试把 ANA 原样拉回来接着做。合并方案见 #27。
- 出行任务核对不了接取或 Boost 结果时会停下整个步骤。11/08–12/19 共 230 次卡住，60% 属于这类。每日广告 12/17 起改成以官方页面为准后，没再因为核对停过。出行也该改成对照官方页面，见 #27。
- 「现在前台是谁」靠窗口事件缓存（`AutoAccessibilityService.foregroundActivity/foregroundStamp`，15 个文件里引用 114 次）。广告关掉后 ANA 不一定发新事件，缓存就一直停在广告上，已为此打过几次补丁（12/18 的 `229cdba8`、`stale_sdk_window_cleared`、MaxBoost 的例外）。另外，「广告还在不在」有两套判断，结论可能相反：12/19 12:40 广告跳到小米商店超时后，恢复流程认为广告已不在前台、跳过重启，导航检查却认为广告还在、拒绝进入分类，汽车一张没约。以后应以当前窗口（`rootInActiveWindow` 和窗口列表）为准，缓存只用来记日志。
- `OfficialAdQuota.kt` 里的 `OfficialAdStore` 现在只读旧的每日广告记录，供启动、重启和诊断判断使用，不再写新的看广告记录。`DailyAdStore.beginAttempt/finishAttempt` 只剩设备测试 `AdTestInstrumentation` 在用。另有约 20 个纯判断函数只有单元测试调用（#8 留言有清单），这些测试通过并不说明手机上的流程没问题。

## 测试

单元测试在 `app/src/test/`，多数用假的 Port 模拟手机，也有用真机节点数据做的回放。
它们能证明判断逻辑没写错，**证明不了手机上真能跑通**。`app/src/androidTest/` 是设备隔离检查，日常不用。
