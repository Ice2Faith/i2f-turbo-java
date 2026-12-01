package i2f.std.consts;

/**
 * @author Ice2Faith
 * @date 2026/12/1 15:42
 * @desc
 */
@FunctionalInterface
public interface StdPropertyResolver {
    String getProperty(String prop);
}
