package i2f.ai.std.agent.hitl.test.gui;

import i2f.ai.std.agent.hitl.test.HitlTestLog;

import javax.swing.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;

/**
 * HitlAgent GUI 验证入口
 * <p>
 * 启动 Swing 窗口，用于可视化验证 HitlAgent 的多轮对话、事件流、工具审批、总结恢复、
 * 结构化输出与会话持久化等能力。
 * <p>
 * 依赖环境变量：DASHSCOPE_OPENAI_URL、DASHSCOPE_API_KEY（与 TestAgent 一致）。
 *
 * @author Ice2Faith
 * @date 2026/12/15
 * @desc HitlAgent GUI 验证启动入口
 */
public class HitlGuiApp {

    public static void main(String[] args) {
        HitlTestLog.init("gui");
        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Throwable ignored) {
                // 系统外观不可用时使用默认外观
            }
            try {
                HitlGuiFrame frame = new HitlGuiFrame();
                frame.setVisible(true);
            } catch (Throwable e) {
                HitlTestLog.finish();
                int ret = JOptionPane.showConfirmDialog(null,
                        "启动 GUI 失败:\n" + e.getClass().getName() + ": " + e.getMessage()
                                + "\n\n是否仍然保留空窗口？",
                        "HitlAgent GUI 启动失败",
                        JOptionPane.YES_NO_OPTION, JOptionPane.ERROR_MESSAGE);
                if (ret == JOptionPane.YES_OPTION) {
                    JFrame empty = new JFrame("HitlAgent GUI 验证台（启动失败）");
                    empty.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
                    empty.setSize(640, 200);
                    empty.setLocationRelativeTo(null);
                    empty.addWindowListener(new WindowAdapter() {
                        @Override
                        public void windowClosed(WindowEvent e) {
                            System.exit(0);
                        }
                    });
                    empty.setVisible(true);
                } else {
                    System.exit(1);
                }
            }
        });
    }
}
