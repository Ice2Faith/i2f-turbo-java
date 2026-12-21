package i2f.ai.std.agent.hitl.internal;

import i2f.ai.std.agent.hitl.*;
import i2f.ai.std.model.message.impl.UserMessage;
import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.schema.JsonSchema;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;
import i2f.ai.std.tool.schema.method.JsonSchemaMethod;
import i2f.ai.std.tool.schema.method.JsonSchemaParameter;
import i2f.invokable.method.IMethod;
import i2f.typeof.token.TypeToken;

import java.lang.reflect.Modifier;
import java.lang.reflect.Type;
import java.util.*;
import java.util.function.Consumer;

/**
 * 结构化输出结果工具支撑组件
 * <p>
 * 负责结构化输出引导消息注入与临时结果存储工具定义构造。
 *
 * @author Ice2Faith
 * @date 2026/12/20
 * @desc 结构化输出辅助
 */
public class HitlStructureResultSupport {
    public static final String DEFAULT_RESULT_TOOL_NAME = "result_store";
    public static final String DEFAULT_RESULT_TOOL_DESCRIPTION = "store result";
    public static final String RESULT_TOOL_DESCRIPTION_NOTE = "\n Note: Save the result even if retrieval fails.";

    protected HitlStructureResultSupport() {
    }

    /**
     * 检查是否需要结构化输出：若已启用且尚未得到结果，注入结果存储指令与临时工具
     *
     * @return true 表示已注入指令，需要继续循环让模型调用结果工具
     */
    public static boolean handleStructureResult(HitlAgent agent, HitlAgentSession session) {
        if (agent == null || session == null) {
            return false;
        }
        HitlAgentContext ctx = session.getContext();
        if (ctx == null || !ctx.isEnableStructureResult()) {
            return false;
        }
        if (session.getStructureResult() != null) {
            return false;
        }
        Type resultType = ctx.getStructureResultType();
        if (resultType == null) {
            return false;
        }
        ToolRawDefinition resultTool = session.getStructureResultTool();
        if (resultTool != null) {
            // 判断类型是否正确，不正确则需要重建工具
            IMethod bindMethod = resultTool.getBindMethod();
            Class<?>[] parameterTypes = bindMethod == null ? null : bindMethod.getParameterTypes();
            Class<Object> rawReturnType = TypeToken.rawType(resultType);
            if (parameterTypes == null || parameterTypes.length < 1 || !rawReturnType.equals(parameterTypes[0])) {
                resultTool = null;
            }
        }
        if (resultTool == null) {
            resultTool = makeStructureResultTool(null, null, resultType, args -> {
                HitlStructureResult res = new HitlStructureResult();
                res.setData(args[0]);
                res.setSuccess(args[1] == null ? false : (Boolean) args[1]);
                res.setMessage((String) args[2]);
                session.setStructureResult(res);
            });
        }
        session.setStructureResultTool(resultTool);

        String content = "please call tool `" + resultTool.getName() + "` to store final result.";
        HitlMessage hitlMsg = agent.fromAiMessage(session, new UserMessage(content));
        session.getMessageList().add(hitlMsg);
        return true;
    }

    /**
     * 构造结构化结果存储用的临时工具定义
     *
     * @param _name          工具名前缀，为空时使用 {@code result_store}
     * @param _description   工具描述，为空时使用 {@code store result}
     * @param resultType     结果数据类型，用作 {@code data} 参数的 JSON Schema 类型
     * @param resultConsumer 调用回调，入参依次为工具参数 {@code data / success / message}
     * @return 工具原始定义（名称为 {@code 前缀_uuid}，标签包含 {@link AiTags#AUTO_VALUE}）
     */
    public static ToolRawDefinition makeStructureResultTool(String _name, String _description, Type resultType, Consumer<Object[]> resultConsumer) {
        if (resultType == null) {
            throw new IllegalArgumentException("resultType must not be null!");
        }
        if (resultConsumer == null) {
            throw new IllegalArgumentException("resultConsumer must not be null!");
        }
        String name = ((_name == null || _name.isEmpty()) ? DEFAULT_RESULT_TOOL_NAME : _name)
                + "_" + UUID.randomUUID().toString().replace("-", "").toLowerCase();
        String description = (_description == null || _description.isEmpty())
                ? DEFAULT_RESULT_TOOL_DESCRIPTION : _description;
        JsonSchemaMethod method = new JsonSchemaMethod().toMutator()
                .apply(e -> {
                    e.setName(name);
                    e.setDescription(description + RESULT_TOOL_DESCRIPTION_NOTE);
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("data");
                                t.setDescription("result object if success is true");
                                t.setRequired(false);
                                t.setType(resultType);
                            })
                            .done());
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("success");
                                t.setDescription("got result state");
                                t.setRequired(true);
                                t.setType(Boolean.class);
                            })
                            .done());
                    e.addParameter(new JsonSchemaParameter().toMutator()
                            .apply(t -> {
                                t.setName("message");
                                t.setDescription("got result error message if when success is false");
                                t.setRequired(false);
                                t.setType(String.class);
                            })
                            .done());
                }).done();
        List<String> parameterNames = new ArrayList<>();
        FunctionJsonSchema schema = JsonSchema.getFunctionJsonSchema(null, method, parameterNames);

        ToolRawDefinition def = new ToolRawDefinition();
        def.setJsonSchema(schema);
        def.setName(schema.getName());
        def.setDescription(schema.getDescription());
        def.setParameterNames(parameterNames);
        def.setTags(new HashSet<>(Collections.singletonList(AiTags.AUTO_VALUE)));

        IMethod bindMethod = new IMethod() {

            @Override
            public Object invoke(Object ivkObj, Object... args) throws Throwable {
                resultConsumer.accept(args);
                return "result has stored.";
            }

            @Override
            public String getName() {
                return method.getName();
            }

            @Override
            public Class<?> getDeclaringClass() {
                return IMethod.class;
            }

            @Override
            public int getModifiers() {
                return Modifier.PUBLIC | Modifier.STATIC;
            }

            @Override
            public Class<?> getReturnType() {
                return String.class;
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
        };

        def.setBindTarget(null);
        def.setBindClass(bindMethod.getDeclaringClass());
        def.setBindMethod(bindMethod);

        return def;
    }
}
