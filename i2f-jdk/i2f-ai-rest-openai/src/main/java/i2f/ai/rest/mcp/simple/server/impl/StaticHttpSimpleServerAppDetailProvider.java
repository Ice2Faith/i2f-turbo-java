package i2f.ai.rest.mcp.simple.server.impl;

import i2f.ai.rest.mcp.simple.server.HttpSimpleServerAppDetailProvider;
import i2f.ai.rest.mcp.simple.server.data.HttpSimpleMcpAppItem;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.concurrent.CopyOnWriteArrayList;

/**
 * @author Ice2Faith
 * @date 2026/12/28 19:34
 * @desc simple MCP 默认应用凭证解析实现，基于内存 appList 遍历匹配 appId
 */
@Data
@NoArgsConstructor
public class StaticHttpSimpleServerAppDetailProvider implements HttpSimpleServerAppDetailProvider {
    protected CopyOnWriteArrayList<HttpSimpleMcpAppItem> appList = new CopyOnWriteArrayList<>();

    @Override
    public HttpSimpleMcpAppItem findByAppId(String appId) throws Exception {
        for (HttpSimpleMcpAppItem item : appList) {
            if (appId.equals(item.getAppId())) {
                return item;
            }
        }
        return null;
    }
}
