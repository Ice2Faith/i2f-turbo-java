package i2f.ai.std.agent.hitl.test.gui;

import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.form.dialog.common.ModernUi;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具调用人工审批面板：展示待审批的工具调用，逐项选择批准/拒绝并回填拒绝原因
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc 工具调用审批交互面板
 */
public class ApprovalPanel extends JPanel {

    /**
     * 审批提交回调：仅包含被拒绝的工具调用审批项
     */
    public interface SubmitListener {
        void onSubmit(List<HitlToolCallApproval> rejections);
    }

    private final JLabel titleLabel;
    private final JPanel rowsPanel;
    private final JButton approveAllButton;
    private final JButton rejectAllButton;
    private final JButton submitButton;
    private final List<ApprovalRow> rows = new ArrayList<>();
    private SubmitListener submitListener;

    public ApprovalPanel() {
        setLayout(new BorderLayout(0, 4));
        setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createTitledBorder("工具调用审批"),
                BorderFactory.createEmptyBorder(2, 6, 4, 6)
        ));
        setPreferredSize(new Dimension(760, 220));

        JPanel header = new JPanel(new BorderLayout(8, 0));
        header.setOpaque(false);
        titleLabel = new JLabel("等待人工审批");
        titleLabel.setFont(ModernUi.font(13).deriveFont(Font.BOLD));
        titleLabel.setForeground(GuiRenderUtil.COLOR_WARN);
        header.add(titleLabel, BorderLayout.WEST);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        buttons.setOpaque(false);
        approveAllButton = createButton("全部批准");
        rejectAllButton = createButton("全部拒绝");
        submitButton = createButton("提交审批");
        approveAllButton.addActionListener(e -> selectAllDecision(0));
        rejectAllButton.addActionListener(e -> selectAllDecision(1));
        submitButton.addActionListener(e -> collectAndSubmit());
        buttons.add(approveAllButton);
        buttons.add(rejectAllButton);
        buttons.add(submitButton);
        header.add(buttons, BorderLayout.EAST);
        add(header, BorderLayout.NORTH);

        rowsPanel = new JPanel();
        rowsPanel.setLayout(new BoxLayout(rowsPanel, BoxLayout.Y_AXIS));
        rowsPanel.setBackground(Color.WHITE);
        JScrollPane scrollPane = new JScrollPane(rowsPanel);
        scrollPane.setBorder(BorderFactory.createLineBorder(ModernUi.COLOR_BORDER));
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        add(scrollPane, BorderLayout.CENTER);

        setVisible(false);
    }

    protected JButton createButton(String text) {
        JButton button = new JButton(text);
        button.setFont(ModernUi.font(12));
        button.setFocusPainted(false);
        button.setCursor(new Cursor(Cursor.HAND_CURSOR));
        return button;
    }

    public void setSubmitListener(SubmitListener submitListener) {
        this.submitListener = submitListener;
    }

    /**
     * 展示一轮待审批工具调用
     *
     * @param toolCalls         模型本轮请求的工具调用列表
     * @param preparedApprovals 审批预置表（reject=false 表示无需审批自动通过）
     */
    public void showApproval(List<ToolCallRequest> toolCalls, List<HitlToolCallApproval> preparedApprovals) {
        rows.clear();
        rowsPanel.removeAll();
        Map<String, HitlToolCallApproval> preparedMap = new HashMap<>();
        if (preparedApprovals != null) {
            for (HitlToolCallApproval item : preparedApprovals) {
                if (item != null && item.getId() != null) {
                    preparedMap.put(item.getId(), item);
                }
            }
        }
        int needDecisionCount = 0;
        if (toolCalls != null) {
            for (ToolCallRequest call : toolCalls) {
                if (call == null) {
                    continue;
                }
                HitlToolCallApproval prepared = call.getId() == null ? null : preparedMap.get(call.getId());
                boolean autoPassed = prepared != null && !prepared.isReject();
                ApprovalRow row = new ApprovalRow(call, autoPassed);
                rows.add(row);
                rowsPanel.add(row.panel);
                rowsPanel.add(Box.createVerticalStrut(6));
                if (!autoPassed) {
                    needDecisionCount++;
                }
            }
        }
        if (rows.isEmpty()) {
            JLabel emptyLabel = new JLabel("没有待审批的工具调用");
            emptyLabel.setFont(ModernUi.font(12));
            emptyLabel.setForeground(ModernUi.COLOR_TEXT_SECONDARY);
            emptyLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            rowsPanel.add(emptyLabel);
        }
        titleLabel.setText("等待人工审批（共 " + rows.size() + " 项，需决策 " + needDecisionCount + " 项）");
        setSubmitting(false);
        setVisible(true);
        revalidate();
        repaint();
    }

    /**
     * 隐藏并清理审批面板
     */
    public void hidePanel() {
        rows.clear();
        rowsPanel.removeAll();
        setVisible(false);
        revalidate();
        repaint();
    }

    /**
     * 设置提交中状态：提交期间禁用操作按钮与行内控件，避免重复提交
     */
    public void setSubmitting(boolean submitting) {
        approveAllButton.setEnabled(!submitting);
        rejectAllButton.setEnabled(!submitting);
        submitButton.setEnabled(!submitting);
        for (ApprovalRow row : rows) {
            row.setEnabled(!submitting);
        }
    }

    protected void selectAllDecision(int index) {
        for (ApprovalRow row : rows) {
            if (!row.autoPassed && row.decisionBox != null) {
                row.decisionBox.setSelectedIndex(index);
            }
        }
    }

    protected void collectAndSubmit() {
        List<HitlToolCallApproval> rejections = new ArrayList<>();
        for (ApprovalRow row : rows) {
            if (row.autoPassed || !row.isRejectSelected()) {
                continue;
            }
            HitlToolCallApproval approval = new HitlToolCallApproval();
            approval.setId(row.call.getId());
            approval.setReject(true);
            String reason = row.reasonField == null ? null : row.reasonField.getText();
            if (reason != null && !reason.trim().isEmpty()) {
                approval.setRejectReason(reason.trim());
            }
            rejections.add(approval);
        }
        setSubmitting(true);
        if (submitListener != null) {
            submitListener.onSubmit(rejections);
        }
    }

    /**
     * 单个工具调用的审批行
     */
    protected static class ApprovalRow {
        protected final ToolCallRequest call;
        protected final boolean autoPassed;
        protected final JPanel panel;
        protected JComboBox<String> decisionBox;
        protected JTextField reasonField;

        public ApprovalRow(ToolCallRequest call, boolean autoPassed) {
            this.call = call;
            this.autoPassed = autoPassed;
            this.panel = new JPanel(new BorderLayout(6, 4));
            this.panel.setBackground(Color.WHITE);
            this.panel.setAlignmentX(Component.LEFT_ALIGNMENT);
            this.panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 150));
            this.panel.setBorder(BorderFactory.createCompoundBorder(
                    new ModernUi.RoundedBorder(ModernUi.COLOR_BORDER, 8),
                    BorderFactory.createEmptyBorder(4, 6, 4, 6)
            ));
            buildContent();
        }

        protected void buildContent() {
            JPanel head = new JPanel(new BorderLayout(8, 0));
            head.setOpaque(false);
            JLabel nameLabel = new JLabel("工具: " + (call.getName() == null ? "(null)" : call.getName())
                    + "    id: " + (call.getId() == null ? "(null)" : call.getId()));
            nameLabel.setFont(ModernUi.font(13).deriveFont(Font.BOLD));
            nameLabel.setForeground(ModernUi.COLOR_TEXT);
            head.add(nameLabel, BorderLayout.WEST);

            JLabel stateLabel = new JLabel(autoPassed ? "自动通过（无需审批）" : "需要人工审批");
            stateLabel.setFont(ModernUi.font(12).deriveFont(Font.BOLD));
            stateLabel.setForeground(autoPassed ? GuiRenderUtil.COLOR_ASSISTANT : GuiRenderUtil.COLOR_WARN);
            head.add(stateLabel, BorderLayout.EAST);
            panel.add(head, BorderLayout.NORTH);

            JTextArea argsArea = new JTextArea("参数: " + (call.getArguments() == null ? "" : call.getArguments()));
            argsArea.setEditable(false);
            argsArea.setLineWrap(true);
            argsArea.setWrapStyleWord(false);
            argsArea.setFont(ModernUi.font(12));
            argsArea.setForeground(ModernUi.COLOR_TEXT);
            argsArea.setBackground(ModernUi.COLOR_FIELD_BG);
            argsArea.setBorder(BorderFactory.createEmptyBorder(3, 5, 3, 5));
            JScrollPane argsScroll = new JScrollPane(argsArea);
            argsScroll.setPreferredSize(new Dimension(600, 50));
            argsScroll.setBorder(BorderFactory.createLineBorder(ModernUi.COLOR_BORDER));
            panel.add(argsScroll, BorderLayout.CENTER);

            if (!autoPassed) {
                JPanel ops = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
                ops.setOpaque(false);
                JLabel decisionLabel = new JLabel("决策:");
                decisionLabel.setFont(ModernUi.font(12));
                decisionLabel.setForeground(ModernUi.COLOR_TEXT);
                ops.add(decisionLabel);

                decisionBox = new JComboBox<>(new String[]{"批准", "拒绝"});
                decisionBox.setFont(ModernUi.font(12));
                decisionBox.setSelectedIndex(0);
                ops.add(decisionBox);

                JLabel reasonLabel = new JLabel("拒绝原因（拒绝时可选）:");
                reasonLabel.setFont(ModernUi.font(12));
                reasonLabel.setForeground(ModernUi.COLOR_TEXT);
                ops.add(reasonLabel);

                reasonField = new JTextField(20);
                reasonField.setFont(ModernUi.font(12));
                reasonField.setToolTipText("选择拒绝时填写，可选");
                ops.add(reasonField);
                panel.add(ops, BorderLayout.SOUTH);
            }
        }

        public boolean isRejectSelected() {
            return decisionBox != null && decisionBox.getSelectedIndex() == 1;
        }

        public void setEnabled(boolean enabled) {
            if (decisionBox != null) {
                decisionBox.setEnabled(enabled);
            }
            if (reasonField != null) {
                reasonField.setEnabled(enabled);
            }
        }
    }
}
