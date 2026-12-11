package com.hakil.gitlabplus.git;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.execution.process.ProcessOutput;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;

import java.io.File;
import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * 合并成功后的本地 Git 收尾动作（全部可选，默认关闭）。
 *
 * <p>为什么用命令行而不是 {@code GitBrancher}：IDEA 262 拆分 vcs-git 后
 * {@code GitLocalBranch} 的父类、{@code GitReference} 等不在插件可编译的
 * classpath 上（已实测缺失），而 {@code git} 本身在 PATH 中可用。
 * 所以这里用 {@link GeneralCommandLine} 直接调 git，行为可预期且不依赖内部类。</p>
 */
public final class PostMergeActions {

  private static final Logger LOG = Logger.getInstance(PostMergeActions.class);
  private static final int TIMEOUT_MS = 60_000;

  private PostMergeActions() {
  }

  /** 单步执行结果。 */
  public record Step(String name, boolean ok, String detail) {
    @Override
    public String toString() {
      return (ok ? "✓ " : "✗ ") + name + (ok || detail == null || detail.isBlank() ? "" : " — " + detail);
    }
  }

  /** 全部步骤。 */
  public record Result(List<Step> steps) {
    public boolean isEmpty() {
      return steps.isEmpty();
    }

    /** 用于通知文案的多行摘要；无动作时返回空串。 */
    public String summary() {
      if (steps.isEmpty()) {
        return "";
      }
      StringBuilder sb = new StringBuilder();
      for (Step step : steps) {
        sb.append("<br>").append(step);
      }
      return sb.toString();
    }
  }

  /**
   * 依次执行：切到目标分支 → 删除本地源分支（均受开关控制）。
   *
   * <p>安全性：不删当前所在分支；分支名与目标分支相同时跳过；单步失败不影响其他步骤。</p>
   */
  public static Result apply(Project project,
                             String targetBranch,
                             String sourceBranch,
                             boolean checkoutTarget,
                             boolean deleteLocalSource) {
    if (!checkoutTarget && !deleteLocalSource) {
      return new Result(List.of());
    }
    List<Step> steps = new ArrayList<>();
    for (GitRepository repository : GitRepositoryManager.getInstance(project).getRepositories()) {
      VirtualFile root = repository.getRoot();
      if (root == null) {
        continue;
      }
      File dir = new File(root.getPath());
      String current = currentBranch(dir);

      if (checkoutTarget && notBlank(targetBranch) && !targetBranch.equals(current)) {
        steps.add(runGit(dir, GitLabPlusBundle.message("postMerge.checkoutTarget", targetBranch), "checkout", targetBranch));
      }
      if (deleteLocalSource && notBlank(sourceBranch)) {
        String nowCurrent = currentBranch(dir);
        if (sourceBranch.equals(nowCurrent)) {
          steps.add(new Step(GitLabPlusBundle.message("postMerge.deleteSource", sourceBranch), false, GitLabPlusBundle.message("postMerge.skip.current")));
        }
        else if (sourceBranch.equals(targetBranch)) {
          steps.add(new Step(GitLabPlusBundle.message("postMerge.deleteSource", sourceBranch), false, GitLabPlusBundle.message("postMerge.skip.sameBranch")));
        }
        else {
          steps.add(runGit(dir, GitLabPlusBundle.message("postMerge.deleteSource", sourceBranch), "branch", "-D", sourceBranch));
        }
      }
      // 命令行改动了工作区/引用，必须让 IDE 重读，否则分支与变更列表不跟着变
      refreshIdeState(project, dir);
    }
    return new Result(steps);
  }

  /**
   * 创建 MR 后单独切到目标分支。
   *
   * <p>与合并后动作的区别：这里**必须先确认工作区干净**。创建 MR 只是开工，
   * 用户可能正处在编辑中；带着未提交修改切分支会把改动带到另一条分支上，
   * 所以有任何未提交内容就不切，只回报原因，不做 stash。</p>
   */
  public static Result checkoutTarget(File workDir, String branch) {
    if (workDir == null || !notBlank(branch)) {
      return new Result(List.of());
    }
    String current = currentBranch(workDir);
    if (branch.equals(current)) {
      return new Result(List.of(new Step(GitLabPlusBundle.message("postMerge.checkoutTarget", branch), false, GitLabPlusBundle.message("postMerge.skip.alreadyThere"))));
    }
    if (isDirty(workDir)) {
      return new Result(List.of(new Step(GitLabPlusBundle.message("postMerge.checkoutTarget", branch), false, GitLabPlusBundle.message("postMerge.skip.dirty"))));
    }
    return new Result(List.of(runGit(workDir, GitLabPlusBundle.message("postMerge.checkoutTarget", branch), "checkout", branch)));
  }

  /**
   * 工作区是否有未提交修改。
   *
   * <p>只统计**已跟踪文件**（{@code --untracked-files=no}）：未跟踪文件切分支时会被 git 保留，
   * 不构成“丢改动”风险；把它们算进来会让几乎所有仓库都被判脏，导致永远不切换。
   * 若未跟踪文件与目标分支冲突，git 会自己拒绝并报错，不会静默覆盖。</p>
   */
  public static boolean isDirty(File workDir) {
    if (workDir == null) {
      return false;
    }
    try {
      GeneralCommandLine cmd =
          new GeneralCommandLine(List.of("git", "status", "--porcelain", "--untracked-files=no"))
              .withWorkDirectory(workDir)
              .withCharset(StandardCharsets.UTF_8);
      ProcessOutput output = new CapturingProcessHandler(cmd).runProcess(TIMEOUT_MS);
      return output.getExitCode() == 0 && !output.getStdout().isBlank();
    }
    catch (Throwable t) {
      LOG.warn("cannot check working tree status in " + workDir, t);
      // 判断不了就不切：避免在未知状态下改动工作区
      return true;
    }
  }

  /**
   * 命令行改动后通知 IDE 重新读取仓库状态。
   *
   * <p>不刷新的话：`git checkout` 在磁盘上生效了（.git/HEAD 已变），但 IDEA 的
   * GitRepository 仍持有旧快照，右下角分支、VCS 变更、Local Changes 都不跟着变，
   * 表现为「提示切换成功但没切换」。</p>
   */
  public static void refreshIdeState(Project project, File workDir) {
    if (project == null || workDir == null || project.isDisposed()) {
      return;
    }
    // GitRepository.update() 要求后台线程（在 EDT 调用会抛 Access from EDT not allowed，
    // 异常被吞后表现为「什么都没刷新」）。所以统一放到线程池执行。
    ApplicationManager.getApplication().executeOnPooledThread(() -> doRefreshIdeState(project, workDir));
  }

  private static void doRefreshIdeState(Project project, File workDir) {
    if (project.isDisposed()) {
      return;
    }
    try {
      // 关键：命令行了 .git/HEAD，但 VFS 缓存的还是旧内容。不先刷新 VFS，
      // repository.update() 读到的仍是旧 HEAD，分支显示不会变（这正是“手动刷新才变”的原因）。
      VirtualFile head = LocalFileSystem.getInstance()
          .refreshAndFindFileByIoFile(new File(workDir, ".git/HEAD"));
      if (head == null) {
        // worktree / submodule 的 .git 是文件，换路径再试一次
        head = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(new File(workDir, ".git"));
      }
      VirtualFile root = LocalFileSystem.getInstance().findFileByIoFile(workDir);
      if (root == null) {
        LOG.info("refresh state: root not found for " + workDir);
        return;
      }
      GitRepository repository = GitRepositoryManager.getInstance(project).getRepositoryForRoot(root);
      if (repository != null) {
        repository.update();
        LOG.info("refresh state: head=" + (head == null ? "missing" : head.getPath())
                 + " repository.update() for " + workDir);
        return;
      }
      root.refresh(false, false);
      LOG.info("refresh state: vfs refresh for " + workDir);
    }
    catch (Throwable failure) {
      LOG.warn("cannot refresh IDE repository state for " + workDir, failure);
    }
  }

  private static Step runGit(File workDir, String label, String... args) {
    try {
      List<String> command = new ArrayList<>();
      command.add("git");
      command.addAll(List.of(args));
      GeneralCommandLine cmd = new GeneralCommandLine(command)
          .withWorkDirectory(workDir)
          .withCharset(StandardCharsets.UTF_8);
      ProcessOutput output = new CapturingProcessHandler(cmd).runProcess(TIMEOUT_MS);
      if (output.getExitCode() == 0) {
        return new Step(label, true, "");
      }
      String detail = (output.getStderr() + " " + output.getStdout()).trim();
      return new Step(label, false, detail.length() > 300 ? detail.substring(0, 300) + "…" : detail);
    }
    catch (Throwable t) {
      LOG.warn("post-merge git action failed: " + String.join(" ", args), t);
      return new Step(label, false, t.getMessage());
    }
  }

  /** 读 {@code .git/HEAD} 得当前分支（detached 时返回 null）。 */
  public static String currentBranch(File workDir) {
    try {
      File head = new File(workDir, ".git/HEAD");
      if (!head.isFile()) {
        return null;
      }
      String text = Files.readString(head.toPath(), StandardCharsets.UTF_8).trim();
      if (text.startsWith("ref: refs/heads/")) {
        return text.substring("ref: refs/heads/".length()).trim();
      }
    }
    catch (Throwable t) {
      LOG.info("cannot read HEAD in " + workDir, t);
    }
    return null;
  }

  private static boolean notBlank(String value) {
    return value != null && !value.isBlank();
  }
}
