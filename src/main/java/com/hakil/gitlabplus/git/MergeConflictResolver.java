package com.hakil.gitlabplus.git;

import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 本地处理 GitLab MR 冲突的 Git 状态机。IDEA 原生 merge dialog 由 UI 层打开。
 *
 * <p>安全边界：已跟踪文件必须干净；只对与远端一致的本地分支做 merge；
 * 绝不 reset / force push / 自动 stash；merge 失败或没有冲突时恢复原分支。</p>
 *
 * <p>未跟踪文件不阻止开始（同 {@link PostMergeActions#isDirty}）：git 在切换/合并
 * 遇到会被覆盖的未跟踪文件时自己会拒绝，不会静默覆盖；开始前把它们记进会话，
 * 提交/中止时的「merge 之外改动」检查不把这些本来就存在的文件算进去。</p>
 */
public final class MergeConflictResolver {

  private MergeConflictResolver() {
  }

  /** 已准备好的未完成 merge。只能通过 finish 或 abort 结束。 */
  public record Session(File workDir,
                        String iid,
                        MergeDirection direction,
                        String originalBranch,
                        String operationBranch,
                        String sourceBranch,
                        String targetBranch,
                        String pushRemote,
                        String pushBranch,
                        String mergeHeadRef,
                        String targetHeadRef,
                        List<File> conflictFiles,
                        List<String> mergePaths,
                        List<String> untrackedBefore) {
  }

  public record StartResult(Session session, String failure) {
    public boolean started() {
      return session != null;
    }
  }

  /** 未执行 push 时退出码为空；提交成功不代表推送成功。 */
  public record FinishResult(boolean committed, @Nullable Integer pushExitCode, String detail) {
    public boolean pushed() {
      return Integer.valueOf(0).equals(pushExitCode);
    }

    public boolean pushFailed() {
      return pushExitCode != null && !pushed();
    }
  }

  /**
   * 反向（目标合入源）默认推送源分支；正向（源合入目标）默认只本地提交，
   * 避免默认直推目标分支绕过 MR 审批。
   */
  public static boolean defaultPush(MergeDirection direction) {
    return direction != MergeDirection.SOURCE_INTO_TARGET;
  }

  /**
   * 取 MR 源分支在目标仓库里的引用与目标分支，然后开始一个不自动提交的 merge。
   *
   * @param targetProject MR 目标项目全路径（用于定位获取 refs 的 remote）
   * @param sourceProject MR 源项目全路径（fork 时与目标不同；为空按目标项目处理）
   */
  public static StartResult start(File workDir,
                                  String targetProject,
                                  String sourceProject,
                                  String iid,
                                  String sourceBranch,
                                  String targetBranch,
                                  MergeDirection direction) {
    if (workDir == null || !workDir.isDirectory()) {
      return failure(GitLabPlusBundle.message("conflict.err.repoMissing"));
    }
    if (!validIid(iid) || !validBranch(workDir, sourceBranch) || !validBranch(workDir, targetBranch)) {
      return failure(GitLabPlusBundle.message("conflict.err.invalidArgs"));
    }
    MergeDirection selectedDirection = direction == null
        ? MergeDirection.TARGET_INTO_SOURCE : direction;
    String sourceOwner = sourceProject == null || sourceProject.isBlank() ? targetProject : sourceProject;

    // 只看已跟踪文件：未跟踪文件切分支/merge 时 git 会保留，遇到冲突会自己拒绝。
    GitProcess.Result status = GitProcess.run(workDir, 30, "status", "--porcelain=v1", "--untracked-files=no");
    if (!status.ok()) {
      return failure(GitLabPlusBundle.message("conflict.err.statusFailed", status.combined()));
    }
    if (!status.stdout().isBlank()) {
      return failure(GitLabPlusBundle.message("conflict.err.dirtyWorkspace"));
    }

    String originalBranch = PostMergeActions.currentBranch(workDir);
    if (originalBranch == null || originalBranch.isBlank()) {
      return failure(GitLabPlusBundle.message("conflict.err.detachedHead"));
    }

    String targetRemote = remoteForProject(workDir, targetProject, false);
    if (targetRemote == null) {
      return failure(GitLabPlusBundle.message("conflict.err.targetRemoteMissing", targetProject));
    }
    String sourcePushRemote = remoteForProject(workDir, sourceOwner, true);
    if (sourcePushRemote == null) {
      return failure(GitLabPlusBundle.message("conflict.err.sourceRemoteMissing", sourceOwner));
    }

    String mergeHeadRef = "refs/gitlabplus/merge-requests/" + iid + "/head";
    String targetHeadRef = "refs/gitlabplus/merge-requests/" + iid + "/target";
    GitProcess.Result fetchMr = GitProcess.run(workDir, GitProcess.NETWORK_TIMEOUT_SECONDS,
        "fetch", "--no-tags", "--no-recurse-submodules", targetRemote,
        "refs/merge-requests/" + iid + "/head:" + mergeHeadRef);
    if (!fetchMr.ok()) {
      return failure(GitLabPlusBundle.message("conflict.err.mrRefFailed", fetchMr.combined()));
    }
    GitProcess.Result fetchTarget = GitProcess.run(workDir, GitProcess.NETWORK_TIMEOUT_SECONDS,
        "fetch", "--no-tags", "--no-recurse-submodules", targetRemote,
        "+refs/heads/" + targetBranch + ":" + targetHeadRef);
    if (!fetchTarget.ok()) {
      cleanupRefs(workDir, mergeHeadRef, targetHeadRef);
      return failure(GitLabPlusBundle.message("conflict.err.targetRefFailed", targetBranch, fetchTarget.combined()));
    }

    String operationBranch = selectedDirection == MergeDirection.TARGET_INTO_SOURCE
        ? sourceBranch : targetBranch;
    String incomingRef = selectedDirection == MergeDirection.TARGET_INTO_SOURCE
        ? targetHeadRef : mergeHeadRef;
    String expectedHeadRef = selectedDirection == MergeDirection.TARGET_INTO_SOURCE
        ? mergeHeadRef : targetHeadRef;
    String pushRemote = selectedDirection == MergeDirection.TARGET_INTO_SOURCE
        ? sourcePushRemote : targetRemote;

    String localHead = revParse(workDir, "refs/heads/" + operationBranch);
    if (localHead == null) {
      cleanupRefs(workDir, mergeHeadRef, targetHeadRef);
      return failure(GitLabPlusBundle.message("conflict.err.branchMissing", operationBranch));
    }
    String expectedHead = revParse(workDir, expectedHeadRef);
    if (expectedHead == null || !localHead.equals(expectedHead)) {
      cleanupRefs(workDir, mergeHeadRef, targetHeadRef);
      return failure(GitLabPlusBundle.message("conflict.err.branchOutOfSync", operationBranch));
    }

    GitProcess.Result checkout = GitProcess.run(workDir, 30, "switch", operationBranch);
    if (!checkout.ok()) {
      cleanupRefs(workDir, mergeHeadRef, targetHeadRef);
      return failure(GitLabPlusBundle.message("conflict.err.checkoutFailed", operationBranch, checkout.combined()));
    }
    GitProcess.Result merge = GitProcess.run(workDir, 120,
        "merge", "--no-ff", "--no-commit", "--no-edit", incomingRef);
    if (!hasMergeHead(workDir)) {
      GitProcess.Result restore = GitProcess.run(workDir, 30, "switch", originalBranch);
      cleanupRefs(workDir, mergeHeadRef, targetHeadRef);
      String reason = merge.combined().isBlank() ? GitLabPlusBundle.message("conflict.err.noMergeCreated") : merge.combined();
      if (!restore.ok()) {
        reason += GitLabPlusBundle.message("conflict.err.restoreFailedSuffix", restore.combined());
      }
      return failure(GitLabPlusBundle.message("conflict.err.notInMerge", reason));
    }

    List<File> conflictFiles = conflictedFiles(workDir);
    if (conflictFiles.isEmpty()) {
      GitProcess.Result abort = GitProcess.run(workDir, 30, "merge", "--abort");
      GitProcess.Result restore = GitProcess.run(workDir, 30, "switch", originalBranch);
      cleanupRefs(workDir, mergeHeadRef, targetHeadRef);
      String reason = abort.ok()
          ? GitLabPlusBundle.message("conflict.err.noConflictLocally") : abort.combined();
      if (!restore.ok()) {
        reason += GitLabPlusBundle.message("conflict.err.restoreFailedSuffix", restore.combined());
      }
      return failure(reason);
    }

    Session session = new Session(workDir, iid, selectedDirection, originalBranch, operationBranch,
        sourceBranch, targetBranch, pushRemote, operationBranch, mergeHeadRef, targetHeadRef,
        conflictFiles, changedPaths(workDir, "diff", "--name-only", "-z", "HEAD"),
        changedPaths(workDir, "ls-files", "--others", "--exclude-standard", "-z"));
    return new StartResult(session, "");
  }

  /** 终止未提交的 merge 并切回原分支；存在 merge 之外的改动时拒绝执行。 */
  public static String abort(Session session) {
    if (session == null) {
      return GitLabPlusBundle.message("conflict.err.sessionMissing");
    }
    if (!hasMergeHead(session.workDir())) {
      return GitLabPlusBundle.message("conflict.err.abortNoMerge");
    }
    PathListing tracked = changedPathsOrNull(session.workDir(), "diff", "--name-only", "-z", "HEAD");
    PathListing untracked = changedPathsOrNull(session.workDir(),
        "ls-files", "--others", "--exclude-standard", "-z");
    if (tracked == null || untracked == null) {
      return GitLabPlusBundle.message("conflict.err.abortVerifyFailed");
    }
    if (hasExtraPaths(session, tracked, untracked)) {
      return GitLabPlusBundle.message("conflict.err.abortExtraChanges");
    }
    GitProcess.Result abort = GitProcess.run(session.workDir(), 30, "merge", "--abort");
    if (!abort.ok()) {
      return GitLabPlusBundle.message("conflict.err.abortFailed", abort.combined());
    }
    GitProcess.Result restore = GitProcess.run(session.workDir(), 30, "switch", session.originalBranch());
    cleanupRefs(session.workDir(), session.mergeHeadRef(), session.targetHeadRef());
    if (!restore.ok()) {
      return GitLabPlusBundle.message("conflict.err.abortedRestoreFailed", session.originalBranch(), restore.combined());
    }
    return GitLabPlusBundle.message("conflict.err.aborted", session.originalBranch());
  }

  /** 完成冲突解决并提交；推送失败时保留本地提交，不强推。 */
  public static FinishResult finish(Session session, boolean push) {
    if (session == null || !hasMergeHead(session.workDir())) {
      return new FinishResult(false, null, GitLabPlusBundle.message("conflict.err.finishNoMerge"));
    }
    List<File> unresolved = conflictedFiles(session.workDir());
    if (!unresolved.isEmpty()) {
      return new FinishResult(false, null, GitLabPlusBundle.message("conflict.err.stillConflicted", unresolved.size()));
    }
    PathListing tracked = changedPathsOrNull(session.workDir(), "diff", "--name-only", "-z", "HEAD");
    PathListing untracked = changedPathsOrNull(session.workDir(),
        "ls-files", "--others", "--exclude-standard", "-z");
    if (tracked == null || untracked == null) {
      return new FinishResult(false, null, GitLabPlusBundle.message("conflict.err.finishVerifyFailed"));
    }
    if (hasExtraPaths(session, tracked, untracked)) {
      return new FinishResult(false, null, GitLabPlusBundle.message("conflict.err.finishExtraChanges"));
    }
    GitProcess.Result commit = GitProcess.run(session.workDir(), 120, "commit", "--no-edit");
    if (!commit.ok()) {
      return new FinishResult(false, null,
          GitLabPlusBundle.message("conflict.err.commitFailed", commit.combined()));
    }
    if (!push) {
      cleanupRefs(session.workDir(), session.mergeHeadRef(), session.targetHeadRef());
      return new FinishResult(true, null,
          GitLabPlusBundle.message("conflict.err.committedLocal", session.operationBranch()));
    }
    GitProcess.Result pushResult = GitProcess.run(session.workDir(), GitProcess.NETWORK_TIMEOUT_SECONDS,
        "push", "-u", session.pushRemote(), session.pushBranch());
    cleanupRefs(session.workDir(), session.mergeHeadRef(), session.targetHeadRef());
    if (!pushResult.ok()) {
      String reason = pushResult.timedOut()
          ? GitLabPlusBundle.message("push.timeout", GitProcess.NETWORK_TIMEOUT_SECONDS)
          : pushResult.combined().replaceAll("(?i)(https?://)[^/\\s]+@", "$1***@");
      if (reason.isBlank()) {
        reason = GitLabPlusBundle.message("push.unknownReason");
      }
      return new FinishResult(true, pushResult.exitCode(),
          GitLabPlusBundle.message("conflict.err.pushFailed", session.operationBranch(), reason));
    }
    return new FinishResult(true, pushResult.exitCode(),
        GitLabPlusBundle.message("conflict.err.committedPushed", session.pushBranch()));
  }

  /** 仓库中当前未解决的冲突文件。 */
  public static List<File> conflictedFiles(File workDir) {
    if (workDir == null) {
      return List.of();
    }
    GitProcess.Result run = GitProcess.run(workDir, 30, "diff", "--name-only", "--diff-filter=U", "-z");
    if (!run.ok()) {
      return List.of();
    }
    List<File> files = new ArrayList<>();
    for (String path : run.stdout().split("\u0000")) {
      if (!path.isBlank()) {
        files.add(new File(workDir, path));
      }
    }
    return List.copyOf(files);
  }

  private static boolean hasExtraPaths(Session session, PathListing tracked, PathListing untracked) {
    List<String> changed = new ArrayList<>(tracked.paths());
    for (String path : untracked.paths()) {
      // 开始前就存在的未跟踪文件不是本次 merge 产生的改动，不参与检查。
      if (!session.untrackedBefore().contains(path)) {
        changed.add(path);
      }
    }
    return changed.stream().anyMatch(path -> !session.mergePaths().contains(path));
  }

  private static boolean validIid(String iid) {
    return iid != null && iid.matches("[0-9]+");
  }

  private static boolean validBranch(File workDir, String branch) {
    if (branch == null || branch.isBlank() || branch.startsWith("-")) {
      return false;
    }
    return GitProcess.run(workDir, 10, "check-ref-format", "--branch", branch).ok();
  }

  /**
   * 按 URL 匹配 remote。
   *
   * @param push true 比较 push 地址（fork 里指向源项目），false 比较 fetch 地址（指向目标项目）
   * @return 匹配不到返回 {@code null}，由调用方提示，不猜测
   */
  private static String remoteForProject(File workDir, String projectPath, boolean push) {
    GitProcess.Result names = GitProcess.run(workDir, 20, "remote");
    if (!names.ok()) {
      return null;
    }
    List<String> remotes = names.stdout().lines().map(String::trim).filter(name -> !name.isEmpty()).toList();
    if (remotes.isEmpty()) {
      return null;
    }
    String wanted = projectPath == null ? "" : projectPath.trim();
    for (String remote : remotes) {
      List<String> args = new ArrayList<>(List.of("remote", "get-url"));
      if (push) {
        args.add("--push");
      }
      args.add(remote);
      GitProcess.Result url = GitProcess.run(workDir, 20, args.toArray(String[]::new));
      GitProjectResolver.Resolved resolved = url.ok()
          ? GitProjectResolver.parseRemoteUrl(url.stdout().trim()) : null;
      if (resolved != null && resolved.projectPath().equalsIgnoreCase(wanted)) {
        return remote;
      }
    }
    return null;
  }

  private static String revParse(File workDir, String ref) {
    GitProcess.Result result = GitProcess.run(workDir, 20, "rev-parse", "--verify", ref);
    return result.ok() ? result.stdout().trim() : null;
  }

  private static List<String> changedPaths(File workDir, String... args) {
    PathListing listing = changedPathsOrNull(workDir, args);
    return listing == null ? List.of() : listing.paths();
  }

  /** 命令失败返回 {@code null}，与「没有改动」区分开。 */
  private static PathListing changedPathsOrNull(File workDir, String... args) {
    GitProcess.Result result = GitProcess.run(workDir, 30, args);
    if (!result.ok()) {
      return null;
    }
    List<String> paths = Arrays.stream(result.stdout().split("\u0000"))
        .filter(path -> !path.isBlank())
        .distinct()
        .toList();
    return new PathListing(paths);
  }

  private record PathListing(List<String> paths) {
  }

  private static boolean hasMergeHead(File workDir) {
    return GitProcess.run(workDir, 15, "rev-parse", "--verify", "-q", "MERGE_HEAD").ok();
  }

  private static void cleanupRefs(File workDir, String... refs) {
    for (String ref : refs) {
      if (ref != null && !ref.isBlank()) {
        GitProcess.run(workDir, 15, "update-ref", "-d", ref);
      }
    }
  }

  private static StartResult failure(String message) {
    return new StartResult(null, message == null || message.isBlank() ? GitLabPlusBundle.message("conflict.err.startGeneric") : message);
  }
}
