package i2f.springboot.ops.ai.util;

import i2f.ai.std.tool.ToolCallContextHolder;
import i2f.springboot.ops.ai.data.BaseAiOperateDto;
import i2f.springboot.ops.ai.properties.OpenAiOpsProperties;

/**
 * @author Ice2Faith
 * @date 2026/9/28 20:58
 * @desc
 */
public class OpenAiOptionsUtil {
    public static OpenAiOpsProperties.OpenAiOptions extractRequestAiOptions() {
        OpenAiOpsProperties.OpenAiOptions ret = new OpenAiOpsProperties.OpenAiOptions();
        BaseAiOperateDto dto = ToolCallContextHolder.get("req");
        if (dto != null) {
            ret.setBaseUrl(dto.getMeta().getBaseUrl());
            ret.setApiKey(dto.getMeta().getApiKey());
            ret.setModel(dto.extractModel());
            ret.setEnable(true);
        }
        return ret;
    }

    public static OpenAiOpsProperties.OpenAiOptions getOrDefaultEndpoint(OpenAiOpsProperties.OpenAiOptions req, OpenAiOpsProperties properties) {
        if (req != null && req.getBaseUrl() != null) {
            OpenAiOpsProperties.OpenAiOptions ret = new OpenAiOpsProperties.OpenAiOptions();
            ret.setEnable(true);
            ret.setModel(req.getModel());
            ret.setBaseUrl(req.getBaseUrl());
            ret.setApiKey(req.getApiKey());
            return ret;
        }
        if (properties != null && properties.getDefaultEndpoint() != null) {
            OpenAiOpsProperties.OpenAiOptions endpoint = properties.getDefaultEndpoint();
            OpenAiOpsProperties.OpenAiOptions ret = new OpenAiOpsProperties.OpenAiOptions();
            ret.setEnable(endpoint.isEnable());
            ret.setModel(endpoint.getModel());
            ret.setBaseUrl(endpoint.getBaseUrl());
            ret.setApiKey(endpoint.getApiKey());
            return ret;
        }
        return null;
    }

    public static OpenAiOpsProperties.OpenAiOptions getOrDefaultDashScopeEndpoint(OpenAiOpsProperties.OpenAiOptions req, OpenAiOpsProperties properties) {
        if (req != null && req.getBaseUrl() != null) {
            OpenAiOpsProperties.OpenAiOptions ret = new OpenAiOpsProperties.OpenAiOptions();
            ret.setEnable(true);
            ret.setModel(req.getModel());
            ret.setBaseUrl(req.getBaseUrl());
            ret.setApiKey(req.getApiKey());
            return ret;
        }
        if (properties != null && properties.getDashscopeEndpoint() != null) {
            OpenAiOpsProperties.OpenAiOptions endpoint = properties.getDashscopeEndpoint();
            OpenAiOpsProperties.OpenAiOptions ret = new OpenAiOpsProperties.OpenAiOptions();
            ret.setEnable(endpoint.isEnable());
            ret.setModel(endpoint.getModel());
            ret.setBaseUrl(endpoint.getBaseUrl());
            ret.setApiKey(endpoint.getApiKey());
            return ret;
        }
        return null;
    }
}
