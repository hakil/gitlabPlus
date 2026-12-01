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
    TestAssert.eq("取值个数", 22, MergeabilityStatus.knownValues().size());
    TestAssert.isTrue("含 CHECKING", MergeabilityStatus.knownValues().contains("CHECKING"));
    TestAssert.isTrue("含 UNCHECKED", MergeabilityStatus.knownValues().contains("UNCHECKED"));
    TestAssert.isTrue("含 MERGEABLE", MergeabilityStatus.knownValues().contains("MERGEABLE"));
    TestAssert.isTrue("含 CONFLICT", MergeabilityStatus.knownValues().contains("CONFLICT"));
    TestAssert.eq("全大写", true, MergeabilityStatus.knownValues().stream()
      .noneMatch(v -> !v.equals(v.toUpperCase(Locale.ROOT))));

    Assertions.assertThrows(UnsupportedOperationException.class,
                            () -> MergeabilityStatus.knownValues().add("BOGUS"));
  }
}
