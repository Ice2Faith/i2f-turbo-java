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
    // 当提供给模型进行推理时，应该在推理之前，转换为模型支持的URL形式
    // 例如http连接，或者转换为 base64 的 data-url
    protected String url;

    public AiFile copy() {
        AiFile copy = new AiFile();
        copy.setFileName(fileName);
        copy.setSizeInBytes(sizeInBytes);
        copy.setContentType(contentType);
        copy.setUrl(url);
        return copy;
    }
}
