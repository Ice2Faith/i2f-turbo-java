package i2f.springboot.ops.ai.tools;

import i2f.ai.std.tools.*;
import i2f.os.OsUtil;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.*;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * @author Ice2Faith
 * @date 2026/12/21 21:11
 * @desc
 */
@Configuration
@Data
@NoArgsConstructor
public class AiToolsAutoConfiguration {
    @Value("${ai.tools.file.root-path:./ai-root}")
    protected String rootPath = "./ai-root";

    @Value("${ai.tools.file.backup-file:true}")
    protected boolean backupFile = true;

    @Value("${ai.tools.file.allow-change-full-access:false}")
    protected boolean allowChangeFullAccess = false;

    @Value("${ai.tools.file.full-access:false}")
    protected boolean fullAccess = false;

    @ConditionalOnExpression("${ai.tools.codec.enable:true}")
    @Bean
    public CodecTools codecTools() {
        return new CodecTools();
    }

    @ConditionalOnExpression("${ai.tools.datetime.enable:true}")
    @Bean
    public DatetimeTools datetimeTools() {
        return new DatetimeTools();
    }

    @ConditionalOnExpression("${ai.tools.jce.enable:true}")
    @Bean
    public JceTools jceTools() {
        return new JceTools();
    }

    @ConditionalOnExpression("${ai.tools.random.enable:true}")
    @Bean
    public RandomTools randomTools() {
        return new RandomTools();
    }

    @ConditionalOnExpression("${ai.tools.file.enable:true}")
    @Bean
    public LocalFileTools localFileTools() {
        LocalFileTools ret = new LocalFileTools();
        ret.setRootPath(rootPath);
        ret.setFullAccess(fullAccess);
        ret.setBackupFile(backupFile);
        ret.setAllowChangeFullAccess(allowChangeFullAccess);
        return ret;
    }

    @ConditionalOnExpression("${ai.tools.command.enable:false}")
    @Bean
    public CommandTools commandTools(@Autowired(required = false) LocalFileTools localFileTools) {
        return new CommandTools(localFileTools);
    }

    public static class NodejsInstalledCondition implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return NodejsTools.getNodejsCommand() != null;
        }
    }

    @ConditionalOnExpression("${ai.tools.nodejs.enable:false}")
    @Conditional(NodejsInstalledCondition.class)
    @Bean
    public NodejsTools nodejsTools(@Autowired(required = false) LocalFileTools localFileTools) {
        return new NodejsTools(localFileTools);
    }

    public static class WindowsFormCondition implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            if (!OsUtil.isWindows()) {
                return false;
            }
            return true;
        }
    }

    @ConditionalOnExpression("${ai.tools.powershell.enable:false}")
    @Conditional(WindowsFormCondition.class)
    @Bean
    public PowershellTools powershellTools(@Autowired(required = false) LocalFileTools localFileTools) {
        return new PowershellTools(localFileTools);
    }

    public static class PythonInstalledCondition implements Condition {

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            return PythonTools.getPythonCommand() != null;
        }
    }

    @ConditionalOnExpression("${ai.tools.python.enable:false}")
    @Conditional(PythonInstalledCondition.class)
    public PythonTools pythonTools(@Autowired(required = false) LocalFileTools localFileTools) {
        return new PythonTools(localFileTools);
    }

    @ConditionalOnExpression("${ai.tools.session-record.enable:true}")
    @Bean
    public SessionRecordTools sessionRecordTools() {
        return new SessionRecordTools();
    }

    @ConditionalOnExpression("${ai.tools.truth.enable:true}")
    @Bean
    public TruthStoreTools truthStoreTools() {
        return new TruthStoreTools();
    }

    @ConditionalOnExpression("${ai.tools.uid.enable:true}")
    @Bean
    public UidTools uidTools() {
        return new UidTools();
    }

}
