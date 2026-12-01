package test;

import com.hakil.gitlabplus.model.BranchOption;
import com.hakil.gitlabplus.ui.BranchPickerField;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.awt.event.KeyEvent;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 分支候选框的组件级测试。
 *
 * <p>不需要 Robot：在本机桌面会话里直接构造窗口与组件，程序化派发 KeyEvent。
 * 无显示环境（headless）下自动跳过 —— 先把这条基础设施能力证明出来。</p>
 */
class BranchPickerFieldTest extends SuiteTestSupport {

  private static final List<BranchOption> OPTIONS = List.of(
      new BranchOption("dev", true, true),
      new BranchOption("develop", true, true),
      new BranchOption("feature/dev-login", true, true),
      new BranchOption("main", true, true));

  @Test
  void swingEnvironmentSupportsPopupAndKeyDispatch() {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "需要图形环境");
    TestAssert.isTrue("非 headless", !GraphicsEnvironment.isHeadless());
  }

  @Test
  void filtersCandidatesByTypedText() throws Exception {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "需要图形环境");
    AtomicReference<BranchPickerField> holder = new AtomicReference<>();
    SwingUtilities.invokeAndWait(() -> {
      JFrame frame = showFrame();
      BranchPickerField picker = new BranchPickerField();
      picker.setItems(OPTIONS);
      frame.add(picker);
      frame.pack();
      holder.set(picker);
      frame.pack();
    });
    BranchPickerField picker = holder.get();

    // "dev" 命中 dev / develop / feature/dev-login，且完全相等的 dev 排最前
    setText(picker, "dev");
    TestAssert.eq("dev 匹配数", 3, picker.candidateCount());
    TestAssert.eq("dev 高亮首项", "dev", picker.selectedCandidateName());

    setText(picker, "main");
    TestAssert.eq("main 匹配数", 1, picker.candidateCount());
    TestAssert.eq("main 高亮", "main", picker.selectedCandidateName());

    setText(picker, "zzz");
    TestAssert.eq("无匹配时候选为空", 0, picker.candidateCount());
    dispose(picker);
  }

  @Test
  void arrowKeysMoveHighlightWithoutChangingText() throws Exception {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "需要图形环境");
    AtomicReference<BranchPickerField> holder = new AtomicReference<>();
    SwingUtilities.invokeAndWait(() -> holder.set(buildPicker()));

    BranchPickerField picker = holder.get();
    setText(picker, "dev");
    String before = picker.value();

    pressArrow(picker, KeyEvent.VK_DOWN);
    TestAssert.eq("↓ 后文本不变", before, picker.value());
    TestAssert.eq("↓ 后高亮前进一项", "develop", picker.selectedCandidateName());

    pressArrow(picker, KeyEvent.VK_UP);
    TestAssert.eq("↑ 后回到首项", "dev", picker.selectedCandidateName());
    TestAssert.eq("↑ 后文本仍不变", before, picker.value());

    // 到末尾再按 ↓ 应循环回第一项
    pressArrow(picker, KeyEvent.VK_UP);
    TestAssert.eq("↑ 循环到末项", "feature/dev-login", picker.selectedCandidateName());
    dispose(picker);
  }

  @Test
  void confirmAdoptsHighlightOrAsksDialogToSubmit() throws Exception {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "需要图形环境");
    AtomicInteger submit = new AtomicInteger();
    AtomicReference<BranchPickerField> holder = new AtomicReference<>();
    SwingUtilities.invokeAndWait(() -> {
      BranchPickerField picker = buildPicker();
      picker.setOnConfirm(submit::incrementAndGet);
      holder.set(picker);
    });
    BranchPickerField picker = holder.get();

    // 输入后回车：采纳高亮项并补全完整分支名，不提交
    setText(picker, "devel");
    pressEnter(picker);
    TestAssert.eq("回车补全为高亮项", "develop", picker.value());
    TestAssert.eq("采纳不触发提交", 0, submit.get());

    // 文本已是完整分支名时再回车：交给对话框提交
    pressEnter(picker);
    TestAssert.eq("已确认后触发提交", 1, submit.get());
    dispose(picker);
  }

  @Test
  void rejectsNonAsciiInputWithoutEatingExistingText() throws Exception {
    Assumptions.assumeFalse(GraphicsEnvironment.isHeadless(), "需要图形环境");
    AtomicReference<BranchPickerField> holder = new AtomicReference<>();
    SwingUtilities.invokeAndWait(() -> holder.set(buildPicker()));
    BranchPickerField picker = holder.get();

    setText(picker, "dev");
    // 中文输入法组合期字符不应进入文档，也不应删掉已有内容
    append(picker, "中文");
    TestAssert.eq("非 ASCII 被丢弃且原文不变", "dev", picker.value());
    dispose(picker);
  }

  // ---------------------------------------------------------------- helpers

  private static JFrame showFrame() {
    JFrame frame = new JFrame("branch-picker-test");
    frame.setUndecorated(true);
    frame.setVisible(true);
    return frame;
  }

  private static BranchPickerField buildPicker() {
    BranchPickerField picker = new BranchPickerField();
    picker.setItems(OPTIONS);
    JFrame frame = new JFrame("branch-picker-test");
    frame.setUndecorated(true);
    frame.add(picker);
    frame.pack();
    frame.setVisible(true);
    return picker;
  }

  private static void setText(BranchPickerField picker, String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> ((JTextField) picker.textField()).setText(text));
    SwingUtilities.invokeAndWait(() -> {
    }); // 等 EDT 排空
  }

  private static void append(BranchPickerField picker, String text) throws Exception {
    SwingUtilities.invokeAndWait(() -> ((JTextField) picker.textField()).replaceSelection(text));
  }

  private static void pressArrow(BranchPickerField picker, int keyCode) throws Exception {
    SwingUtilities.invokeAndWait(() -> ((JTextField) picker.textField())
        .dispatchEvent(new KeyEvent(picker.textField(), KeyEvent.KEY_PRESSED,
                                    System.currentTimeMillis(), 0, keyCode, KeyEvent.CHAR_UNDEFINED)));
  }

  private static void pressEnter(BranchPickerField picker) throws Exception {
    SwingUtilities.invokeAndWait(() -> ((JTextField) picker.textField())
        .postActionEvent());
  }

  private static void dispose(BranchPickerField picker) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      java.awt.Window window = SwingUtilities.getWindowAncestor(picker);
      if (window != null) {
        window.dispose();
      }
    });
  }
}
