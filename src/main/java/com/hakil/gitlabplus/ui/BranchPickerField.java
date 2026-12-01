package com.hakil.gitlabplus.ui;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.event.ActionEvent;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;

import com.hakil.gitlabplus.i18n.GitLabPlusBundle;
import com.hakil.gitlabplus.model.BranchMatcher;
import com.hakil.gitlabplus.model.BranchOption;

/**
 * 分支选择输入框：文本输入 + 自绘候选弹层。
 *
 * <p>为什么不用 {@code editable JComboBox}：其内置弹层在输入过滤场景下不可控 ——
 * <ul>
 *   <li>{@code BasicComboPopup} 收到 "model" 属性变化会无条件 {@code hide()}，且不发属性事件；</li>
 *   <li>editable 模式下 LAF 的 Enter 处理被 {@code !isEditable()} 挡死，回车会落到对话框默认按钮；</li>
 *   <li>↑↓ 的 LAF 实现挂在 combo 自身的 KeyListener 上，焦点在编辑器时收不到。</li>
 * </ul>
 * 这里改用「JTextField + JPopupMenu + JList」，过滤、高亮、回车、鼠标选择全部自己掌控。</p>
 */
public final class BranchPickerField extends JPanel {

  private final JTextField field = new JTextField();
  private final JList<BranchOption> list = new JList<>();
  private final JPopupMenu popup = new JPopupMenu();
  private final JScrollPane scroll = new JScrollPane(list);

  private List<BranchOption> all = List.of();
  private boolean suppressPopup;
  private Runnable onChange = () -> {
  };
  private Runnable onConfirm = () -> {
  };

  public BranchPickerField() {
    super(new BorderLayout());
    add(field, BorderLayout.CENTER);

    list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    list.setCellRenderer(new OptionRenderer());
    list.setFocusable(false);
    scroll.setBorder(null);
    scroll.getVerticalScrollBar().setUnitIncrement(16);

    popup.setFocusable(false);
    popup.setBorder(BorderFactory.createLineBorder(new java.awt.Color(0x9E9E9E)));
    popup.add(scroll);

    if (field.getDocument() instanceof AbstractDocument document) {
      document.setDocumentFilter(new AsciiInputFilter());
    }
    field.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
      @Override
      public void insertUpdate(javax.swing.event.DocumentEvent event) {
        refilter();
      }

      @Override
      public void removeUpdate(javax.swing.event.DocumentEvent event) {
        refilter();
      }

      @Override
      public void changedUpdate(javax.swing.event.DocumentEvent event) {
        refilter();
      }
    });
    // Enter 走 JTextField 内建的 notify-field-accept：不覆盖它，actionPerformed 必定触发
    field.addActionListener(event -> confirm());
    field.addKeyListener(new KeyAdapter() {
      @Override
      public void keyPressed(KeyEvent event) {
        switch (event.getKeyCode()) {
          case KeyEvent.VK_DOWN -> {
            move(1);
            event.consume();
          }
          case KeyEvent.VK_UP -> {
            move(-1);
            event.consume();
          }
          case KeyEvent.VK_ESCAPE -> {
            hidePopup();
            event.consume();
          }
          default -> {
          }
        }
      }
    });
    field.addFocusListener(new FocusAdapter() {
      @Override
      public void focusLost(FocusEvent event) {
        hidePopup();
      }
    });

    list.addMouseListener(new MouseAdapter() {
      @Override
      public void mouseClicked(MouseEvent event) {
        adopt();
      }
    });
  }

  /** 候选全量（过滤基于它）。是否弹出由输入内容决定。 */
  public void setItems(List<BranchOption> items) {
    all = items == null ? List.of() : new ArrayList<>(items);
    refilter();
  }

  /** 按分支名设值并同步高亮；名字为空时清空。 */
  public void setValue(String branchName) {
    suppressPopup = true;
    try {
      field.setText(branchName == null ? "" : branchName);
    }
    finally {
      suppressPopup = false;
    }
    selectByName(branchName);
  }

  /** 当前输入的文本（已 trim）。 */
  public String value() {
    String text = field.getText();
    return text == null ? "" : text.trim();
  }

  /** 输入变化回调（用于刷新提示与自动标题）。 */
  public void addChangeListener(Runnable listener) {
    onChange = listener == null ? () -> {
    } : listener;
  }

  /** 回车且弹层已收起时的回调（通常用于触发对话框「确定」）。 */
  public void setOnConfirm(Runnable listener) {
    onConfirm = listener == null ? () -> {
    } : listener;
  }

  /** 供对话框设置初始焦点。 */
  public JComponent textField() {
    return field;
  }

  // ---------------------------------------------------------------- internals

  private void refilter() {
    String query = BranchMatcher.queryOf(field.getText());
    List<BranchOption> matched = filterItems(all, query);
    DefaultListModel<BranchOption> model = new DefaultListModel<>();
    for (BranchOption option : matched) {
      model.addElement(option);
    }
    list.setModel(model);
    if (!model.isEmpty()) {
      list.setSelectedIndex(0);
    }
    boolean shouldShow = !suppressPopup && !query.isBlank() && !matched.isEmpty() && field.isShowing();
    if (shouldShow) {
      showPopup();
    }
    else {
      hidePopup();
    }
  }

  private void showPopup() {
    int rows = Math.max(1, Math.min(12, list.getModel().getSize()));
    int width = Math.max(320, field.getWidth());
    scroll.setPreferredSize(new Dimension(width, rows * 20 + 6));
    if (!popup.isVisible()) {
      popup.show(field, 0, field.getHeight());
    }
    else {
      popup.pack();
    }
  }

  private void hidePopup() {
    if (popup.isVisible()) {
      popup.setVisible(false);
    }
  }

  /** ↑↓：只移动候选高亮，不动输入文本。 */
  private void move(int delta) {
    int size = list.getModel().getSize();
    if (size == 0) {
      return;
    }
    int index = list.getSelectedIndex();
    index = index < 0 ? 0 : (index + delta + size) % size;
    list.setSelectedIndex(index);
    list.ensureIndexIsVisible(index);
    if (!popup.isVisible()) {
      showPopup();
    }
  }

  /** 采纳高亮项：补全完整分支名并收起弹层。 */
  private void adopt() {
    BranchOption picked = list.getSelectedValue();
    if (picked == null) {
      return;
    }
    suppressPopup = true;
    try {
      field.setText(picked.name());
    }
    finally {
      suppressPopup = false;
    }
    hidePopup();
    field.setCaretPosition(field.getText().length());
    onChange.run();
  }

  /** 回车：弹层可见时采纳高亮项；已收起时交给对话框提交。 */
  private void confirm() {
    if (popup.isVisible() && list.getSelectedValue() != null) {
      adopt();
      return;
    }
    hidePopup();
    onConfirm.run();
  }

  private void selectByName(String branchName) {
    if (branchName == null || branchName.isBlank()) {
      return;
    }
    for (int i = 0; i < list.getModel().getSize(); i++) {
      if (branchName.equals(list.getModel().getElementAt(i).name())) {
        list.setSelectedIndex(i);
        return;
      }
    }
  }

  private static List<BranchOption> filterItems(List<BranchOption> items, String query) {
    if (items == null || items.isEmpty()) {
      return List.of();
    }
    List<String> names = new ArrayList<>();
    Map<String, BranchOption> byName = new LinkedHashMap<>();
    for (BranchOption option : items) {
      names.add(option.name());
      byName.putIfAbsent(option.name(), option);
    }
    List<BranchOption> result = new ArrayList<>();
    for (String name : BranchMatcher.filter(names, query)) {
      BranchOption option = byName.get(name);
      if (option != null) {
        result.add(option);
      }
    }
    return result;
  }

  /** 只允许可见 ASCII：中文输入法的组合期字符不进入文档，避免打断过滤。 */
  private static final class AsciiInputFilter extends DocumentFilter {
    @Override
    public void insertString(FilterBypass fb, int offset, String text, AttributeSet attrs)
        throws BadLocationException {
      String cleaned = BranchMatcher.sanitize(text);
      if (!cleaned.isEmpty()) {
        super.insertString(fb, offset, cleaned, attrs);
      }
    }

    @Override
    public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs)
        throws BadLocationException {
      String cleaned = BranchMatcher.sanitize(text);
      if (cleaned.isEmpty() && text != null && !text.isEmpty()) {
        return;
      }
      super.replace(fb, offset, length, cleaned, attrs);
    }
  }

  /** 候选渲染：显示带来源标签的文本（编辑器里只放分支名）。 */
  private static final class OptionRenderer extends javax.swing.DefaultListCellRenderer {
    @Override
    public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                  boolean selected, boolean focused) {
      super.getListCellRendererComponent(list, value, index, selected, focused);
      if (value instanceof BranchOption option) {
        setText(option.displayText());
      }
      else if (value == null) {
        setText("");
      }
      setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
      return this;
    }
  }

  /** 供测试与诊断：当前候选数量。 */
  public int candidateCount() {
    return list.getModel().getSize();
  }

  /** 当前高亮候选的分支名；无候选时为 null（供测试与诊断）。 */
  public String selectedCandidateName() {
    BranchOption selected = list.getSelectedValue();
    return selected == null ? null : selected.name();
  }
}
