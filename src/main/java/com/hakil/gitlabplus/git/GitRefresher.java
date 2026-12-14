package com.hakil.gitlabplus.git;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import com.intellij.openapi.vfs.VirtualFile;
import git4idea.fetch.GitFetchResult;
import git4idea.fetch.GitFetchSupport;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * 合并后的本地 Git 刷新。
 *
 * <p>合并发生在远端，本地引用与分支视图不会自动更新；fetch + prune 之后 IDEA 的
 * VCS 面板、分支树与 incoming/outgoing 计数由平台自身刷新。</p>
 *
 * <p>多仓库工程里一次性 fetch 全部仓库会让合并结果等待所有网络往返。因此只对
 * <b>本次合并对应的仓库</b>同步 fetch（它的状态直接影响刚完成的操作），
 * 其余仓库转到后台线程异步 fetch。</p>
 */
public final class GitRefresher {

  private static final Logger LOG = Logger.getInstance(GitRefresher.class);

  private GitRefresher() {
  }

  public record Result(boolean success, int repositoryCount, String message) {
  }

  /**
   * 同步刷新与本次操作对应的仓库，其余仓库后台异步刷新。
   *
   * @param primaryWorkDir 目标仓库工作目录；为 {@code null} 时退化为「同步刷新全部」
   *                       之外的路径（不阻塞，全部转后台）
   */
  public static Result fetchPrimaryThenOthersAsync(Project project, File primaryWorkDir) {
    List<GitRepository> repositories = GitRepositoryManager.getInstance(project).getRepositories();
    if (repositories.isEmpty()) {
      return new Result(false, 0, GitLabPlusBundle.message("fetch.noRepo"));
    }
    List<String> roots = new ArrayList<>();
    for (GitRepository repository : repositories) {
      VirtualFile root = repository.getRoot();
      roots.add(root == null ? null : root.getPath());
    }
    int primaryIndex = indexOfRoot(roots, primaryWorkDir);

    List<GitRepository> others = new ArrayList<>(repositories);
    GitRepository primary = null;
    if (primaryIndex >= 0) {
      primary = others.remove(primaryIndex);
    }

    Result result;
    if (primary != null) {
      result = fetchSync(project, List.of(primary), repositoryName(primary));
    }
    else {
      // 无法确定主仓库时不在前台等待任何网络操作
      result = new Result(true, 0, "");
    }

    if (!others.isEmpty()) {
      List<GitRepository> background = List.copyOf(others);
      ApplicationManager.getApplication().executeOnPooledThread(() -> {
        try {
          GitFetchResult fetched = withProgressContext(() ->
              GitFetchSupport.fetchSupport(project).fetchAllRemotes(background));
          LOG.info("background git fetch: " + background.size() + " repositories, successful="
                       + fetched.isSuccessful());
        }
        catch (Throwable t) {
          // 后台刷新失败不影响合并结果
          LOG.info("background git fetch failed", t);
        }
      });
    }
    return result;
  }

  private static Result fetchSync(Project project, List<GitRepository> repositories, String name) {
    try {
      GitFetchResult result = withProgressContext(() ->
          GitFetchSupport.fetchSupport(project).fetchDefaultRemote(repositories));
      if (result.isSuccessful()) {
        return new Result(true, repositories.size(), GitLabPlusBundle.message("fetch.done", name));
      }
      return new Result(false, repositories.size(), GitLabPlusBundle.message("fetch.failed", name));
    }
    catch (Throwable t) {
      LOG.warn("git fetch failed after merge", t);
      return new Result(false, repositories.size(), GitLabPlusBundle.message("fetch.error", t.getMessage()));
    }
  }

  /**
   * 在带 ProgressIndicator 的线程上下文里执行 fetch。
   *
   * <p>平台 fetch 成功后会把 {@code GitFetchHandler} 的全部扩展点实现回调一遍，例如 GitHub 插件的
   * 保护分支规则加载，其中用到 {@code runBlockingCancellable}，要求当前线程上下文存在 Job 或
   * ProgressIndicator；裸后台线程两者都没有，会抛
   * “There is no ProgressIndicator or Job in this thread”，fetch 本身也就此中断。</p>
   *
   * <p>这里挂一个不显示 UI 的 indicator：既满足该前提，也不会在后台刷新时弹出进度窗口。</p>
   */
  private static GitFetchResult withProgressContext(Supplier<GitFetchResult> action) {
    GitFetchResult[] holder = new GitFetchResult[1];
    ProgressManager.getInstance().runProcess(() -> holder[0] = action.get(), new EmptyProgressIndicator());
    return holder[0];
  }

  private static String repositoryName(GitRepository repository) {
    VirtualFile root = repository.getRoot();
    return root == null ? GitLabPlusBundle.message("fetch.repoFallback") : root.getName();
  }

  /**
   * 在仓库根路径列表里定位工作目录。
   *
   * @return 匹配项下标，找不到（或参数为空）返回 {@code -1}
   */
  public static int indexOfRoot(List<String> roots, File workDir) {
    if (roots == null || workDir == null) {
      return -1;
    }
    String target = normalize(workDir.getPath());
    for (int i = 0; i < roots.size(); i++) {
      String root = roots.get(i);
      if (root != null && normalize(root).equals(target)) {
        return i;
      }
    }
    return -1;
  }

  /** 去掉尾部分隔符并统一分隔符，便于比较 Windows 下的 \ 与 / 混用。 */
  public static String normalize(String path) {
    if (path == null) {
      return "";
    }
    String normalized = path.replace('\\', '/');
    while (normalized.length() > 1 && normalized.endsWith("/")) {
      normalized = normalized.substring(0, normalized.length() - 1);
    }
    return normalized;
  }
}
