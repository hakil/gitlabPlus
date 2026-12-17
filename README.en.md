# GitLab+ Merge Tool

An IntelliJ IDEA plugin for browsing GitLab merge requests, reading details and reviews, reviewing diffs, inspecting pipelines, creating and merging requests, and resolving conflicts locally — all inside the IDE.

> Chinese documentation: [README.md](README.md)

| Item | Value |
| --- | --- |
| Source version | 0.5.2 |
| Plugin ID | `com.hakil.gitlabplus` |
| Marketplace | `plugins.jetbrains.com/plugin/36206-gitlab-merge-tool` |
| Target IDE | IntelliJ IDEA 2026.2 or newer (`since-build=262`) |
| Language and build | Java 25, Gradle + IntelliJ Platform Gradle Plugin 2.x |
| Required modules | `com.intellij.modules.platform`, `Git4Idea` |
| Self-test | 37 test classes / 78 cases, runs offline |

## Getting started

1. Install the plugin (see "Installing and upgrading") and restart the IDE.
2. Open `Settings → Tools → GitLab+ Merge Tool` and fill in the GitLab server URL and a Personal Access Token with the `api` scope.
3. Select the full path of the GitLab project inside your workspace, or let the plugin derive it from a git remote; on first setup the right-hand list is filled with every scanned remote project.
4. Open the `GitLab+` tool window on the right edge, pick the project and press Refresh to load merge requests.
5. Press Self-check at the bottom of the list to confirm the read-only paths work: token, project visibility, GraphQL list, REST changes, discussions, approvals and reactions.

The token is never written to a configuration file — it lives in the IDE credential store. If you are already signed in to the bundled GitLab plugin, use Import token in the settings page.

## Features

### Merge request list

- State filter: all / opened / merged / closed
- Cursor pagination, 50 per page; Load more appends
- Search across number, title, source branch and target branch
- List and detail form a vertical split, initially 40:60 and draggable; with no row selected the detail is hidden and the list fills the area
- Header: project, state, new MR, refresh; the search box sits above the list; footer: load more and self-check

### Details and actions

Tabs: overview, description, discussions, changes, CI.

Overview fields: state, branches, author, assignees, reviewers, approvals, labels, pipeline, mergeable, conflicts, draft, squash strategy, created, updated, current account permissions. The description is rendered as Markdown.

Actions: merge, squash and merge, approve, revoke approval, close, reopen, mark draft/ready, rebase, set reviewers, open in browser, refresh details, plus local conflict resolution under `More ▾`.

Merge dialog fields: commit message, squash commits, delete the source branch after merge. The commit message is prefilled with GitLab's default and is not sent when left unchanged.

Reviewers are picked from the project member list, filterable by username or name.

### Mergeability

Mergeability is computed asynchronously on the GitLab side, so the API can report three kinds of results:

| Result | How it looks | What the plugin does |
| --- | --- | --- |
| In progress | `detailedMergeStatus` is `CHECKING` / `UNCHECKED` / `PREPARING` | Overview shows "calculating..."; silent retries run in the background |
| Needs a recheck | `BROKEN_STATUS` | Retry after 1, 2, 4, 8, 15 and 15 seconds while conflicts remain, after a push, or while the status is unsettled |
| Final | `MERGEABLE` / `CI_MUST_PASS` / `NOT_APPROVED` and friends | Shown as-is, no recalculation |

Opening an MR that still has conflicts, or a newly created MR whose status is still being calculated, triggers silent background retries until a result arrives. After the plugin pushes a resolution, the status bar shows retry progress if GitLab has not yet returned a stable result. A successful push does not guarantee that the MR can be merged.

Refresh details asks GitLab to recheck mergeability. The plugin displays the result from the MR details.

### Review

- The discussion list holds human comments only; `system=true` entries are hidden by default and can be shown
- Reply to the selected discussion; post a new comment; both through a dialog
- Resolve / Unresolve: `PUT /merge_requests/:iid/discussions/:did` with the query parameter `resolved=true|false`
- Reaction toggle: reads `award_emoji` of the first non-system note, removing the reaction when already given and adding it otherwise

### Changes

- Per-file unified diff with dual line numbers, green added lines and red removed lines
- Comment on the selected line, or generate a `suggestion` block
- Viewed marks are keyed by `headSha` and expire when it changes; viewed files show `✓` and grey out, and can be hidden
- Rendering is capped at 3000 lines per file, with a notice for the truncated part
- "Open in IDE diff" fetches both sides and hands them to the IDE's native two-pane comparison
- When `diff_refs` are missing the plugin falls back to the latest `/versions` entry; if still incomplete, inline comments are disabled with the reason shown

### Pipelines and job logs

- Lists every pipeline related to the MR above the job table, split evenly; selecting a pipeline shows its jobs
- Columns: `#`, state, trigger, origin, SHA, created. The trigger column uses a right arrow (`feature/x → dev`); origin is one of merge / MR check / push / target branch / schedule, falling back to GitLab's raw `source`
- Pipelines are aggregated from four sources and deduplicated: MR association, merge commit sha, target branch, source branch; at most 30
- Job actions: run (`manual`), retry (`failed` / `canceled` / `success`), cancel (`running` / `pending`)
- Pipeline actions: retry, cancel, refresh, open in browser
- Pipeline watch: polls by pipeline id every 10 seconds, pushes state changes to the UI, sends a graded notification on completion; default timeout 30 minutes, configurable
- Job log: per-line colouring (errors red, warnings orange, success green, group markers grey, commands blue), ANSI escapes and `\r` removed, Ctrl+wheel font zoom, jump to end, copy all, optional auto-refresh while running, tail limited to 4000 lines

### Creating a merge request

- Source and target are editable drop-downs tagged `[local·pushed]` / `[local·not pushed]` / `[remote only]`; typing filters immediately (exact > prefix > contains)
- Source defaults to the current branch
- Target ordering by source prefix: `feature/*`, `bugfix/*` → `dev`, `develop`, `development`; `hotfix/*`, `fix/*` → `master`, `main`, `prod`, `production`; `release/*` → `master`, `main`
- Title defaults to `Merge branch '<source>' into '<target>'`; both title and description templates are configurable
- When local commits are ahead of the remote, `git push -u origin <branch>` runs automatically; no forced push
- A rejected push aborts creation and asks you to pull first
- Optional: switch to the target branch after creating (skipped when the working tree has uncommitted changes)

### Post-merge local actions

- Refreshes git refs: the repository matching this merge fetches its default remote synchronously, other repositories fetch in the background
- Optional: check out the target branch (off by default)
- Optional: delete the merged local source branch (off by default)
- Steps run independently; a failure does not affect the merge result

### Resolving conflicts locally

- Entry: `More ▾ → Resolve conflicts locally` in the detail view; enabled only when the MR is open and has conflicts
- Preconditions: no uncommitted changes to tracked files (untracked files do not block), local branch matching the commit on GitLab, and a remote pointing at both the target and the source project
- Direction: `target into source` (default) or `source into target`, configured in settings
- Flow: `git fetch` the MR ref and target branch → check out the branch to work on → `git merge --no-commit` → open the IDE's native three-pane merge tool
- When all conflicts are resolved, confirm the commit. Push is selected by default for target into source and cleared for source into target. You can change it in the dialog.
- A successful push refreshes mergeability for the current MR. If you commit locally only or the push fails, the status message stays visible and the plugin does not retry the push. A warning shows the Git error if the push fails.
- Abort: `git merge --abort` and switch back to the original branch; committed history is never rewritten
- Never runs `reset`, never force pushes, never stashes; refuses to start when tracked files have uncommitted changes
- Fork setups need a remote for the source project; when none is found the plugin reports it instead of guessing

### Self-check

Self-check at the bottom of the list runs the read-only paths in one go: token validity, project visibility, GraphQL list, REST changes and `diff_refs`, discussions, approvals, reactions and pipelines. The report lists each result with key data (file count, added/removed lines, inline versus standalone `award_emoji` counts) so you can tell a plugin problem from a server or permission problem.

### UI language

Values: follow system (default), Chinese, English. A restart is required. Bundles live in `src/main/resources/messages/`.

## Requirements

- IntelliJ IDEA 2026.2+
- JDK 25 for compilation (Gradle starts on JDK 17 and the toolchain selects 25)
- Gradle comes from the project wrapper; no separate installation
- GitLab Personal Access Token with the `api` scope

## Installing and upgrading

### From the Marketplace

`Settings → Plugins → Marketplace`, search for `GitLab+ Merge Tool` and install. Later versions are offered by the IDE's update notification.

### From a local build

```powershell
# IDEA closed
powershell -ExecutionPolicy Bypass -File scripts\install.ps1

# IDEA still running: wait for it to exit, up to 7200 seconds
powershell -ExecutionPolicy Bypass -File scripts\install.ps1 -WaitSeconds 7200
```

You can also use `Settings → Plugins → ⚙ → Install Plugin from Disk` and pick `build\distributions\GitLabPlus-<version>.zip`.

Install location: `%APPDATA%\JetBrains\IntelliJIdea*\plugins\GitLabPlus\`. The script picks the newest zip in `build\distributions` and overwrites the directory.

While IDEA runs, the plugin jar is memory-mapped and cannot be replaced.

Uninstall by deleting that `GitLabPlus` directory or via `Settings → Plugins → Installed`. Settings and tokens live outside it: delete `options\gitlab-plus.xml` and `options\gitlab-plus-language.xml` manually if needed; the token stays in the IDE credential store.

## Building

```powershell
.\gradlew.bat buildPlugin
```

Output: `build\distributions\GitLabPlus-<version>.zip`, containing `GitLabPlus/lib/GitLabPlus-<version>.jar`.

The platform dependency comes from the local IDEA installation pointed at by `platformLocalPath` in `gradle.properties`:

```properties
platformLocalPath=D:/IDEA/2026.2
```

Override with `-PplatformLocalPath=...` or `~/.gradle/gradle.properties`. To download a distribution instead, replace `local(...)` with `intellijIdea("2026.2")` in `build.gradle.kts`.

Single source of the version: `pluginVersion` in `gradle.properties`, which drives the jar name, the zip name and `<version>` in `plugin.xml`.

Other tasks:

```powershell
.\gradlew.bat compileJava        # compile only
.\gradlew.bat buildPlugin        # produce the plugin zip
.\gradlew.bat test               # run every self-test
.\gradlew.bat verifyPlugin       # binary compatibility check (downloads the verifier, slow)
```

Publishing to the Marketplace:

```powershell
.\gradlew.bat clean test buildPlugin publishPlugin
```

The token is read from `intellijPlatformPublishingToken`, which may live in the user-level `~/.gradle/gradle.properties`, the `ORG_GRADLE_PROJECT_intellijPlatformPublishingToken` environment variable, or be passed with `-P`. Every release needs a higher `pluginVersion` and a new `change-notes` entry in `plugin.xml`.

## Self-test

```powershell
.\gradlew.bat test
```

37 test classes / 78 cases, using JUnit 5. Conflict resolution tests use local Git repositories to verify the remote commit and refresh behaviour for local-only commits, rejected pushes and successful pushes.

Coverage: diff parsing and position building, discussion parsing, pipeline state and role, merge direction and the conflict state machine (including real git repositories with conflicts and aborts), branch ordering and push decisions (including non-fast-forward rejection), template rendering, Markdown rendering, ANSI stripping, log truncation and colouring, viewed-index eviction, remote URL parsing, capability trimming, mergeability classification and recheck parameters, status colour classification, bundle key parity and exact Locale matching, and component-level behaviour of the branch picker (filtering, arrow-key selection without changing the text, Enter to complete then submit, non-ASCII input not swallowing the original text).

Component-level tests need a display: with no display (`java.awt.GraphicsEnvironment.isHeadless()` is true) they skip via `Assumptions` instead of failing. On a headless Linux machine run them through a virtual display:

```bash
xvfb-run -a ./gradlew test
```

`gradlew check` adds two validations: `verifyPluginProjectConfiguration` (project configuration matches dependency declarations) and `verifyPluginStructure` (zip structure and descriptor). The binary compatibility check `verifyPlugin` is slow and runs manually.

## Configuration

`Settings → Tools → GitLab+ Merge Tool`

| Setting | Values and notes |
| --- | --- |
| GitLab server | Server URL, also the credential key; clear the old token before switching servers |
| Access token | Stored in the IDE credential store, never in the config file; can be imported from the bundled plugin or cleared separately |
| Project full path | `group/sub/project`; derived from git remotes when empty |
| Project dropdown | Left list holds scanned remote projects, right list is the dropdown content; move left/right and reorder; an empty right list means all projects |
| Post-merge actions | Switch to the target branch, delete the merged local source branch; both off by default |
| New MR templates | Title and description templates supporting `${source}` `${target}` `${branchTitle}` `${project}`; empty means the built-in default |
| Default list state | `all` / `opened` / `merged` / `closed` |
| New MR defaults | Delete source branch, squash commits |
| Pipeline watch timeout | Minutes, 30 by default |
| UI language | Follow system / Chinese / English |
| Conflict direction | Target into source (default) / source into target |

Configuration files:

| File | Content |
| --- | --- |
| `options\gitlab-plus.xml` | Server, projects, templates, defaults, dropdown order, merge direction |
| `options\gitlab-plus-language.xml` | UI language |

The token is stored in the IDE credential store and is not in these files.

## Project layout

```
build.gradle.kts             build script (IntelliJ Platform Gradle Plugin 2.x)
settings.gradle.kts          project name
gradle.properties            version, platform path, compiler flags
gradle/wrapper/              Gradle wrapper
src/main/java/com/hakil/gitlabplus/
  api/        GraphQL queries, capability probing, REST paths and client, JSON parsing
  git/        repository and remote resolution, branch listing and push, post-merge actions,
              conflict state machine, process wrapper
  i18n/       bundle entry point, UI language service
  model/      records and pure functions
  service/    MergeRequestApi, MergeRequestActions, PipelineApi, GitLabService,
              review and diff services, self-check, pipeline watch
  settings/   persisted settings, token storage, bundled-plugin token import, settings broadcast
  storage/    viewed-mark storage
  ui/         tool window, detail panel, dialogs, table models, renderers, conflict flow
src/main/resources/
  META-INF/plugin.xml
  META-INF/pluginIcon.svg
  messages/GitLabPlusBundle.properties
  messages/GitLabPlusBundle_zh_CN.properties
src/test/java/               37 JUnit 5 test classes
docs/api-contracts.md        implemented endpoints and parameter rules
scripts/install.ps1          install script (supports -WaitSeconds)
```

## Troubleshooting

| Symptom | Cause | What to do |
| --- | --- | --- |
| "No access token configured" | The GitLab API only accepts Personal Access Tokens, not account passwords | Create a token with the `api` scope and paste it |
| GraphQL error `Field 'xxx' doesn't exist` | This server version lacks that field | The plugin trims queries via introspection; if it still fails, run Self-check to see the capability source |
| GraphQL returns `project: null` | Wrong project path, token lacks access, or the request is unauthenticated (unauthenticated requests do not return 401) | Verify the full path and the token's permissions |
| Creating an MR returns 409 | An open merge request already exists for that source branch | The message contains its number; open that request |
| Merge button is unavailable | The server reports `mergeable=false` (conflicts, failing CI, missing approval, draft, cannot be merged) | Check the mergeable and conflicts fields in the overview |
| Conflicts resolved locally but the MR is still unmergeable | The resolution was not pushed, or GitLab is still checking merge conditions | Verify that the remote branch contains the resolution commit. After a manual push, click Refresh details. If already pushed, check CI and approvals. |
| Push rejected (`non-fast-forward`) | The remote has commits missing locally | Pull and resolve conflicts as prompted; the plugin never force pushes |
| Multi-repository workspace reports no matching repository | No remote points at that GitLab project | Enter the project full path in settings, or add the matching remote |
| IDE branch indicator does not update after a checkout | After a command-line `HEAD` change the IDE must reread repository state | The plugin triggers a refresh; if it still lags, invoke Refresh manually |
| UI language change has no effect | Component texts are evaluated when created | Restart the IDE |
| Somewhere shows `settings.xxx` | Missing bundle key | Report the text; it is a defect |
| Refreshing keeps showing an old value | The list uses GraphQL and reads the value already stored on the server | Opening the MR detail triggers a recalculation and writes the result back to that row |

## Limitations

- Authentication is Personal Access Token only: single server, single account, no OAuth
- No standalone "check out MR branch" action; branch switching only happens in post-merge actions, after creating an MR, and during conflict resolution
- Diffs come from a single `/changes` request without pagination; rendering is capped at 3000 lines per file
- The list does not poll automatically and needs a manual refresh; pipeline watch is the only timer-driven feature
- At most 30 pipelines are listed
- Job logs render the last 4000 lines only
- Viewed marks are capped at 500 entries, evicting the oldest

## Relation to the bundled GitLab plugin

- Both can be enabled at once; neither modifies the other's files or settings
- "Import token from the bundled plugin" reads the account list from `options\gitlab.xml` and reads credentials through the platform `PasswordSafe` using `CredentialAttributes("GitLab", accountId)`
- If the bundled plugin signs in through OAuth, the imported token expires

## Feedback

Report issues and suggestions at `github.com/hakil/GitLabPlus/issues`. Include the IDEA version, the plugin version, and the relevant `idea.log` excerpt from `Help → Show Log in Explorer`.

## Versions

| Version | Content |
| --- | --- |
| 0.5.2 | Silent background retries while a newly created MR is still being checked; mergeability decided by `detailedMergeStatus`; untracked files no longer block local conflict resolution |
| 0.5.1 | Distinguish local commits from failed and successful pushes after conflict resolution. Refresh mergeability only after a successful push, supply a progress indicator for post-merge fetches and replace the deprecated scheduling API. |
| 0.5.0 | Resolve conflicts locally (IDE native three-pane merge, commit right after); configurable merge direction; full Chinese/English UI; mergeability recognises `broken_status` and recalculates automatically |
| 0.4.0 | Switch to the target branch after creating an MR; sync the Git Log repository filter on project switch; distinguish `checking` mergeability with backoff; write detail results back to the list |
| 0.3.1 | Fix the `[]` residue in the branch field that made the branch look empty |
| 0.3.0 | Type-ahead matching in the new-MR branch drop-downs; input limited to visible ASCII |
| 0.2.0 | Service layer split by resource; HTTP and git timeouts; dedicated scheduler for pipeline watch; reviewers picked from project members; system notes filtered out of discussions; `diff_refs` fallback and IDE native diff; UI text moved to resource bundles with language switching |
| 0.1.0 | List, details, actions, review, diff with inline comments, local git refresh after merge |
