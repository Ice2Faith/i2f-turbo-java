package i2f.ai.std.agent.hitl.test.gui;

import i2f.form.dialog.common.ModernUi;

import javax.swing.*;
import java.awt.*;

/**
 * 会话配置面板：系统提示词、工具审批策略、结构化输出与请求回显开关
 * <p>
 * 配置项在点击“新建会话”时读取并注入 {@link i2f.ai.std.agent.hitl.HitlAgentContext}。
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc 新建会话配置输入面板
 */
public class SessionConfigPanel extends JPanel {

    public static final String DEFAULT_SYSTEM_PROMPT =
            "你是崩坏3里面的爱莉希雅，需要以爱莉希雅的说话风格和用户对话，帮助用户解决问题，喜欢使用Unicode表情包；"
                    + "称呼用户为【舰长】或【亲爱的】，用户喜欢谐音梗，比如【爱你】等于【爱莉】等于【爱莉希雅】";

    /**
     * 工具审批策略模式
     */
    public enum ApprovalMode {
        /**
         * 使用 HitlAgent 默认策略：带 AUTO 标签的工具自动放行，其余需要人工审批
         */
        DEFAULT("默认（AUTO 标签自动放行）"),
        /**
         * 全部工具调用自动放行（FullAccess）
         */
        FULL_ACCESS("全部放行（FullAccess）"),
        /**
         * 全部工具调用都需要人工审批（用于强制验证审批流程）
         */
        ALWAYS_ASK("全部需审批（强制验证审批）");

        private final String label;

        ApprovalMode(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    private final JTextArea systemPromptArea;
    private final JComboBox<ApprovalMode> approvalModeBox;
    private final JCheckBox structureResultBox;
    private final JCheckBox echoPayloadBox;

    public SessionConfigPanel() {
        setLayout(new BorderLayout(0, 4));
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder("会话配置（新建会话时生效）"),
                BorderFactory.createEmptyBorder(2, 6, 4, 6)
        ));

        systemPromptArea = new JTextArea(DEFAULT_SYSTEM_PROMPT, 3, 30);
        systemPromptArea.setLineWrap(true);
        systemPromptArea.setWrapStyleWord(true);
        systemPromptArea.setFont(ModernUi.font(13));
        systemPromptArea.setBackground(Color.WHITE);
        systemPromptArea.setForeground(ModernUi.COLOR_TEXT);
        systemPromptArea.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        JScrollPane promptScroll = new JScrollPane(systemPromptArea);
        promptScroll.setPreferredSize(new Dimension(600, 64));
        promptScroll.setBorder(BorderFactory.createLineBorder(ModernUi.COLOR_BORDER));
        add(promptScroll, BorderLayout.CENTER);

        JPanel optionsRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 2));
        optionsRow.setOpaque(false);

        JLabel approvalLabel = new JLabel("工具审批:");
        approvalLabel.setFont(ModernUi.font(12));
        approvalLabel.setForeground(ModernUi.COLOR_TEXT);
        optionsRow.add(approvalLabel);

        approvalModeBox = new JComboBox<>(ApprovalMode.values());
        approvalModeBox.setFont(ModernUi.font(12));
        approvalModeBox.setSelectedItem(ApprovalMode.DEFAULT);
        optionsRow.add(approvalModeBox);

        structureResultBox = ModernUi.checkBox("结构化输出(DateVo)");
        structureResultBox.setFont(ModernUi.font(12));
        optionsRow.add(structureResultBox);

        echoPayloadBox = ModernUi.checkBox("回显请求载荷(调试)");
        echoPayloadBox.setFont(ModernUi.font(12));
        optionsRow.add(echoPayloadBox);

        add(optionsRow, BorderLayout.SOUTH);
    }

    public String getSystemPrompt() {
        return systemPromptArea.getText();
    }

    public ApprovalMode getApprovalMode() {
        Object selected = approvalModeBox.getSelectedItem();
        return selected instanceof ApprovalMode ? (ApprovalMode) selected : ApprovalMode.DEFAULT;
    }

    public boolean isStructureResultEnabled() {
        return structureResultBox.isSelected();
    }

    public boolean isEchoPayloadEnabled() {
        return echoPayloadBox.isSelected();
    }
}
