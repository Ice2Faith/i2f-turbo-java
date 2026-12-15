package i2f.ai.std.agent.hitl.test.gui;

import i2f.form.dialog.common.ModernUi;

import javax.swing.*;
import javax.swing.text.BadLocationException;
import java.awt.*;

/**
 * 事件流展示面板：实时追加会话事件（载敏感字段脱敏、过长载荷截断）
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc 事件流日志面板
 */
public class EventStreamPanel extends JPanel {

    /**
     * 面板最多保留的事件行数，超出时裁剪最早的一半，避免长时间运行内存持续增长
     */
    protected static final int MAX_EVENT_LINES = 4000;

    private final JTextArea textArea;
    private JLabel countLabel;
    private JCheckBox autoScrollBox;

    public EventStreamPanel() {
        setLayout(new BorderLayout(0, 4));
        add(buildHeader(), BorderLayout.NORTH);

        textArea = new JTextArea();
        textArea.setEditable(false);
        textArea.setLineWrap(true);
        textArea.setWrapStyleWord(false);
        textArea.setFont(ModernUi.font(12));
        textArea.setForeground(ModernUi.COLOR_TEXT);
        textArea.setBackground(new Color(0xFB, 0xFC, 0xFE));
        textArea.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));

        JScrollPane scrollPane = new JScrollPane(textArea);
        scrollPane.setBorder(BorderFactory.createLineBorder(ModernUi.COLOR_BORDER));
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        add(scrollPane, BorderLayout.CENTER);
    }

    protected JPanel buildHeader() {
        JPanel header = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 2));
        header.setOpaque(false);
        countLabel = new JLabel("事件数: 0");
        countLabel.setFont(ModernUi.font(12).deriveFont(Font.BOLD));
        countLabel.setForeground(ModernUi.COLOR_TEXT);
        header.add(countLabel);

        JLabel tip = new JLabel("（载荷超长截断，完整内容见 runtime/tmp/hitl-test 日志）");
        tip.setFont(ModernUi.font(11));
        tip.setForeground(ModernUi.COLOR_TEXT_SECONDARY);
        header.add(tip);

        autoScrollBox = ModernUi.checkBox("自动滚动");
        autoScrollBox.setSelected(true);
        autoScrollBox.setFont(ModernUi.font(12));
        header.add(autoScrollBox);

        JButton clearButton = new JButton("清空");
        clearButton.setFont(ModernUi.font(12));
        clearButton.setFocusPainted(false);
        clearButton.addActionListener(e -> clearEvents());
        header.add(clearButton);
        return header;
    }

    /**
     * 追加一行事件文本（必须在 EDT 调用）
     */
    public void appendLine(String line) {
        if (line == null) {
            return;
        }
        textArea.append(line + "\n");
        trimIfNeeded();
        countLabel.setText("事件数: " + textArea.getLineCount());
        if (autoScrollBox.isSelected()) {
            textArea.setCaretPosition(textArea.getDocument().getLength());
        }
    }

    /**
     * 清空事件流展示
     */
    public void clearEvents() {
        textArea.setText("");
        countLabel.setText("事件数: 0");
    }

    /**
     * 超出最大行数时裁剪最早的一半行
     */
    protected void trimIfNeeded() {
        int lineCount = textArea.getLineCount();
        if (lineCount <= MAX_EVENT_LINES) {
            return;
        }
        int removeLines = lineCount - MAX_EVENT_LINES / 2;
        String text = textArea.getText();
        int cutPos = 0;
        for (int i = 0; i < removeLines; i++) {
            int idx = text.indexOf('\n', cutPos);
            if (idx < 0) {
                break;
            }
            cutPos = idx + 1;
        }
        if (cutPos <= 0) {
            return;
        }
        try {
            textArea.getDocument().remove(0, cutPos);
        } catch (BadLocationException ignored) {
            // 裁剪失败不影响后续追加展示
        }
    }
}
