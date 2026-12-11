package test;

import com.hakil.gitlabplus.ui.StatusRenderer;
import com.intellij.util.ui.UIUtil;
import org.junit.jupiter.api.Test;

/**
 * 表格状态着色自测。
 *
 * <p>本次国际化改造后，表格里既可能是 GitLab 原始状态码（{@code running}），
 * 也可能是 {@code PipelineState.displayName} 给出的显示名（随界面语言变化）。
 * 着色靠关键字匹配文本，只认中文就会在英文界面下失效，所以这里锁住中英两套。</p>
 */
class StatusRendererTest extends SuiteTestSupport {

  @Test
  void chineseDisplayNames() {
    TestAssert.eq("失败", StatusRenderer.COLOR_FAILURE, StatusRenderer.colorOf("失败"));
    TestAssert.eq("已取消", StatusRenderer.COLOR_FAILURE, StatusRenderer.colorOf("已取消"));
    TestAssert.eq("成功", StatusRenderer.COLOR_SUCCESS, StatusRenderer.colorOf("成功"));
    TestAssert.eq("已跳过", StatusRenderer.COLOR_SUCCESS, StatusRenderer.colorOf("已跳过"));
    TestAssert.eq("执行中", StatusRenderer.COLOR_RUNNING, StatusRenderer.colorOf("执行中"));
    TestAssert.eq("排队中", StatusRenderer.COLOR_RUNNING, StatusRenderer.colorOf("排队中"));
    TestAssert.eq("等待手动触发", StatusRenderer.COLOR_MANUAL, StatusRenderer.colorOf("等待手动触发"));
    TestAssert.eq("等待人工放行", StatusRenderer.COLOR_MANUAL, StatusRenderer.colorOf("等待人工放行"));
  }

  @Test
  void englishDisplayNames() {
    TestAssert.eq("Failed", StatusRenderer.COLOR_FAILURE, StatusRenderer.colorOf("Failed"));
    TestAssert.eq("Canceled", StatusRenderer.COLOR_FAILURE, StatusRenderer.colorOf("Canceled"));
    TestAssert.eq("Success", StatusRenderer.COLOR_SUCCESS, StatusRenderer.colorOf("Success"));
    TestAssert.eq("Skipped", StatusRenderer.COLOR_SUCCESS, StatusRenderer.colorOf("Skipped"));
    TestAssert.eq("Running", StatusRenderer.COLOR_RUNNING, StatusRenderer.colorOf("Running"));
    TestAssert.eq("Pending", StatusRenderer.COLOR_RUNNING, StatusRenderer.colorOf("Pending"));
    TestAssert.eq("Preparing", StatusRenderer.COLOR_RUNNING, StatusRenderer.colorOf("Preparing"));
    TestAssert.eq("Created", StatusRenderer.COLOR_RUNNING, StatusRenderer.colorOf("Created"));
    TestAssert.eq("Waiting for a manual run", StatusRenderer.COLOR_MANUAL,
                  StatusRenderer.colorOf("Waiting for a manual run"));
    TestAssert.eq("Waiting for manual unblock", StatusRenderer.COLOR_MANUAL,
                  StatusRenderer.colorOf("Waiting for manual unblock"));
  }

  @Test
  void rawStatusCodes() {
    TestAssert.eq("failed", StatusRenderer.COLOR_FAILURE, StatusRenderer.colorOf("failed"));
    TestAssert.eq("cancelled", StatusRenderer.COLOR_FAILURE, StatusRenderer.colorOf("cancelled"));
    TestAssert.eq("success", StatusRenderer.COLOR_SUCCESS, StatusRenderer.colorOf("success"));
    TestAssert.eq("running", StatusRenderer.COLOR_RUNNING, StatusRenderer.colorOf("running"));
    TestAssert.eq("manual", StatusRenderer.COLOR_MANUAL, StatusRenderer.colorOf("manual"));
    TestAssert.eq("blocked", StatusRenderer.COLOR_MANUAL, StatusRenderer.colorOf("blocked"));
  }

  @Test
  void unknownTextUsesDefaultForeground() {
    TestAssert.eq("null 用默认前景色", UIUtil.getLabelForeground(), StatusRenderer.colorOf(null));
    TestAssert.eq("空串用默认前景色", UIUtil.getLabelForeground(), StatusRenderer.colorOf(""));
    TestAssert.eq("未知文本用默认前景色", UIUtil.getLabelForeground(), StatusRenderer.colorOf("zzz"));
  }
}
