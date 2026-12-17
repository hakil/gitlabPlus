package com.hakil.gitlabplus.ui;

import com.hakil.gitlabplus.git.GitProcess;
import com.hakil.gitlabplus.git.MergeConflictResolver;
import com.hakil.gitlabplus.git.MergeDirection;
import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用本地 bare 仓库核对远端实际收到的提交，再验证详情页的回调选择。 */
class MergeConflictFlowTest {

  @TempDir Path temp;
  private final List<String> statuses = new ArrayList<>();
  private final AtomicInteger rechecks = new AtomicInteger();

  @Test
  void localOnlyDoesNotRecheck() throws IOException {
    var result = finish(false, false);
    assertNull(result.pushExitCode());
    assertFalse(result.pushFailed());
    assertEquals(List.of(GitLabPlusBundle.message("conflict.err.committedLocal", "feature")), statuses);
    assertEquals(0, rechecks.get());
  }

  @Test
  void rejectedPushRetainsLocalCommitAndReasonWithoutRechecking() throws IOException {
    var result = finish(true, true);
    assertTrue(result.pushFailed());
    assertNotEquals(0, result.pushExitCode().intValue());
    String summary = GitLabPlusBundle.message("conflict.err.pushFailed", "feature", "").strip();
    assertEquals(List.of(summary), statuses);
    assertTrue(result.detail().startsWith(summary + "\n"));
    assertFalse(result.detail().substring(summary.length()).isBlank());
    assertEquals(0, rechecks.get());
  }

  @Test
  void successfulPushRechecksOnceAndDoesNotOverwriteProgress() throws IOException {
    var result = finish(true, false);
    assertEquals(0, result.pushExitCode().intValue());
    assertFalse(result.pushFailed());
    assertTrue(statuses.isEmpty());
    assertEquals(1, rechecks.get());
  }

  @Test
  void failedCommitDoesNotStartARecheck() {
    var result = MergeConflictResolver.finish(null, true);
    MergeConflictFlow.reportFinish(result, statuses::add, rechecks::incrementAndGet);
    assertFalse(result.committed());
    assertNull(result.pushExitCode());
    assertEquals(List.of(result.detail()), statuses);
    assertEquals(0, rechecks.get());
  }

  @Test
  void lateResultBelongsOnlyToTheOriginalProjectAndMr() {
    var target = new MergeRequestDetailPanel.ConflictTarget("group/risk", "114");
    assertTrue(target.matches("group/risk", "114"));
    assertFalse(target.matches("group/risk", "117"));
    assertFalse(target.matches("group/other", "114"));
    assertFalse(target.matches("group/risk", null));
  }

  private MergeConflictResolver.FinishResult finish(boolean push, boolean reject) throws IOException {
    Path bare = temp.resolve("remote.git");
    Path repo = temp.resolve("work");
    git(temp, "init", "--bare", bare.toString());
    git(temp, "init", "-b", "feature", repo.toString());
    git(repo, "config", "user.name", "test");
    git(repo, "config", "user.email", "test@example.invalid");
    git(repo, "config", "commit.gpgSign", "false");
    git(repo, "remote", "add", "origin", bare.toString());
    Path file = repo.resolve("file.txt");
    Files.writeString(file, "base\n");
    git(repo, "add", "file.txt");
    git(repo, "commit", "-m", "base");
    git(repo, "branch", "target");
    Files.writeString(file, "source\n");
    git(repo, "commit", "-am", "source");
    git(repo, "push", "origin", "feature");
    String oldHead = git(bare, "rev-parse", "refs/heads/feature");
    if (reject) {
      git(bare, "config", "receive.hideRefs", "refs/heads/feature");
    }
    git(repo, "switch", "target");
    Files.writeString(file, "target\n");
    git(repo, "commit", "-am", "target");
    git(repo, "switch", "feature");
    var merge = GitProcess.run(repo.toFile(), "merge", "--no-ff", "--no-commit", "target");
    assertEquals(1, merge.exitCode(), merge::combined);
    assertEquals("file.txt", git(repo, "diff", "--name-only", "--diff-filter=U"));
    var session = new MergeConflictResolver.Session(repo.toFile(), "114", MergeDirection.TARGET_INTO_SOURCE,
        "feature", "feature", "feature", "target", "origin", "feature",
        "refs/gitlabplus/merge-requests/114/head", "refs/gitlabplus/merge-requests/114/target",
        List.of(file.toFile()), List.of("file.txt"), List.of());
    Files.writeString(file, "resolved\n");
    git(repo, "add", "file.txt");
    var result = MergeConflictResolver.finish(session, push);
    assertTrue(result.committed(), result::detail);
    assertEquals(push && !reject, result.pushed(), result::detail);
    String head = git(repo, "rev-parse", "HEAD");
    assertNotEquals(oldHead, head);
    assertEquals(oldHead, git(repo, "rev-parse", "HEAD^1"));
    assertEquals(git(repo, "rev-parse", "target"), git(repo, "rev-parse", "HEAD^2"));
    assertEquals(push && !reject ? head : oldHead, git(bare, "rev-parse", "refs/heads/feature"));
    MergeConflictFlow.reportFinish(result, statuses::add, rechecks::incrementAndGet);
    return result;
  }

  private static String git(Path repo, String... args) {
    GitProcess.Result result = GitProcess.run(repo.toFile(), args);
    assertTrue(result.ok(), result::combined);
    return result.stdout().strip();
  }
}
