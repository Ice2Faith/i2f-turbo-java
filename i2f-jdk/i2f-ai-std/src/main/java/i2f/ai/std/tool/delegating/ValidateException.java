package i2f.ai.std.tool.delegating;

/**
 * @author Ice2Faith
 * @date 2026/12/31 14:54
 * @desc
 */
public class ValidateException extends RuntimeException {
    public ValidateException() {
    }

    public ValidateException(String message) {
        super(message);
    }

    public ValidateException(String message, Throwable cause) {
        super(message, cause);
    }

    public ValidateException(Throwable cause) {
        super(cause);
    }
}
