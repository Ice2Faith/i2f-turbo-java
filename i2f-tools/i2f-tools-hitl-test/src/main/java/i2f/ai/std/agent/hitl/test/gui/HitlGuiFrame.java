package i2f.ai.std.agent.hitl.test.gui;

import i2f.ai.std.agent.hitl.HitlAgent;
import i2f.ai.std.agent.hitl.HitlAgentContext;
import i2f.ai.std.agent.hitl.HitlAgentSession;
import i2f.ai.std.agent.hitl.HitlMessage;
import i2f.ai.std.agent.hitl.HitlRequest;
import i2f.ai.std.agent.hitl.event.HitlAgentEvent;
import i2f.ai.std.agent.hitl.event.HitlAgentEventType;
import i2f.ai.std.agent.hitl.store.DefaultHitlAgentSessionStore;
import i2f.ai.std.agent.hitl.test.DateVo;
import i2f.ai.std.agent.hitl.test.HitlTestLog;
import i2f.ai.std.agent.hitl.tool.HitlToolCallApproval;
import i2f.ai.std.agent.hitl.tool.impl.FullAccessHitlToolCallApprovalStrategy;
import i2f.ai.std.model.message.AiMessage;
import i2f.ai.std.model.message.impl.AssistantMessage;
import i2f.ai.std.model.message.tool.ToolCallRequest;
import i2f.form.dialog.common.ModernUi;

import javax.swing.*;
import java.awt.*;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * HitlAgent GUI 验证主窗口
 * <p>
 * 功能覆盖：
 * <ul>
 *     <li>新建会话（系统提示词 / 审批策略 / 结构化输出 / 请求载荷回显配置）</li>
 *     <li>多轮对话与运行中插话（append 待投递队列）</li>
 *     <li>实时事件流回显（HitlAgentEvent）</li>
 *     <li>工具调用人工审批（逐项批准/拒绝并回填原因）</li>
 *     <li>上下文总结暂停（summary_done）后的手动恢复（resume）</li>
 *     <li>结构化结果展示、会话持久化保存与加载、诊断信息查看</li>
 * </ul>
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc HitlAgent Swing 验证主窗口
 */
public class HitlGuiFrame extends JFrame {

    private static final long serialVersionUID = 1L;

    protected final HitlAgent agent;
    /**
     * 会话持久化统一使用默认文件系统实现（runtime/persist/agent-sessions/{sessionId}/data.json）
     */
    protected final DefaultHitlAgentSessionStore sessionStore = new DefaultHitlAgentSessionStore();
    protected final ExecutorService worker = Executors.newCachedThreadPool(r -> {
        Thread thread = new Thread(r, "hitl-gui-worker");
        thread.setDaemon(true);
        return thread;
    });

    protected HitlAgentSession session;
    protected Consumer<HitlAgentEvent> sessionEventConsumer;
    /**
     * 正在提交审批的目标会话：提交期间抑制审批面板被事件刷新重新弹出
     */
    protected HitlAgentSession approvalSubmittingSession;

    // 组件
    protected final SessionConfigPanel configPanel = new SessionConfigPanel();
    protected final ChatTranscriptPanel transcriptPanel = new ChatTranscriptPanel();
    protected final EventStreamPanel eventPanel = new EventStreamPanel();
    protected final ApprovalPanel approvalPanel = new ApprovalPanel();
    protected JTextArea inputArea;
    protected JTextArea structureResultArea;
    protected JTextArea diagnosticsArea;
    protected JButton newSessionButton;
    protected JButton saveSessionButton;
    protected JButton loadSessionButton;
    protected JButton sendButton;
    protected JButton resumeButton;
    protected JPanel pausedBar;
    protected JLabel sessionIdLabel;
    protected JLabel runStatusLabel;
    protected JLabel countsLabel;
    protected JLabel pendingLabel;
    protected JLabel progressLabel;

    public HitlGuiFrame() {
        super("HitlAgent GUI 验证台");
        this.agent = GuiHitlAgentFactory.createAgent();
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(1100, 720));
        setSize(1380, 880);
        setLocationRelativeTo(null);
        setIconImage(ModernUi.appIcon());
        initComponents();
        bindActions();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                confirmExit();
            }
        });
        refreshUiFromSession(true);
    }

    protected void initComponents() {
        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        root.add(buildNorthPanel(), BorderLayout.NORTH);

        JSplitPane splitPane = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, buildLeftPanel(), buildRightPanel());
        splitPane.setResizeWeight(0.62);
        splitPane.setDividerLocation(840);
        splitPane.setContinuousLayout(true);
        splitPane.setBorder(null);
        root.add(splitPane, BorderLayout.CENTER);
        setContentPane(root);
    }

    protected JPanel buildNorthPanel() {
        JPanel north = new JPanel();
        north.setLayout(new BoxLayout(north, BoxLayout.Y_AXIS));
        north.add(buildToolbar());
        north.add(buildStatusBar());
        return north;
    }

    protected JPanel buildToolbar() {
        JPanel toolbar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        toolbar.setOpaque(false);
        newSessionButton = createButton("新建会话");
        saveSessionButton = createButton("保存会话");
        loadSessionButton = createButton("加载会话");
        toolbar.add(newSessionButton);
        toolbar.add(saveSessionButton);
        toolbar.add(loadSessionButton);

        JLabel hint = new JLabel("新建会话后输入消息即可验证；运行中再次发送会作为插话入队，触发审批时下方会出现审批面板。");
        hint.setFont(ModernUi.font(12));
        hint.setForeground(ModernUi.COLOR_TEXT_SECONDARY);
        toolbar.add(Box.createHorizontalStrut(12));
        toolbar.add(hint);
        return toolbar;
    }

    protected JPanel buildStatusBar() {
        JPanel statusBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 14, 3));
        statusBar.setBackground(new Color(0xF5, 0xF7, 0xFA));
        statusBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(ModernUi.COLOR_BORDER),
                BorderFactory.createEmptyBorder(2, 6, 2, 6)
        ));
        sessionIdLabel = createStatusLabel("会话: 未创建");
        runStatusLabel = createStatusLabel("状态: -");
        countsLabel = createStatusLabel("推理: 0  工具: 0  消息: 0  归档: 0");
        pendingLabel = createStatusLabel("待投递: 0");
        progressLabel = createStatusLabel("进度: -");
        statusBar.add(sessionIdLabel);
        statusBar.add(runStatusLabel);
        statusBar.add(countsLabel);
        statusBar.add(pendingLabel);
        statusBar.add(progressLabel);
        return statusBar;
    }

    protected JLabel createStatusLabel(String text) {
        JLabel label = new JLabel(text);
        label.setFont(ModernUi.font(12));
        label.setForeground(ModernUi.COLOR_TEXT);
        return label;
    }

    protected JButton createButton(String text) {
        JButton button = new JButton(text);
        button.setFont(ModernUi.font(13));
        button.setFocusPainted(false);
        button.setCursor(new Cursor(Cursor.HAND_CURSOR));
        return button;
    }

    protected JPanel buildLeftPanel() {
        JPanel left = new JPanel(new BorderLayout(0, 6));
        left.add(configPanel, BorderLayout.NORTH);
        left.add(transcriptPanel, BorderLayout.CENTER);

        JPanel bottomStack = new JPanel();
        bottomStack.setLayout(new BoxLayout(bottomStack, BoxLayout.Y_AXIS));
        bottomStack.add(approvalPanel);
        bottomStack.add(buildPausedBar());
        bottomStack.add(buildInputPanel());
        left.add(bottomStack, BorderLayout.SOUTH);
        return left;
    }

    protected JPanel buildPausedBar() {
        pausedBar = new JPanel(new BorderLayout(8, 0));
        pausedBar.setBackground(new Color(0xFF, 0xF8, 0xE1));
        pausedBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 1, 0, new Color(0xE6, 0xC2, 0x4A)),
                BorderFactory.createEmptyBorder(6, 8, 6, 8)
        ));
        pausedBar.setAlignmentX(Component.LEFT_ALIGNMENT);
        pausedBar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));

        JLabel label = new JLabel("上下文总结已完成（summary_done），点击“继续运行”恢复驱动。");
        label.setFont(ModernUi.font(12).deriveFont(Font.BOLD));
        label.setForeground(GuiRenderUtil.COLOR_WARN);
        pausedBar.add(label, BorderLayout.WEST);
        resumeButton = createButton("继续运行 (resume)");
        resumeButton.setEnabled(false);
        pausedBar.add(resumeButton, BorderLayout.EAST);
        pausedBar.setVisible(false);
        return pausedBar;
    }

    protected JPanel buildInputPanel() {
        JPanel panel = new JPanel(new BorderLayout(0, 4));
        panel.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.setBorder(BorderFactory.createTitledBorder("消息输入"));

        inputArea = new JTextArea(3, 40);
        inputArea.setLineWrap(true);
        inputArea.setWrapStyleWord(true);
        inputArea.setFont(ModernUi.font(14));
        inputArea.setBackground(Color.WHITE);
        inputArea.setForeground(ModernUi.COLOR_TEXT);
        inputArea.setBorder(BorderFactory.createEmptyBorder(4, 6, 4, 6));
        JScrollPane inputScroll = new JScrollPane(inputArea);
        inputScroll.setBorder(BorderFactory.createLineBorder(ModernUi.COLOR_BORDER));
        panel.add(inputScroll, BorderLayout.CENTER);

        JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 2));
        JLabel quickLabel = new JLabel("快捷指令:");
        quickLabel.setFont(ModernUi.font(12));
        quickLabel.setForeground(ModernUi.COLOR_TEXT);
        actions.add(quickLabel);

        JComboBox<String> quickBox = new JComboBox<>(new String[]{
                "现在几点了？请调用工具获取当前时间，然后用一句话告诉我。",
                "现在几点了？",
                "回复：收到",
                "用一句话介绍你自己。"
        });
        quickBox.setFont(ModernUi.font(12));
        quickBox.setPreferredSize(new Dimension(330, 26));
        actions.add(quickBox);

        JButton fillButton = createButton("填入");
        fillButton.setFont(ModernUi.font(12));
        fillButton.addActionListener(e -> {
            Object selected = quickBox.getSelectedItem();
            if (selected != null) {
                inputArea.setText(String.valueOf(selected));
                inputArea.requestFocusInWindow();
            }
        });
        actions.add(fillButton);

        JLabel shortcutHint = new JLabel("Ctrl+Enter 发送");
        shortcutHint.setFont(ModernUi.font(11));
        shortcutHint.setForeground(ModernUi.COLOR_TEXT_SECONDARY);
        actions.add(shortcutHint);

        sendButton = createButton("发送");
        actions.add(sendButton);
        panel.add(actions, BorderLayout.SOUTH);

        inputArea.getInputMap().put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, InputEvent.CTRL_DOWN_MASK), "sendMessage");
        inputArea.getActionMap().put("sendMessage", new AbstractAction() {
            @Override
            public void actionPerformed(java.awt.event.ActionEvent e) {
                sendInputMessage();
            }
        });
        return panel;
    }

    protected JTabbedPane buildRightPanel() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(ModernUi.font(13));
        tabs.addTab("事件流", eventPanel);

        structureResultArea = createReadOnlyArea();
        JScrollPane structureScroll = new JScrollPane(structureResultArea);
        structureScroll.setBorder(BorderFactory.createLineBorder(ModernUi.COLOR_BORDER));
        tabs.addTab("结构化结果", structureScroll);

        diagnosticsArea = createReadOnlyArea();
        JScrollPane diagnosticsScroll = new JScrollPane(diagnosticsArea);
        diagnosticsScroll.setBorder(BorderFactory.createLineBorder(ModernUi.COLOR_BORDER));
        tabs.addTab("会话状态", diagnosticsScroll);
        return tabs;
    }

    protected JTextArea createReadOnlyArea() {
        JTextArea area = new JTextArea();
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(false);
        area.setFont(ModernUi.font(12));
        area.setForeground(ModernUi.COLOR_TEXT);
        area.setBackground(new Color(0xFB, 0xFC, 0xFE));
        area.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));
        return area;
    }

    protected void bindActions() {
        newSessionButton.addActionListener(e -> createNewSession());
        saveSessionButton.addActionListener(e -> saveCurrentSession());
        loadSessionButton.addActionListener(e -> loadSessionById());
        sendButton.addActionListener(e -> sendInputMessage());
        resumeButton.addActionListener(e -> resumeCurrentSession());
        approvalPanel.setSubmitListener(rejections -> submitApproval(rejections));
    }

    // ///////////////////////////////////////////////
    // 会话生命周期

    protected void createNewSession() {
        if (!confirmDetachRunningSession("新建会话")) {
            return;
        }
        try {
            HitlAgentContext ctx = buildContextFromConfig();
            HitlRequest request = new HitlRequest();
            String systemPrompt = configPanel.getSystemPrompt();
            if (systemPrompt != null && !systemPrompt.trim().isEmpty()) {
                request.system(systemPrompt);
            }
            HitlAgentSession created = agent.createSession(request, ctx);
            attachSession(created);
            logLocalEvent("gui_session_new", "新建会话 sessionId=" + created.getSessionId()
                    + ", approvalMode=" + configPanel.getApprovalMode()
                    + ", structureResult=" + configPanel.isStructureResultEnabled()
                    + ", echoPayload=" + configPanel.isEchoPayloadEnabled());
            refreshUiFromSession(true);
        } catch (Throwable e) {
            showGuiError("新建会话失败", e);
        }
    }

    protected HitlAgentContext buildContextFromConfig() {
        HitlAgentContext ctx = new HitlAgentContext();
        applyApprovalMode(ctx, configPanel.getApprovalMode());
        if (configPanel.isEchoPayloadEnabled()) {
            ctx.setEnableEchoRequestPayload(true);
        }
        if (configPanel.isStructureResultEnabled()) {
            ctx.setEnableStructureResult(true);
            ctx.setStructureResultType(DateVo.class);
        }
        return ctx;
    }

    protected void applyApprovalMode(HitlAgentContext ctx, SessionConfigPanel.ApprovalMode mode) {
        if (ctx == null || mode == null) {
            return;
        }
        if (mode == SessionConfigPanel.ApprovalMode.FULL_ACCESS) {
            ctx.setToolCallApprovalStrategy(new FullAccessHitlToolCallApprovalStrategy());
            return;
        }
        if (mode == SessionConfigPanel.ApprovalMode.ALWAYS_ASK) {
            ctx.setToolCallApprovalStrategy((call, def, context) -> true);
            return;
        }
        // 默认策略由 HitlAgent 内部处理（AnyTagAllow AUTO）
        ctx.setToolCallApprovalStrategy(null);
    }

    protected void attachSession(HitlAgentSession target) {
        detachCurrentSessionEvents();
        this.session = target;
        this.approvalSubmittingSession = null;
        Consumer<HitlAgentEvent> consumer = event -> onAgentEvent(target, event);
        this.sessionEventConsumer = consumer;
        target.onEvent(consumer);
    }

    protected void detachCurrentSessionEvents() {
        if (this.session != null && this.sessionEventConsumer != null) {
            this.session.offEvent(this.sessionEventConsumer);
        }
        this.sessionEventConsumer = null;
    }

    protected boolean confirmDetachRunningSession(String actionLabel) {
        if (session == null || !session.isRunning()) {
            return true;
        }
        int ret = JOptionPane.showConfirmDialog(this,
                "当前会话仍在运行中，确定要" + actionLabel + "吗？\n旧会话的后台运行可能继续，但其事件不再显示在本界面。",
                "确认" + actionLabel, JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
        return ret == JOptionPane.YES_OPTION;
    }

    // ///////////////////////////////////////////////
    // 会话操作

    protected void sendInputMessage() {
        final HitlAgentSession target = session;
        if (target == null) {
            JOptionPane.showMessageDialog(this, "请先点击“新建会话”。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String status = target.getRunStatus();
        if (HitlAgentSession.RunStatus.approval.equals(status)) {
            JOptionPane.showMessageDialog(this, "当前正在等待工具审批，请先在下方审批面板完成决策。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (HitlAgentSession.RunStatus.summary_done.equals(status)) {
            JOptionPane.showMessageDialog(this, "当前会话暂停在 summary_done，请先点击“继续运行 (resume)”。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        String text = inputArea.getText();
        if (text == null || text.trim().isEmpty()) {
            JOptionPane.showMessageDialog(this, "请输入要发送的内容。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        inputArea.setText("");
        submitTask("发送消息", target, () -> agent.append(target, new HitlRequest().user(text)));
    }

    protected void resumeCurrentSession() {
        final HitlAgentSession target = session;
        if (target == null) {
            return;
        }
        if (!HitlAgentSession.RunStatus.summary_done.equals(target.getRunStatus())) {
            logLocalEvent("gui_warn", "当前状态不是 summary_done，忽略 resume 操作");
            return;
        }
        resumeButton.setEnabled(false);
        logLocalEvent("gui_resume", "调用 agent.resume 恢复运行");
        submitTask("继续运行", target, () -> agent.resume(target));
    }

    protected void submitApproval(List<HitlToolCallApproval> rejections) {
        final HitlAgentSession target = session;
        if (target == null) {
            approvalPanel.hidePanel();
            return;
        }
        if (!HitlAgentSession.RunStatus.approval.equals(target.getRunStatus())) {
            approvalPanel.hidePanel();
            logLocalEvent("gui_warn", "当前状态不是 approval，忽略审批提交");
            return;
        }
        int rejectedCount = rejections == null ? 0 : rejections.size();
        logLocalEvent("gui_approval_submit", "提交工具审批决策，拒绝数=" + rejectedCount + "（其余放行）");
        approvalSubmittingSession = target;
        approvalPanel.hidePanel();
        List<HitlToolCallApproval> submitList = rejections == null ? Collections.emptyList() : rejections;
        submitTask("提交审批", target, () -> agent.resolveApproval(target, submitList), () -> {
            if (approvalSubmittingSession == target) {
                approvalSubmittingSession = null;
            }
        });
    }

    protected void saveCurrentSession() {
        final HitlAgentSession target = session;
        if (target == null) {
            JOptionPane.showMessageDialog(this, "当前没有可保存的会话。", "提示", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        submitTask("保存会话", target, () -> {
            sessionStore.store(target);
            File dataFile = sessionStore.resolveSessionFile(target.getSessionId());
            SwingUtilities.invokeLater(() -> {
                if (target == session) {
                    logLocalEvent("gui_session_save", "会话已保存: " + dataFile.getAbsolutePath());
                }
                if (!isDisplayable()) {
                    return;
                }
                JOptionPane.showMessageDialog(this, "会话已保存:\n" + dataFile.getAbsolutePath(),
                        "保存成功", JOptionPane.INFORMATION_MESSAGE);
            });
        });
    }

    protected void loadSessionById() {
        if (!confirmDetachRunningSession("加载会话")) {
            return;
        }
        String defaultId = session == null || session.getSessionId() == null ? "" : session.getSessionId();
        Object input = JOptionPane.showInputDialog(this,
                "输入要加载的 sessionId（仅允许字母、数字、下划线、连字符）:",
                "加载会话", JOptionPane.QUESTION_MESSAGE, null, null, defaultId);
        if (input == null) {
            return;
        }
        String sessionId = String.valueOf(input).trim();
        if (sessionId.isEmpty()) {
            JOptionPane.showMessageDialog(this, "sessionId 不能为空。", "提示", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            HitlAgentSession loaded = sessionStore.load(sessionId);
            if (loaded == null) {
                JOptionPane.showMessageDialog(this, "未找到会话数据: " + sessionId, "加载失败", JOptionPane.WARNING_MESSAGE);
                return;
            }
            reinjectLoadedSessionConfig(loaded);
            attachSession(loaded);
            logLocalEvent("gui_session_load", "加载会话 sessionId=" + sessionId
                    + ", runStatus=" + loaded.getRunStatus()
                    + ", 已按当前配置重注入审批策略=" + configPanel.getApprovalMode());
            refreshUiFromSession(true);
        } catch (Throwable e) {
            showGuiError("加载会话失败", e);
        }
    }

    /**
     * JSON 无法还原接口/Class 类型字段，加载后按当前界面配置重新注入
     */
    protected void reinjectLoadedSessionConfig(HitlAgentSession loaded) {
        HitlAgentContext ctx = loaded.getContext();
        if (ctx == null) {
            ctx = new HitlAgentContext();
            loaded.setContext(ctx);
        }
        applyApprovalMode(ctx, configPanel.getApprovalMode());
        if (ctx.isEnableStructureResult() && ctx.getStructureResultType() == null) {
            ctx.setStructureResultType(DateVo.class);
        }
        if (configPanel.isEchoPayloadEnabled()) {
            ctx.setEnableEchoRequestPayload(true);
        }
    }

    // ///////////////////////////////////////////////
    // 后台任务与事件桥接

    protected void submitTask(String actionName, HitlAgentSession target, Runnable task) {
        submitTask(actionName, target, task, null);
    }

    protected void submitTask(String actionName, HitlAgentSession target, Runnable task, Runnable afterCompleteOnEdt) {
        worker.submit(() -> {
            try {
                task.run();
            } catch (Throwable e) {
                String message = e.getClass().getName() + ": " + e.getMessage();
                SwingUtilities.invokeLater(() -> handleTaskError(actionName, target, message));
            } finally {
                SwingUtilities.invokeLater(() -> {
                    if (afterCompleteOnEdt != null) {
                        afterCompleteOnEdt.run();
                    }
                    if (target == session) {
                        refreshUiFromSession(true);
                    }
                });
            }
        });
    }

    protected void handleTaskError(String actionName, HitlAgentSession target, String message) {
        String sanitized = HitlTestLog.sanitize(message);
        logLocalEvent("gui_error", "[" + actionName + "] " + sanitized);
        if (target != session || !isDisplayable()) {
            return;
        }
        JOptionPane.showMessageDialog(this, sanitized, actionName + "失败", JOptionPane.ERROR_MESSAGE);
    }

    protected void onAgentEvent(HitlAgentSession target, HitlAgentEvent event) {
        if (event == null) {
            return;
        }
        // 同时写入标准日志文件（与冒烟测试共用同一事件日志格式，敏感字段脱敏）
        HitlTestLog.event(event);
        String line = GuiRenderUtil.formatEventLine(event);
        SwingUtilities.invokeLater(() -> {
            if (target != session) {
                return;
            }
            eventPanel.appendLine(line);
            handleEventUi(event);
        });
    }

    protected void handleEventUi(HitlAgentEvent event) {
        String type = event.getType();
        if (HitlAgentEventType.ECHO_PROGRESS.equals(type)) {
            Object data = event.getData();
            if (data != null) {
                progressLabel.setText("进度: " + HitlTestLog.sanitize(String.valueOf(data)));
            }
            return;
        }
        if (HitlAgentEventType.ASSISTANT.equals(type)
                || HitlAgentEventType.TOOL.equals(type)
                || HitlAgentEventType.ECHO_TOOL.equals(type)
                || HitlAgentEventType.ECHO_INTERJECT.equals(type)
                || HitlAgentEventType.ACTION_SUMMARY_DONE.equals(type)) {
            refreshUiFromSession(true);
            return;
        }
        if (HitlAgentEventType.ACTION_RUN_STATUS.equals(type)
                || HitlAgentEventType.ACTION_APPROVAL_REQUIRED.equals(type)
                || HitlAgentEventType.ECHO_ERROR.equals(type)) {
            refreshUiFromSession(false);
        }
    }

    // ///////////////////////////////////////////////
    // 界面刷新

    protected void refreshUiFromSession(boolean renderTranscript) {
        HitlAgentSession current = this.session;
        if (current == null) {
            refreshEmptyState(renderTranscript);
            return;
        }
        String status = current.getRunStatus();
        updateStatusLabels(current, status);
        if (renderTranscript) {
            transcriptPanel.renderMessages(current.getMessageList());
        }
        structureResultArea.setText(GuiRenderUtil.formatStructureResult(agent, current));
        diagnosticsArea.setText(GuiRenderUtil.formatDiagnostics(agent, current));

        syncApprovalPanel(current, status);
        boolean summaryDone = HitlAgentSession.RunStatus.summary_done.equals(status);
        if (pausedBar.isVisible() != summaryDone) {
            pausedBar.setVisible(summaryDone);
            revalidate();
        }
        resumeButton.setEnabled(summaryDone);
        updateControlEnableState(current, status);
    }

    protected void refreshEmptyState(boolean renderTranscript) {
        sessionIdLabel.setText("会话: 未创建");
        runStatusLabel.setText("状态: -");
        runStatusLabel.setForeground(ModernUi.COLOR_TEXT_SECONDARY);
        countsLabel.setText("推理: 0  工具: 0  消息: 0  归档: 0");
        pendingLabel.setText("待投递: 0");
        progressLabel.setText("进度: -");
        if (renderTranscript) {
            transcriptPanel.renderMessages(null);
        }
        structureResultArea.setText(GuiRenderUtil.formatStructureResult(agent, null));
        diagnosticsArea.setText(GuiRenderUtil.formatDiagnostics(agent, null));
        if (approvalPanel.isVisible()) {
            approvalPanel.hidePanel();
        }
        if (pausedBar.isVisible()) {
            pausedBar.setVisible(false);
            revalidate();
        }
        resumeButton.setEnabled(false);
        updateControlEnableState(null, null);
    }

    protected void updateStatusLabels(HitlAgentSession current, String status) {
        sessionIdLabel.setText("会话: " + (current.getSessionId() == null ? "-" : current.getSessionId()));
        runStatusLabel.setText("状态: " + (status == null ? "-" : status));
        runStatusLabel.setForeground(GuiRenderUtil.statusColor(status));
        countsLabel.setText("推理: " + current.getCurrentInferCount()
                + "  工具: " + current.getCurrentToolCallCount()
                + "  消息: " + GuiRenderUtil.sizeOf(current.getMessageList())
                + "  归档: " + GuiRenderUtil.sizeOf(current.historyMessages()));
        pendingLabel.setText("待投递: " + GuiRenderUtil.sizeOf(current.pendingMessages()));
        if (!HitlAgentSession.RunStatus.running.equals(status)) {
            progressLabel.setText("进度: -");
        }
    }

    protected void updateControlEnableState(HitlAgentSession current, String status) {
        boolean hasSession = current != null;
        newSessionButton.setEnabled(agent != null);
        saveSessionButton.setEnabled(hasSession);
        loadSessionButton.setEnabled(true);
        boolean approvalPaused = hasSession && HitlAgentSession.RunStatus.approval.equals(status);
        boolean summaryPaused = hasSession && HitlAgentSession.RunStatus.summary_done.equals(status);
        sendButton.setEnabled(hasSession && !approvalPaused && !summaryPaused);
        boolean running = hasSession && HitlAgentSession.RunStatus.running.equals(status);
        sendButton.setText(running ? "插话" : "发送");
    }

    protected void syncApprovalPanel(HitlAgentSession current, String status) {
        if (!HitlAgentSession.RunStatus.approval.equals(status)) {
            if (approvalPanel.isVisible()) {
                approvalPanel.hidePanel();
            }
            return;
        }
        if (approvalSubmittingSession == current) {
            return;
        }
        if (approvalPanel.isVisible()) {
            // 仍处于本轮审批暂停，保留用户当前选择，不重建面板
            return;
        }
        List<ToolCallRequest> calls = extractPendingToolCalls(current);
        List<HitlToolCallApproval> prepared = current.getToolCallApprovalList();
        approvalPanel.showApproval(calls, prepared);
        revalidate();
    }

    protected List<ToolCallRequest> extractPendingToolCalls(HitlAgentSession current) {
        HitlMessage last = current.last();
        if (last == null) {
            return null;
        }
        AiMessage aiMsg = last.toAiMessage();
        if (!(aiMsg instanceof AssistantMessage)) {
            return null;
        }
        return ((AssistantMessage) aiMsg).getToolCallRequestList();
    }

    // ///////////////////////////////////////////////
    // 日志与错误提示

    protected void logLocalEvent(String type, String message) {
        HitlAgentEvent event = new HitlAgentEvent();
        event.setSeq(0);
        event.setTimestamp(System.currentTimeMillis());
        event.setType(type);
        event.setData(message);
        HitlTestLog.event(event);
        eventPanel.appendLine(GuiRenderUtil.formatEventLine(event));
    }

    protected void showGuiError(String title, Throwable e) {
        String message = e.getClass().getName() + ": " + e.getMessage();
        String sanitized = HitlTestLog.sanitize(message);
        logLocalEvent("gui_error", title + ": " + sanitized);
        JOptionPane.showMessageDialog(this, sanitized, title, JOptionPane.ERROR_MESSAGE);
    }

    protected void confirmExit() {
        if (session != null && session.isRunning()) {
            int ret = JOptionPane.showConfirmDialog(this,
                    "当前会话仍在运行，确定退出吗？", "确认退出",
                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (ret != JOptionPane.YES_OPTION) {
                return;
            }
        }
        HitlTestLog.finish();
        worker.shutdownNow();
        dispose();
        System.exit(0);
    }
}
