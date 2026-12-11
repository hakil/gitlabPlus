package com.hakil.gitlabplus.ui;

import com.intellij.util.ui.UIUtil;

import javax.swing.JTable;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.Color;
import java.awt.Component;

/**
 * 状态列着色：失败红 / 成功绿 / 执行中蓝 / 需人工橙。
 *
 * <p>判定用「中文展示名或原始状态名都识别」，因为同一列里两种值都会出现
 * （pipeline 行显示 {@code displayStatus()}，job 行显示原始 {@code status}）。</p>
 */
public final class StatusRenderer extends DefaultTableCellRenderer {

  /** 状态颜色（测试需要断言分类，故公开）。 */
  public static final Color COLOR_FAILURE = Color.RED.darker();
  /** 状态颜色（测试需要断言分类，故公开）。 */
  public static final Color COLOR_SUCCESS = new Color(0, 128, 0);
  /** 状态颜色（测试需要断言分类，故公开）。 */
  public static final Color COLOR_RUNNING = new Color(0, 100, 180);
  /** 状态颜色（测试需要断言分类，故公开）。 */
  public static final Color COLOR_MANUAL = new Color(160, 110, 0);

  @Override
  public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                                                 boolean focused, int row, int column) {
    Component component = super.getTableCellRendererComponent(table, value, selected, focused, row, column);
    if (!selected && value != null) {
      component.setForeground(colorOf(value.toString()));
    }
    return component;
  }

  /**
   * 各类状态的识别关键字（小写比较）。
   *
   * <p>表格里放的可能是 GitLab 原始状态码（running / failed），也可能是本插件
   * {@code PipelineState.displayName} 给出的显示名；显示名随界面语言变化，
   * 所以中英两套都要认，否则切到英文后着色会失效。</p>
   */
  private static final String[] KEY_FAILURE = {"failed", "canceled", "cancelled", "失败", "已取消"};
  private static final String[] KEY_SUCCESS = {"success", "skipped", "成功", "已跳过"};
  private static final String[] KEY_RUNNING = {"running", "pending", "created", "preparing",
    "waiting_for_resource", "执行中", "排队", "已创建", "准备中", "等待资源"};
  private static final String[] KEY_MANUAL = {"manual", "blocked", "手动", "人工"};

  /** 单个状态的展示颜色（纯函数，便于单测）。 */
  public static Color colorOf(String text) {
    if (text == null) {
      return UIUtil.getLabelForeground();
    }
    String lower = text.trim().toLowerCase(java.util.Locale.ROOT);
    if (containsAny(lower, KEY_FAILURE)) {
      return COLOR_FAILURE;
    }
    if (containsAny(lower, KEY_SUCCESS)) {
      return COLOR_SUCCESS;
    }
    if (containsAny(lower, KEY_RUNNING)) {
      return COLOR_RUNNING;
    }
    if (containsAny(lower, KEY_MANUAL)) {
      return COLOR_MANUAL;
    }
    return UIUtil.getLabelForeground();
  }

  private static boolean containsAny(String lower, String[] needles) {
    for (String needle : needles) {
      if (lower.contains(needle)) {
        return true;
      }
    }
    return false;
  }
}
