# 接手与协作规则（所有开发者、所有 AI 通用）

本文件是唯一的协作规则。Claude Code 通过 `CLAUDE.md` 读取它，Codex 直接读取它，ChatGPT 或人工请先打开它。
规则有变就改这里，不要在别处另写一份。

## 五分钟接手

1. 读 [STATUS.md](STATUS.md)：手机上是哪个版本、已经做到哪、还剩什么、下一步。
2. 读 [docs/REQUIREMENTS.md](docs/REQUIREMENTS.md)：用户要什么，哪些决定已经拍板。
3. 要改代码，看 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)；要构建、装机、监控、回滚，看 [docs/OPERATIONS.md](docs/OPERATIONS.md)。
4. 动手前扫一眼 [docs/LESSONS.md](docs/LESSONS.md)，里面的坑都真实踩过。
5. 待办在 [GitHub Issues](https://github.com/tuffy-xie/tuffy-auto-toolbox/issues)，版本变化在 [CHANGELOG.md](CHANGELOG.md)。

`docs/archive/` 是历史原件，只供查旧事，**里面的规则和状态一律不作数**。

## 用户的工作方式

- 用**简体中文**回复，只报结果和需要用户知道的事。
- 目标是**简单、稳定、实用**。出问题先想能不能删掉多余判断，不要再叠一层检查。
- 技术方案、测试、装机时间由开发者自己定，不逐步请示。只有改变业务目标、花钱、删数据、重大不可逆操作才问。
- 真机结果优先于单元测试。测试通过不等于功能完成，没验证就写没验证。
- 先跑完再修：任务运行中不打断，跑完再改；只有不修就无法继续时才紧急处理。

## 硬性禁令

数据与账号
- 不卸载 App、不清数据、不 root、不直接改手机上的 SQLite 或配置文件。
- 不改用户的设置和排程，除非用户明确要求。
- 不伪造完成或到账记录；昨天、今天、明天的记录不能混用。
- 结果不明的观看不当作成功，也不补写回执。它是否挡住后续任务，以 REQUIREMENTS 的业务规则为准（每日广告不会被挡）。
- 不输入密码或验证码，不点广告里的下载、安装、购买，不碰付费或消耗点数的操作。出现账号风险提示立即停。

手机
- Tuffy 正在运行时，它是手机的唯一控制者，电脑只读日志，不点屏幕。
- 同一时间只有一个人或一个 AI 操作手机。
- 不用 `uiautomator dump`，它会让系统停掉 Tuffy 的无障碍服务。
- 不绕过 MIUI 的安全确认框；出现了就让用户在手机上处理。

仓库
- 这是**公开仓库**。以下内容永远不提交：签名私钥和密码、Bot Token、Chat ID、邮箱、设备序列号、电脑用户名和个人路径、手机日志、截图、诊断导出包、数据库。
- 不 force push，不改写已发布的提交、标签和 Release。
- 正式包必须用同一把签名，证书 SHA-256 见 OPERATIONS。签名不同就无法覆盖安装，用户数据会丢。
- `versionCode` 保持 44，直到用户同意升级；版本靠提交号和 APK SHA-256 区分。

## 分支与提交

- `trunk` 是唯一主线，也是默认分支，永远保持可构建、可交接。
- 小改动直接在 `trunk` 上提交；较大的改动开短分支 `<谁>/<做什么>`，例如 `claude/daily-ad-cleanup`，验证后快进回 `trunk` 并删除。
- 多人同时开发时各用各的 `git worktree`。推送前先 `git fetch`，有冲突先看懂对方改了什么。
- `archive/*` 和旧的 `feat/`、`fix/`、`docs/`、`backup/` 分支只读，只用来查历史或挑选提交。
- 提交信息一句话说清改了什么、为什么。作者统一用仓库所有者 `tuffy-xie <156120910+tuffy-xie@users.noreply.github.com>`，不要用真实邮箱。提交信息和 PR 里不加 AI 署名（不写 `Co-Authored-By`、`Generated with` 之类）。

## 每次改完都要做的事

1. 跑相关单元测试；动了公共流程就跑全量。
2. 需要装机时按 OPERATIONS 的步骤走：备份、核对、覆盖安装、读回、真机跑一次。
3. 更新 `STATUS.md`（覆盖旧状态，不追加流水账）和 `CHANGELOG.md`（加一条）。
4. 用户新定的规则写进 `docs/REQUIREMENTS.md`，并删掉被取代的旧规则；踩了新坑写进 `docs/LESSONS.md`。
5. 关掉或新建对应的 Issue。
6. 运行 `python tools/check_public.py`，通过后推送。装过手机的提交打标签 `device/YYYYMMDD-<短提交号>`。

**还没推送，就不算做完。** 任何 AI 随时可能断线，GitHub 上的内容必须够下一个人接着做。

## 交接时要写清的四件事

直接写进 `STATUS.md`：手机上的版本（提交号和 APK SHA-256）、刚做完并验证了什么、做到一半的是什么（分支名）、下一步第一件事。
