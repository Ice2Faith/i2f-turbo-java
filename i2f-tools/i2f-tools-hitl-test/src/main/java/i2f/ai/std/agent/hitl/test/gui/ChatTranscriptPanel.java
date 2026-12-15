package i2f.ai.std.agent.hitl.test.gui;

import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.form.dialog.common.ModernUi;

import javax.swing.*;
import javax.swing.text.BadLocationException;
import javax.swing.text.Style;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;
import java.awt.*;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 对话记录展示面板：按角色着色渲染会话消息列表与工具调用明细
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc 对话记录消息渲染面板
 */
public class ChatTranscriptPanel extends JPanel {

    private final JTextPane textPane;
    private final JLabel countLabel;
    private final Map<String, Style> roleStyleMap = new HashMap<>();
    private Style bodyStyle;
    private Style noticeStyle;

    public ChatTranscriptPanel() {
        setLayout(new BorderLayout(0, 4));
        countLabel = new JLabel("对话记录（消息数: 0）");
        countLabel.setFont(ModernUi.font(13).deriveFont(Font.BOLD));
        countLabel.setForeground(ModernUi.COLOR_TEXT);
        add(countLabel, BorderLayout.NORTH);

        textPane = new JTextPane();
        textPane.setEditable(false);
        textPane.setBackground(Color.WHITE);
        textPane.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        initStyles();

        JScrollPane scrollPane = new JScrollPane(textPane);
        scrollPane.setBorder(BorderFactory.createLineBorder(ModernUi.COLOR_BORDER));
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        add(scrollPane, BorderLayout.CENTER);
    }

    protected void initStyles() {
        Font baseFont = ModernUi.font(14);
        String family = baseFont.getFamily();
        int size = baseFont.getSize();

        bodyStyle = textPane.addStyle("body", null);
        StyleConstants.setFontFamily(bodyStyle, family);
        StyleConstants.setFontSize(bodyStyle, size);
        StyleConstants.setForeground(bodyStyle, ModernUi.COLOR_TEXT);
        StyleConstants.setLeftIndent(bodyStyle, 12f);
        StyleConstants.setLineSpacing(bodyStyle, 0.15f);

        noticeStyle = textPane.addStyle("notice", null);
        StyleConstants.setFontFamily(noticeStyle, family);
        StyleConstants.setFontSize(noticeStyle, size);
        StyleConstants.setItalic(noticeStyle, true);
        StyleConstants.setForeground(noticeStyle, ModernUi.COLOR_TEXT_SECONDARY);

        addRoleStyle(HitlMessage.Type.user, ModernUi.COLOR_PRIMARY, family, size);
        addRoleStyle(HitlMessage.Type.assistant, GuiRenderUtil.COLOR_ASSISTANT, family, size);
        addRoleStyle(HitlMessage.Type.tool, GuiRenderUtil.COLOR_TOOL, family, size);
        addRoleStyle(HitlMessage.Type.system, ModernUi.COLOR_TEXT_SECONDARY, family, size);
        addRoleStyle(HitlMessage.Type.summary, GuiRenderUtil.COLOR_SUMMARY, family, size);
    }

    protected void addRoleStyle(String type, Color color, String family, int size) {
        Style style = textPane.addStyle("role-" + type, null);
        StyleConstants.setFontFamily(style, family);
        StyleConstants.setFontSize(style, size);
        StyleConstants.setBold(style, true);
        StyleConstants.setForeground(style, color);
        roleStyleMap.put(type, style);
    }

    /**
     * 使用会话当前消息列表重建对话展示（必须在 EDT 调用）
     */
    public void renderMessages(List<HitlMessage> messages) {
        StyledDocument doc = textPane.getStyledDocument();
        try {
            doc.remove(0, doc.getLength());
            int count = GuiRenderUtil.sizeOf(messages);
            countLabel.setText("对话记录（消息数: " + count + "）");
            if (messages == null || messages.isEmpty()) {
                doc.insertString(doc.getLength(), "暂无消息。点击上方“新建会话”，然后在下方输入消息开始验证。", noticeStyle);
                return;
            }
            for (HitlMessage msg : messages) {
                if (msg == null) {
                    continue;
                }
                String role = "【" + GuiRenderUtil.describeMessageRole(msg) + "】";
                Style roleStyle = roleStyleMap.get(msg.getType());
                if (roleStyle == null) {
                    roleStyle = bodyStyle;
                }
                doc.insertString(doc.getLength(), role + "\n", roleStyle);
                String body = GuiRenderUtil.describeMessageText(msg);
                if (body == null || body.isEmpty()) {
                    body = "(空)";
                }
                doc.insertString(doc.getLength(), body + "\n\n", bodyStyle);
            }
            textPane.setCaretPosition(doc.getLength());
        } catch (BadLocationException e) {
            // 文档重建失败时降级为纯文本展示，保证界面仍可用
            textPane.setText("对话记录渲染失败: " + e.getMessage());
        }
    }
}
