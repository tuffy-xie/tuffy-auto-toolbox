# 构建、装机、监控、回滚

命令都在仓库根目录执行。Windows 用 PowerShell，其他系统把 `gradle` 换成自己的路径即可。

## 1. 准备环境

需要 JDK 17、Android SDK 34（build-tools 34.0.0）、Gradle 8.9、Python 3.9 以上、adb。
Windows 可以运行 `scripts/setup.ps1`，装到用户目录下的 `android-build`。之后设置：

```powershell
$env:JAVA_HOME    = "$env:USERPROFILE\android-build\jdk"
$env:ANDROID_HOME = "$env:USERPROFILE\android-build\sdk"
```

首次接手时，建 `.private/words.txt`（不会被提交），每行写一个不能公开的词：设备序列号、电脑用户名、邮箱。

## 2. 测试

```powershell
gradle :app:testDebugUnitTest --tests "com.anapocket.auto.DailyViewingTest"   # 单个
gradle :app:testDebugUnitTest                                                 # 全量，约 10 分钟
gradle :app:compileReleaseAndroidTestKotlin -x :app:preReleaseBuild           # 改过 app/src/androidTest/ 时再跑，只编译
```

容易写错的地方：
- 设备检查代码跟 `release` 走（`testBuildType 'release'`），所以没有 `compileDebugAndroidTestKotlin` 这个任务。CI 也不编译这部分，改了要自己跑上面那条。`-x` 是跳过签名检查，只有这种不出包的编译才能用，打正式包时不能加。
- `app/src/debug/` 里有一份同名的 `CheckinStoreProbe.kt`，两份要一起改。
- `git` 要在 PATH 里，找不到就先加进去。

推送到 `trunk` 后，GitHub Actions 会自动跑全量测试并打一个调试包。调试包签名不同，**不能装到正式手机**。

## 3. 打正式包

正式签名私钥**不在仓库里**，由用户本人保管，维护电脑上有一份。没有它就只能开发和测试，不能更新手机，这时请找用户要。

```powershell
$env:TUFFY_KEYSTORE_FILE="..."; $env:TUFFY_KEY_ALIAS="..."
$env:TUFFY_STORE_PASSWORD="..."; $env:TUFFY_KEY_PASSWORD="..."
gradle :app:assembleRelease
```

- 先提交再打包，保证工作区干净，包能对应到确切的提交。
- 把产物命名为 `Tuffy_code44_<短提交号>_signed.apk` 另外存好，APK 不提交进 git。
- 证书 SHA-256 必须是 `ab39397d23fca7803fa7cd3e33125874d010874d5641e6ffd044a2a3b55f484c`。

## 4. 装机

1. 选空闲时间：没有任务在跑，离下一个闹钟至少 20 分钟。
2. 手机亮屏解锁，在 Tuffy「记录 → 运行诊断 → 导出故障包」导出备份，再用 `adb pull` 取到电脑。备份在手机的 `/sdcard/Android/data/com.anapocket.auto/files/exports/`。
3. 先空跑检查，再真装：
   ```powershell
   python tools/device.py install <apk> <备份.zip> --dry-run
   python tools/device.py install <apk> <备份.zip>
   ```
   工具会核对空闲、签名、备份、装后版本、无障碍和闹钟，任何一项不对就停。
4. 真机跑一次改动的功能，从日志看到明确结果。
5. 更新 `STATUS.md`，给提交打标签：
   ```powershell
   git tag -a device/20261216-aae8612f aae8612f -m "APK SHA-256 ..."
   ```

手机弹出安全确认时由用户点，不要想办法绕过。

**第一次装带自动清理（#28，`StorageJanitor`）的版本之前**，先把手机上的诊断资料全部备份到电脑：

```powershell
python tools/device.py backup <电脑上的新空文件夹>
```

它只读：拉取 logs、exports、faults_h14、faults、evidence，按手机端 SHA-256 逐个核对，写下 `SHA256SUMS.txt` 和 `summary.json`（各目录大小、首次清理释放量、长期占用上限）。最后一行写「已核对」才可以装。备份不提交进 git，长期放在电脑的归档盘上。装好以后手机每天自己清理，不再需要电脑。12/19 实际做过一次：约 10 万个文件、5.8 GB，拉取约 4 分钟，手机端逐个算哈希约 1.5 小时，期间 Tuffy 不能运行。

## 5. 监控

只读日志，不碰屏幕：

```powershell
python tools/device.py status
python tools/device.py log ROUTINE
```

| 日志里看到 | 意思 |
|---|---|
| `ROUTINE START run=… reason=alarm` | 主任务由闹钟启动；`manual` 是手动，`auto_retry` 是自动重试 |
| `stage=ADS state=…` | 某一步的结果，步骤名见 ARCHITECTURE |
| `daily_ad=OFFICIAL_LIMIT` | 每日广告见到官方上限 |
| `ROUTINE END … state=DONE` | 全部做完。`PARTIALLY_COMPLETED` 是部分完成，`BLOCKED` 是没做完 |
| `FAULT saved` | 保存了一份故障现场 |
| `RETRY` | 下一次自动重试的时间，或不再重试的原因 |
| `lockConfirmed=true` | 已锁屏收尾 |
| `STORAGE evidence removed=…` | 每天一次的自动清理；带 `unfinished` 表示被任务打断，下个小时接着做 |
| `untrusted_restart ad_left_ana front=…` | 明日预约里卡住的广告跳到了浏览器、应用商店或选择页，重启判断前先把 ANA 调回来 |
| `prior_reservation_ad_not_recovered why=…` | 上一轮留下的广告还在前台，但没有接手重启，`why` 是原因 |
| `RETRY … clean_start why=ad_left_in_ana removed=true` | 自动重试开始时 ANA 里留着没关掉的广告，已从最近任务关掉 ANA；`front=… ANA brought back` 是先把 ANA 从浏览器/商店/选择页调回来；`not_needed` 是现场正常照常接续，`skipped=…` 是没看的原因 |
| `ROUTINE … travel_blocked_isolated` | 出行因没结清的观看停下，但已用「参加中」隔离，日广等其他任务这一轮照常 |
| `HELD … open_after_unfinished_run KEY=n` | 这条 Boost 观看已经连续 n 轮没结清 |
| `HELD … set_aside result=UNKNOWN` | 连续两轮没结清又隔离不了，已放在一边：不算成功、不写回执，这张卡今天不再自动处理 |
| `ASIDE … official_max settled=true` | 放在一边的卡，官方详情显示已满 5 次且任务编号一致，记为已满；那条广告仍是结果不明 |
| `ASIDE … official_count shown=[n] noted=true` | 放在一边的卡，官方列表显示 n 次，只记下来给首页和日报看；`noted=false` 是没找到、同名分不清或读不懂 |
| `ASIDE … skipped=…` | 这一轮没核对，后面是原因；当天如果还有下一轮会再试 |
| `LOGINASK signed_out … ask=n` | ANA 停在登录页，当天第 n 次在 Telegram 问用户要不要登录；`telegram_not_ready` 是没设置好，问不了 |
| `LOGINASK state=A->B` | 登录提问走到哪一步：ASKING、WAITING（等回复）、APPROVED、RUNNING、LOGGED_IN、DONE；DECLINED 不登，FAILED 没登上，EXPIRED 作废 |
| `LOGINASK poll http=409` | 这个机器人的消息被别的程序读走，或设了 Webhook，收不到回复 |
| `LOGINASK run=LG… ok=… reason=…` | 登录结果；失败时的页面结构在 `evidence/login_LG….txt`，不含账号 |
| `TOMORROW skip already_complete` | 12:00 已全部约完，22:30 不再补跑 |
| `TOMORROW summary_resumed_to_max was=… now=RESERVED` | 这张卡中途卡住，后来在同一轮由接续升到 5/5，结束摘要按已约满算 |
| `ANA version 2.3.9/… was=…` | ANA 自己升级了。之后出现新的卡住，先怀疑 ANA 改了画面 |

每天看三个时间点：主任务结束、上午签到结束、12:00 预约结束。超过 12 分钟没有新日志再去查是否卡住。

## 6. 出了问题怎么办

1. 等当前任务结束。
2. 从日志找到第一处异常，不是最后一处报错。再看同一时间保存的故障截图。
3. 在代码里搜日志里的原因词，定位判断所在。
4. 优先删掉或放宽错误的判断；写一个能重现它的单元测试；装机跑一次。
5. 修好后关闭 Issue；有通用价值的写进 LESSONS。

## 7. 回滚

可用版本在 `STATUS.md` 的表里，APK 在 GitHub Releases。步骤与装机相同，只是换成旧的 APK：`versionCode` 相同，可以直接覆盖，数据保留。
**绝不能用卸载重装来回滚**，会丢掉全部记录和设置。

## 8. 发布 Release

- 装机并跑过一晚主任务和上午签到，没有倒退：发 **Pre-release**。
- 同一个包连续 7 天没有倒退：改标 **Latest**。中途换包，天数重算。
- 标签 `v22.0.14-R47-YYYYMMDD`。说明写清：对应提交、APK SHA-256、改了什么、验证了什么、没验证什么。
- 每次发布传两个附件：带日期的 `Tuffy_Auto_Toolbox_v22.0.14-R47_vc44_YYYYMMDD.apk`，和内容完全相同、固定叫 `Tuffy_Auto_Toolbox.apk` 的一份。README 的下载链接靠固定名字指向最新 Latest，漏传会失效；README 不用每次改。
- 上传后下载一次核对 SHA-256。旧 Release 一律保留。
