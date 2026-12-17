package test;

import com.hakil.gitlabplus.model.MergeabilityStatus;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.Locale;

/**
 * 可合并性枚举判定自测。
 *
 * <p>重点：GitLab 只在大写枚举名里表达「计算中」与「冲突」，界面文案靠
 * {@code mergeability.status.<小写>} 的 i18n key 拼出来，拼错就静默降级成裸 key。</p>
 */
class MergeabilityStatusTest extends SuiteTestSupport {

  @Test
  void pendingAndFinal() {
    TestAssert.isTrue("CHECKING 计算中", MergeabilityStatus.isPending("CHECKING"));
    TestAssert.isTrue("UNCHECKED 计算中", MergeabilityStatus.isPending("UNCHECKED"));
    TestAssert.isTrue("小写+空白 计算中", MergeabilityStatus.isPending(" checking "));
    TestAssert.eq("MERGEABLE 非计算中", false, MergeabilityStatus.isPending("MERGEABLE"));
    TestAssert.eq("CONFLICT 非计算中", false, MergeabilityStatus.isPending("CONFLICT"));
    TestAssert.eq("空串非计算中", false, MergeabilityStatus.isPending(""));
    TestAssert.eq("null 非计算中", false, MergeabilityStatus.isPending(null));

    TestAssert.isTrue("CONFLICT 冲突", MergeabilityStatus.isConflict("CONFLICT"));
    TestAssert.eq("CONFLICTS 不是枚举值", false, MergeabilityStatus.isConflict("CONFLICTS"));
    TestAssert.isTrue("mergeable 可合并", MergeabilityStatus.isMergeable("mergeable"));
    TestAssert.eq("CONFLICT 不可合并", false, MergeabilityStatus.isMergeable("CONFLICT"));
    TestAssert.eq("null 不可合并", false, MergeabilityStatus.isMergeable(null));
  }

  @Test
  void changedByConflictFix() {
    TestAssert.isTrue("CHECKING 会变", MergeabilityStatus.mayChangeAfterConflictFix("CHECKING"));
    TestAssert.isTrue("UNCHECKED 会变", MergeabilityStatus.mayChangeAfterConflictFix("UNCHECKED"));
    TestAssert.isTrue("旧的 CONFLICT 会变", MergeabilityStatus.mayChangeAfterConflictFix("CONFLICT"));
    TestAssert.isTrue("小写+空白", MergeabilityStatus.mayChangeAfterConflictFix(" conflict "));
    TestAssert.isTrue("空值（老服务端）会变", MergeabilityStatus.mayChangeAfterConflictFix(""));
    TestAssert.isTrue("null 会变", MergeabilityStatus.mayChangeAfterConflictFix(null));

    TestAssert.eq("MERGEABLE 不用再刷", false, MergeabilityStatus.mayChangeAfterConflictFix("MERGEABLE"));
    TestAssert.eq("CI_MUST_PASS 与冲突无关", false, MergeabilityStatus.mayChangeAfterConflictFix("CI_MUST_PASS"));
    TestAssert.eq("CI_STILL_RUNNING 与冲突无关", false, MergeabilityStatus.mayChangeAfterConflictFix("CI_STILL_RUNNING"));
    TestAssert.eq("DRAFT_STATUS 与冲突无关", false, MergeabilityStatus.mayChangeAfterConflictFix("DRAFT_STATUS"));
    TestAssert.eq("NOT_OPEN 与冲突无关", false, MergeabilityStatus.mayChangeAfterConflictFix("NOT_OPEN"));
    TestAssert.eq("NEED_REBASE 不会被 merge commit 消除", false,
                  MergeabilityStatus.mayChangeAfterConflictFix("NEED_REBASE"));
  }

  /**
   * 2026-12-11 实测的 broken_status 场景：merge_status 仍是 cannot_be_merged、
   * 冲突检查却说没冲突（GitLab 17 起）。日志原始值：
   * {@code iid=109 mergeable=false conflicts=true detailed=BROKEN_STATUS}，
   * 一分钟后变成 {@code mergeable=true conflicts=false detailed=MERGEABLE}。
   */
  @Test
  void brokenStatusIsUnsettled() {
    TestAssert.isTrue("BROKEN_STATUS 结论不可信", MergeabilityStatus.isUnsettled("BROKEN_STATUS"));
    TestAssert.isTrue("REST 小写 broken_status 同样处理",
                     MergeabilityStatus.isUnsettled("broken_status"));
    TestAssert.isTrue("PREPARING 不可信", MergeabilityStatus.isUnsettled("PREPARING"));
    TestAssert.isTrue("APPROVALS_SYNCING 不可信", MergeabilityStatus.isUnsettled("APPROVALS_SYNCING"));
    TestAssert.isTrue("CHECKING 仍算不可信", MergeabilityStatus.isUnsettled("CHECKING"));

    TestAssert.eq("MERGEABLE 是稳定结论", false, MergeabilityStatus.isUnsettled("MERGEABLE"));
    TestAssert.eq("CI_MUST_PASS 是稳定结论", false, MergeabilityStatus.isUnsettled("CI_MUST_PASS"));
    TestAssert.eq("CONFLICT 不算「未定」（需 push 才变）", false,
                  MergeabilityStatus.isUnsettled("CONFLICT"));
    TestAssert.eq("null 不算未定", false, MergeabilityStatus.isUnsettled(null));

    TestAssert.isTrue("broken_status 值得重刷",
                      MergeabilityStatus.mayChangeAfterConflictFix("BROKEN_STATUS"));
    TestAssert.isTrue("枚举表包含 BROKEN_STATUS",
                      MergeabilityStatus.knownValues().contains("BROKEN_STATUS"));
  }

  /**
   * 2026-12-17 实测：新建 MR 后立即查询，同一次响应出现 mergeable=false 但 detailed=MERGEABLE，
   * 十秒后布尔才变 true。以 detailed 为准后，这种滞后快照不再误显示「否」、也不再拦合并。
   */
  @Test
  void effectiveMergeablePrefersDetailedStatus() {
    TestAssert.eq("detailed MERGEABLE 胜过滞后的 false 布尔", true,
                  MergeabilityStatus.effectiveMergeable("MERGEABLE", false));
    TestAssert.eq("detailed 小写带空白同样处理", true,
                  MergeabilityStatus.effectiveMergeable(" mergeable ", false));
    TestAssert.eq("布尔 true 但 detailed 还没算完时按 detailed", false,
                  MergeabilityStatus.effectiveMergeable("CHECKING", true));
    TestAssert.eq("布尔 true 但 detailed 有冲突时按 detailed", false,
                  MergeabilityStatus.effectiveMergeable("CONFLICT", true));
    TestAssert.eq("布尔 true 但 detailed=CI_MUST_PASS 按 detailed", false,
                  MergeabilityStatus.effectiveMergeable("CI_MUST_PASS", true));
    TestAssert.eq("老服务端无 detailed 回退布尔 true", true,
                  MergeabilityStatus.effectiveMergeable("", true));
    TestAssert.eq("老服务端无 detailed 回退布尔 false", false,
                  MergeabilityStatus.effectiveMergeable(null, false));
  }

  @Test
  void keysAndDisplay() {
    TestAssert.eq("i18n key", "mergeability.status.checking", MergeabilityStatus.resourceKey("CHECKING"));
    TestAssert.eq("i18n key 去空白", "mergeability.status.need_rebase", MergeabilityStatus.resourceKey(" Need_Rebase "));
    TestAssert.eq("i18n key 空串", null, MergeabilityStatus.resourceKey(""));
    TestAssert.eq("i18n key null", null, MergeabilityStatus.resourceKey(null));

    TestAssert.eq("展示值大写", "CHECKING", MergeabilityStatus.displayValue(" checking "));
    TestAssert.eq("展示值空串", "", MergeabilityStatus.displayValue(""));
    TestAssert.eq("展示值 null", "", MergeabilityStatus.displayValue(null));
  }

  @Test
  void knownValuesAreImmutable() {
    TestAssert.eq("取值个数", 23, MergeabilityStatus.knownValues().size());
    TestAssert.isTrue("含 CHECKING", MergeabilityStatus.knownValues().contains("CHECKING"));
    TestAssert.isTrue("含 UNCHECKED", MergeabilityStatus.knownValues().contains("UNCHECKED"));
    TestAssert.isTrue("含 MERGEABLE", MergeabilityStatus.knownValues().contains("MERGEABLE"));
    TestAssert.isTrue("含 CONFLICT", MergeabilityStatus.knownValues().contains("CONFLICT"));
    TestAssert.isTrue("含 BROKEN_STATUS", MergeabilityStatus.knownValues().contains("BROKEN_STATUS"));
    TestAssert.eq("全大写", true, MergeabilityStatus.knownValues().stream()
      .noneMatch(v -> !v.equals(v.toUpperCase(Locale.ROOT))));

    Assertions.assertThrows(UnsupportedOperationException.class,
                            () -> MergeabilityStatus.knownValues().add("BOGUS"));
  }
}
