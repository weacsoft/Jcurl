package com.jcurl.util;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcurl.model.AuthConfig;
import com.jcurl.model.CollectionFile;
import com.jcurl.model.CollectionItem;
import com.jcurl.model.FolderNode;
import com.jcurl.model.KeyValue;
import com.jcurl.model.RequestNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Postman Collection v2.1 导入器。
 * 将 Postman 导出的 JSON 文件转换为 CollectionFile。
 */
public class PostmanImporter {

    /**
     * 导入 Postman Collection v2.1 JSON。
     * @param jsonText Postman 导出的 JSON 文本
     * @param objectMapper Jackson ObjectMapper
     * @return 导入的 CollectionFile
     */
    public static CollectionFile importCollection(String jsonText, ObjectMapper objectMapper) throws Exception {
        JsonNode root = objectMapper.readTree(jsonText);
        JsonNode info = root.path("info");

        CollectionFile collection = new CollectionFile();
        collection.setName(info.path("name").asText("导入的集合"));
        collection.setDescription(info.path("description").asText(null));

        JsonNode itemArray = root.path("item");
        if (itemArray.isArray()) {
            for (JsonNode item : itemArray) {
                collection.getItems().add(parseItem(item));
            }
        }
        return collection;
    }

    private static CollectionItem parseItem(JsonNode node) {
        boolean hasRequest = node.has("request");
        if (hasRequest) {
            return parseRequest(node);
        } else {
            return parseFolder(node);
        }
    }

    private static FolderNode parseFolder(JsonNode node) {
        FolderNode folder = new FolderNode(node.path("name").asText("文件夹"));
        JsonNode items = node.path("item");
        if (items.isArray()) {
            for (JsonNode item : items) {
                folder.addItem(parseItem(item));
            }
        }
        return folder;
    }

    /**
     * Postman 的 description 既可能是字符串, 也可能是对象
     * {content, format:"text|markdown|html", type, lang} (v2.1)。
     * 这里统一取出其 content 文本。
     */
    private static String parseDescription(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return "";
        }
        if (node.isTextual()) {
            return node.asText();
        }
        if (node.isObject()) {
            return node.path("content").asText("");
        }
        return "";
    }

    private static RequestNode parseRequest(JsonNode node) {
        RequestNode request = new RequestNode(node.path("name").asText("请求"));
        JsonNode reqNode = node.path("request");

        // method
        request.setMethod(reqNode.path("method").asText("GET"));

        // url
        JsonNode urlNode = reqNode.path("url");
        if (urlNode.isTextual()) {
            request.setUrl(urlNode.asText());
        } else if (urlNode.isObject()) {
            request.setUrl(urlNode.path("raw").asText(null));
            // 解析 query params
            JsonNode queryArray = urlNode.path("query");
            if (queryArray.isArray()) {
                List<KeyValue> params = new ArrayList<>();
                for (JsonNode q : queryArray) {
                    params.add(new KeyValue(
                        q.path("key").asText(""),
                        q.path("value").asText(""),
                        parseDescription(q.path("description")),
                        !q.path("disabled").asBoolean(false)
                    ));
                }
                request.setParams(params);
            }
        }
        // request 级 description (字符串或 {content,format,type,lang} 对象)
        if (node.hasNonNull("description")) {
            request.setDescription(parseDescription(node.get("description")));
        }

        // headers
        JsonNode headerArray = reqNode.path("header");
        if (headerArray.isArray()) {
            List<KeyValue> headers = new ArrayList<>();
            for (JsonNode h : headerArray) {
                headers.add(new KeyValue(
                    h.path("key").asText(""),
                    h.path("value").asText(""),
                    h.path("description").asText(""),
                    !h.path("disabled").asBoolean(false)
                ));
            }
            request.setHeaders(headers);
        }

        // body
        JsonNode bodyNode = reqNode.path("body");
        if (!bodyNode.isMissingNode() && bodyNode.path("mode").asText(null) != null) {
            String mode = bodyNode.path("mode").asText();
            if ("raw".equals(mode)) {
                request.setBodyType("raw");
                request.setBodyContent(bodyNode.path("raw").asText(""));
                JsonNode options = bodyNode.path("options");
                if (options.has("raw")) {
                    String lang = options.path("raw").path("language").asText("text");
                    switch (lang) {
                        case "json": request.setRawContentType("application/json"); break;
                        case "xml": request.setRawContentType("application/xml"); break;
                        case "html": request.setRawContentType("text/html"); break;
                        default: request.setRawContentType("text/plain");
                    }
                }
            } else if ("urlencoded".equals(mode)) {
                request.setBodyType("urlencoded");
                List<KeyValue> kvs = new ArrayList<>();
                JsonNode dataArray = bodyNode.path("urlencoded");
                if (dataArray.isArray()) {
                    for (JsonNode d : dataArray) {
                        kvs.add(new KeyValue(
                            d.path("key").asText(""),
                            d.path("value").asText(""),
                            parseDescription(d.path("description")),
                            !d.path("disabled").asBoolean(false)
                        ));
                    }
                }
                try {
                    request.setBodyContent(new ObjectMapper().writeValueAsString(kvs));
                } catch (Exception e) {
                    request.setBodyContent("[]");
                }
            } else if ("formdata".equals(mode)) {
                request.setBodyType("form-data");
                // bodyContent 为 JSON 数组, 每项携带 type 字段 (text/file),
                // 与引擎 buildMultipartBody 的契约一致:
                // type=file 时 value 填 Postman 的 src (文件路径), 引擎按路径读取文件
                List<Map<String, String>> parts = new ArrayList<>();
                JsonNode dataArray = bodyNode.path("formdata");
                if (dataArray.isArray()) {
                    for (JsonNode d : dataArray) {
                        String type = d.path("type").asText("text");
                        String value;
                        if ("file".equalsIgnoreCase(type)) {
                            // Postman v2.1 文件项: src 为文件路径 (可能带 srccontent 内嵌内容)
                            value = d.path("src").asText("");
                            type = "file";
                        } else {
                            value = d.path("value").asText("");
                        }
                        Map<String, String> part = new LinkedHashMap<>();
                        part.put("key", d.path("key").asText(""));
                        part.put("value", value);
                        part.put("type", type);
                        part.put("enabled", String.valueOf(!d.path("disabled").asBoolean(false)));
                        String desc = parseDescription(d.path("description"));
                        if (!desc.isEmpty()) {
                            part.put("description", desc);
                        }
                        parts.add(part);
                    }
                }
                try {
                    request.setBodyContent(new ObjectMapper().writeValueAsString(parts));
                } catch (Exception e) {
                    request.setBodyContent("[]");
                }
            }
        }

        // auth
        JsonNode authNode = reqNode.path("auth");
        if (!authNode.isMissingNode()) {
            String authType = authNode.path("type").asText(null);
            if (authType != null) {
                AuthConfig auth = new AuthConfig();
                auth.setType(authType);
                JsonNode typeNode = authNode.path(authType);
                if (typeNode.isArray()) {
                    for (JsonNode pair : typeNode) {
                        String key = pair.path("key").asText();
                        String value = pair.path("value").asText();
                        if ("username".equals(key)) auth.setBasicUsername(value);
                        else if ("password".equals(key)) auth.setBasicPassword(value);
                        else if ("token".equals(key)) auth.setBearerToken(value);
                        else if ("key".equals(key)) auth.setApiKeyName(value);
                        else if ("value".equals(key)) auth.setApiKeyValue(value);
                        // Postman v2.1 的 apikey 用 {key:"in", value:"header|query|cookie"}
                        // 指定存放位置; 不识别会丢失该信息 (一直落回默认 header)
                        else if ("in".equals(key)) auth.setApiKeyIn(value);
                    }
                }
                request.setAuth(auth);
            }
        }

        return request;
    }
}
