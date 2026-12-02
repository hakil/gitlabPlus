package test;

import org.junit.jupiter.api.Test;
import com.hakil.gitlabplus.git.PostMergeActions;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 合并后收尾动作的纯逻辑自测：HEAD 解析、结果摘要、步骤文案。
 */
class PostMergeActionsTest extends SuiteTestSupport {

    @Test
  void suite() throws Exception {
    Path temp = Files.createTempDirectory("gitlabplus-head");
    try {
      Path gitDir = temp.resolve(".git");
      Files.createDirectories(gitDir);

      Files.writeString(gitDir.resolve("HEAD"), "ref: refs/heads/feature/login\n", StandardCharsets.UTF_8);
      TestAssert.eq("分支名解析", "feature/login", PostMergeActions.currentBranch(temp.toFile()));

      Files.writeString(gitDir.resolve("HEAD"), "ref: refs/heads/dev\n", StandardCharsets.UTF_8);
      TestAssert.eq("简单分支名", "dev", PostMergeActions.currentBranch(temp.toFile()));

      Files.writeString(gitDir.resolve("HEAD"), "abc123def456\n", StandardCharsets.UTF_8);
      TestAssert.eq("detached HEAD -> null", null, PostMergeActions.currentBranch(temp.toFile()));

      Files.writeString(gitDir.resolve("HEAD"), "  ref: refs/heads/trimmed  \n", StandardCharsets.UTF_8);
      TestAssert.eq("首尾空白被裁掉", "trimmed", PostMergeActions.currentBranch(temp.toFile()));
    }
    finally {
      deleteTree(temp);
    }

    File noGit = Files.createTempDirectory("gitlabplus-nogit").toFile();
    TestAssert.eq("无 .git -> null", null, PostMergeActions.currentBranch(noGit));
    deleteTree(noGit.toPath());

    TestAssert.eq("空结果摘要为空串", "", new PostMergeActions.Result(List.of()).summary());
    TestAssert.eq("空结果 isEmpty", true, new PostMergeActions.Result(List.of()).isEmpty());

    PostMergeActions.Result result = new PostMergeActions.Result(List.of(
        new PostMergeActions.Step("切到 dev", true, ""),
        new PostMergeActions.Step("删除本地分支 feature/x", false, "error: branch not found")));
    TestAssert.eq("多步骤 isEmpty=false", false, result.isEmpty());
    String summary = result.summary();
    TestAssert.eq("摘要含成功项", true, summary.contains("✓ 切到 dev"));
    TestAssert.eq("摘要含失败原因", true, summary.contains("✗ 删除本地分支 feature/x — error: branch not found"));
    TestAssert.eq("摘要以换行开头", true, summary.startsWith("<br>"));
  }

  @Test
  void checkoutTargetSkipsDirtyWorkingTree() throws Exception {
    Path repo = Files.createTempDirectory("gitlabplus-checkout");
    try {
      git(repo, "init", "-b", "main");
      Files.writeString(repo.resolve("a.txt"), "1", StandardCharsets.UTF_8);
      git(repo, "add", ".");
      git(repo, "commit", "-m", "init");
      git(repo, "branch", "dev");

      TestAssert.eq("干净工作区被识别为不脏", false, PostMergeActions.isDirty(repo.toFile()));
      PostMergeActions.Result ok = PostMergeActions.checkoutTarget(repo.toFile(), "dev");
      TestAssert.eq("干净工作区切换成功", true, ok.steps().get(0).ok());
      TestAssert.eq("切换后当前分支", "dev", PostMergeActions.currentBranch(repo.toFile()));

      PostMergeActions.Result same = PostMergeActions.checkoutTarget(repo.toFile(), "dev");
      TestAssert.eq("已在该分支不重复切换", false, same.steps().get(0).ok());
      TestAssert.eq("已在该分支给出原因", true,
                    same.steps().get(0).detail().contains("当前已在该分支"));

      // 有未提交修改：必须拒绝并保留在原分支，不能把改动带到目标分支
      Files.writeString(repo.resolve("a.txt"), "2", StandardCharsets.UTF_8);
      TestAssert.eq("脏工作区被识别", true, PostMergeActions.isDirty(repo.toFile()));
      PostMergeActions.Result dirty = PostMergeActions.checkoutTarget(repo.toFile(), "main");
      TestAssert.eq("脏工作区不切换", false, dirty.steps().get(0).ok());
      TestAssert.eq("脏工作区给出原因", true, dirty.steps().get(0).detail().contains("未提交"));
      TestAssert.eq("脏工作区后仍在原分支", "dev", PostMergeActions.currentBranch(repo.toFile()));
    }
    finally {
      deleteTree(repo);
    }

    TestAssert.eq("null 工作目录返回空结果", true,
                  PostMergeActions.checkoutTarget(null, "dev").isEmpty());
    TestAssert.eq("空分支名返回空结果", true,
                  PostMergeActions.checkoutTarget(new File("."), "").isEmpty());
  }

  private static void git(Path dir, String... args) throws Exception {
    List<String> command = new java.util.ArrayList<>(
        List.of("git", "-c", "user.name=test", "-c", "user.email=test@example.com"));
    command.addAll(List.of(args));
    Process process = new ProcessBuilder(command)
        .directory(dir.toFile())
        .redirectErrorStream(true)
        .start();
    process.getInputStream().readAllBytes();
    process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
  }

  private static void deleteTree(Path path) {
    try {
      Files.walk(path)
          .sorted((a, b) -> b.getNameCount() - a.getNameCount())
          .forEach(p -> p.toFile().delete());
    }
    catch (Exception ignored) {
      // 临时目录清理失败不影响断言
    }
  }
}
