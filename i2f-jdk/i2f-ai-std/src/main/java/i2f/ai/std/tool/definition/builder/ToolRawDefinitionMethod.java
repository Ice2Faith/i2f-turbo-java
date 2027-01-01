package i2f.ai.std.tool.definition.builder;

import i2f.ai.std.tool.schema.method.JsonSchemaMethod;
import i2f.ai.std.tool.schema.method.JsonSchemaParameter;
import i2f.invokable.method.IMethod;
import i2f.typeof.token.TypeToken;

import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.List;

/**
 * @author Ice2Faith
 * @date 2027/1/1 16:12
 * @desc
 */
public class ToolRawDefinitionMethod implements IMethod {
    private JsonSchemaMethod method;
    private ToolCallCallback callback;

    public ToolRawDefinitionMethod(JsonSchemaMethod method, ToolCallCallback callback) {
        this.method = method;
        this.callback = callback;
    }

    @Override
    public Object invoke(Object ivkObj, Object... args) throws Throwable {
        return callback.call(args);
    }

    @Override
    public String getName() {
        return method.getName();
    }

    @Override
    public Class<?> getDeclaringClass() {
        return ToolRawDefinitionMethod.class;
    }

    @Override
    public int getModifiers() {
        return Modifier.PUBLIC | Modifier.STATIC;
    }

    @Override
    public Class<?> getReturnType() {
        return Object.class;
    }

    @Override
    public Class<?>[] getParameterTypes() {
        List<JsonSchemaParameter> parameters = method.getParameters();
        Class<?>[] ret = new Class[parameters.size()];
        for (int i = 0; i < parameters.size(); i++) {
            JsonSchemaParameter parameter = parameters.get(i);
            Type type = parameter.getType();
            ret[i] = TypeToken.rawType(type);
        }
        return ret;
    }
}
