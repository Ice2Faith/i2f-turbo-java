package i2f.ai.std.agent.hitl.test;

import i2f.ai.std.agent.hitl.event.HitlAgentEvent;
import i2f.std.consts.StdConst;

import java.io.*;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * 测试工程标准输出日志：同时输出到控制台与 {@link StdConst#RUNTIME_TMP_DIR} 下按日分片的日志文件
 * <p>
 * 日志路径：{@code runtime/tmp/hitl-test/hitl-test-yyyy-MM-dd.log}（同一天多次运行追加写入，UTF-8）
 */
public class HitlTestLog {
    public static final String LOG_SUB_DIR = "hitl-test";
    public static final String LOG_FILE_PREFIX = "hitl-test-";
    /**
     * 敏感字段脱敏规则：避免事件载荷中的工具配置（如模型配置）将密钥写入标准输出/日志文件
     */
    protected static final String SECRET_PATTERN = "(?i)(api[_-]?key|secret|password|access[_-]?token|[\"']?token[\"']?)([\\s\"']*[=:][\\s\"']*)[^,)\"'\\s}]+";
    protected static final String SECRET_REPLACEMENT = "$1$2***";

    /**
     * 初始化标准输出/错误输出双写
     *
     * @param mode 本次运行模式（写入运行分隔头，便于区分多次运行）
     * @return 当前按日分片的日志文件
     */
    public static File init(String mode) {
        String day = new SimpleDateFormat("yyyy-MM-dd").format(new Date());
        File dir = new File(StdConst.RUNTIME_TMP_DIR, LOG_SUB_DIR);
        File logFile = new File(dir, LOG_FILE_PREFIX + day + ".log");
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                System.err.println("create log dir failed: " + dir.getAbsolutePath());
                return logFile;
            }
            OutputStream fileOut = new FileOutputStream(logFile, true);
            PrintStream teeOut = new PrintStream(new TeeOutputStream(System.out, fileOut), true, "UTF-8");
            PrintStream teeErr = new PrintStream(new TeeOutputStream(System.err, fileOut), true, "UTF-8");
            System.setOut(teeOut);
            System.setErr(teeErr);

            String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date());
            System.out.println("========== HitlTest run start [" + now + "] mode=" + mode + " ==========");
            System.out.println("logFile=" + logFile.getAbsolutePath());
            return logFile;
        } catch (IOException e) {
            System.err.println("init hitl test log failed: " + e.getMessage());
            return logFile;
        }
    }

    /**
     * 输出事件系统事件到标准输出（同步双写到按日日志文件），完整保留事件载荷不截断
     * <p>
     * 格式：{@code [event#seq][HH:mm:ss.SSS] type => data}
     */
    public static void event(HitlAgentEvent event) {
        if (event == null) {
            return;
        }
        String time = new SimpleDateFormat("HH:mm:ss.SSS").format(new Date(event.getTimestamp()));
        String head = "[event#" + event.getSeq() + "][" + time + "] " + event.getType();
        Object data = event.getData();
        if (data == null) {
            System.out.println(head);
        } else {
            System.out.println(head + " => " + sanitize(String.valueOf(data)));
        }
        System.out.flush();
    }

    /**
     * 对输出内容中的密钥类敏感字段做脱敏
     */
    public static String sanitize(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        return text.replaceAll(SECRET_PATTERN, SECRET_REPLACEMENT);
    }

    /**
     * 写入本次运行结束分隔标记
     */
    public static void finish() {
        String now = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date());
        System.out.println("========== HitlTest run end [" + now + "] ==========");
        System.out.flush();
    }

    /**
     * 双写输出流：控制台原样输出，文件输出流同步追加（以文件流为锁，避免 stdout/stderr 交叉写入乱序）
     */
    protected static class TeeOutputStream extends OutputStream {
        protected final OutputStream first;
        protected final OutputStream second;

        public TeeOutputStream(OutputStream first, OutputStream second) {
            this.first = first;
            this.second = second;
        }

        @Override
        public void write(int b) throws IOException {
            first.write(b);
            synchronized (second) {
                second.write(b);
            }
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            first.write(b, off, len);
            synchronized (second) {
                second.write(b, off, len);
            }
        }

        @Override
        public void flush() throws IOException {
            first.flush();
            synchronized (second) {
                second.flush();
            }
        }

        @Override
        public void close() throws IOException {
            synchronized (second) {
                second.close();
            }
        }
    }
}
