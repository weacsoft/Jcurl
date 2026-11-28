package com.jcurl.plugin.model.dto;

import com.jcurl.plugin.model.component.AuthConfig;
import com.jcurl.plugin.model.component.Header;
import com.jcurl.plugin.model.component.QueryParam;
import com.jcurl.plugin.model.component.RequestBody;

import java.util.ArrayList;
import java.util.List;

/**
 * 请求执行配置 — 经变量解析、集合继承合并后的最终请求配置,供 HttpEngineService 执行。
 * <p>
 * 与 {@link com.jcurl.model.RequestNode} 的区别:
 * RequestNode 是集合树中的持久化节点;RequestConfig 是执行时的瞬时配置,已合并集合级配置、已解析变量。
 */
public class RequestConfig {

    private String method = "GET";
    private String url = "";
    private List<QueryParam> params = new ArrayList<>();
    private List<Header> headers = new ArrayList<>();
    private RequestBody body = new RequestBody("none");
    private AuthConfig auth = AuthConfig.none();
    /** 是否自动附带 Cookie (从当前集合存储中匹配域名/路径), 默认 true */
    private boolean includeCookies = true;
    /**
     * 是否自动跟随重定向 (301/302/303/307/308), 默认 false — 与 curl 默认行为一致,
     * 需显式 -L/--location 才跟随。
     */
    private boolean followRedirects = false;
    /** 跳过 TLS 证书验证 (curl -k/--insecure), 默认 false */
    private boolean insecure = false;
    /** 连接超时毫秒数; null 表示使用引擎默认值 */
    private Integer connectTimeoutMs;
    /** 读取超时毫秒数; null 表示使用引擎默认值 */
    private Integer readTimeoutMs;
    /** 整体请求超时毫秒数(含连接与读取); null 表示不限制 */
    private Integer callTimeoutMs;
    /**
     * 自定义 DNS 解析 (curl --resolve), 格式 host:port:address,
     * 如 "example.com:443:127.0.0.1" 或 "localhost:0:[::1]" (IPv6 须用方括号, 端口 0 表示不限定);
     * 匹配按主机名进行, 端口仅用于校验; null 表示不启用
     */
    private String resolve;

    public RequestConfig() {}

    public RequestConfig(String method, String url) {
        this.method = method;
        this.url = url;
    }

    public String getMethod() { return method; }
    public void setMethod(String method) { this.method = method; }
    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public List<QueryParam> getParams() {
        if (params == null) params = new ArrayList<>();
        return params;
    }
    public void setParams(List<QueryParam> params) { this.params = params; }
    public List<Header> getHeaders() {
        if (headers == null) headers = new ArrayList<>();
        return headers;
    }
    public void setHeaders(List<Header> headers) { this.headers = headers; }
    public RequestBody getBody() {
        if (body == null) body = new RequestBody("none");
        return body;
    }
    public void setBody(RequestBody body) { this.body = body; }
    public AuthConfig getAuth() {
        if (auth == null) auth = AuthConfig.none();
        return auth;
    }
    public void setAuth(AuthConfig auth) { this.auth = auth; }

    public boolean isIncludeCookies() { return includeCookies; }
    public void setIncludeCookies(boolean includeCookies) { this.includeCookies = includeCookies; }

    public boolean isFollowRedirects() { return followRedirects; }
    public void setFollowRedirects(boolean followRedirects) { this.followRedirects = followRedirects; }

    public boolean isInsecure() { return insecure; }
    public void setInsecure(boolean insecure) { this.insecure = insecure; }

    public Integer getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(Integer connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }

    public Integer getReadTimeoutMs() { return readTimeoutMs; }
    public void setReadTimeoutMs(Integer readTimeoutMs) { this.readTimeoutMs = readTimeoutMs; }

    public Integer getCallTimeoutMs() { return callTimeoutMs; }
    public void setCallTimeoutMs(Integer callTimeoutMs) { this.callTimeoutMs = callTimeoutMs; }

    public String getResolve() { return resolve; }
    public void setResolve(String resolve) { this.resolve = resolve; }
}
