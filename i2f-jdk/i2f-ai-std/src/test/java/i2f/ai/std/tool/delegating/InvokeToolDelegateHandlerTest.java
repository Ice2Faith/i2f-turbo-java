package i2f.ai.std.tool.delegating;

import i2f.ai.std.tool.ToolBaseCallRequest;
import i2f.ai.std.tool.ToolManager;
import i2f.ai.std.tool.definition.ToolDefinition;
import i2f.ai.std.tool.schema.JsonSchema;
import i2f.ai.std.tool.schema.data.FunctionJsonSchema;

import java.util.*;

/**
 * InvokeToolDelegateHandler 单元测试（plain main 风格，无网络依赖）
 * <p>
 * 覆盖：
 * toolName 为空 / 自递归 / 找不到工具一律拒绝；
 * 校验失败抛 ValidateException（不被吞）、执行异常向上抛出（fail-safe）；
 * arguments 兼容 Map / POJO / JSON 字符串三种形态，null 视为空参数；
 * parseAndValidate 返回规范化后的真实调用请求（验证规则单一来源）。
 *
 * @author Ice2Faith
 * @date 2026/12/31
 * @desc invoke_tool 委托调用处理类单元测试
 */
public class InvokeToolDelegateHandlerTest {

    private static int passed = 0;

    public static void main(String[] args) throws Throwable {
        testToolNameEmpty();
        testSelfRecursionRejected();
        testNotFoundTool();
        testArgumentsMap();
        testArgumentsNull();
        testArgumentsJsonString();
        testArgumentsJsonStringNonObject();
        testArgumentsJsonStringInvalid();
        testArgumentsPojo();
        testSchemaValidateFail();
        testExecExceptionNotSwallowed();
        testParseAndValidateNormalized();
        System.out.println("all passed: " + passed);
    }

    /**
     * 测试工具定义（参数 schema 可定制）
     */
    public static class FakeTool implements ToolDefinition {
        private final String name;
        private final Map<String, Object> parameters;

        FakeTool(String name, Map<String, Object> parameters) {
            this.name = name;
            this.parameters = parameters;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getDescription() {
            return "fake tool " + name;
        }

        @Override
        public FunctionJsonSchema getJsonSchema() {
            FunctionJsonSchema schema = new FunctionJsonSchema();
            schema.setName(name);
            schema.setDescription(getDescription());
            schema.setStrict(true);
            schema.setParameters(parameters);
            return schema;
        }

        @Override
        public Set<String> getTags() {
            return Collections.emptySet();
        }
    }

    /**
     * 测试工具管理器（记录调用，可注入执行失败）
     */
    public static class FakeToolManager implements ToolManager {
        private final List<ToolDefinition> tools = new ArrayList<>();
        final List<ToolBaseCallRequest> calls = new ArrayList<>();
        private Throwable failWith;

        FakeToolManager(ToolDefinition... tools) {
            Collections.addAll(this.tools, tools);
        }

        @Override
        public List<ToolDefinition> listTools() {
            return tools;
        }

        @Override
        public boolean support(ToolBaseCallRequest request) {
            return true;
        }

        @Override
        public Object callTool(ToolBaseCallRequest request) throws Throwable {
            calls.add(request);
            if (failWith != null) {
                throw failWith;
            }
            return "tool-result:" + request.getName();
        }
    }

    /**
     * 测试 POJO 参数载体
     */
    public static class DemoPojo {
        public String name;
        public Integer age;

        public DemoPojo() {
        }

        public DemoPojo(String name, Integer age) {
            this.name = name;
            this.age = age;
        }
    }

    private interface ThrowingCallable {
        void call() throws Throwable;
    }

    private static Map<String, Object> schema(String type) {
        Map<String, Object> ret = new LinkedHashMap<>();
        ret.put(JsonSchema.SchemaField.TYPE, type);
        return ret;
    }

    private static Map<String, Object> objSchema(Map<String, Object> properties, String... required) {
        Map<String, Object> ret = schema(JsonSchema.SchemaType.OBJECT);
        if (properties != null) {
            ret.put(JsonSchema.SchemaField.PROPERTIES, properties);
        }
        if (required != null && required.length > 0) {
            ret.put(JsonSchema.SchemaField.REQUIRED, Arrays.asList(required));
        }
        return ret;
    }

    private static ToolDefinition tool(String name, Map<String, Object> parameters) {
        return new FakeTool(name, parameters);
    }

    private static void pass() {
        passed++;
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError("ASSERT FAIL: " + message);
        }
    }

    private static void eq(Object expected, Object actual, String message) {
        if (expected == null) {
            if (actual != null) {
                throw new AssertionError("ASSERT FAIL: " + message + ", expected=<null>, actual=" + actual);
            }
            return;
        }
        if (!expected.equals(actual)) {
            throw new AssertionError("ASSERT FAIL: " + message + ", expected=" + expected + ", actual=" + actual);
        }
    }

    private static void same(Object expected, Object actual, String message) {
        if (expected != actual) {
            throw new AssertionError("ASSERT FAIL: " + message + ", expected same instance");
        }
    }

    private static ValidateException expectValidate(ThrowingCallable callable, String messageContains) {
        try {
            callable.call();
        } catch (ValidateException e) {
            if (messageContains != null && !e.getMessage().contains(messageContains)) {
                throw new AssertionError("ASSERT FAIL: exception message not contains [" + messageContains + "], actual: " + e.getMessage());
            }
            return e;
        } catch (Throwable e) {
            throw new AssertionError("ASSERT FAIL: expect ValidateException containing [" + messageContains + "], but caught " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        throw new AssertionError("ASSERT FAIL: expect ValidateException containing [" + messageContains + "]");
    }

    private static void testToolNameEmpty() {
        FakeToolManager manager = new FakeToolManager(tool("echo", null));
        expectValidate(() -> InvokeToolDelegateHandler.parseAndValidate(manager, null, "", null),
                "`invoke_tool` require parameter `toolName`");
        expectValidate(() -> InvokeToolDelegateHandler.parseAndValidate(manager, null, null, null),
                "`invoke_tool` require parameter `toolName`");
        pass();
    }

    private static void testSelfRecursionRejected() {
        FakeToolManager manager = new FakeToolManager(tool("echo", null));
        expectValidate(() -> InvokeToolDelegateHandler.parseAndValidate(manager, null, "invoke_tool", Collections.emptyMap()),
                "not allow delegate invoke `invoke_tool` itself");
        pass();
    }

    private static void testNotFoundTool() {
        FakeToolManager manager = new FakeToolManager(tool("echo", null));
        expectValidate(() -> InvokeToolDelegateHandler.parseAndValidate(manager, null, "no-such-tool", Collections.emptyMap()),
                "not found tool `no-such-tool`");
        pass();
    }

    private static void testArgumentsMap() throws Throwable {
        Map<String, Object> params = objSchema(null, "name");
        FakeToolManager manager = new FakeToolManager(tool("echo", params));
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("name", "Tom");
        Object ret = new InvokeToolDelegateHandler(manager).invoke("echo", args);
        eq("tool-result:echo", ret, "invoke result");
        eq(1, manager.calls.size(), "manager called once");
        ToolBaseCallRequest request = manager.calls.get(0);
        eq("echo", request.getName(), "request name");
        check(request.getArguments() != null && request.getArguments().contains("\"name\":\"Tom\""),
                "request arguments serialized");
        pass();
    }

    private static void testArgumentsNull() throws Throwable {
        FakeToolManager manager = new FakeToolManager(tool("echo", null));
        Object ret = new InvokeToolDelegateHandler(manager).invoke("echo", null);
        eq("tool-result:echo", ret, "null arguments ok");
        eq("{}", manager.calls.get(0).getArguments(), "null arguments serialized as empty object");
        pass();
    }

    private static void testArgumentsJsonString() throws Throwable {
        Map<String, Object> params = objSchema(null, "name");
        FakeToolManager manager = new FakeToolManager(tool("echo", params));
        Object ret = new InvokeToolDelegateHandler(manager).invoke("echo", "{\"name\":\"Tom\"}");
        eq("tool-result:echo", ret, "json string arguments ok");
        check(manager.calls.get(0).getArguments().contains("\"name\":\"Tom\""),
                "json string arguments parsed and re-serialized");
        pass();
    }

    private static void testArgumentsJsonStringNonObject() {
        FakeToolManager manager = new FakeToolManager(tool("echo", null));
        expectValidate(() -> new InvokeToolDelegateHandler(manager).invoke("echo", "[1,2,3]"),
                "require `arguments` be a JSON object");
        eq(0, manager.calls.size(), "manager not called on non-object json");
        pass();
    }

    private static void testArgumentsJsonStringInvalid() {
        FakeToolManager manager = new FakeToolManager(tool("echo", null));
        expectValidate(() -> new InvokeToolDelegateHandler(manager).invoke("echo", "{not-json"),
                "parse `arguments` json error");
        eq(0, manager.calls.size(), "manager not called on invalid json");
        pass();
    }

    private static void testArgumentsPojo() throws Throwable {
        Map<String, Object> params = objSchema(null, "name");
        FakeToolManager manager = new FakeToolManager(tool("echo", params));
        Object ret = new InvokeToolDelegateHandler(manager).invoke("echo", new DemoPojo("Tom", 18));
        eq("tool-result:echo", ret, "pojo arguments ok");
        pass();
    }

    private static void testSchemaValidateFail() {
        Map<String, Object> params = objSchema(null, "name");
        FakeToolManager manager = new FakeToolManager(tool("echo", params));
        // required name 缺失 → ValidateException 不被吞掉
        expectValidate(() -> new InvokeToolDelegateHandler(manager).invoke("echo", Collections.emptyMap()),
                "require field `name`, but is missing");
        eq(0, manager.calls.size(), "manager not called on validate fail");
        pass();
    }

    private static void testExecExceptionNotSwallowed() throws Throwable {
        FakeToolManager manager = new FakeToolManager(tool("echo", null));
        final RuntimeException boom = new RuntimeException("boom");
        manager.failWith = boom;
        InvokeToolDelegateHandler handler = new InvokeToolDelegateHandler(manager);
        try {
            handler.invoke("echo", null);
        } catch (RuntimeException e) {
            same(boom, e, "exec exception not swallowed");
            pass();
            return;
        }
        throw new AssertionError("ASSERT FAIL: expect exec exception propagated");
    }

    private static void testParseAndValidateNormalized() {
        Map<String, Object> params = objSchema(null, "name");
        FakeToolManager manager = new FakeToolManager(tool("echo", params));
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("name", "Tom");
        ToolBaseCallRequest request = InvokeToolDelegateHandler.parseAndValidate(manager, null, "echo", args);
        eq("echo", request.getName(), "normalized name");
        check(request.getId() != null && request.getId().startsWith("ivk_"), "generated id");
        check(request.getArguments() != null && request.getArguments().contains("\"name\":\"Tom\""),
                "normalized arguments json");
        eq(0, manager.calls.size(), "parseAndValidate not call manager");
        pass();
    }
}
