package com.hakil.gitlabplus.ui;

import com.hakil.gitlabplus.api.GitLabClient;
import com.hakil.gitlabplus.git.BranchLister;
import com.hakil.gitlabplus.git.BranchPusher;
import com.hakil.gitlabplus.git.PostMergeActions;
import com.hakil.gitlabplus.git.GitProjectResolver;
import com.hakil.gitlabplus.git.IdeGitLogSync;
import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import com.hakil.gitlabplus.model.MergeabilityStatus;
import com.hakil.gitlabplus.model.ProjectSelection;
import com.hakil.gitlabplus.git.GitRefresher;
import com.hakil.gitlabplus.model.MergeRequestFilter;
import com.hakil.gitlabplus.model.MergeRequestInfo;
import com.hakil.gitlabplus.model.TemplateRenderer;
import com.hakil.gitlabplus.service.GitLabService;
import com.hakil.gitlabplus.service.MergeRequestApi;
import com.hakil.gitlabplus.service.SelfCheckService;
import com.hakil.gitlabplus.settings.GitLabPlusSettings;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.util.PropertiesComponent;
import git4idea.repo.GitRepository;
import git4idea.repo.GitRepositoryManager;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.Nullable;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.List;

/**
 * 工具窗口内容：项目 open merge request 列表 + 合并动作。
 *
 * <p>合并成功后自动执行 {@code git fetch --all --prune}（{@link GitRefresher}），
 * 这是内置 GitLab 插件缺失的一环。</p>
 */
public final class GitLabMergePanel implements com.intellij.openapi.Disposable {

  private static final String NOTIFICATION_GROUP = "GitLabPlus.Notifications";
  private static final com.intellij.openapi.diagnostic.Logger LOG =
      com.intellij.openapi.diagnostic.Logger.getInstance(GitLabMergePanel.class);
  private static final String KEY_TARGET_BRANCH = "gitlabplus.lastTargetBranch";

  private final Project project;
  private final JPanel root = new JPanel(new BorderLayout(0, 6));
  private final javax.swing.JLabel serverLabel = new javax.swing.JLabel(" ");
  private String lastLoadedPath = "";
  /** 重建下拉项期间抑制 action（removeAllItems/addItem 会触发 combo 事件，否则会递归刷新）。 */
  private boolean refreshingChoices;
  /** 构造期间不触发自动刷新。 */
  private boolean initializing = true;
  private final JComboBox<String> projectCombo = new JComboBox<>();
  private final java.util.Map<String, String> projectServerMap = new java.util.LinkedHashMap<>();
  private final JButton refreshButton = new JButton(GitLabPlusBundle.message("action.refresh"));
  private final JButton selfCheckButton = new JButton(GitLabPlusBundle.message("list.selfCheck"));
  private final JButton createButton = new JButton("+ " + GitLabPlusBundle.message("list.newMr"));
  private final JButton loadMoreButton = new JButton(GitLabPlusBundle.message("list.loadMore"));

  /** 用户刷新列表后最多对多少条「疑似过期」的 MR 做强制重算（GitLab 侧是 expensive）。 */
  private static final int MAX_RECHECK_ROWS = 5;
  private final JComboBox<String> stateCombo =
      new JComboBox<>(MergeRequestFilter.STATES.toArray(new String[0]));
  private final JTextField searchField = new JTextField(16);
  private final JLabel statusLabel = new JLabel(GitLabPlusBundle.message("list.status.ready"));
  private final JLabel filterLabel = new JLabel(" ");
  private final MergeRequestTableModel tableModel = new MergeRequestTableModel();
  private final JTable table = new JTable(tableModel);
  private final MergeRequestDetailPanel detailPanel;
  private @Nullable JSplitPane mainSplit;
  private String nextCursor;
  private boolean hasNextPage;
  /** 自己的 busy 状态（不再用「刷新按钮是否禁用」推断，避免与控件状态耦合）。 */
  private boolean busy;

  public GitLabMergePanel(Project project) {
    this.project = project;
    this.detailPanel = new MergeRequestDetailPanel(project, this::service, this::currentProjectPath,
                                                   () -> reload(false),
                                                   details -> tableModel.updateMergeable(details.iid,
                                                       MergeabilityStatus.effectiveMergeable(details.detailedMergeStatus, details.mergeable)));
    buildUi();
    prefillFromSettings();
    initializing = false;
    // VCS 初始化可能晚于工具窗口创建：首屏为空时延时重试一次，否则用户必须手点刷新才有项目下拉
    // IDEA 启动初期 Git 仓库索引可能尚未建完（表现为项目下拉只到 1 个），
    // 所以分几次重扫；数量有变化就刷新服务器标签，稳定后自然停止。
    scheduleProjectChoicesReload();
    // 设置页 Apply 后就地重建 client 并重载，不用用户再手点刷新
    ApplicationManager.getApplication().getMessageBus().connect(this).subscribe(
        com.hakil.gitlabplus.settings.SettingsChangedNotifier.TOPIC,
        () -> javax.swing.SwingUtilities.invokeLater(() -> {
          if (!root.isShowing()) {
            return;
          }
          refreshProjectChoices();
          updateServerLabel();
          reload(true);
        }));
    if (!currentProjectPath().isBlank() && GitLabPlusSettings.getInstance().getToken() != null) {
      ApplicationManager.getApplication().invokeLater(() -> reload(false));
    }
  }

  public JComponent component() {
    return root;
  }

  private void buildUi() {
    // 顶部：项目/环境 + 主操作；搜索框下放到列表区上方
    JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    top.add(new JLabel(GitLabPlusBundle.message("list.project") + ":"));
    projectCombo.setEditable(true);
    projectCombo.setPreferredSize(new Dimension(240, projectCombo.getPreferredSize().height));
    projectCombo.setMinimumSize(new Dimension(140, projectCombo.getPreferredSize().height));
    projectCombo.setToolTipText(GitLabPlusBundle.message("list.projectTooltip"));
    projectCombo.addActionListener(e -> onProjectChanged());
    top.add(projectCombo);
    top.add(new JLabel(GitLabPlusBundle.message("list.state") + ":"));
    top.add(stateCombo);
    top.add(createButton);
    top.add(refreshButton);

    JPanel filterRow = new JPanel(new BorderLayout());
    filterRow.add(top, BorderLayout.NORTH);

    table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    table.setRowHeight(22);
    table.getTableHeader().setReorderingAllowed(false);
    // 列宽自适应：上下布局下列表占满宽度，无需横向滚动
    table.setAutoResizeMode(JTable.AUTO_RESIZE_ALL_COLUMNS);
    DefaultTableCellRenderer rendererCenter = new DefaultTableCellRenderer();
    rendererCenter.setHorizontalAlignment(SwingConstants.CENTER);
    int[] columnWidths = {55, 380, 300, 90, 80, 70};
    int[] columnMinWidths = {45, 180, 150, 70, 60, 50};
    for (int i = 0; i < columnWidths.length; i++) {
      var column = table.getColumnModel().getColumn(i);
      column.setPreferredWidth(columnWidths[i]);
      column.setMinWidth(columnMinWidths[i]);
    }
    table.getColumnModel().getColumn(0).setCellRenderer(rendererCenter);
    table.getColumnModel().getColumn(4).setCellRenderer(rendererCenter);
    table.getColumnModel().getColumn(5).setCellRenderer(rendererCenter);

    // 搜索框紧邻列表：它作用于列表内容，放在顶部会让人误以为是全局搜索
    JPanel searchRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
    searchRow.add(new JLabel(GitLabPlusBundle.message("list.search") + ":"));
    searchRow.add(searchField);
    searchRow.add(filterLabel);

    JPanel bottom = new JPanel(new BorderLayout(6, 0));
    JPanel bottomLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
    bottomLeft.add(loadMoreButton);
    bottomLeft.add(statusLabel);
    bottom.add(bottomLeft, BorderLayout.WEST);
    // 自检是低频诊断入口，放到列表底部的最右侧，不占主操作位
    JPanel bottomRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 2));
    bottomRight.add(selfCheckButton);
    bottom.add(bottomRight, BorderLayout.EAST);

    JPanel listPanel = new JPanel(new BorderLayout());
    listPanel.add(searchRow, BorderLayout.NORTH);
    listPanel.add(new JBScrollPane(table), BorderLayout.CENTER);
    // 加载更多 + 数量描述跟随列表底部：选中详情时它们随列表一起上浮
    listPanel.add(bottom, BorderLayout.SOUTH);
    listPanel.setMinimumSize(new Dimension(200, 70));
    root.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
    root.add(filterRow, BorderLayout.NORTH);
    // 上下布局：列表为主（初始约 62% 高度），详情仅在选中 MR 后才浮现
    mainSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT, listPanel, detailPanel.component());
    mainSplit.setResizeWeight(0.4);
    mainSplit.setContinuousLayout(true);
    mainSplit.setOneTouchExpandable(true);
    detailPanel.component().setMinimumSize(new Dimension(200, 70));
    javax.swing.SwingUtilities.invokeLater(() -> {
      if (mainSplit != null) {
        mainSplit.setDividerLocation(0.4);
      }
    });
    // 工具窗口被压矮（如在底部打开 Git 面板）时，按比例纠正分隔位，避免详情区被挤成 0
    SplitRatioKeeper.keep(mainSplit, 0.4, 32, () -> detailPanel.component().isVisible());
    root.add(mainSplit, BorderLayout.CENTER);
    showDetail(false);
    // 不设 preferredSize：否则工具窗口无法缩窄；只给合理的最小尺寸
    root.setMinimumSize(new Dimension(280, 160));

    refreshButton.addActionListener(e -> {
      refreshProjectChoices();
      reload(true);
    });
    selfCheckButton.addActionListener(e -> selfCheck());
    createButton.addActionListener(e -> createMergeRequest());
    stateCombo.addActionListener(e -> {
      // 初始化/预填阶段不要触发加载，否则会多打一次接口甚至递归
      if (initializing || refreshingChoices || isBusy()) {
        return;
      }
      reload(true);
    });
    loadMoreButton.addActionListener(e -> loadMore());
    searchField.getDocument().addDocumentListener(new DocumentListener() {
      @Override
      public void insertUpdate(DocumentEvent e) {
        applyFilter();
      }

      @Override
      public void removeUpdate(DocumentEvent e) {
        applyFilter();
      }

      @Override
      public void changedUpdate(DocumentEvent e) {
        applyFilter();
      }
    });
    table.getSelectionModel().addListSelectionListener(e -> {
      if (e.getValueIsAdjusting()) {
        return;
      }
      updateButtons();
      MergeRequestInfo row = selectedRow();
      showDetail(row != null);
      detailPanel.load(row == null ? null : row.iid);
    });
    updateButtons();
  }

  /** 只读自检：一次验证 token / 项目 / GraphQL / changes / discussions 五条链路。 */
  private void selfCheck() {
    GitLabPlusSettings settings = GitLabPlusSettings.getInstance();
    String server = currentServerUrl();
    String token = settings.getToken();
    String projectPath = currentProjectPath();
    if (server.isEmpty() || token == null || token.isBlank()) {
      Messages.showWarningDialog(project,
          GitLabPlusBundle.message("selfCheck.noConfig"),
          GitLabPlusBundle.message("dialog.selfCheck"));
      return;
    }
    if (projectPath.isEmpty()) {
      Messages.showWarningDialog(project, GitLabPlusBundle.message("selfCheck.noProject"), GitLabPlusBundle.message("dialog.selfCheck"));
      return;
    }
    setBusy(true, GitLabPlusBundle.message("status.selfChecking"));
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      List<SelfCheckService.Step> steps;
      try {
        steps = SelfCheckService.run(new GitLabClient(server, token), projectPath);
      }
      catch (Exception t) {
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.selfCheckFailed"));
          showError(GitLabPlusBundle.message("selfCheck.failed"), t);
        });
        return;
      }
      String report = SelfCheckService.report(steps);
      UIUtil.invokeLaterIfNeeded(() -> {
        setBusy(false, GitLabPlusBundle.message("status.selfCheckDone"));
        Messages.showInfoMessage(project, report, GitLabPlusBundle.message("dialog.selfCheckResult"));
      });
    });
  }

  /** 从当前分支创建 merge request（REST v4，与官方字段集对齐）。 */
  private void createMergeRequest() {
    GitLabService service = service();
    if (service == null) {
      return;
    }
    String path = currentProjectPath();
    if (path.isEmpty()) {
      Messages.showWarningDialog(project, GitLabPlusBundle.message("create.noProject"), GitLabPlusBundle.message("dialog.createMr"));
      return;
    }
    String source = BranchLister.currentBranch(project, path);
    if (source == null) {
      Messages.showWarningDialog(project,
                                 GitLabPlusBundle.message("create.repoMissing", path),
                                 GitLabPlusBundle.message("dialog.createMr"));
      return;
    }
    java.io.File workDir = BranchLister.workDirFor(project, path);
    if (workDir == null) {
      Messages.showWarningDialog(project,
                                 GitLabPlusBundle.message("create.repoAmbiguous", path),
                                 GitLabPlusBundle.message("dialog.createMr"));
      return;
    }
    BranchLister.Branches branches = BranchLister.forProject(project, path);
    java.util.Map<String, String> variables = new java.util.LinkedHashMap<>();
    variables.put("source", source);
    variables.put("target", lastTargetBranch());
    variables.put("branchTitle", TemplateRenderer.branchTitle(source));
    variables.put("project", path);
    GitLabPlusSettings settings = GitLabPlusSettings.getInstance();
    CreateMergeRequestDialog dialog = new CreateMergeRequestDialog(
        project,
        branches,
        workDir,
        source,
        lastTargetBranch(),
        settings.getTitleTemplate(),
        settings.getDescriptionTemplate(),
        variables,
        settings.isDefaultRemoveSourceBranch(),
        settings.isDefaultSquashOnMerge());
    if (!dialog.showAndGet()) {
      return;
    }
    String target = dialog.targetBranch();
    String sourceBranch = dialog.sourceBranch();
    if (!branches.isLocal(sourceBranch) && !branches.isRemote(sourceBranch)) {
      Messages.showWarningDialog(project,
                                 GitLabPlusBundle.message("create.sourceMissing", sourceBranch),
                                 GitLabPlusBundle.message("dialog.createMr"));
      return;
    }
    PropertiesComponent.getInstance().setValue(KEY_TARGET_BRANCH, target);
    // 是否要推送：仅本地分支才可能推送。
    // 仅远程分支（本地无该 ref）直接创建 MR；对它 push 会报 src refspec ... does not match any。
    // 且必须用与分支列表同源的 workDir，否则会推到别的仓库。
    boolean needsPush = BranchLister.needsPush(branches, workDir, sourceBranch);
    setBusy(true, needsPush ? GitLabPlusBundle.message("status.pushing", sourceBranch) : GitLabPlusBundle.message("status.creatingMr"));
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        // 本地分支未推送时先推送：拒绝（远程有新提交）则停下，要求先 Pull 解决冲突
        if (needsPush) {
          BranchPusher.Result push = BranchPusher.push(workDir, sourceBranch);
          if (!push.pushed()) {
            String advice = BranchPusher.advice(push, sourceBranch);
            UIUtil.invokeLaterIfNeeded(() -> {
              setBusy(false, push.rejected() ? GitLabPlusBundle.message("status.pushRejected") : GitLabPlusBundle.message("status.pushFailed"));
              Messages.showErrorDialog(project, advice, GitLabPlusBundle.message("dialog.needPush"));
            });
            return;
          }
        }
        GitLabService.Created created = service.createMergeRequest(
            path, dialog.sourceBranch(), target, dialog.title(), dialog.description(),
            dialog.removeSourceBranch(), dialog.squash());
        // 创建成功后再切分支：放在 MR 已建好之后，即使切换失败也不影响 MR 本身
        PostMergeActions.Result checkout = dialog.checkoutTarget()
            ? PostMergeActions.checkoutTarget(workDir, target)
            : null;
        LOG.info("create mr: workDir=" + workDir + " target=[" + target + "] checkoutTarget="
                 + dialog.checkoutTarget() + " steps="
                 + (checkout == null ? "skipped" : checkout.steps()));
        UIUtil.invokeLaterIfNeeded(() -> {
          boolean checkoutOk = checkout != null && !checkout.isEmpty()
              && checkout.steps().stream().allMatch(PostMergeActions.Step::ok);
          // 状态栏也带上结果：通知容易被收进 Notifications 工具窗口而看不见
          String status = GitLabPlusBundle.message("status.mrCreated", created.iid());
          if (checkout != null && !checkout.isEmpty()) {
            status = status + " · " + checkout.summary().replace("<br>", " ");
          }
          setBusy(false, status);
          // 不自动弹浏览器：创建是高频动作，抢焦点会打断当前工作。
          // 通知里保留 MR 号，需要时在列表选中后点「更多 → 打开网页」。
          NotificationGroupManager.getInstance()
              .getNotificationGroup(NOTIFICATION_GROUP)
              .createNotification("GitLab+",
                                 GitLabPlusBundle.message("status.mrCreated", created.iid())
                                     + (created.webUrl() == null || created.webUrl().isBlank()
                                            ? "" : "\n" + created.webUrl()),
                                 NotificationType.INFORMATION)
              .notify(project);
          if (checkout != null && !checkout.isEmpty()) {
            // 未提交修改导致未切换时用 WARNING，不能静默吞掉
            NotificationGroupManager.getInstance()
                .getNotificationGroup(NOTIFICATION_GROUP)
                .createNotification("GitLab+", checkout.summary(),
                                   checkoutOk ? NotificationType.INFORMATION : NotificationType.WARNING)
                .notify(project);
            // 命令行切分支后 IDE 不会自动感知，必须显式刷新，否则右下角仍显示旧分支
            if (checkoutOk) {
              PostMergeActions.refreshIdeState(project, workDir);
            }
          }
          reload(true);
        });
      }
      catch (Exception t) {
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.actionFailed", GitLabPlusBundle.message("list.newMr")));
          showError(GitLabPlusBundle.message("status.createMrFailed"), t);
        });
      }
    });
  }


  private String lastTargetBranch() {
    String stored = PropertiesComponent.getInstance().getValue(KEY_TARGET_BRANCH);
    return stored == null || stored.isBlank() ? "dev" : stored;
  }


  /** 详情区是否显示：未选中 MR 时隐藏（列表占满），选中后浮现并占下方约 38%。 */
  private void showDetail(boolean show) {
    JComponent detail = detailPanel.component();
    if (detail.isVisible() == show) {
      return;
    }
    detail.setVisible(show);
    if (mainSplit != null) {
      mainSplit.setResizeWeight(show ? 0.4 : 1.0);
      mainSplit.setDividerLocation(show ? 0.4 : 1.0);
    }
  }

  private void applyFilter() {
    tableModel.setFilter(searchField.getText());
    filterLabel.setText(GitLabPlusBundle.message("list.shownRatio", tableModel.visibleCount(), tableModel.totalCount()));
  }

  private void prefillFromSettings() {
    GitLabPlusSettings settings = GitLabPlusSettings.getInstance();
    refreshProjectChoices();
    // 列表默认状态来自设置（默认 opened）
    stateCombo.setSelectedItem(settings.getDefaultMrState());

    String configuredPath = settings.getProjectPath();
    if (configuredPath != null && !configuredPath.isBlank()) {
      projectCombo.getEditor().setItem(configuredPath);
      updateServerLabel();
      return;
    }
    if (projectCombo.getItemCount() > 0) {
      projectCombo.setSelectedIndex(0);
      updateServerLabel();
      return;
    }
    statusLabel.setText(GitLabPlusBundle.message("list.remoteUnparsed"));
    updateServerLabel();
  }

  /** 服务器地址标签跟随项目下拉（地址修改统一在设置页）。 */
  private void updateServerLabel() {
    String server = currentServerUrl();
    serverLabel.setText(server.isBlank() ? " " : server);
    serverLabel.setToolTipText(server);
  }

  /** 项目切换：同步服务器标签，值真正变化时自动刷新列表，并让 Git 工具窗口跟随。 */
  private void onProjectChanged() {
    if (initializing || refreshingChoices) {
      return;
    }
    updateServerLabel();
    String path = currentProjectPath();
    if (!path.isBlank() && !path.equals(lastLoadedPath) && !isBusy()) {
      syncIdeGitLog(path);
      reload(true);
    }
  }

  /** 把 IDEA Git 工具窗口的 Log 页切到当前项目对应的仓库；失败不影响主流程。 */
  private void syncIdeGitLog(String projectPath) {
    java.io.File workDir = BranchLister.workDirFor(project, projectPath);
    if (workDir == null) {
      LOG.info("log sync skipped: no repository matches " + projectPath);
      return;
    }
    IdeGitLogSync.selectRepository(project, workDir);
  }

  private String currentServerUrl() {
    String mapped = projectServerMap.get(currentProjectPath());
    if (mapped != null && !mapped.isBlank()) {
      return mapped;
    }
    String fallback = GitLabPlusSettings.getInstance().getServerUrl();
    return fallback == null ? "" : fallback.trim();
  }

  /**
   * 用当前 IDEA 中所有 Git 仓库的 remote 重建项目下拉（保留用户正在编辑的值）。
   *
   * <p>按设置做过滤（逗号分隔关键字）与排序（name / path / recent）。</p>
   */
  private void refreshProjectChoices() {
    Object current = currentProjectPathRaw();
    boolean previous = refreshingChoices;
    refreshingChoices = true;
    try {
      GitLabPlusSettings settings = GitLabPlusSettings.getInstance();
      projectServerMap.clear();
      projectCombo.removeAllItems();
      for (GitProjectResolver.Resolved item : GitProjectResolver.resolveAll(project)) {
        projectServerMap.put(item.projectPath(), item.serverUrl());
      }
      // 下拉内容与顺序由设置里的双列表决定（未配置 = 全部，首次开箱即用）
      java.util.List<String> available = new java.util.ArrayList<>(projectServerMap.keySet());
      for (String path : ProjectSelection.ordered(settings.getDropdownProjects(), available)) {
        projectCombo.addItem(path);
      }
      if (current != null && !current.toString().isBlank()) {
        projectCombo.getEditor().setItem(current.toString());
      }
    }
    finally {
      refreshingChoices = previous;
    }
  }

  /**
   * 启动/首次打开时多次重扫项目下拉。
   *
   * <p>{@code GitRepositoryManager} 在 IDEA 启动早期可能只返回当前项目，
   * 等后台索引建完才包含其它仓库；固定顺序的几次重试能兑付“首次只有 1 个项目”的体验。</p>
   */
  private void scheduleProjectChoicesReload() {
    for (int delay : new int[]{800, 2500, 6000, 12000}) {
      javax.swing.Timer timer = new javax.swing.Timer(delay, e -> {
        if (!root.isShowing()) {
          return;
        }
        int before = projectCombo.getItemCount();
        refreshProjectChoices();
        if (projectCombo.getItemCount() != before) {
          updateServerLabel();
        }
      });
      timer.setRepeats(false);
      timer.setInitialDelay(delay);
      timer.start();
    }
  }


  private void updateButtons() {
    loadMoreButton.setEnabled(!isBusy() && hasNextPage);
  }

  @Override
  public void dispose() {
    // 订阅随本面板的 Disposable 生命周期释放
    busy = false;
  }

  private boolean isBusy() {
    return busy;
  }

  private void setBusy(boolean busy, String status) {
    this.busy = busy;
    refreshButton.setEnabled(!busy);
    stateCombo.setEnabled(!busy);
    searchField.setEnabled(!busy);
    loadMoreButton.setEnabled(!busy && hasNextPage);
    if (status != null) {
      statusLabel.setText(status);
    }
  }

  @Nullable
  private MergeRequestInfo selectedRow() {
    return tableModel.at(table.getSelectedRow());
  }

  private @Nullable GitLabService service() {
    GitLabPlusSettings settings = GitLabPlusSettings.getInstance();
    String server = currentServerUrl();
    String token = settings.getToken();
    if (server.isEmpty()) {
      Messages.showWarningDialog(project, GitLabPlusBundle.message("settings.noServer"), "GitLab+");
      return null;
    }
    if (token == null || token.isBlank()) {
      Messages.showWarningDialog(project,
          GitLabPlusBundle.message("settings.noToken"),
          "GitLab+");
      return null;
    }
    return new GitLabService(server, token);
  }

  private String currentProjectPath() {
    Object value = currentProjectPathRaw();
    return value == null ? "" : value.toString().trim();
  }

  /** 下拉可编辑：优先取编辑器内容，否则取选中项。 */
  private @Nullable Object currentProjectPathRaw() {
    Object value = projectCombo.isEditable()
        ? projectCombo.getEditor().getItem()
        : projectCombo.getSelectedItem();
    if (value == null || value.toString().isBlank()) {
      value = projectCombo.getSelectedItem();
    }
    return value;
  }

  /**
   * 用户刷新列表后，对「服务端说还有冲突、但本地可能已经解决」的行在后台重算。
   *
   * <p>只挑 {@code conflicts=true} 的行：冲突是可被本地解决的，库里可能还停在旧结论
   * （{@code broken_status} / 旧的 {@code CONFLICT}）。CI 未过、未批准这类不可合并
   * 与冲突无关，重算没意义，反而把刷新拖慢。</p>
   */
  private void recheckStaleRows(GitLabService service, String projectPath,
                                List<MergeRequestInfo> rows) {
    List<MergeRequestInfo> suspects = new ArrayList<>();
    for (MergeRequestInfo info : rows) {
      if (suspects.size() >= MAX_RECHECK_ROWS) {
        break;
      }
      if (!info.mergeable && info.conflicts && "opened".equalsIgnoreCase(info.state)) {
        suspects.add(info);
      }
    }
    if (suspects.isEmpty()) {
      return;
    }
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      for (MergeRequestInfo info : suspects) {
        try {
          MergeRequestApi.MergeState state = service.recheckMergeability(projectPath, info.iid);
          if (state != null) {
            UIUtil.invokeLaterIfNeeded(() -> tableModel.updateMergeable(info.iid,
                MergeabilityStatus.effectiveMergeable(state.detailed(), state.mergeable())));
            LOG.info("list mergeability recheck: iid=" + info.iid + " state=" + state);
          }
        }
        catch (RuntimeException e) {
          LOG.info("list mergeability recheck failed: iid=" + info.iid + " " + e.getMessage());
        }
      }
    });
  }

  /** 加载列表；用户刷新时把当前输入写回配置。 */
  private void reload(boolean fromUser) {
    if (fromUser) {
      GitLabPlusSettings.getInstance().setServerUrl(currentServerUrl());
      GitLabPlusSettings.getInstance().setProjectPath(currentProjectPath());
    }
    GitLabService service = service();
    if (service == null) {
      return;
    }
    String projectPath = currentProjectPath();
    if (projectPath.isEmpty()) {
      Messages.showWarningDialog(project, GitLabPlusBundle.message("settings.noProjectPath"), "GitLab+");
      return;
    }
    lastLoadedPath = projectPath;

    setBusy(true, GitLabPlusBundle.message("status.loadingMr"));
    String state = MergeRequestFilter.toGraphQLState((String) stateCombo.getSelectedItem());
    nextCursor = null;
    hasNextPage = false;
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        GitLabService.Page page = service.listMergeRequests(projectPath, state, null);
        UIUtil.invokeLaterIfNeeded(() -> {
          tableModel.setRows(page.items());
          nextCursor = page.endCursor();
          hasNextPage = page.hasNextPage();
          setBusy(false, describeCount());
          updateButtons();
          if (fromUser) {
            recheckStaleRows(service, projectPath, page.items());
          }
        });
      }
      catch (Exception t) {
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.loadFailed", GitLabPlusBundle.message("noun.mr")) + "：" + rootMessage(t));
          showError(GitLabPlusBundle.message("status.loadMrFailed"), t);
        });
      }
    });
  }

  /** 取下一页并追加（按 iid 去重）。 */
  private void loadMore() {
    GitLabService service = service();
    if (service == null) {
      return;
    }
    String cursor = nextCursor;
    if (cursor == null || cursor.isBlank()) {
      return;
    }
    String projectPath = currentProjectPath();
    String state = MergeRequestFilter.toGraphQLState((String) stateCombo.getSelectedItem());
    setBusy(true, GitLabPlusBundle.message("list.loadMore") + "…");
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        GitLabService.Page page = service.listMergeRequests(projectPath, state, cursor);
        UIUtil.invokeLaterIfNeeded(() -> {
          tableModel.appendRows(page.items());
          nextCursor = page.endCursor();
          hasNextPage = page.hasNextPage();
          setBusy(false, describeCount());
          updateButtons();
        });
      }
      catch (Exception t) {
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.loadMoreFailed") + "：" + rootMessage(t));
          showError(GitLabPlusBundle.message("status.loadMoreFailed"), t);
        });
      }
    });
  }

  private String describeCount() {
    String base = GitLabPlusBundle.message("list.total", tableModel.totalCount());
    if (tableModel.visibleCount() != tableModel.totalCount()) {
      base += GitLabPlusBundle.message("list.filteredSuffix", tableModel.visibleCount());
    }
    return hasNextPage ? base + GitLabPlusBundle.message("list.moreSuffix") : base;
  }



  private void showError(String title, Throwable t) {
    String message = t instanceof GitLabClient.GitLabApiException ? t.getMessage() : rootMessage(t);
    Messages.showErrorDialog(project, message, title);
  }

  private static String rootMessage(Throwable t) {
    Throwable current = t;
    while (current.getCause() != null && current.getCause() != current) {
      current = current.getCause();
    }
    String message = current.getMessage();
    return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
  }


  /** 表格模型：累积分页数据 + 客户端搜索过滤。 */
  private static final class MergeRequestTableModel extends AbstractTableModel {
    private final String[] columns = {
      GitLabPlusBundle.message("list.column.number"),
      GitLabPlusBundle.message("list.column.title"),
      GitLabPlusBundle.message("list.column.branches"),
      GitLabPlusBundle.message("list.column.state"),
      GitLabPlusBundle.message("list.column.mergeable"),
      GitLabPlusBundle.message("list.column.draft")};
    private final List<MergeRequestInfo> allRows = new ArrayList<>();
    private final List<MergeRequestInfo> visibleRows = new ArrayList<>();
    /**
     * 详情刷新后回写的可合并状态（iid → mergeable）。
     *
     * <p>列表与详情是两个独立快照：不这么用会让「刷了详情、列表还是旧值」（反之亦然）。
     * reload 时清空，由新列表数据接管。</p>
     */
    private final Map<String, Boolean> mergeableOverrides = new HashMap<>();
    private String filter = "";

    void setRows(List<MergeRequestInfo> newRows) {
      mergeableOverrides.clear();
      allRows.clear();
      allRows.addAll(newRows);
      refilter();
    }

    void appendRows(List<MergeRequestInfo> more) {
      List<MergeRequestInfo> merged = MergeRequestFilter.mergeDistinct(allRows, more);
      allRows.clear();
      allRows.addAll(merged);
      refilter();
    }

    void setFilter(String text) {
      filter = text == null ? "" : text;
      refilter();
    }

    /**
     * 回写某一行的可合并状态。
     *
     * <p>只刷新该行（{@code fireTableRowsUpdated}），不重排不重建，
     * 避免触发选中变更进而又把详情重新加载一次。</p>
     */
    void updateMergeable(String iid, boolean mergeable) {
      if (iid == null || iid.isBlank()) {
        return;
      }
      for (int i = 0; i < visibleRows.size(); i++) {
        if (iid.equals(visibleRows.get(i).iid)) {
          mergeableOverrides.put(iid, mergeable);
          fireTableRowsUpdated(i, i);
          return;
        }
      }
    }

    private void refilter() {
      visibleRows.clear();
      visibleRows.addAll(MergeRequestFilter.filter(allRows, filter));
      fireTableDataChanged();
    }

    int totalCount() {
      return allRows.size();
    }

    int visibleCount() {
      return visibleRows.size();
    }

    @Nullable
    MergeRequestInfo at(int index) {
      if (index < 0 || index >= visibleRows.size()) {
        return null;
      }
      return visibleRows.get(index);
    }

    @Override
    public int getRowCount() {
      return visibleRows.size();
    }

    @Override
    public int getColumnCount() {
      return columns.length;
    }

    @Override
    public String getColumnName(int column) {
      return columns[column];
    }

    @Override
    public boolean isCellEditable(int rowIndex, int columnIndex) {
      return false;
    }

    @Override
    public Object getValueAt(int rowIndex, int columnIndex) {
      MergeRequestInfo info = visibleRows.get(rowIndex);
      return switch (columnIndex) {
        case 0 -> info.iid;
        case 1 -> info.shortTitle();
        case 2 -> info.displayBranch();
        case 3 -> info.state;
        case 4 -> mergeableOverrides.getOrDefault(info.iid, info.mergeable)
          ? GitLabPlusBundle.message("detail.value.yes") : GitLabPlusBundle.message("detail.value.no");
        case 5 -> info.draft ? GitLabPlusBundle.message("detail.value.yes") : "";
        default -> "";
      };
    }
  }
}
