package com.hakil.gitlabplus.ui;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.AbstractAction;
import javax.swing.DefaultComboBoxModel;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;

import com.hakil.gitlabplus.git.BranchLister;
import com.hakil.gitlabplus.git.BranchPusher;
import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import com.hakil.gitlabplus.model.BranchMatcher;
import com.hakil.gitlabplus.model.BranchOption;
import com.hakil.gitlabplus.model.BranchOrdering;
import com.hakil.gitlabplus.model.TemplateRenderer;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.ValidationInfo;
import org.jetbrains.annotations.Nullable;

/**
 * 创建 merge request 对话框（对齐官方 create MR 的字段集）。
 *
 * <p>源 / 目标分支为可编辑下拉，并<b>区分本地与远程</b>：
 * 显示为 <code>[本地·已推送]</code> / <code>[本地·未推送]</code> / <code>[仅远程]</code>。</p>
 *
 * <p>选中「本地·未推送」分支时会在对话框内提示：创建前需先推送，
 * 而推送被拒绝（远程有新提交）时会停止并要求先 Pull 解决冲突。</p>
 */
public final class CreateMergeRequestDialog extends DialogWrapper {

  private static final Logger LOG = Logger.getInstance(CreateMergeRequestDialog.class);


  /** 标记该 combo 已有一个排队中的过滤任务，避免连续输入堆积。 */
  private static final String KEY_FILTER_SCHEDULED = "gitlabplus.filterScheduled";

  private final BranchPickerField sourcePicker = new BranchPickerField();
  private final BranchPickerField targetPicker = new BranchPickerField();
  private final JTextField titleField = new JTextField(32);
  private final JTextArea descriptionArea = new JTextArea(6, 40);
  private final JLabel hintLabel = new JLabel(" ");
  private final JCheckBox removeSourceCheck = new JCheckBox(GitLabPlusBundle.message("create.removeSource"), true);
  /** 创建 MR 后是否切到目标分支；默认不勾（创建后通常还会留在源分支继续改）。 */
  private final JCheckBox checkoutTargetCheck =
      new JCheckBox(GitLabPlusBundle.message("create.checkoutTarget"), false);
  private final JCheckBox squashCheck = new JCheckBox(GitLabPlusBundle.message("create.squash"), false);

  private final String titleTemplate;
  private final Map<String, String> variables;
  private final File workDir;
  /** 用户是否仍在使用自动生成的标题（手改后不再跟随目标分支）。 */
  private boolean titleAutoFilled = true;
  private boolean updatingTitle = false;
  /** 全量分支候选：输入过滤时从这里取，过滤不改变原始顺序。 */
  private final List<BranchOption> sourceItems = new ArrayList<>();
  private final List<BranchOption> targetItems = new ArrayList<>();
  /** 防止重建下拉模型时编辑器文本变更再次触发过滤。 */
  private boolean filteringBranches;

  public CreateMergeRequestDialog(Project project,
                                  BranchLister.Branches branches,
                                  File workDir,
                                  String currentBranch,
                                  String defaultTargetBranch,
                                  String titleTemplate,
                                  String descriptionTemplate,
                                  Map<String, String> variables,
                                  boolean defaultRemoveSource,
                                  boolean defaultSquash) {
    super(project, true);
    this.workDir = workDir;
    removeSourceCheck.setSelected(defaultRemoveSource);
    squashCheck.setSelected(defaultSquash);
    this.titleTemplate = titleTemplate == null ? "" : titleTemplate;
    this.variables = variables == null ? Map.of() : variables;
    fillBranches(branches, currentBranch, defaultTargetBranch);
    descriptionArea.setText(TemplateRenderer.render(descriptionTemplate, this.variables));
    descriptionArea.setCaretPosition(0);
    descriptionArea.setLineWrap(true);
    descriptionArea.setWrapStyleWord(true);
    titleField.getDocument().addDocumentListener(new DocumentListener() {
      @Override
      public void insertUpdate(DocumentEvent e) {
        markManual();
      }

      @Override
      public void removeUpdate(DocumentEvent e) {
        markManual();
      }

      @Override
      public void changedUpdate(DocumentEvent e) {
        markManual();
      }
    });
    setTitle(GitLabPlusBundle.message("create.title"));
    init();
    updateHint();
    refreshAutoTitle();
  }

  /** 用户手动编辑标题后，就不再随目标分支重算。 */
  private void markManual() {
    if (!updatingTitle) {
      titleAutoFilled = false;
    }
  }

  /** 根据当前源/目标分支重新渲染标题（仅当用户未手改）。 */
  private void refreshAutoTitle() {
    if (!titleAutoFilled) {
      return;
    }
    Map<String, String> vars = new LinkedHashMap<>(variables);
    vars.put("source", sourceBranch());
    vars.put("target", targetBranch());
    vars.put("branchTitle", TemplateRenderer.branchTitle(sourceBranch()));
    updatingTitle = true;
    try {
      titleField.setText(TemplateRenderer.render(titleTemplate, vars).trim());
      titleField.setCaretPosition(0);
    }
    finally {
      updatingTitle = false;
    }
  }


  private void fillBranches(BranchLister.Branches branches,
                            String currentBranch,
                            String defaultTarget) {
    if (branches == null) {
      return;
    }
    for (String name : BranchOrdering.orderSources(branches.sourceCandidates(), currentBranch)) {
      sourceItems.add(new BranchOption(name, branches.isLocal(name), branches.isPushed(name)));
    }
    // 目标分支：场景推荐 → 上次使用 → 主干优先级 → 其余，减少手动选择
    List<String> orderedTargets =
        BranchOrdering.orderTargets(branches.targetCandidates(), defaultTarget, currentBranch);
    for (String name : orderedTargets) {
      targetItems.add(new BranchOption(name, branches.isLocal(name), branches.isPushed(name)));
    }

    sourcePicker.setItems(sourceItems);
    targetPicker.setItems(targetItems);
    sourcePicker.setValue(currentBranch);
    targetPicker.setValue(BranchOrdering.pickTarget(orderedTargets, defaultTarget, currentBranch));
    sourcePicker.addChangeListener(this::onBranchChanged);
    targetPicker.addChangeListener(this::onBranchChanged);
    sourcePicker.setOnConfirm(this::doOKAction);
    targetPicker.setOnConfirm(this::doOKAction);
  }

  /** 分支变化后刷新提示与自动标题。 */
  private void onBranchChanged() {
    updateHint();
    refreshAutoTitle();
  }
  private static BranchOption findByName(List<BranchOption> items, String name) {
    if (name == null) {
      return null;
    }
    for (BranchOption item : items) {
      if (item.name().equals(name)) {
        return item;
      }
    }
    return null;
  }

  private void updateHint() {
    // 按最终分支名取候选：输入过滤后下拉的选中项可能不是用户正在输入的那一项
    String sourceName = sourcePicker.value();
    BranchOption source = findByName(sourceItems, sourceName);
    if (source == null) {
      hintLabel.setText(sourceName.isBlank()
                            ? " "
                            : GitLabPlusBundle.message("create.hint.unknownBranch", escape(sourceName)));
      return;
    }
    if (source.local() && !source.pushed()) {
      hintLabel.setText("<html>该分支尚未推送到远程：创建前会自动 <code>git push -u origin "
                            + escape(source.name())
                            + "</code>；若远程已有新提交导致推送被拒绝，会停下并要求先 Pull 解决冲突。</html>");
    }
    else if (source.local()) {
      // 远程已存在同名分支，但本地可能还有未推送提交（含该情况的 MR 会没有任何变更）
      int ahead = workDir == null ? -1 : BranchPusher.aheadCount(workDir, source.name());
      if (ahead > 0) {
        hintLabel.setText("<html>该分支有 <b>" + ahead + "</b> 个提交尚未推送：创建前会自动 push，否则 MR 不会有任何变更。"
                              + "若推送被拒绝，会停下并要求先 Pull 解决冲突。</html>");
      }
      else {
        hintLabel.setText("<html>该分支与远程 <code>origin/" + escape(source.name()) + "</code> 已同步。</html>");
      }
    }
    else if (!source.local()) {
      hintLabel.setText("<html>该分支仅存在于远程，将直接以远程分支创建 merge request。</html>");
    }
    else {
      hintLabel.setText(" ");
    }
  }

  @Override
  protected @Nullable JComponent createCenterPanel() {
    JPanel panel = CreateMergeRequestForm.build(List.of(
        new CreateMergeRequestForm.Row(GitLabPlusBundle.message("create.source") + "：", sourcePicker, false),
        new CreateMergeRequestForm.Row(GitLabPlusBundle.message("create.target") + "：", targetPicker, false),
        new CreateMergeRequestForm.Row(null, hintLabel, true),
        new CreateMergeRequestForm.Row(GitLabPlusBundle.message("create.titleField") + "：", titleField, false),
        new CreateMergeRequestForm.Row(GitLabPlusBundle.message("create.descriptionField") + "：",
                                       new JScrollPane(descriptionArea), false, true),
        new CreateMergeRequestForm.Row(null, checkoutTargetCheck, true),
        new CreateMergeRequestForm.Row(null, removeSourceCheck, true),
        new CreateMergeRequestForm.Row(null, squashCheck, true)));
    panel.setMinimumSize(CreateMergeRequestForm.minimumSize());
    panel.setPreferredSize(new Dimension(760, 460));
    return panel;
  }

  @Override
  protected @Nullable ValidationInfo doValidate() {
    if (sourceBranch().isBlank()) {
      return new ValidationInfo("源分支不能为空", sourcePicker.textField());
    }
    if (targetBranch().isBlank()) {
      return new ValidationInfo("目标分支不能为空", targetPicker.textField());
    }
    if (sourceBranch().equals(targetBranch())) {
      return new ValidationInfo("源分支与目标分支不能相同", targetPicker.textField());
    }
    if (titleField.getText().isBlank()) {
      return new ValidationInfo("标题不能为空", titleField);
    }
    return null;
  }

  @Override
  public @Nullable JComponent getPreferredFocusedComponent() {
    return targetPicker.textField();
  }

  public String sourceBranch() {
    return sourcePicker.value();
  }

  public String targetBranch() {
    return targetPicker.value();
  }

  public String title() {
    return titleField.getText().trim();
  }

  public String description() {
    return descriptionArea.getText();
  }

  public boolean removeSourceBranch() {
    return removeSourceCheck.isSelected();
  }

  /** 创建后是否切到目标分支。 */
  public boolean checkoutTarget() {
    return checkoutTargetCheck.isSelected();
  }

  public boolean squash() {
    return squashCheck.isSelected();
  }

  /** 可编辑下拉：编辑器文本与选中项一致时取分支名；否则视为手输。 */
  private static String escape(String text) {
    return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
