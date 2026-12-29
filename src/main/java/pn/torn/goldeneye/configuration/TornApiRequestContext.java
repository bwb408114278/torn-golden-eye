package pn.torn.goldeneye.configuration;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.ResponseEntity;
import pn.torn.goldeneye.repository.model.setting.TornApiKeyDO;
import pn.torn.goldeneye.utils.JsonUtils;

/**
 * Torn API 请求上下文
 *
 * @param uri      请求路径
 * @param apiKey   请求使用的API Key，调用方未指定时为null
 * @param response HTTP响应，尚未获得响应时为null
 * @author Bai
 * @version 1.10.0
 * @since 2026.03.09
 */
record TornApiRequestContext(String uri,
                             TornApiKeyDO apiKey,
                             ResponseEntity<String> response) {
    boolean hasError() {
        return errorNode() != null;
    }

    Integer getErrorCode() {
        JsonNode node = errorNode();
        if (node == null) {
            return null;
        }
        JsonNode codeNode = node.get("code");
        return codeNode != null && !codeNode.isNull() ? codeNode.asInt() : null;
    }

    Integer statusCode() {
        return response == null ? null : response.getStatusCode().value();
    }

    String body() {
        return response == null ? null : response.getBody();
    }

    Long keyId() {
        return apiKey == null ? null : apiKey.getId();
    }

    /**
     * 解析JSON error节点；响应体为空或不是合法JSON（如网关HTML错误页）时返回null，不抛解析异常。
     *
     * @return error节点，无错误时返回null
     */
    private JsonNode errorNode() {
        String body = body();
        if (body == null || body.isBlank()) {
            return null;
        }
        JsonNode node = JsonUtils.getNode(body, "error");
        return node == null || node.isNull() ? null : node;
    }
}
