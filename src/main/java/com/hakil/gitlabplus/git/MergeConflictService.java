package com.hakil.gitlabplus.git;

import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.Nullable;

/**
 * 保存当前项目里正在进行的本地冲突解决会话。
 *
 * <p>会话必须跨对话框存活：用户可能关掉 IDEA 的 merge 面板后去编辑器里改代码，
 * 再用「完成本地合并」收尾。</p>
 */
@Service(Service.Level.PROJECT)
public final class MergeConflictService {

  private volatile MergeConflictResolver.Session session;

  public static MergeConflictService getInstance(Project project) {
    return project.getService(MergeConflictService.class);
  }

  public @Nullable MergeConflictResolver.Session session() {
    return session;
  }

  public boolean active() {
    return session != null;
  }

  /** 该会话是否属于指定 MR，避免在另一个 MR 上误用句柄。 */
  public boolean activeFor(String iid) {
    MergeConflictResolver.Session current = session;
    return current != null && iid != null && iid.equals(current.iid());
  }

  public void start(MergeConflictResolver.Session started) {
    this.session = started;
  }

  public void clear() {
    this.session = null;
  }
}
