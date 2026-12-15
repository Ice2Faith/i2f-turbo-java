package i2f.ai.std.model.message.file;

import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * @author Ice2Faith
 * @date 2026/12/15 21:19
 * @desc
 */
@Data
@NoArgsConstructor
public class AiFile {
    protected String fileName;
    protected long sizeInBytes;
    protected String contentType;
    protected String url;
}
