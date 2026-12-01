# AGENTS.md

本文件是 campus-reader 唯一的 agent 规则来源。Antigravity、Codex 直接读取，Claude Code 通过 CLAUDE.md 的 `@AGENTS.md` 读取。规则以本文件为准；操作流程在 `.agents/skills/` 里，用到时加载。

## 项目

北邮人信息（campus-reader）：北邮信息门户的本地通知阅读器。**只开发 Android 端。**

- 主线 `main` 从 0.9.1-campus 继续，下一版是 **0.11.0-campus（versionCode 17）**。
- 分支 `dsh-plugin-0.10` 是封存的插件平台版本（0.10.0），**不合并、不在上面开发、不从里面搬代码**，除非用户在任务里明确要求。
- iOS 和网页版已从主线移除，存档在标签 `v0.9.1-full`。不要恢复它们。
- 产品方向：以完整 App 为主，不做插件。自定义能力（首页标签、主题、功能开关等）直接做进 App。
- 仓库之外的旧工作目录（包括 DSH 时期的资料）是封存资料，不读取、不引用。需要时由用户提供。

| 模块 | 职责 |
| --- | --- |
| `app` | 原生登录、直连 / VPN 选路、阅读、推荐、提醒、AI、政策与媒体 |
| `campus-auth` | 延迟初始化的官方 SDK 适配、VPN 认证及隧道状态 |
| `campus-portal` | 门户列表、详情、附件和分页解析 |
| `campus-extension` | SQLite 通知缓存、稳定身份、阅读状态、标签和摘要 |
| `campus-config` | 北邮公开预设、网址校验、站点范围 |
| `checks` | 不依赖 SDK 的合成数据核心检查 |

开始改代码前，先读 `docs/ARCHITECTURE.md` 中与任务相关的部分。

## 命令

本机构建统一用仓库**上一级目录**的 `build-android.ps1`。它自带 JDK、Android SDK、Gradle 和厂商 SDK 的位置，不依赖环境变量。在仓库根目录运行：

- 核心检查：`powershell -ExecutionPolicy Bypass -Command "& ..\build-android.ps1 -GradleTasks @(':checks:verify')"`
- 完整 Android 验证：`powershell -ExecutionPolicy Bypass -Command "& ..\build-android.ps1 -GradleTasks @(':app:testDebugUnitTest',':app:assembleDebug',':app:lintDebug')"`
- 公开文件白名单检查：`python scripts/check_public_tree.py --tracked`
- 已全局配置 JDK 17 的环境（例如云端会话），核心检查也可以用 `gradlew.bat :checks:verify -PcampusTestDefaults=true`。

构建出的 APK 在 `app/build/outputs/apk/`。不在任何会提交的文件里写 SDK 位置或其他本机绝对路径。

## 协作分工

可用工具：Antigravity（Gemini 账号 A / B 手动切换）、Codex、Claude Code（本地会话）。

**每个阶段由用户指定分工**，写在本地 `TASKS.md` 顶部的「当前阶段」：

| 角色 | 做什么 |
| --- | --- |
| 实现 | 按任务写代码、提交、交接 |
| 任务审查 | 每个任务完成后审查（`review`） |
| 阶段复查 | 阶段所有任务完成后，审查整个阶段的改动（`stage-review`） |
| 救火 | 实现者同一问题失败两次时接手；不能是本阶段的任务审查者 |

- 开工前先读「当前阶段」，确认自己在本阶段的角色。**只做自己角色的事**；不在分工里的工具，只有用户明确要求时才动手。
- 实现者不能兼任本阶段的任务审查或阶段复查。救火者写的代码，同样由任务审查者审。
- 「当前阶段」没写或写得不清楚时，停下问用户，不要自己猜。
- 第一次体检和第一次规划由 Claude 负责（见 CLAUDE.md）。

- **接力模式**：同一时间只有一个 agent 修改代码。不开分支、不开 worktree，都在 `main` 上工作。
- **规划和实现分开**：规划会话只改 TASKS.md，不改代码；实现会话按任务写代码，**不得修改任何任务的验收标准**。做不到时停下，在 HANDOFF.md「疑问」里写明原因，等用户决定。
- **自己写的不自己审**：审查由没写这段代码的工具做。

## 协作文件（都只在本地，已被 .gitignore 忽略）

- `TASKS.md`：任务清单。状态只用：`待办` / `进行中` / `待审查` / `待人工验证` / `完成`。
- `HANDOFF.md`：当前进度，每次交接整份覆盖；旧版追加到 `.work/handoff-log.md`。
- `.work/audit-report.md`：体检报告。可能涉及安全问题细节，只放本地。
- `.work/stage-review-<阶段名>.md`：阶段复查报告。
- 开工用 skill `pickup`，收尾用 `handoff`，规划用 `plan`，任务审查用 `review`，阶段复查用 `stage-review`。
- 每个阶段开始时打标签 `stage-<阶段名>-start`（由规划会话在用户确认后打），阶段复查以它为基准。

## 什么时候交接（运行 `handoff`）

1. 一个任务完成。
2. 当前额度快用完（5 小时窗口约 80%）。必须在耗尽前交接。
3. 同一个问题连续失败两次。把卡点写进 HANDOFF.md，状态保持 `进行中`，交给本阶段的救火者。
4. 当天收工。

**切换 Gemini 账号前**：运行 `handoff` 的「检查点」模式（WIP 提交 + 一行进度），然后在原会话继续。

## 审查范围（当前阶段）

审查范围以 `TASKS.md`「当前阶段」的「审查范围」为准。**默认所有任务都审**；用户明确改成「只审 [高风险]」后，其他任务验证通过即可 `完成`。

高风险改动指涉及以下任何一项：门户登录与凭据存储、VPN 认证与隧道、SQLite 缓存与数据迁移、后台同步与通知提醒、AI 请求与发送范围、屏蔽规则与推荐、账号切换与锁（`ACCOUNT_LOCK → KeywordRules.LOCK` 顺序）。

## 「已核对」的标准

- 每个任务：核心检查 + 白名单检查都通过。
- 改动 Android 界面、缓存或后台行为：再跑一次完整 Android 验证，确认 APK 生成。
- 改动界面：在 HANDOFF.md 写清楚用户在手机上怎么验证（从哪进入、点什么、应该看到什么）。
- 只写实际执行过的命令和结果。没跑的写「未核对」，需要真机或真实账号的写「待人工验证」。

## 提交与推送

- 验证通过后提交。提交信息沿用仓库风格：一句英文祈使句，说明对用户的效果，例如 `Keep the notice preview open when a reader lifts their finger`。
- 用户能感知到的改动，在 `CHANGELOG.md` 当前开发版本下加一条中文说明。
- 提交后可直接 `git push`。pre-push 钩子会运行白名单检查；被拒绝时修正问题，**禁止** `--no-verify` 绕过。
- 检查点的 WIP 提交只留在本地，不推送；完成任务后再整理提交。

## 公开仓库规则

本仓库公开。不得提交：真实站点配置、通知正文、附件、登录页转储、账号、Cookie、动态密码、token、SDK、签名文件、本机路径。测试只用合成 HTML/XML 和示例域名。新增公开文件或目录要先加入 `scripts/check_public_tree.py` 的白名单。

必须保持的行为：

- 通知身份稳定，重复刷新不重置已读、稍后读或标签。
- 账号及缓存隔离；门户登录与 VPN 隧道状态分别判断。
- 屏蔽规则优先，不因为规则保存重推历史通知。
- 缓存容量有上限，内容清理保留轻量历史和阅读状态。
- 新增资源必须有可公开分发的来源及许可证说明。
- 数据库只做向前迁移。改动数据库结构时必须写迁移和迁移检查。

## 账号与真实门户

- 只有任务标注了 `[真实门户]` 时，才可以读取 `.work/test-account.properties`，且只能在本机会话中使用；云端会话一律不读。
- 账号、密码、Cookie、token 不得出现在任何文件、提交信息、日志、HANDOFF.md 或回复里。
- 遇到动态密码、验证码，停下等用户输入。不尝试绕过。

## 沟通

用中文回复用户。用户不是专业开发者：说明时少用术语，必要时解释。改动保持聚焦，不顺手做与任务无关的重构。
