package i2f.springboot.ops.ai.async;

import i2f.springboot.ops.ai.data.AiMeta;

/**
 * @author Ice2Faith
 * @date 2026/9/1 14:26
 * @desc
 */
public interface AsyncTaskResolver {
    boolean support(AsyncTaskItem item, AiMeta meta) throws Exception;

    AsyncTaskItem resolve(AsyncTaskItem item, AiMeta meta) throws Exception;
}
