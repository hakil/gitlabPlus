package com.hakil.gitlabplus.ui;

import com.hakil.gitlabplus.git.MergeConflictResolver;
import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import org.jetbrains.annotations.Nullable;

import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Dimension;

/**
 * 完成本地冲突解决前的确认：是否推送到远端。
 *
 * <p>默认值按方向决定：目标合入源默认推送，源合入目标默认只本地提交。</p>
 */
public final class MergeFinishDialog extends DialogWrapper {

  private final JCheckBox pushCheck = new JCheckBox();

  public MergeFinishDialog(Project project, MergeConflictResolver.Session session, boolean defaultPush) {
    super(project, true);
    pushCheck.setSelected(defaultPush);
    pushCheck.setText(GitLabPlusBundle.message("conflict.pushTo",
        session.pushBranch(), session.pushRemote()));
    setTitle(GitLabPlusBundle.message("conflict.finishTitle", session.operationBranch()));
    init();
  }

  @Override
  protected @Nullable JComponent createCenterPanel() {
    JPanel root = new JPanel(new BorderLayout(0, 6));
    JPanel options = new JPanel();
    options.setLayout(new BoxLayout(options, BoxLayout.Y_AXIS));
    options.add(pushCheck);
    options.add(new JLabel(GitLabPlusBundle.message("conflict.pushHint")));
    root.add(options, BorderLayout.NORTH);
    root.add(new JLabel(GitLabPlusBundle.message("conflict.commitHint")), BorderLayout.SOUTH);
    root.setPreferredSize(new Dimension(520, 120));
    return root;
  }

  public boolean push() {
    return pushCheck.isSelected();
  }
}
