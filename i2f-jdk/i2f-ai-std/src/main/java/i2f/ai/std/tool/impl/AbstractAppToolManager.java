package i2f.ai.std.tool.impl;

import i2f.ai.std.tags.AiTags;
import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.ToolRawDefinition;
import i2f.ai.std.tool.ToolRawHelper;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.proxy.std.IProxyInvocationHandler;
import i2f.serialize.std.str.json.IJsonSerializer;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * @author Ice2Faith
 * @date 2026/7/5 16:13
 * @desc
 */
public abstract class AbstractAppToolManager implements ToolManager {

    public abstract IJsonSerializer getJsonSerializer();

    public abstract IProxyInvocationHandler getInvocationHandler();

    @Override
    public boolean support(ToolBaseCallRequest request) {
        List<ToolDefinition> tools = listTools();
        String name = request.getName();
        for (ToolDefinition tool : tools) {
            ToolRawDefinition def = ToolRawHelper.extractRawDefinition(tool);
            if (def == null) {
                continue;
            }
            if (tool.getName().equals(name)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public Object callTool(ToolBaseCallRequest request) throws Throwable {
        List<ToolDefinition> tools = listTools();
        String name = request.getName();
        for (ToolDefinition tool : tools) {
            ToolRawDefinition def = ToolRawHelper.extractRawDefinition(tool);
            if (def.getName().equals(name)) {
                Set<String> tags = tool.getTags();
                int tryCount = 1;
                double sleepTs = 300;
                if (tags != null && tags.contains(AiTags.RETRYABLE_VALUE)) {
                    tryCount = 3;
                }
                Throwable lex = null;

                while (tryCount > 0) {
                    try {
                        ToolRawDefinition rawTool = def;
                        IJsonSerializer jsonSerializer = getJsonSerializer();
                        IProxyInvocationHandler invocationHandler = getInvocationHandler();
                        Map<String, Object> parameterMap = jsonSerializer.deserializeAsMap(request.getArguments());
                        return ToolRawHelper.invokeTool(rawTool, parameterMap, invocationHandler);
                    } catch (Throwable e) {
                        lex = e;
                    }
                    tryCount--;
                    if (tryCount <= 0) {
                        break;
                    }
                    try {
                        Thread.sleep((long) sleepTs);
                    } catch (Exception e) {
                        // ignore
                    }
                    sleepTs += 1200;
                }
                if (lex != null) {
                    throw lex;
                }
            }
        }
        throw new IllegalStateException("un-support tool call request!");
    }
}
