package i2f.ai.std.tool;

import i2f.invokable.method.IMethod;
import i2f.invokable.method.impl.jdk.JdkMethod;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.lang.reflect.Method;

/**
 * @author Ice2Faith
 * @date 2026/3/19 11:25
 * @desc
 */
@Data
@NoArgsConstructor
public class ToolRawDefinition extends ToolBaseDefinition {
    protected transient IMethod bindMethod;
    protected transient Class<?> bindClass;
    protected transient Object bindTarget;

    public Method tryExtraNativeMethod() {
        if (bindMethod == null) {
            return null;
        }
        if (bindMethod instanceof JdkMethod) {
            JdkMethod jdkMethod = (JdkMethod) bindMethod;
            return jdkMethod.getMethod();
        }
        return null;
    }
}