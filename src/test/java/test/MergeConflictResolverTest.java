package test;

import com.hakil.gitlabplus.git.MergeConflictResolver;
import com.hakil.gitlabplus.git.MergeDirection;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 本地冲突解决状态机：拒绝条件、完成提交、中止还原。
 *
 * <p>用真实 git 仓库构造冲突（而不是 mock），因为要验证的正是
 * {@code MERGE_HEAD}、{@code diff --diff-filter=U} 这些只有真 git 才有的状态。</p>
 */
class MergeConflictResolverTest extends SuiteTestSupport {

  @Test
  void suite() throws Exception {
    // ---- 纯逻辑：方向默认值与推送策略 ----
    TestAssert.eq("缺失配置默认目标合入源", MergeDirection.TARGET_INTO_SOURCE,
                  MergeDirection.fromConfig(null));
    TestAssert.eq("空串默认目标合入源", MergeDirection.TARGET_INTO_SOURCE,
                  MergeDirection.fromConfig("  "));
    TestAssert.eq("非法值默认目标合入源", MergeDirection.TARGET_INTO_SOURCE,
                  MergeDirection.fromConfig("NOT_A_DIRECTION"));
    TestAssert.eq("合法值原样解析", MergeDirection.SOURCE_INTO_TARGET,
                  MergeDirection.fromConfig("SOURCE_INTO_TARGET"));
    TestAssert.eq("反向默认推送", true, MergeConflictResolver.defaultPush(MergeDirection.TARGET_INTO_SOURCE));
    TestAssert.eq("正向默认不推送", false,
                  MergeConflictResolver.defaultPush(MergeDirection.SOURCE_INTO_TARGET));

    // ---- 拒绝条件（早于任何网络与分支改动） ----
    Path temp = Files.createTempDirectory("gitlabplus-conflict");
    try {
      File repo = temp.resolve("repo").toFile();
      run(temp.toFile(), "init", repo.getPath());
      configure(repo);
      Files.writeString(repo.toPath().resolve("file.txt"), "base\n");
      run(repo, "add", ".");
      run(repo, "commit", "-m", "base");
      run(repo, "branch", "-M", "main");

      run(repo, "checkout", "-b", "dev");
      Files.writeString(repo.toPath().resolve("file.txt"), "dev\n");
      run(repo, "commit", "-am", "dev change");

      run(repo, "checkout", "main");
      run(repo, "checkout", "-b", "feature");
      Files.writeString(repo.toPath().resolve("file.txt"), "feature\n");
      run(repo, "commit", "-am", "feature change");

      Files.writeString(repo.toPath().resolve("file.txt"), "dirty\n");
      MergeConflictResolver.StartResult dirty = MergeConflictResolver.start(repo, "group/proj",
          "group/proj", "1", "feature", "dev", MergeDirection.TARGET_INTO_SOURCE);
      TestAssert.eq("已跟踪文件有修改时被拒绝", false, dirty.started());
      TestAssert.eq("脏工作区提示不提 stash", true, dirty.failure().contains("stash"));
      run(repo, "checkout", "--", "file.txt");

      // 未跟踪文件不再当作脏：走到 remote 检查才算通过这一步
      Files.writeString(repo.toPath().resolve("untracked.txt"), "u\n");
      MergeConflictResolver.StartResult untracked = MergeConflictResolver.start(repo, "group/proj",
          "group/proj", "1", "feature", "dev", MergeDirection.TARGET_INTO_SOURCE);
      TestAssert.eq("未跟踪文件不拦 start", true, untracked.failure().contains("remote"));
      Files.deleteIfExists(repo.toPath().resolve("untracked.txt"));

      MergeConflictResolver.StartResult badIid = MergeConflictResolver.start(repo, "group/proj",
          "group/proj", "1;rm -rf /", "feature", "dev", MergeDirection.TARGET_INTO_SOURCE);
      TestAssert.eq("非法 iid 被拒绝", false, badIid.started());

      MergeConflictResolver.StartResult badBranch = MergeConflictResolver.start(repo, "group/proj",
          "group/proj", "1", "-f", "dev", MergeDirection.TARGET_INTO_SOURCE);
      TestAssert.eq("以短横线开头的分支被拒绝", false, badBranch.started());

      MergeConflictResolver.StartResult noRemote = MergeConflictResolver.start(repo, "group/proj",
          "group/proj", "1", "feature", "dev", MergeDirection.TARGET_INTO_SOURCE);
      TestAssert.eq("无匹配 remote 被拒绝", false, noRemote.started());
      TestAssert.eq("无 remote 提示不猜", true, noRemote.failure().contains("remote"));

      // ---- 真实冲突：finish 与 abort ----
      run(repo, "merge", "--no-ff", "--no-commit", "dev");
      TestAssert.eq("冲突文件被识别", 1,
                    MergeConflictResolver.conflictedFiles(repo).size());

      // 开始前就存在的未跟踪文件不算 merge 之外的新增改动
      Files.writeString(repo.toPath().resolve("untracked.txt"), "u\n");
      MergeConflictResolver.Session session = new MergeConflictResolver.Session(repo, "1",
          MergeDirection.TARGET_INTO_SOURCE, "main", "feature", "feature", "dev",
          "origin", "feature", "refs/gitlabplus/mr/1/head", "refs/gitlabplus/mr/1/target",
          MergeConflictResolver.conflictedFiles(repo), List.of("file.txt"), List.of("untracked.txt"));

      MergeConflictResolver.FinishResult blocked = MergeConflictResolver.finish(session, false);
      TestAssert.eq("仍有冲突时不提交", false, blocked.committed());
      TestAssert.eq("仍有冲突时提示数量", true, blocked.detail().contains("1"));

      // 解决冲突
      Files.writeString(repo.toPath().resolve("file.txt"), "resolved\n");
      run(repo, "add", "file.txt");
      MergeConflictResolver.FinishResult extra = MergeConflictResolver.finish(
          new MergeConflictResolver.Session(repo, "1", MergeDirection.TARGET_INTO_SOURCE,
              "main", "feature", "feature", "dev", "origin", "feature",
              "refs/gitlabplus/mr/1/head", "refs/gitlabplus/mr/1/target",
              MergeConflictResolver.conflictedFiles(repo), List.of("other.txt"), List.of()), false);
      TestAssert.eq("存在 merge 外改动时拒绝提交", false, extra.committed());

      MergeConflictResolver.FinishResult done = MergeConflictResolver.finish(session, false);
      TestAssert.eq("解决后可提交", true, done.committed());
      TestAssert.eq("未跟踪文件原地保留", true, Files.exists(repo.toPath().resolve("untracked.txt")));
      Files.deleteIfExists(repo.toPath().resolve("untracked.txt"));
      TestAssert.eq("未勾选推送则不推送", false, done.pushed());
      TestAssert.eq("提交后 MERGE_HEAD 消失", false, hasMergeHead(repo));
      TestAssert.eq("提交信息为 merge 提交", true, lastCommitMessage(repo).contains("Merge"));

      // 再次制造冲突（新文件，两侧各自新增），验证中止还原
      run(repo, "checkout", "feature");
      Files.writeString(repo.toPath().resolve("b.txt"), "feature-b\n");
      run(repo, "add", "b.txt");
      run(repo, "commit", "-m", "feature b");
      run(repo, "checkout", "main");
      Files.writeString(repo.toPath().resolve("b.txt"), "main-b\n");
      run(repo, "add", "b.txt");
      run(repo, "commit", "-m", "main b");
      // 模拟 start：originalBranch=main，切到待操作分支后 merge
      run(repo, "checkout", "feature");
      run(repo, "merge", "--no-ff", "--no-commit", "main");
      TestAssert.eq("第二次进入冲突", 1, MergeConflictResolver.conflictedFiles(repo).size());
      MergeConflictResolver.Session toAbort = new MergeConflictResolver.Session(repo, "2",
          MergeDirection.TARGET_INTO_SOURCE, "main", "feature", "feature", "main",
          "origin", "feature", "refs/gitlabplus/mr/2/head", "refs/gitlabplus/mr/2/target",
          MergeConflictResolver.conflictedFiles(repo), List.of("b.txt"), List.of());
      String abortDetail = MergeConflictResolver.abort(toAbort);
      TestAssert.eq("中止后 MERGE_HEAD 消失", false, hasMergeHead(repo));
      TestAssert.eq("中止后切回原分支", "main", currentBranch(repo));
      TestAssert.eq("中止提示切回分支", true, abortDetail.contains("main"));

      // 已无 merge 时再次中止：只提示，不改分支
      String second = MergeConflictResolver.abort(toAbort);
      TestAssert.eq("重复中止不报错", true, second.contains("没有未完成的 merge"));
      TestAssert.eq("重复中止仍在原分支", "main", currentBranch(repo));
    }
    finally {
      deleteTree(temp);
    }
  }

  private static boolean hasMergeHead(File repo) throws Exception {
    Process process = new ProcessBuilder("git", "rev-parse", "--verify", "-q", "MERGE_HEAD")
        .directory(repo).redirectErrorStream(true).start();
    process.getInputStream().readAllBytes();
    return process.waitFor() == 0;
  }

  private static String currentBranch(File repo) throws Exception {
    return output(repo, "rev-parse", "--abbrev-ref", "HEAD").trim();
  }

  private static String lastCommitMessage(File repo) throws Exception {
    return output(repo, "log", "-1", "--pretty=%s");
  }

  private static String output(File dir, String... args) throws Exception {
    List<String> cmd = new java.util.ArrayList<>();
    cmd.add("git");
    cmd.addAll(List.of(args));
    Process process = new ProcessBuilder(cmd).directory(dir).redirectErrorStream(true).start();
    String text = new String(process.getInputStream().readAllBytes());
    process.waitFor();
    return text;
  }

  private static void configure(File repo) throws Exception {
    run(repo, "config", "user.email", "test@example.com");
    run(repo, "config", "user.name", "test");
  }

  private static void run(File dir, String... args) throws Exception {
    output(dir, args);
  }

  private static void deleteTree(Path path) {
    try {
      Files.walk(path).sorted((a, c) -> c.getNameCount() - a.getNameCount())
          .forEach(p -> p.toFile().delete());
    }
    catch (Exception ignored) {
      // 清理失败不影响断言
    }
  }
}
