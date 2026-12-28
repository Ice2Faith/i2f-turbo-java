package i2f.ai.rest.mcp.simple.server;

import i2f.ai.rest.mcp.simple.server.data.HttpSimpleMcpAppItem;

/**
 * @author Ice2Faith
 * @date 2026/12/28 19:26
 * @desc
 */
public interface HttpSimpleServerAppDetailProvider {
    HttpSimpleMcpAppItem findByAppId(String appId) throws Exception;
}
