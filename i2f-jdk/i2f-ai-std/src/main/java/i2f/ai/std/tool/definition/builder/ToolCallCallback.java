package i2f.ai.std.tool.definition.builder;

/**
 * @author Ice2Faith
 * @date 2027/1/1 16:12
 * @desc
 */
@FunctionalInterface
public interface ToolCallCallback {
    Object call(Object... args) throws Throwable;
}
