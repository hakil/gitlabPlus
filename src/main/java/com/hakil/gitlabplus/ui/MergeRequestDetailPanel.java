package com.hakil.gitlabplus.ui;

import com.hakil.gitlabplus.api.GitLabClient;
import com.hakil.gitlabplus.git.BranchLister;
import com.hakil.gitlabplus.git.GitRefresher;
import com.hakil.gitlabplus.git.MergeConflictService;
import com.hakil.gitlabplus.git.PostMergeActions;
import com.hakil.gitlabplus.model.MarkdownRenderer;
import com.hakil.gitlabplus.model.ChangesPage;
import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import com.hakil.gitlabplus.model.MergeabilityStatus;
import com.hakil.gitlabplus.model.MergeRequestDetails;
import com.hakil.gitlabplus.model.ProjectMember;
import com.hakil.gitlabplus.service.GitLabDiffService;
import com.hakil.gitlabplus.service.GitLabService;
import com.hakil.gitlabplus.service.MergeRequestApi;
import com.hakil.gitlabplus.settings.GitLabPlusSettings;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.Nullable;

import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextPane;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * MR 详情面板（P1）：对齐官方 review 详情页的信息面与操作集合。
 *
 * <p>元信息、描述、时间线只读展示；操作包括 Merge / Squash、Approve / Revoke、
 * Close / Reopen、Draft / Ready、Rebase、设置审阅人、打开网页。</p>
 */
public final class MergeRequestDetailPanel {

  private static final String NOTIFICATION_GROUP = "GitLabPlus.Notifications";
  private static final com.intellij.openapi.diagnostic.Logger LOG =
      com.intellij.openapi.diagnostic.Logger.getInstance(MergeRequestDetailPanel.class);

  /** 普通加载的退避重试上限（1s/2s/4s）。 */
  private static final int DEFAULT_RETRY_LIMIT = 3;
  /** 冲突解决并推送后的重试上限（1s/2s/4s/8s/15s/15s，合计约 45 秒）。 */
  private static final int CONFLICT_RETRY_LIMIT = 6;
  /** 单次退避间隔上限，防止后几次间隔无限增大。 */
  private static final int MAX_RETRY_DELAY_MS = 15_000;

  private final Project project;
  private final Supplier<GitLabService> serviceSupplier;
  private final Supplier<String> projectPathSupplier;
  private final Runnable onDataChanged;
  /** 详情加载成功后的回调：把最新的 mergeable 回写给列表行，避免两个快照长期不一致。 */
  private final Consumer<MergeRequestDetails> onDetailsLoaded;

  private final JPanel root = new JPanel(new BorderLayout(0, 6));
  private final JLabel titleLabel = new JLabel(GitLabPlusBundle.message("detail.noSelection"));
  private final JLabel statusLabel = new JLabel(" ");
  private final JTextPane overviewPane = htmlPane();
  private final JTextPane descriptionPane = htmlPane();
  private final ReviewPanel reviewPanel;
  private final DiffPanel diffPanel;
  private final CiPanel ciPanel;

  private final JButton mergeButton = new JButton(GitLabPlusBundle.message("detail.action.merge"));
  private final JButton squashButton = new JButton(GitLabPlusBundle.message("detail.action.squashMerge"));
  private final JButton approveButton = new JButton(GitLabPlusBundle.message("detail.action.approve"));
  private final JButton revokeButton = new JButton(GitLabPlusBundle.message("detail.action.revoke"));
  /** 当前账号是否已批准（来自 REST approvals；canApprove 只表示“能否批准”）。 */
  private boolean userHasApproved;
  private final JButton closeButton = new JButton(GitLabPlusBundle.message("detail.action.close"));
  private final JButton reopenButton = new JButton(GitLabPlusBundle.message("detail.action.reopen"));
  private final JButton draftButton = new JButton(GitLabPlusBundle.message("detail.action.draft"));
  private final JButton rebaseButton = new JButton(GitLabPlusBundle.message("detail.action.rebase"));
  private final JButton reviewersButton = new JButton(GitLabPlusBundle.message("detail.action.reviewers"));
  private final JButton webButton = new JButton(GitLabPlusBundle.message("detail.action.openWeb"));
  private final JButton reloadButton = new JButton(GitLabPlusBundle.message("detail.action.refreshDetails"));
  private final JButton moreButton = new JButton(GitLabPlusBundle.message("action.more") + " \u25BE");

  private @Nullable String iid;
  private @Nullable MergeRequestDetails current;
  private boolean busy;
  /**
   * 详情请求代次。每次 load 自增，响应回 EDT 时校验；不一致则丢弃。
   *
   * <p>为什么必需：选中 A 后立即切到 B 时，A 的响应可能晚于 B 到达，
   * 会把面板覆盖回 A（标题与按钮对象错位），自动重试会放大这个泄口。</p>
   */
  private long generation;
  /** 可合并性计算中的退避重试次数（仅自动重试用，用户主动刷新归零）。 */
  private int retryAttempt;
  /**
   * 本轮最多重试几次：只有「本地解决冲突并推送」后的等待窗口才重试。
   */
  private int retryLimit = DEFAULT_RETRY_LIMIT;
  /**
   * 是否处于「刚解决冲突并已推送」的等待窗口。
   *
   * <p>该窗口内不只认 CHECKING/UNCHECKED，旧的 CONFLICT 也当作可能过期（push 后
   * GitLab 重建 merge ref 期间会继续返回上次结论）——这正是「解决完冲突但界面
   * 还说不可以合并」的直接成因。</p>
   */
  private boolean awaitMergeable;
  /** 下一次加载是否先触发一次服务端重算（用户主动刷新时置位，用后即清）。 */
  private boolean recheckOnce;
  /** 本轮加载是否已自动重算过一次，防止「旧值 → 重算 → 仍旧值」无限循环。 */
  private boolean recheckUsed;
  private @Nullable javax.swing.Timer retryTimer;

  public MergeRequestDetailPanel(Project project,
                                 Supplier<GitLabService> serviceSupplier,
                                 Supplier<String> projectPathSupplier,
                                 Runnable onDataChanged,
                                 Consumer<MergeRequestDetails> onDetailsLoaded) {
    this.project = project;
    this.serviceSupplier = serviceSupplier;
    this.projectPathSupplier = projectPathSupplier;
    this.onDataChanged = onDataChanged;
    this.onDetailsLoaded = onDetailsLoaded;
    this.reviewPanel = new ReviewPanel(project, serviceSupplier, projectPathSupplier);
    this.diffPanel = new DiffPanel(project, serviceSupplier, projectPathSupplier);
    this.ciPanel = new CiPanel(project, serviceSupplier, projectPathSupplier);
    buildUi();
    updateButtons();
  }

  public JComponent component() {
    return root;
  }

  /** 包裹列表与详情，形成官方风格的主从布局。 */
  public JSplitPane wrapWithList(JComponent listComponent) {
    JSplitPane split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, listComponent, root);
    split.setResizeWeight(0.4);
    split.setContinuousLayout(true);
    split.setOneTouchExpandable(true);
    split.setDividerLocation(0.4);
    split.setMinimumSize(new Dimension(200, 90));
    SplitRatioKeeper.keep(split, 0.4, 40);
    return split;
  }

  private void buildUi() {
    titleLabel.setFont(titleLabel.getFont().deriveFont(titleLabel.getFont().getStyle() | java.awt.Font.BOLD, 14f));
    descriptionPane.setEditable(false);

    JPanel header = new JPanel(new BorderLayout());
    header.add(titleLabel, BorderLayout.NORTH);
    header.add(statusLabel, BorderLayout.SOUTH);

    JPanel infoPanel = new JPanel(new BorderLayout(0, 2));
    infoPanel.add(new JLabel(GitLabPlusBundle.message("detail.overview")), BorderLayout.NORTH);
    infoPanel.add(new JBScrollPane(overviewPane), BorderLayout.CENTER);
    infoPanel.setPreferredSize(new Dimension(360, 140));
    infoPanel.setMinimumSize(new Dimension(160, 36));

    JPanel descPanel = new JPanel(new BorderLayout(0, 2));
    descPanel.add(new JLabel(GitLabPlusBundle.message("detail.description")), BorderLayout.NORTH);
    descPanel.add(new JBScrollPane(descriptionPane), BorderLayout.CENTER);
    descPanel.setPreferredSize(new Dimension(360, 80));
    descPanel.setMinimumSize(new Dimension(160, 28));

    // 概览与描述用垂直分割：窗口被压矮时两者按比例一起缩，而不是把描述区压没
    JSplitPane overviewTab = new JSplitPane(JSplitPane.VERTICAL_SPLIT, infoPanel, descPanel);
    overviewTab.setResizeWeight(0.6);
    overviewTab.setContinuousLayout(true);
    overviewTab.setOneTouchExpandable(true);
    overviewTab.setDividerLocation(0.6);
    SplitRatioKeeper.keep(overviewTab, 0.6, 24);

    JTabbedPane tabs = new JTabbedPane();
    tabs.addTab(GitLabPlusBundle.message("detail.overview"), overviewTab);
    tabs.addTab(GitLabPlusBundle.message("detail.discussions"), reviewPanel.component());
    tabs.addTab(GitLabPlusBundle.message("detail.changes"), diffPanel.component());
    tabs.addTab(GitLabPlusBundle.message("detail.ci"), ciPanel.component());

    // 主操作只留 3 个按钮，其余收进「更多」菜单 —— 避免按钮行把窗口宽度顶住无法缩小
    JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
    actions.add(mergeButton);
    actions.add(squashButton);
    actions.add(approveButton);
    actions.add(moreButton);

    JPanel center = new JPanel(new BorderLayout(0, 4));
    center.add(tabs, BorderLayout.CENTER);

    root.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
    root.add(header, BorderLayout.NORTH);
    root.add(center, BorderLayout.CENTER);
    root.add(actions, BorderLayout.SOUTH);

    mergeButton.addActionListener(e -> merge(false));
    moreButton.addActionListener(e -> showMoreMenu());
    squashButton.addActionListener(e -> merge(true));
    approveButton.addActionListener(e -> run("Approve", (service, path, id) -> service.approve(path, id)));
    revokeButton.addActionListener(e -> run("Revoke approval", (service, path, id) -> service.unapprove(path, id)));
    closeButton.addActionListener(e -> {
      if (confirm(GitLabPlusBundle.message("detail.confirm.close", iid))) {
        run("Close", (service, path, id) -> service.updateState(path, id, "CLOSE"));
      }
    });
    reopenButton.addActionListener(e -> run("Reopen", (service, path, id) -> service.updateState(path, id, "REOPEN")));
    draftButton.addActionListener(e -> toggleDraft());
    rebaseButton.addActionListener(e -> {
      if (confirm(GitLabPlusBundle.message("detail.confirm.rebase", iid))) {
        run("Rebase", (service, path, id) -> service.rebase(path, id));
      }
    });
    reviewersButton.addActionListener(e -> editReviewers());
    webButton.addActionListener(e -> openWeb());
    reloadButton.addActionListener(e -> refresh(iid));
  }

  // ------------------------------------------------------------------ 加载与渲染

  /**
   * Approve 可用：能批准且尚未批准。
   *
   * <p>抽成纯函数便于单测：GitLab 在「我已批准」后会返回 canApprove=false，
   * 所以两个按钮不能都用 canApprove 判断。</p>
   */
  public static boolean approveEnabled(boolean canApprove, boolean userHasApproved) {
    return canApprove && !userHasApproved;
  }

  /** Revoke 可用：仅当我已经批准过。 */
  public static boolean revokeEnabled(boolean userHasApproved) {
    return userHasApproved;
  }

  /** 用户入口：重置退避计数后加载。 */
  public void load(@Nullable String iid) {
    retryAttempt = 0;
    retryLimit = DEFAULT_RETRY_LIMIT;
    awaitMergeable = false;
    recheckOnce = false;
    recheckUsed = false;
    loadInternal(iid);
  }

  /**
   * 用户主动刷新：本次加载先让服务端重算可合并性。
   *
   * <p>普通 {@link #load} 不重算，因为 GitLab 读的是库里的 merge_status，
   * 后台未算完时刷多少次都是同一个旧值；只有带 {@code with_merge_status_recheck}
   * 的 REST 请求才会逼服务端先重算。该端点是 expensive operation，所以只给
   * 「用户点刷新」这个明确意图用。</p>
   */
  public void refresh(@Nullable String iid) {
    retryAttempt = 0;
    retryLimit = DEFAULT_RETRY_LIMIT;
    awaitMergeable = false;
    recheckOnce = true;
    recheckUsed = true;
    loadInternal(iid);
  }

  /**
   * 冲突解决后的刷新：已推送时才进入长等待窗口。
   *
   * <p>未推送时 GitLab 侧数据根本没变，长等只会白白发出请求，所以只刷新一次
   * 并明确提示原因。</p>
   */
  private void loadAfterConflict(@Nullable String targetIid, boolean pushed) {
    if (targetIid == null || targetIid.isBlank()) {
      return;
    }
    if (!pushed) {
      showStatus(GitLabPlusBundle.message("conflict.notPushed"));
      load(targetIid);
      return;
    }
    retryAttempt = 0;
    retryLimit = CONFLICT_RETRY_LIMIT;
    awaitMergeable = true;
    recheckUsed = false;
    loadInternal(targetIid);
  }

  /**
   * 实际加载。代次自增，响应回 EDT 时校验，不一致则丢弃（防旧响应覆盖新选中）。
   *
   * <p>退避重试也走这里，所以 {@code retryAttempt} 不在此重置。</p>
   */
  private void loadInternal(@Nullable String iid) {
    cancelRetry();
    this.iid = iid;
    generation++;
    long requested = generation;
    if (iid == null || iid.isBlank()) {
      current = null;
      titleLabel.setText(GitLabPlusBundle.message("detail.noSelection"));
      statusLabel.setText(" ");
      overviewPane.setText("");
      descriptionPane.setText("");
      reviewPanel.load(null);
      updateButtons();
      return;
    }
    GitLabService service = serviceSupplier.get();
    if (service == null) {
      return;
    }
    String path = projectPathSupplier.get();
    if (path == null || path.isBlank()) {
      return;
    }
    setBusy(true, GitLabPlusBundle.message("status.loading", GitLabPlusBundle.message("noun.details")));
    // 在 EDT 读取后传入后台：界面状态不应在后台线程读。
    boolean recheck = awaitMergeable || recheckOnce;
    recheckOnce = false;    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        if (recheck) {
          // 先让服务端重算：GraphQL 读的是库里的 merge_status，不重算就一直是旧值。
          MergeRequestApi.MergeState state = service.recheckMergeability(path, iid);
          LOG.info("mergeability recheck: iid=" + iid + " state=" + state);
        }
        MergeRequestDetails details = service.loadFullDetails(path, iid);
        LOG.info("mergeability detail: iid=" + iid
            + " mergeable=" + details.mergeable
            + " conflicts=" + details.conflicts
            + " detailed=" + details.detailedMergeStatus);
        // 区分「我能批准」(canApprove) 与「我已批准」(user_has_approved)：
        // Revoke 的可用性只看后者。
        boolean approved;
        try {
          approved = service.userHasApproved(path, iid);
        }
        catch (Throwable ignored) {
          approved = false;
        }
        boolean approvedFlag = approved;
        UIUtil.invokeLaterIfNeeded(() -> {
          if (requested != generation) {
            return;
          }
          // 自动重算服务于「冲突结论可能过期」：服务端说还有冲突（conflicts=true），
          // 或本地刚解决完并推送。冲突是可以被本地解决的，库里却可能还停在旧值
          // （旧的 CONFLICT / broken_status），普通查询读多少次都是同一个值，
          // 必须 with_merge_status_recheck 逼服务端先重算。
          // 非冲突的不可合并（CI 未过、未批准、草稿）不重算，也不会出现等待描述。
          if (!recheck && !recheckUsed && (awaitMergeable || details.conflicts)
              && MergeabilityStatus.mayChangeAfterConflictFix(details.detailedMergeStatus)) {
            recheckUsed = true;
            recheckOnce = true;
            LOG.info("mergeability auto-recheck: iid=" + details.iid
                + " conflicts=" + details.conflicts
                + " detailed=" + details.detailedMergeStatus);
            loadInternal(details.iid);
            return;
          }
          userHasApproved = approvedFlag;
          current = details;
          render(details);
          reviewPanel.load(details.iid);
          diffPanel.load(details.iid);
          ciPanel.load(details.iid);
          setBusy(false, GitLabPlusBundle.message("status.ready"));
          if (onDetailsLoaded != null) {
            onDetailsLoaded.accept(details);
          }
          scheduleRetryIfPending(details);
        });
      }
      catch (Exception t) {
        UIUtil.invokeLaterIfNeeded(() -> {
          if (requested != generation) {
            return;
          }
          setBusy(false, GitLabPlusBundle.message("status.loadDetailsFailed"));
          showError(GitLabPlusBundle.message("status.loadDetailsFailedTitle"), t);
        });
      }
    });
  }

  /** 可合并性仍在计算时退避重取。
   *
   * <p>普通加载只对 CHECKING/UNCHECKED 重试（1s/2s/4s）；冲突解决并推送后进入
   * 长等待窗口，旧的 CONFLICT 也当过期重取（1s/2s/4s/8s/15s/15s，合计约 45 秒），
   * 因为 push 后 GitLab 重建 merge ref 有延迟，期间会继续返回上一次的结论。</p>
   */
  private void scheduleRetryIfPending(MergeRequestDetails details) {
    // 两类场景需要退避重试：
    // ① 本地刚解决冲突并推送（awaitMergeable）—— 会显示等待进度；
    // ② 服务端说仍有冲突但结论是 BROKEN_STATUS 这类陈旧态 —— 静默重试，不占状态栏。
    // 其它情况（如刚创建 MR 的 CHECKING、CI 未过）一律不重试，不出现任何等待描述。
    boolean conflicted = details.conflicts;
    if (!awaitMergeable && !conflicted) {
      return;
    }
    if (!MergeabilityStatus.mayChangeAfterConflictFix(details.detailedMergeStatus)) {
      awaitMergeable = false;
      return;
    }
    int limit = awaitMergeable ? retryLimit : CONFLICT_RETRY_LIMIT;
    if (retryAttempt >= limit) {
      if (awaitMergeable) {
        statusLabel.setText(GitLabPlusBundle.message("detail.mergeability.gaveUp"));
      }
      awaitMergeable = false;
      return;
    }
    int delay = Math.min(1000 << retryAttempt, MAX_RETRY_DELAY_MS);
    retryAttempt++;
    LOG.info("mergeability retry: iid=" + details.iid + " attempt=" + retryAttempt + "/" + limit
        + " await=" + awaitMergeable + " detailed=" + details.detailedMergeStatus);
    if (awaitMergeable) {
      // 只有用户刚解决完冲突时才提示进度；普通打开冲突 MR 时重试在后台静默进行。
      statusLabel.setText(GitLabPlusBundle.message("detail.mergeability.waiting",
          retryAttempt, limit));
    }
    retryTimer = new javax.swing.Timer(delay, e -> {
      cancelRetry();
      if (details.iid.equals(this.iid)) {
        // 每次重试都要求服务端先重算：普通查询读的是库里已算好的值，
        // 不重算的话，重试 6 次也只是把同一个旧值读 6 遍。
        recheckOnce = true;
        loadInternal(this.iid);
      }
    });
    retryTimer.setRepeats(false);
    retryTimer.start();
  }

  /** 停掉待执行的退避重试（用户切 MR、手动刷新或面板重载时）。 */
  private void cancelRetry() {
    if (retryTimer != null) {
      retryTimer.stop();
      retryTimer = null;
    }
  }

  private void render(MergeRequestDetails details) {
    titleLabel.setText("!" + details.iid + "  " + details.title);
    statusLabel.setText(details.statusSummary());
    overviewPane.setText(buildOverviewHtml(details));
    overviewPane.setCaretPosition(0);
    descriptionPane.setText(MarkdownRenderer.toHtml(details.description));
    descriptionPane.setCaretPosition(0);
    updateButtons();
  }

  /**
   * 概览里的「可合并」文本。
   *
   * <p>GitLab 的 mergeable=false 同时覆盖「确定不可合并」与「尚未算完」，
   * 因此有 detailedMergeStatus 时优先用它区分，避免把计算中误报为不可合并。</p>
   */
  private static String mergeabilityText(MergeRequestDetails d) {
    if (MergeabilityStatus.isPending(d.detailedMergeStatus)) {
      return GitLabPlusBundle.message("detail.mergeability.checking");
    }
    if (MergeabilityStatus.isConflict(d.detailedMergeStatus)) {
      return GitLabPlusBundle.message("detail.mergeability.conflict");
    }
    if (MergeabilityStatus.isMergeable(d.detailedMergeStatus)) {
      return GitLabPlusBundle.message("detail.mergeability.yes");
    }
    // 服务端未返回该字段（老版本）时退回旧口径
    return mergeableText(d);
  }

  private String buildOverviewHtml(MergeRequestDetails d) {
    StringBuilder sb = new StringBuilder("<html><body style='font-family:sans-serif;font-size:11px'>");
    row(sb, GitLabPlusBundle.message("detail.label.status"), d.state);
    row(sb, GitLabPlusBundle.message("detail.label.branches"), d.displayBranch());
    row(sb, GitLabPlusBundle.message("detail.label.author"), d.author);
    row(sb, GitLabPlusBundle.message("detail.label.assignees"), join(d.assignees));
    row(sb, GitLabPlusBundle.message("detail.label.reviewers"), join(d.reviewers));
    row(sb, GitLabPlusBundle.message("detail.label.approvedBy"), join(d.approvedBy));
    row(sb, GitLabPlusBundle.message("detail.label.labels"), join(d.labels));
    row(sb, "CI", d.pipelineStatus);
    row(sb, GitLabPlusBundle.message("detail.label.mergeable"), mergeableText(d));
    row(sb, GitLabPlusBundle.message("detail.label.draft"), d.draft ? GitLabPlusBundle.message("detail.value.yes") : GitLabPlusBundle.message("detail.value.no"));
    row(sb, GitLabPlusBundle.message("detail.label.squash"), squashText(d));
    row(sb, GitLabPlusBundle.message("detail.label.created"), d.createdAt);
    row(sb, GitLabPlusBundle.message("detail.label.updated"), d.updatedAt);
    row(sb, GitLabPlusBundle.message("detail.label.permissions"), "merge=" + d.canMerge + " approve=" + d.canApprove);
    sb.append("</body></html>");
    return sb.toString();
  }

  private static void row(StringBuilder sb, String key, String value) {
    sb.append("<div><b>").append(escape(key)).append("</b>：")
        .append(escape(value == null || value.isBlank() ? "—" : value)).append("</div>");
  }


  // ------------------------------------------------------------------ 操作

  private void merge(boolean squash) {
    MergeRequestDetails details = current;
    if (details == null) {
      return;
    }
    GitLabService service = serviceSupplier.get();
    String path = projectPathSupplier.get();
    if (service == null || path == null || path.isBlank()) {
      return;
    }
    String blockReason = validateMergeable(details, squash);
    if (blockReason != null) {
      Messages.showWarningDialog(project, blockReason, GitLabPlusBundle.message("detail.cannotMergeTitle"));
      return;
    }
    MergeDialog dialog = new MergeDialog(project, details, squash);
    if (!dialog.showAndGet()) {
      return;
    }
    setBusy(true, GitLabPlusBundle.message("status.merging"));
    boolean useSquash = dialog.squash();
    String commitMessage = dialog.commitMessage();
    String squashMessage = dialog.squashCommitMessage();
    boolean deleteSource = dialog.deleteSourceBranch();
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        // head sha 不从 GraphQL 取：DiffRefs.headSha 是非空字段，
        // 对无 diff 的 MR 会返回 null 并拖垓整个查询（Cannot return null for non-nullable field）。
        // 合并前改用 REST /changes 的 diff_refs（与行内评论同一数据源）。
        String headSha = resolveHeadSha(service, path, details);
        service.accept(path, details.iid, headSha, commitMessage, squashMessage, useSquash, deleteSource);
        String state = service.awaitMerged(path, details.iid);
        boolean merged = "MERGED".equalsIgnoreCase(state);
        java.io.File fetchDir = BranchLister.workDirFor(project, path);
        GitRefresher.Result fetch = GitRefresher.fetchPrimaryThenOthersAsync(project, fetchDir);
        GitLabPlusSettings settings = GitLabPlusSettings.getInstance();
        PostMergeActions.Result post = PostMergeActions.apply(
            project, details.targetBranch, details.sourceBranch,
            settings.isCheckoutTargetAfterMerge(), settings.isDeleteLocalSourceAfterMerge());
        String message = merged
            ? GitLabPlusBundle.message("detail.mergedNotice", details.iid, fetch.message(), post.summary())
            : GitLabPlusBundle.message("detail.stateNotice", state, fetch.message(), post.summary());
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, merged ? GitLabPlusBundle.message("status.merged") : GitLabPlusBundle.message("status.stateIs", state));
          notify(message, merged ? NotificationType.INFORMATION : NotificationType.WARNING);
          onDataChanged.run();
          load(details.iid);
        });
      }
      catch (Exception t) {
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.mergeFailed"));
          showError(GitLabPlusBundle.message("status.mergeFailed"), t);
        });
      }
    });
  }

  /** 优先用已解析到的 sha，否则从 REST changes 取 diff_refs.head_sha。 */
  private static String resolveHeadSha(GitLabService service, String path, MergeRequestDetails details) {
    if (details.headSha != null && !details.headSha.isBlank()) {
      return details.headSha;
    }
    ChangesPage page = new GitLabDiffService(service.client()).loadChanges(path, details.iid);
    String sha = page.diffRefs().headSha();
    if (sha == null || sha.isBlank()) {
      throw new GitLabClient.GitLabApiException(
          GitLabPlusBundle.message("detail.noHeadSha"));
    }
    return sha;
  }

  /** 「更多」菜单：低频操作集中在这里，保持主界面窄。 */
  private void showMoreMenu() {
    JPopupMenu menu = new JPopupMenu();
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.revoke"), () -> run("Revoke approval",
        (service, path, id) -> service.unapprove(path, id)), revokeButton.isEnabled());
    menu.addSeparator();
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.close"), () -> {
      if (confirm(GitLabPlusBundle.message("detail.confirm.close", iid))) {
        run("Close", (service, path, id) -> service.updateState(path, id, "CLOSE"));
      }
    }, closeButton.isEnabled());
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.reopen"), () -> run("Reopen",
        (service, path, id) -> service.updateState(path, id, "REOPEN")), reopenButton.isEnabled());
    addMenuItem(menu, draftButton.getText(), this::toggleDraft, draftButton.isEnabled());
    menu.addSeparator();
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.rebase"), () -> {
      if (confirm(GitLabPlusBundle.message("detail.confirm.rebase", iid))) {
        run("Rebase", (service, path, id) -> service.rebase(path, id));
      }
    }, rebaseButton.isEnabled());
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.reviewers") + "...", this::editReviewers, reviewersButton.isEnabled());
    menu.addSeparator();
    MergeRequestDetails details = current;
    MergeConflictService sessions = MergeConflictService.getInstance(project);
    boolean active = details != null && sessions.activeFor(details.iid);
    boolean conflicted = details != null && details.isOpen() && details.conflicts;
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.resolveConflict"),
        () -> startLocalConflict(details), !active && conflicted && !busy);
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.finishConflict"),
        this::finishLocalConflict, active && !busy);
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.abortConflict"),
        this::abortLocalConflict, active && !busy);
    menu.addSeparator();
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.openWeb"), this::openWeb, webButton.isEnabled());
    addMenuItem(menu, GitLabPlusBundle.message("detail.action.refreshDetails"), () -> refresh(iid), reloadButton.isEnabled());
    menu.show(moreButton, 0, moreButton.getHeight());
  }

  /** 本地解决冲突入口：先定位仓库，再交给 IDEA 原生 merge 面板。 */
  private void startLocalConflict(@Nullable MergeRequestDetails details) {
    if (details == null) {
      return;
    }
    String path = projectPathSupplier.get();
    if (path == null || path.isBlank()) {
      Messages.showWarningDialog(project, GitLabPlusBundle.message("conflict.noProject"),
                                 GitLabPlusBundle.message("conflict.title"));
      return;
    }
    java.io.File workDir = BranchLister.workDirFor(project, path);
    MergeConflictFlow.start(project, details, workDir, path, this::showStatus,
                            pushed -> reloadDetails(details.iid),
                            // 自动提交与手动提交必须同一条刷新路径：只有 loadAfterConflict
                            // 会进入 awaitMergeable 窗口（recheck + 退避重试），
                            // 普通 reloadDetails 不会，于是“解决完冲突但界面还说不可以合并”。
                            pushed -> loadAfterConflict(details.iid, pushed));
  }

  private void finishLocalConflict() {
    MergeConflictFlow.finish(project, this::showStatus, pushed -> loadAfterConflict(iid, pushed));
  }

  private void abortLocalConflict() {
    MergeConflictFlow.abort(project, this::showStatus, pushed -> reloadDetails(iid));
  }

  private void reloadDetails(@Nullable String targetIid) {
    if (targetIid != null && !targetIid.isBlank()) {
      load(targetIid);
    }
  }

  private void showStatus(String text) {
    if (text != null && !text.isBlank()) {
      statusLabel.setText(text);
    }
  }

  private static void addMenuItem(JPopupMenu menu, String text, Runnable action, boolean enabled) {
    JMenuItem item = new JMenuItem(text);
    item.setEnabled(enabled);
    item.addActionListener(e -> action.run());
    menu.add(item);
  }

  private @Nullable String validateMergeable(MergeRequestDetails details, boolean squash) {
    if (!details.isOpen()) {
      return GitLabPlusBundle.message("detail.block.notOpen", details.state);
    }
    if (!details.canMerge) {
      return GitLabPlusBundle.message("detail.block.noPermission");
    }
    if (details.draft) {
      return GitLabPlusBundle.message("detail.block.draft");
    }
    // 计算中优先判定：此时 conflicts 与 mergeable 都不可信（checking 恒为 false）
    if (MergeabilityStatus.isPending(details.detailedMergeStatus)) {
      return GitLabPlusBundle.message("detail.mergeability.pending");
    }
    if (details.conflicts) {
      return GitLabPlusBundle.message("detail.block.conflict");
    }
    if (!details.mergeable) {
      return GitLabPlusBundle.message("detail.block.notMergeable");
    }
    if (squash && details.squashReadOnly && !details.squashOnMerge) {
      return GitLabPlusBundle.message("detail.block.squashLocked");
    }
    return null;
  }

  private void toggleDraft() {
    MergeRequestDetails details = current;
    if (details == null) {
      return;
    }
    run(GitLabPlusBundle.message(details.draft ? "detail.action.ready" : "detail.action.draft"),
        (service, path, id) -> service.setDraft(path, id, !details.draft));
  }

  /** 从项目成员里选审阅人（不再让用户手输用户名）。 */
  private void editReviewers() {
    MergeRequestDetails details = current;
    GitLabService service = serviceSupplier.get();
    String path = projectPathSupplier.get();
    if (details == null || service == null || path == null || path.isBlank()) {
      return;
    }
    setBusy(true, GitLabPlusBundle.message("status.loading", GitLabPlusBundle.message("noun.members")));
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        List<ProjectMember> members = service.listProjectMembers(path);
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.ready"));
          if (members.isEmpty()) {
            Messages.showWarningDialog(GitLabPlusBundle.message("detail.membersEmpty"), GitLabPlusBundle.message("detail.action.reviewers"));
            return;
          }
          ReviewerPickerDialog dialog =
              new ReviewerPickerDialog(project, members, details.reviewers);
          if (!dialog.showAndGet()) {
            return;
          }
          List<String> usernames = dialog.selectedUsernames();
          run(GitLabPlusBundle.message("detail.action.reviewers"), (svc, p, id) -> svc.setReviewers(p, id, usernames));
        });
      }
      catch (Exception t) {
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.loadMembersFailed"));
          Messages.showErrorDialog(GitLabPlusBundle.message("detail.membersFailed", t.getMessage()), GitLabPlusBundle.message("detail.action.reviewers"));
        });
      }
    });
  }

  private void openWeb() {
    MergeRequestDetails details = current;
    if (details == null || details.webUrl == null || details.webUrl.isBlank()) {
      return;
    }
    com.intellij.ide.BrowserUtil.browse(details.webUrl);
  }

  private void run(String label, Action action) {
    MergeRequestDetails details = current;
    if (details == null) {
      return;
    }
    GitLabService service = serviceSupplier.get();
    String path = projectPathSupplier.get();
    if (service == null || path == null || path.isBlank()) {
      return;
    }
    setBusy(true, label + "…");
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        action.execute(service, path, details.iid);
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.actionDone", label));
          notify(GitLabPlusBundle.message("detail.actionSucceeded", details.iid, label), NotificationType.INFORMATION);
          onDataChanged.run();
          load(details.iid);
        });
      }
      catch (Exception t) {
        UIUtil.invokeLaterIfNeeded(() -> {
          setBusy(false, GitLabPlusBundle.message("status.actionFailed", label));
          showError(GitLabPlusBundle.message("status.actionFailed", label), t);
        });
      }
    });
  }

  /** 三个参数的操作（便于 lambda 传 service / projectPath / iid）。 */
  @FunctionalInterface
  private interface Action {
    void execute(GitLabService service, String projectPath, String iid);
  }

  // ------------------------------------------------------------------ 状态

  private void updateButtons() {
    MergeRequestDetails d = current;
    boolean has = d != null && !busy;
    boolean open = has && d.isOpen();
    mergeButton.setEnabled(open && d.canMerge);
    squashButton.setEnabled(open && d.canMerge);
    approveButton.setEnabled(has && open && approveEnabled(d.canApprove, userHasApproved));
    // Revoke 的可用性取决于「我已经批准了」，而不是 canApprove：
    // 已批准后 GitLab 会把 canApprove 置 false，用它判断会把撤销按钮永久置灰。
    revokeButton.setEnabled(has && open && revokeEnabled(userHasApproved));
    closeButton.setEnabled(open && d.canUpdate);
    reopenButton.setEnabled(has && !d.isOpen() && !d.isMerged() && d.canUpdate);
    draftButton.setEnabled(open && d.canUpdate);
    draftButton.setText(has && d.draft
        ? GitLabPlusBundle.message("detail.action.ready") : GitLabPlusBundle.message("detail.action.draft"));
    rebaseButton.setEnabled(has && open);
    reviewersButton.setEnabled(has && d.canUpdate);
    webButton.setEnabled(has && d.webUrl != null && !d.webUrl.isBlank());
    reloadButton.setEnabled(has);
  }

  private void setBusy(boolean busy, String status) {
    this.busy = busy;
    if (status != null) {
      statusLabel.setText(status);
    }
    updateButtons();
  }

  private void notify(String html, NotificationType type) {
    NotificationGroupManager.getInstance()
        .getNotificationGroup(NOTIFICATION_GROUP)
        .createNotification("GitLab+", html, type)
        .notify(project);
  }

  private void showError(String title, Throwable t) {
    String message = t instanceof GitLabClient.GitLabApiException ? t.getMessage() : rootMessage(t);
    Messages.showErrorDialog(project, message, title);
  }

  private boolean confirm(String message) {
    return Messages.showYesNoDialog(project, message, "GitLab+", Messages.getQuestionIcon()) == Messages.YES;
  }

  private static String rootMessage(Throwable t) {
    Throwable cur = t;
    while (cur.getCause() != null && cur.getCause() != cur) {
      cur = cur.getCause();
    }
    String message = cur.getMessage();
    return message == null || message.isBlank() ? cur.getClass().getSimpleName() : message;
  }


  /** 可合并性的展示文本：是/否 + 是否还有冲突。 */
  private static String mergeableText(MergeRequestDetails d) {
    String base = d.mergeable
        ? GitLabPlusBundle.message("detail.value.yes")
        : GitLabPlusBundle.message("detail.value.no");
    return d.conflicts ? base + GitLabPlusBundle.message("detail.value.withConflicts") : base;
  }

  /** squash 策略的展示文本。 */
  private static String squashText(MergeRequestDetails d) {
    String base = d.squashOnMerge
        ? GitLabPlusBundle.message("detail.value.squashOn")
        : GitLabPlusBundle.message("detail.value.squashOff");
    return d.squashReadOnly ? base + GitLabPlusBundle.message("detail.value.projectLocked") : base;
  }

  private static String join(List<String> values) {
    return values == null || values.isEmpty() ? "—" : String.join(", ", values);
  }

  private static String escape(String text) {
    if (text == null) {
      return "";
    }
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }

  private static JTextPane htmlPane() {
    JTextPane pane = new JTextPane();
    pane.setContentType("text/html");
    pane.setEditable(false);
    pane.setBackground(UIUtil.getPanelBackground());
    return pane;
  }
}
