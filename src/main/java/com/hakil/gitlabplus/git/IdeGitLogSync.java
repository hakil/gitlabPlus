package com.hakil.gitlabplus.git;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcs.log.VcsLogFilterCollection;
import com.intellij.vcs.log.VcsLogRootFilter;
import com.intellij.vcs.log.impl.VcsProjectLog;
import com.intellij.vcs.log.ui.filter.VcsLogFilterUiEx;
import com.intellij.vcs.log.visible.filters.VcsLogFiltersKt;

import java.io.File;
import java.util.Collection;
import kotlin.Unit;

import java.util.List;

/**
 * 让 Git 工具窗口的 Log 页跟随插件当前选中的 GitLab 项目。
 *
 * <p>{@code GitRepositoryManager} 没有「设置选中仓库」的 API —— 选中态是各面板自己的 UI 状态。
 * Log 页的「Repository」筛选本质是一条 {@link VcsLogRootFilter}，因此这里改的是
 * {@link VcsLogFilterUiEx#setFilters}，而不是去改某个下拉框的选中项。</p>
 *
 * <p>{@code VcsLogRootFilter} 的实现类 {@code VcsLogRootFilterImpl} 是包私有、无法构造，
 * 所以这里提供自己的实现：接口只要求 {@link VcsLogRootFilter#getRoots()}，
 * {@code getKey()} 有默认实现并返回 {@code VcsLogFilterCollection.ROOT_FILTER}。</p>
 */
public final class IdeGitLogSync {

  private static final Logger LOG = Logger.getInstance(IdeGitLogSync.class);

  private IdeGitLogSync() {
  }

  /**
   * 把 Log 页的 root 过滤切到该仓库；其它过滤条件保持不变。
   *
   * <p>失败只记日志：这是联动增强，不该影响切换项目这个主操作。</p>
   */
  public static void selectRepository(Project project, File workDir) {
    if (project == null || workDir == null || project.isDisposed()) {
      return;
    }
    VirtualFile root = LocalFileSystem.getInstance().findFileByIoFile(workDir);
    if (root == null) {
      LOG.info("log sync: root not found for " + workDir);
      return;
    }
    ApplicationManager.getApplication().invokeLater(() -> {
      if (project.isDisposed()) {
        return;
      }
      try {
        // 用 VcsProjectLog.Companion.runInMainLog：VcsLogContentUtil.runInMainLog 已标记 deprecated，
        // 官方给出的替代正是这个入口（@RequiresEdt，调用方已在 invokeLater 中）。
        VcsProjectLog.Companion.runInMainLog(project, ui -> {
          try {
            VcsLogFilterUiEx filterUi = ui.getFilterUi();
            VcsLogFilterCollection current = filterUi.getFilters();
            VcsLogFilterCollection withoutRoot =
                VcsLogFiltersKt.without(current, VcsLogFilterCollection.ROOT_FILTER);
            filterUi.setFilters(VcsLogFiltersKt.with(withoutRoot, new SingleRootFilter(List.of(root))));
            LOG.info("log sync: root filter set to " + root.getPath());
          }
          catch (Throwable failure) {
            LOG.warn("log sync: cannot set root filter", failure);
          }
          return Unit.INSTANCE;
        });
      }
      catch (Throwable failure) {
        LOG.warn("log sync: cannot run in main log for " + workDir, failure);
      }
    });
  }

  /** 只包含单个仓库的 root 过滤。 */
  static final class SingleRootFilter implements VcsLogRootFilter {

    private final Collection<VirtualFile> roots;

    SingleRootFilter(Collection<VirtualFile> roots) {
      this.roots = List.copyOf(roots);
    }

    @Override
    public Collection<VirtualFile> getRoots() {
      return roots;
    }

    @Override
    public String toString() {
      return "SingleRootFilter" + roots;
    }
  }
}
