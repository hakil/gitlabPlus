# GitLab+ Merge Tool

IntelliJ IDEA 插件，在 IDE 内完成 GitLab 合并请求的浏览、详情查看、评审、Diff 审查、流水线查看、创建与合并，以及冲突的本地解决。

> English documentation: [README.en.md](README.en.md)

| 项目 | 值 |
| --- | --- |
| 源码版本 | 0.5.2 |
| 插件 ID | `com.hakil.gitlabplus` |
| Marketplace | `plugins.jetbrains.com/plugin/36206-gitlab-merge-tool` |
| 目标 IDE | IntelliJ IDEA 2026.2 及以上（`since-build=262`） |
| 语言与构建 | Java 25，Gradle + IntelliJ Platform Gradle Plugin 2.x |
| 依赖模块 | `com.intellij.modules.platform`、`Git4Idea` |
| 自测 | 37 个测试类 / 78 个用例，可离线运行 |

## 快速开始

1. 安装插件（见「安装与升级」），重启 IDE。
2. 打开 `Settings → Tools → GitLab+ Merge Tool`，填写 GitLab 服务器地址与 Personal Access Token（scope 需含 `api`）。
3. 工程内选中 GitLab 项目对应的全路径，或让插件从 git remote 推导；首次配置时右侧下拉列表会装满扫描到的全部远程项目。
4. 打开右侧边栏的 `GitLab+` 工具窗口，选择项目后点击「刷新」加载合并请求列表。
5. 点击列表底部的「自检」，确认 token、项目可见性、GraphQL 列表、REST changes、讨论、审批、reaction 等只读链路均可用。

Token 不会写入配置文件，保存在 IDE 凭据库；若已在内置 GitLab 插件中登录，可用设置页的「导入 Token」直接读取。

## 功能

### 合并请求列表

- 状态过滤：全部 / 待合并 / 已合并 / 已关闭
- 游标分页，每页 50 条，「加载更多」追加
- 搜索匹配编号、标题、源分支、目标分支
- 列表与详情为垂直分栏，初始比例 40:60，可拖动；未选中行时详情隐藏，列表占满
- 头部：项目、状态、新建 MR、刷新；搜索框位于列表上方；底栏：加载更多与自检

### 详情与操作

页签：概览、描述、讨论、变更、CI。

概览字段：状态、源/目标分支、作者、指派、审阅人、已批准、标签、流水线、可合并、冲突、草稿、压缩策略、创建时间、更新时间、当前账号权限。描述按 Markdown 渲染。

操作：合并、压缩合并、批准、撤回批准、关闭、重新打开、标记草稿/就绪、变基、设置审阅人、打开网页、刷新详情，以及「更多 ▾」中的本地冲突解决。

合并对话框字段：提交信息、压缩提交、合并后删除源分支。提交信息按 GitLab 默认值预填，保持原样时不写入合并提交。

设置审阅人从项目成员列表多选，支持按用户名或姓名过滤。

### 可合并状态

GitLab 侧的可合并性由服务端异步计算，接口可能返回三类结论：

| 结论 | 表现 | 插件行为 |
| --- | --- | --- |
| 计算中 | `detailedMergeStatus` 为 `CHECKING` / `UNCHECKED` / `PREPARING` | 概览显示「计算中…」，后台静默重试至出结论 |
| 需复查 | `BROKEN_STATUS` | 仍有冲突、刚推送解决结果或状态未定时，按 1、2、4、8、15、15 秒的间隔重试 |
| 确定结论 | `MERGEABLE` / `CI_MUST_PASS` / `NOT_APPROVED` 等 | 直接展示，不重算 |

打开仍有冲突的 MR，或新建 MR 后服务端仍报告计算中时，插件在后台静默复查并按退避重试，无需手动刷新。通过插件推送冲突解决结果后，若 GitLab 尚未返回稳定结论，状态栏会显示重试进度。推送成功不代表 MR 一定可以合并。

「刷新详情」会请求 GitLab 重新检查可合并性，结果以返回的 MR 详情为准。

### 评审

- 讨论列表默认只含人工评论，`system=true` 的条目默认隐藏，可切换显示
- 回复选中讨论；发表新评论；两者均通过对话框输入
- Resolve / Unresolve：`PUT /merge_requests/:iid/discussions/:did`，query 参数 `resolved=true|false`
- 点赞切换：查询讨论中第一条非系统评论的 `award_emoji`，已点赞则删除，未点赞则新增

### 变更

- 逐文件 unified diff，双列行号，新增行绿底、删除行红底
- 选中行可发评论或生成 `suggestion` 建议块
- 已读标记以 `headSha` 为版本，`headSha` 变化后失效；已读文件显示 `✓` 并置灰，可隐藏
- 单文件渲染上限 3000 行，超出部分不渲染并提示
- 「在 IDEA Diff 中打开」：读取 base / head 两侧全文，交给 IDE 原生两栏对比
- `diff_refs` 缺失时自动用 `/versions` 最近一条补齐；仍不完整则禁用行内评论并给出原因

### 流水线与 Job 日志

- 列出该 MR 关联的全部流水线，上下分栏各占一半；选中流水线即显示其 job 列表
- 列：`#`、状态、触发、来源、SHA、创建时间。触发列使用向右箭头（`feature/x → dev`）；来源列为 `合并` / `MR 校验` / `推送` / `目标分支` / `定时`，无法判定时显示 GitLab 原始 `source`
- 流水线来源为四路聚合去重：MR 关联、merge commit sha、目标分支、源分支，最多 30 条
- Job 操作：运行（`manual`）、重跑（`failed` / `canceled` / `success`）、取消（`running` / `pending`）
- 流水线操作：重跑、取消、刷新、打开网页
- 关注流水线：按 pipeline id 每 10 秒轮询，状态变化回传界面，结束时按结果分级通知；默认超时 30 分钟，可在设置中修改
- Job 日志：按行着色（错误红、警告橙、成功绿、分组灰、命令蓝），移除 ANSI 转义与 `\r`，Ctrl+滚轮调整字号，跳至末尾，复制全文，运行中可开启自动刷新，仅渲染尾部 4000 行

### 新建合并请求

- 源/目标分支为可编辑下拉，标注 `[本地·已推送]` / `[本地·未推送]` / `[仅远程]`；输入即过滤（完全相等 > 前缀 > 包含）
- 源分支默认为当前分支
- 目标分支按源分支前缀排序：`feature/*`、`bugfix/*` → `dev`、`develop`、`development`；`hotfix/*`、`fix/*` → `master`、`main`、`prod`、`production`；`release/*` → `master`、`main`
- 标题默认 `Merge branch '<source>' into '<target>'`；标题与描述模板可配置
- 本地领先远端时自动执行 `git push -u origin <branch>`；不执行强制推送
- 推送被拒时中止创建，提示先执行 Pull
- 可选：创建成功后切换到目标分支（工作区有未提交改动时跳过）

### 合并后本地动作

- 刷新 git 引用：与本次合并对应的仓库同步 fetch 默认 remote，其余仓库在后台异步 fetch
- 可选：切换到目标分支（默认关闭）
- 可选：删除已合并的本地源分支（默认关闭）
- 各步骤独立执行，失败不影响合并结果

### 本地解决冲突

- 入口：冲突 MR 详情页 `更多 ▾ → 本地解决冲突`；仅在该 MR 打开且存在冲突时可用
- 前置条件：已跟踪文件无未提交改动（未跟踪文件不阻止开始）、本地分支与 GitLab 上的提交一致、能找到指向目标项目与源项目的 remote
- 方向：设置内配置「目标分支合入源分支」（默认）或「源分支合入目标分支」
- 执行：`git fetch` MR ref 与目标分支 → 切到待操作分支 → `git merge --no-commit` → 打开 IDEA 原生三栏合并工具
- 冲突全部解决后弹出提交确认。目标合入源时默认勾选推送，源合入目标时默认只提交到本地，可在确认框中更改。
- 推送成功后自动刷新当前 MR 的可合并状态。仅本地提交或推送失败时保留提示，不自动补推；推送失败时还会显示 Git 返回的原因。
- 中止：`git merge --abort` 并切回原分支，不改写已有提交
- 不执行 `reset`、不强制推送、不自动 stash；已跟踪文件有未提交改动时拒绝执行
- fork 场景需为源项目配置 remote，找不到时明确报错而不猜测

### 自检

列表底部的「自检」一次执行只读链路：token 有效性、项目可见性、GraphQL 列表、REST changes 与 `diff_refs`、讨论、审批、reaction、流水线。报告逐项给出结果与关键数据（如文件数、增删行数、内联与独立 `award_emoji` 数量），用于区分「插件问题」与「服务端或权限问题」。

### 界面语言

取值：跟随系统（默认）、中文、English。修改后需重启 IDE。资源束位置：`src/main/resources/messages/`。

## 环境要求

- IntelliJ IDEA 2026.2+
- JDK 25（编译用；Gradle 用 JDK 17 启动并由 toolchain 指定 25）
- Gradle 由项目自带的 wrapper 提供，无需预装
- GitLab Personal Access Token，scope 包含 `api`

## 安装与升级

### 从 Marketplace

`Settings → Plugins → Marketplace`，搜索 `GitLab+ Merge Tool` 后安装。后续版本由 IDE 提示更新。

### 从本地构建产物

```powershell
# IDEA 已关闭
powershell -ExecutionPolicy Bypass -File scripts\install.ps1

# IDEA 仍在运行时等待其退出后再安装，最长等待 7200 秒
powershell -ExecutionPolicy Bypass -File scripts\install.ps1 -WaitSeconds 7200
```

也可在 `Settings → Plugins → ⚙ → Install Plugin from Disk` 选择 `build\distributions\GitLabPlus-<version>.zip`。

安装目录：`%APPDATA%\JetBrains\IntelliJIdea*\plugins\GitLabPlus\`。脚本取 `build\distributions` 中最新的 zip，解压后覆盖同名目录。

IDEA 运行期间插件 jar 被内存映射占用，无法覆盖。

卸载：删除上述 `GitLabPlus` 目录，或在 `Settings → Plugins → Installed` 中卸载。配置与 Token 独立存放，卸载不会清理；需要时手动删除 `options\gitlab-plus.xml` 与 `options\gitlab-plus-language.xml`，Token 在 IDE 凭据库中。

## 构建

```powershell
.\gradlew.bat buildPlugin
```

产物：`build\distributions\GitLabPlus-<version>.zip`，内含 `GitLabPlus/lib/GitLabPlus-<version>.jar`。

平台依赖由 `gradle.properties` 的 `platformLocalPath` 指向本机 IDEA 安装目录：

```properties
platformLocalPath=D:/IDEA/2026.2
```

可用 `-PplatformLocalPath=...` 或 `~/.gradle/gradle.properties` 覆盖。若要改为下载发行包，在 `build.gradle.kts` 中把 `local(...)` 换成 `intellijIdea("2026.2")`。

版本号单一来源：`gradle.properties` 的 `pluginVersion`，同时决定 jar 名、zip 名与 `plugin.xml` 的 `<version>`。

其他常用任务：

```powershell
.\gradlew.bat compileJava        # 仅编译
.\gradlew.bat buildPlugin        # 产出插件 zip
.\gradlew.bat test               # 运行全部自测
.\gradlew.bat verifyPlugin       # 二进制兼容性校验（需下载校验器，耗时较长）
```

发布到 Marketplace：

```powershell
.\gradlew.bat clean test buildPlugin publishPlugin
```

Token 读取 `intellijPlatformPublishingToken`，可放在用户级 `~/.gradle/gradle.properties`、环境变量 `ORG_GRADLE_PROJECT_intellijPlatformPublishingToken`，或 `-P` 传入。每次发布需递增 `pluginVersion` 并更新 `plugin.xml` 的 `change-notes`。

## 自测

```powershell
.\gradlew.bat test
```

37 个测试类 / 78 个用例，使用 JUnit 5。冲突解决测试使用本地 Git 仓库验证仅提交、推送被拒和推送成功时的远端提交与刷新行为。

覆盖对象：Diff 解析与 position 构造、讨论解析、流水线状态与角色、合并方向与冲突状态机（含真实 git 仓库构造的冲突与中止场景）、分支排序与推送判定（含非快进拒绝）、模板渲染、Markdown 渲染、ANSI 清理、日志截断与配色、已读索引淘汰、远端 URL 解析、能力裁剪、可合并性分类与重算参数、状态着色分类、资源束键集一致性与 Locale 精确匹配，以及分支候选框的组件级行为（过滤收敛、↑↓ 移动高亮不改文本、回车补全与二次回车提交、非 ASCII 输入不吞原文）。

组件级测试需要图形环境：无显示器时（`java.awt.GraphicsEnvironment.isHeadless()` 为 true）这部分用例通过 `Assumptions` 自动跳过，不会报红。在无显示器的 Linux 上要真正执行它们，用虚拟显示器：

```bash
xvfb-run -a ./gradlew test
```

`gradlew check` 额外执行两项校验：`verifyPluginProjectConfiguration`（工程配置与依赖声明一致性）、`verifyPluginStructure`（插件 zip 结构与描述符）。二进制兼容性校验 `verifyPlugin` 耗时较长，手动执行。

## 配置项

`Settings → Tools → GitLab+ Merge Tool`

| 配置项 | 取值与说明 |
| --- | --- |
| GitLab 服务器 | 服务器地址，同时作为凭据键；更换服务器前建议先清除旧 Token |
| Access Token | 存于 IDE 凭据库，不写入配置文件；支持从内置插件导入、单独清除 |
| 项目全路径 | `group/sub/project`；为空时从 git remote 推导 |
| 项目下拉 | 左列为扫描到的远程项目，右列为下拉内容；支持左右移动与上下排序；右侧为空时显示全部 |
| 合并后收尾 | 切换到目标分支、删除已合并的本地源分支，默认均关闭 |
| 新建 MR 模板 | 标题、描述模板，支持 `${source}` `${target}` `${branchTitle}` `${project}`；留空使用内置默认 |
| 列表默认状态 | `all` / `opened` / `merged` / `closed` |
| 新建 MR 默认勾选 | 删除源分支、压缩提交 |
| 流水线关注超时 | 分钟，默认 30 |
| 界面语言 | 跟随系统 / 中文 / English |
| 冲突解决方向 | 「目标分支合入源分支」（默认）/「源分支合入目标分支」 |

配置文件：

| 文件 | 内容 |
| --- | --- |
| `options\gitlab-plus.xml` | 服务器、项目、模板、默认值、项目下拉顺序、合并方向 |
| `options\gitlab-plus-language.xml` | 界面语言 |

Token 存储于 IDE 凭据库，不在上述文件中。

## 目录结构

```
build.gradle.kts             构建脚本（IntelliJ Platform Gradle Plugin 2.x）
settings.gradle.kts          工程名
gradle.properties            版本号、平台路径、编译参数
gradle/wrapper/              Gradle wrapper
src/main/java/com/hakil/gitlabplus/
  api/        GraphQL 查询、能力探测、REST 路径与客户端、JSON 解析
  git/        仓库与远端解析、分支列举与推送、合并后动作、冲突解决状态机、进程执行封装
  i18n/       资源束入口、界面语言服务
  model/      数据记录与纯函数
  service/    MergeRequestApi、MergeRequestActions、PipelineApi、GitLabService、
              评审与 Diff 服务、自检、流水线关注
  settings/   配置持久化、Token 存取、内置插件 Token 导入、设置变更广播
  storage/    已读标记存储
  ui/         工具窗口、详情面板、对话框、表格模型、渲染器、冲突流程
src/main/resources/
  META-INF/plugin.xml
  META-INF/pluginIcon.svg
  messages/GitLabPlusBundle.properties
  messages/GitLabPlusBundle_zh_CN.properties
src/test/java/               37 个 JUnit 5 测试类
docs/api-contracts.md        已实现端点与参数规则
scripts/install.ps1          安装（支持 -WaitSeconds）
```

## 故障排查

| 现象 | 原因 | 处置 |
| --- | --- | --- |
| 提示「未配置 Access Token」 | GitLab API 只接受 Personal Access Token，账号密码无效 | 生成带 `api` scope 的 PAT 填入 |
| GraphQL 报 `Field 'xxx' doesn't exist` | 该服务端版本没有这个字段 | 插件按 introspection 自动裁剪；仍报错时点「自检」查看能力来源 |
| GraphQL 返回 `project: null` | 项目路径不对、token 无该项目权限，或请求未认证（未认证不返回 401） | 核对项目全路径与 token 权限 |
| 创建 MR 报 409 | 同源分支已存在打开状态的合并请求 | 提示中带有编号，直接打开该请求 |
| 合并按钮不可用 | 服务端返回 `mergeable=false`（冲突、CI 未过、未批准、草稿、不可合并） | 看概览的「可合并」与「冲突」字段定位原因 |
| 本地冲突已解决但仍显示不可合并 | 解决提交尚未推送，或 GitLab 仍在检查合并条件 | 先核对远端分支是否包含解决提交。手动推送后点「刷新详情」；若已推送，检查 CI 和审批状态。 |
| 推送被拒（`non-fast-forward`） | 远程有本地没有的提交 | 按提示先 Pull 并解决冲突；插件不做强制推送 |
| 多仓库工程提示找不到匹配仓库 | 没有任何仓库的 remote 指向该 GitLab 项目 | 设置里填写项目全路径，或为该仓库添加对应 remote |
| 切分支后 IDE 右下角未更新 | 命令行修改 `HEAD` 后 IDE 需要重读仓库状态 | 插件在切分支后已触发刷新；仍不生效时手动 Refresh |
| 切换界面语言后未变化 | 组件文案在构造时求值 | 重启 IDE |
| 界面出现 `settings.xxx` 这类文字 | 资源束缺键 | 反馈该文字，属缺陷 |
| 刷新后状态仍是旧值 | 列表走 GraphQL，读的是服务端已算好的值 | 打开该 MR 的详情会触发重算并回写列表行 |

## 限制

- 认证方式仅 Personal Access Token，单服务器、单账号；不支持 OAuth
- 不提供独立的「检出 MR 分支」入口；切分支只发生在合并后收尾、创建 MR 后切目标分支、冲突解决三处
- Diff 通过单次 `/changes` 请求获取，无分页；单文件渲染上限 3000 行
- 列表不自动轮询，需手动刷新；流水线关注是唯一有定时器的场景
- 流水线列表最多展示 30 条
- Job 日志仅渲染尾部 4000 行
- 已读标记上限 500 条，超出按写入时间淘汰

## 与内置 GitLab 插件

- 两者可同时启用，互不修改对方的文件与配置
- 「从内置插件导入 Token」读取 `options\gitlab.xml` 的账户列表，使用 `CredentialAttributes("GitLab", accountId)` 通过平台 `PasswordSafe` 读取凭据
- 内置插件使用 OAuth 登录时，导入的 token 会过期

## 反馈

问题与建议提交至 `github.com/hakil/GitLabPlus/issues`。反馈时附上 IDEA 版本、插件版本，以及 `Help → Show Log in Explorer` 中 `idea.log` 的相关片段。

## 版本

| 版本 | 内容 |
| --- | --- |
| 0.5.2 | 新建 MR 计算中自动静默重查可合并性；以 detailedMergeStatus 为准判定可合并；未跟踪文件不再阻止本地解决冲突 |
| 0.5.1 | 区分冲突解决后的提交与推送结果，仅推送成功后自动刷新可合并状态；修复合并后 Git fetch 的进度上下文异常；替换已弃用的冲突调度 API |
| 0.5.0 | 本地解决冲突（IDEA 原生三栏合并，解决完直接提交）；合并方向可选；界面中英双语；可合并性识别 `broken_status` 并自动重算 |
| 0.4.0 | 创建 MR 后可切换到目标分支；切换项目联动 Git Log 页仓库；可合并性区分「计算中」并退避重取；详情刷新回写列表 |
| 0.3.1 | 修复选择分支后输入框残留 `[]` 并被判为空分支 |
| 0.3.0 | 新建 MR 分支下拉支持输入即时匹配；输入限定可见 ASCII |
| 0.2.0 | 服务层按资源拆分；HTTP 与 git 调用超时；流水线关注使用独立调度器；审阅人改为成员多选；讨论列表过滤系统条目；Diff 支持 `diff_refs` 回退与 IDE 原生对比；界面文案国际化与语言切换 |
| 0.1.0 | 列表、详情、操作、评审、Diff 与行内评论、合并后刷新本地 Git |
