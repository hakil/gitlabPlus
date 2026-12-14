package com.hakil.gitlabplus.ui;

import com.hakil.gitlabplus.model.MergeRequestDetails;
import com.hakil.gitlabplus.git.MergeConflictResolver;
import com.hakil.gitlabplus.git.MergeConflictService;
import com.hakil.gitlabplus.git.MergeDirection;
import com.hakil.gitlabplus.git.PostMergeActions;
import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import com.hakil.gitlabplus.settings.GitLabPlusSettings;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.vcs.AbstractVcsHelper;
import com.intellij.openapi.vcs.merge.MergeProvider;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import git4idea.GitVcs;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 本地解决 MR 冲突的 UI 流程：准备 merge、交给 IDEA 原生冲突工具、完成或中止。
 *
 * <p>git 操作全部在后台线程；只有 VCS 对话框与确认框在 EDT。</p>
 */
public final class MergeConflictFlow {

  private static final Logger LOG = Logger.getInstance(MergeConflictFlow.class);

  private MergeConflictFlow() {
  }

  /**
   * 启动本地 merge 并打开 IDEA 原生冲突解决界面。
   *
   * @param status 本地操作的进度或未推送的原因；仅修改工作区时不刷新远端 MR
   * @param onPushed 仅在推送成功后通知详情页重新查询 GitLab
   */
  public static void start(Project project,
                           MergeRequestDetails details,
                           File workDir,
                           String targetProject,
                           Consumer<String> status,
                           Runnable onPushed) {
    if (workDir == null) {
      Messages.showWarningDialog(project,
          GitLabPlusBundle.message("conflict.noRepository"), GitLabPlusBundle.message("conflict.title"));
      return;
    }
    MergeConflictService sessions = MergeConflictService.getInstance(project);
    if (sessions.active()) {
      Messages.showInfoMessage(project,
          GitLabPlusBundle.message("conflict.alreadyActive"), GitLabPlusBundle.message("conflict.title"));
      return;
    }
    MergeDirection direction = GitLabPlusSettings.getInstance().getMergeConflictDirection();
    String prompt = GitLabPlusBundle.message("conflict.startPrompt",
        direction.getDescription(), details.sourceBranch, details.targetBranch);
    if (Messages.showOkCancelDialog(project, prompt, GitLabPlusBundle.message("conflict.title"),
        GitLabPlusBundle.message("conflict.startOk"),
        Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.OK) {
      return;
    }

    progress(project, GitLabPlusBundle.message("conflict.preparing"), () -> {
      MergeConflictResolver.StartResult result = MergeConflictResolver.start(workDir,
          targetProject, details.sourceProjectPath, details.iid,
          details.sourceBranch, details.targetBranch, direction);
      invokeWriteSafe(project, () -> {
        if (!result.started()) {
          status.accept(GitLabPlusBundle.message("conflict.startFailed"));
          Messages.showErrorDialog(project, result.failure(), GitLabPlusBundle.message("conflict.title"));
          return;
        }
        sessions.start(result.session());
        PostMergeActions.refreshIdeState(project, workDir);
        status.accept(GitLabPlusBundle.message("conflict.started", result.session().operationBranch()));
        openMergeDialog(project, result.session(), status, onPushed);
      });
    });
  }

  /**
   * 在写安全上下文里执行：{@code AbstractVcsHelper.showMergeDialogWithResult} 内部会刷新 VFS，
   * 而刷新 VFS 属于模型变更，只允许发生在 write-safe context。
   *
   * <p>{@code TransactionGuard.submitTransaction} 已被平台弃用，官方建议改为
   * {@code Application.invokeLater}，并传入一个在写安全上下文里创建的 modality；
   * 拿不准时用 {@link ModalityState#nonModal()}——它恒为 write-safe，
   * 而 {@code any()} 恒为 write-unsafe。project 销毁后不再执行。</p>
   */
  private static void invokeWriteSafe(Project project, @NotNull Runnable action) {
    ApplicationManager.getApplication().invokeLater(action, ModalityState.nonModal(),
                                                   ignored -> project.isDisposed());
  }

  /**
   * 打开 IDEA 自带的冲突解决对话框。
   *
   * <p>关闭后若冲突已清零，直接进入提交确认（{@link #finish}），不再要求用户回详情页
   * 再点一次「完成本地合并」；冲突仍存在时只提示剩余文件数，提交入口仍在详情页。</p>
   */
  private static void openMergeDialog(Project project,
                                      MergeConflictResolver.Session session,
                                      Consumer<String> status,
                                      Runnable onPushed) {
    List<VirtualFile> files = new ArrayList<>();
    for (File file : session.conflictFiles()) {
      VirtualFile vf = VfsUtil.findFileByIoFile(file, true);
      if (vf != null) {
        files.add(vf);
      }
    }
    if (files.isEmpty()) {
      Messages.showWarningDialog(project,
          GitLabPlusBundle.message("conflict.filesMissing"), GitLabPlusBundle.message("conflict.title"));
      return;
    }
    try {
      MergeProvider provider = GitVcs.getInstance(project).getMergeProvider();
      if (provider == null) {
        Messages.showWarningDialog(project,
            GitLabPlusBundle.message("conflict.noProvider"), GitLabPlusBundle.message("conflict.title"));
        return;
      }
      AbstractVcsHelper.getInstance(project).showMergeDialogWithResult(files, provider);
    }
    catch (Exception e) {
      Messages.showErrorDialog(project, String.valueOf(e.getMessage()),
          GitLabPlusBundle.message("conflict.title"));
      return;
    }
    int remaining = MergeConflictResolver.conflictedFiles(session.workDir()).size();
    if (remaining > 0) {
      // 用户可能只解决了部分文件就关掉对话框：此时不能提交，
      // 否则未解决的文件（含冲突标记）会被一并提交。
      status.accept(GitLabPlusBundle.message("conflict.remaining", remaining));
      Messages.showWarningDialog(project,
          GitLabPlusBundle.message("conflict.remaining", remaining),
          GitLabPlusBundle.message("conflict.title"));
      return;
    }
    status.accept(GitLabPlusBundle.message("conflict.resolved"));
    // 冲突已清零：直接弹提交确认（可选推送），省掉「回详情页再点完成」这一步。
    finish(project, status, onPushed);
  }

  /** 提交已解决的 merge；是否推送由对话框决定（默认按方向策略）。 */
  public static void finish(Project project, Consumer<String> status, Runnable onPushed) {
    MergeConflictService sessions = MergeConflictService.getInstance(project);
    MergeConflictResolver.Session session = sessions.session();
    if (session == null) {
      Messages.showInfoMessage(project,
          GitLabPlusBundle.message("conflict.none"), GitLabPlusBundle.message("conflict.title"));
      return;
    }
    int remaining = MergeConflictResolver.conflictedFiles(session.workDir()).size();
    if (remaining > 0) {
      Messages.showWarningDialog(project,
          GitLabPlusBundle.message("conflict.stillConflicted", remaining),
          GitLabPlusBundle.message("conflict.title"));
      return;
    }
    boolean defaultPush = MergeConflictResolver.defaultPush(session.direction());
    MergeFinishDialog dialog = new MergeFinishDialog(project, session, defaultPush);
    if (!dialog.showAndGet()) {
      return;
    }
    boolean push = dialog.push();
    progress(project, GitLabPlusBundle.message("conflict.finishing"), () -> {
      MergeConflictResolver.FinishResult result = MergeConflictResolver.finish(session, push);
      // 不把仓库地址、分支名或可能携带凭据的 Git 输出写入日志。
      LOG.info("local merge finish: iid=" + session.iid() + " direction=" + session.direction()
          + " pushRequested=" + push + " committed=" + result.committed()
          + " pushExit=" + (result.pushExitCode() == null ? "not-run" : result.pushExitCode())
          + " pushed=" + result.pushed());
      invokeWriteSafe(project, () -> {
        if (result.committed()) {
          sessions.clear();
          PostMergeActions.refreshIdeState(project, session.workDir());
        }
        reportFinish(result, status, onPushed);
        String title = GitLabPlusBundle.message("conflict.title");
        if (!result.committed()) {
          Messages.showErrorDialog(project, result.detail(), title);
        }
        else if (result.pushFailed()) {
          Messages.showWarningDialog(project, result.detail(), title);
        }
        else {
          Messages.showInfoMessage(project, result.detail(), title);
        }
      });
    });
  }

  /** 自动完成和菜单手动完成共用：只有 Git 确认推送成功后，才进入远端重算。 */
  static void reportFinish(MergeConflictResolver.FinishResult result, Consumer<String> status, Runnable onPushed) {
    if (result.pushed()) {
      onPushed.run();
    }
    else {
      // 弹窗保留完整原因；状态栏只显示首行，不展示多行 Git 输出。
      status.accept(result.detail().lines().findFirst().orElse(""));
    }
  }

  /** 中止：撤销未提交 merge 并切回原分支。 */
  public static void abort(Project project, Consumer<String> status, Consumer<Boolean> onChanged) {
    MergeConflictService sessions = MergeConflictService.getInstance(project);
    MergeConflictResolver.Session session = sessions.session();
    if (session == null) {
      Messages.showInfoMessage(project,
          GitLabPlusBundle.message("conflict.none"), GitLabPlusBundle.message("conflict.title"));
      return;
    }
    if (Messages.showOkCancelDialog(project,
        GitLabPlusBundle.message("conflict.abortPrompt", session.originalBranch()),
        GitLabPlusBundle.message("conflict.title"),
        GitLabPlusBundle.message("conflict.abortOk"),
        Messages.getCancelButton(), Messages.getWarningIcon()) != Messages.OK) {
      return;
    }
    progress(project, GitLabPlusBundle.message("conflict.aborting"), () -> {
      String detail = MergeConflictResolver.abort(session);
      invokeWriteSafe(project, () -> {
        sessions.clear();
        PostMergeActions.refreshIdeState(project, session.workDir());
        onChanged.accept(false);
        status.accept(detail);
        Messages.showInfoMessage(project, detail, GitLabPlusBundle.message("conflict.title"));
      });
    });
  }

  /** 不可取消的后台任务：git 已在 {@code GitProcess} 里带超时，这里只负责不冻结 UI。 */
  private static void progress(Project project, String title, @NotNull Runnable work) {
    ProgressManager.getInstance().run(new Task.Backgroundable(project, title, false) {
      @Override
      public void run(@NotNull ProgressIndicator indicator) {
        work.run();
      }
    });
  }
}
