package i2f.ai.rest.mcp.simple.server;

import i2f.ai.rest.mcp.simple.server.data.HttpSimpleMcpAppItem;

/**
 * @author Ice2Faith
 * @date 2026/12/28 19:26
 * @desc simple MCP 服务端应用凭证解析接口，按 appId 查找应用密钥等凭证信息
 */
public interface HttpSimpleServerAppDetailProvider {
    HttpSimpleMcpAppItem findByAppId(String appId) throws Exception;
}
