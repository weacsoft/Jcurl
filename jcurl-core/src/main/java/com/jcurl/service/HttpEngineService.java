package com.jcurl.service;

import com.jcurl.http.TimingEventListener;
import com.jcurl.plugin.model.component.AuthConfig;
import com.jcurl.plugin.model.component.FormItem;
import com.jcurl.plugin.model.component.Header;
import com.jcurl.plugin.model.component.QueryParam;
import com.jcurl.plugin.model.dto.RequestConfig;
import com.jcurl.plugin.model.dto.ResponseData;
import com.jcurl.plugin.model.dto.TimingMetrics;
import com.jcurl.plugin.net.ResolveDns;
import com.jcurl.plugin.PluginService;
import com.jcurl.plugin.extension.RequestExecutorExtension;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Dns;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.FormBody;

import java.net.InetAddress;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.security.KeyManagementException;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

/**
 * HTTP 请求引擎 — 封装 OkHttp,负责请求构建、发送、响应解析、性能指标采集。
 * <p>
 * 核心能力:
 * <ul>
 *   <li>7 种标准方法:GET/POST/PUT/DELETE/PATCH/HEAD/OPTIONS</li>
 *   <li>5 种 Body 类型:none/form-data/x-www-form-urlencoded/raw/binary</li>
 *   <li>4 种认证:none/basic/bearer/apikey</li>
 *   <li>默认执行 TLS 证书验证;insecure 配置开启后信任所有证书(对应 curl -k)</li>
 *   <li>按请求配置覆盖连接/读取/整体超时与 --resolve 自定义 DNS</li>
 *   <li>EventListener 采集 DNS/TCP/TLS/TTFB/Total 耗时</li>
 *   <li>请求取消(通过 executionId 管理 Call 引用)</li>
 * </ul>
 */
public class HttpEngineService {

    private static final Logger log = LoggerFactory.getLogger(HttpEngineService.class);

    private OkHttpClient client;

    /** 进行中的请求 Call 映射,key=executionId,供取消使用 */
    private final Map<String, Call> activeCalls = new ConcurrentHashMap<>();

    /** 插件服务(由 AppContext 构造器注入;插件服务 → 本类 为单向依赖,无需 @Lazy) */
    private final PluginService pluginService;

    /** 默认请求头提供者 (自动头合并) */
    private final DefaultHeaderProvider defaultHeaderProvider;

    /** Cookie 管理服务 (按集合隔离的自动 Cookie) */
    private final CookieService cookieService;

    public HttpEngineService(PluginService pluginService,
                             DefaultHeaderProvider defaultHeaderProvider,
                             CookieService cookieService) {
        this.pluginService = pluginService;
        this.defaultHeaderProvider = defaultHeaderProvider;
        this.cookieService = cookieService;
    }

    /** 由 AppContext 在装配完成后显式调用(原 @PostConstruct)。 */
    public void init() {
        client = buildHttpClient(null, false);
    }

    /**
     * 同步执行请求。
     * <p>
     * 执行流程:
     * <ol>
     *   <li>调用插件请求拦截器({@link PluginService#beforeRequest})</li>
     *   <li>检查是否有自定义请求执行器插件,有则使用,否则使用 OkHttp</li>
     *   <li>调用插件响应拦截器({@link PluginService#afterResponse})</li>
     * </ol>
     *
     * @param config      请求配置(已解析变量、已合并集合继承)
     * @param executionId 执行 ID(用于取消请求,传 null 则不可取消)
     * @return 响应数据
     */
    public ResponseData execute(RequestConfig config, String executionId) {
        // 插件:请求拦截器
        if (pluginService != null) {
            config = pluginService.beforeRequest(config);
        }

        // 插件:检查自定义执行器
        if (pluginService != null) {
            RequestExecutorExtension customExecutor = pluginService.findRequestExecutor(config);
            if (customExecutor != null) {
                ResponseData response = customExecutor.execute(config, pluginService.getPluginContext());
                // 自动存储 Cookie(按最终生效 URL, 重定向链末端)
                cookieService.storeFromResponse(effectiveUrl(response, config.getUrl()), response.getHeaders());
                return pluginService.afterResponse(response, config);
            }
        }

        TimingEventListener listener = new TimingEventListener();
        Request request;
        Call call;
        try {
            // buildRequest 可能抛出 IllegalArgumentException(非法 URL/resolve 配置等),
            // 在此捕获转为错误响应, 避免异常冒泡导致调用方崩溃
            request = buildRequest(config);
            call = clientFor(config, listener).newCall(request);
        } catch (IllegalArgumentException e) {
            ResponseData errorResponse = buildErrorResponse(e, listener.getMetrics(), false);
            if (pluginService != null) {
                errorResponse = pluginService.afterResponse(errorResponse, config);
            }
            return errorResponse;
        }

        if (executionId != null) {
            activeCalls.put(executionId, call);
        }

        try {
            Response response = call.execute();
            ResponseData responseData = parseResponse(response, listener.getMetrics());
            // 自动存储 Cookie(按最终生效 URL, 重定向链末端)
            cookieService.storeFromResponse(effectiveUrl(response, config.getUrl()), responseData.getHeaders());
            // 插件:响应拦截器
            if (pluginService != null) {
                responseData = pluginService.afterResponse(responseData, config);
            }
            return responseData;
        } catch (IOException e) {
            ResponseData errorResponse = buildErrorResponse(e, listener.getMetrics(), call.isCanceled());
            // 插件:响应拦截器(即使是错误响应也通知)
            if (pluginService != null) {
                errorResponse = pluginService.afterResponse(errorResponse, config);
            }
            return errorResponse;
        } finally {
            if (executionId != null) {
                activeCalls.remove(executionId);
            }
        }
    }

    /**
     * 异步执行请求。
     * <p>
     * 与 {@link #execute} 相同,包含插件拦截器调用。
     *
     * @param config      请求配置
     * @param executionId 执行 ID
     * @return CompletableFuture(完成后含 ResponseData)
     */
    public CompletableFuture<ResponseData> executeAsync(RequestConfig config, String executionId) {
        // 插件:请求拦截器(使用 final 变量供 lambda 引用)
        final RequestConfig finalConfig;
        if (pluginService != null) {
            finalConfig = pluginService.beforeRequest(config);
        } else {
            finalConfig = config;
        }

        // 插件:检查自定义执行器
        if (pluginService != null) {
            RequestExecutorExtension customExecutor = pluginService.findRequestExecutor(finalConfig);
            if (customExecutor != null) {
                try {
                    ResponseData response = customExecutor.execute(finalConfig, pluginService.getPluginContext());
                    // 自动存储 Cookie(按最终生效 URL, 重定向链末端)
                    cookieService.storeFromResponse(effectiveUrl(response, finalConfig.getUrl()), response.getHeaders());
                    ResponseData intercepted = pluginService.afterResponse(response, finalConfig);
                    return CompletableFuture.completedFuture(intercepted);
                } catch (Exception e) {
                    ResponseData errorResponse = new ResponseData();
                    errorResponse.setError(e.getMessage());
                    return CompletableFuture.completedFuture(
                            pluginService.afterResponse(errorResponse, finalConfig));
                }
            }
        }

        CompletableFuture<ResponseData> future = new CompletableFuture<>();
        TimingEventListener listener = new TimingEventListener();
        Request request;
        Call call;
        try {
            request = buildRequest(finalConfig);
            call = clientFor(finalConfig, listener).newCall(request);
        } catch (IllegalArgumentException e) {
            ResponseData errorResponse = buildErrorResponse(e, listener.getMetrics(), false);
            if (pluginService != null) {
                errorResponse = pluginService.afterResponse(errorResponse, finalConfig);
            }
            return CompletableFuture.completedFuture(errorResponse);
        }

        if (executionId != null) {
            activeCalls.put(executionId, call);
        }

        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call call, IOException e) {
                if (executionId != null) activeCalls.remove(executionId);
                ResponseData errorResponse = buildErrorResponse(e, listener.getMetrics(), call.isCanceled());
                if (pluginService != null) {
                    errorResponse = pluginService.afterResponse(errorResponse, finalConfig);
                }
                future.complete(errorResponse);
            }

            @Override
            public void onResponse(Call call, Response response) {
                if (executionId != null) activeCalls.remove(executionId);
                try {
                    ResponseData responseData = parseResponse(response, listener.getMetrics());
                    // 自动存储 Cookie(按最终生效 URL, 重定向链末端)
                    cookieService.storeFromResponse(effectiveUrl(response, finalConfig.getUrl()), responseData.getHeaders());
                    if (pluginService != null) {
                        responseData = pluginService.afterResponse(responseData, finalConfig);
                    }
                    future.complete(responseData);
                } catch (Exception e) {
                    ResponseData errorResponse = buildErrorResponse(e, listener.getMetrics(), false);
                    if (pluginService != null) {
                        errorResponse = pluginService.afterResponse(errorResponse, finalConfig);
                    }
                    future.complete(errorResponse);
                }
            }
        });

        return future;
    }

    /** 取消指定执行 ID 的请求 */
    public boolean cancel(String executionId) {
        Call call = activeCalls.get(executionId);
        log.debug("cancel: id={}, call present={}, isCanceled={}", executionId, call != null, call != null && call.isCanceled());
        if (call != null && !call.isCanceled()) {
            call.cancel();
            return true;
        }
        return false;
    }

    /** 检查指定执行 ID 的请求是否仍在进行中(测试用) */
    public boolean isActive(String executionId) {
        return activeCalls.containsKey(executionId);
    }

    // ==================== 请求构建 ====================

    /**
     * 构建 OkHttp Request — 处理 URL+Params、Headers、Body、Auth。
     */
    private Request buildRequest(RequestConfig config) {
        // 1. URL + Query Params
        HttpUrl httpUrl = buildUrl(config.getUrl(), config.getParams());

        // 2. Request.Builder
        Request.Builder builder = new Request.Builder().url(httpUrl);

        // 3. Auth 注入(可能添加 Header 或 Query 参数)
        applyAuth(builder, httpUrl, config.getAuth());

        // 4. Headers —— 默认头与用户头合并(用户同名头覆盖默认头)
        String bodyType = config.getBody() != null ? config.getBody().getType() : null;
        String rawCt = defaultHeaderProvider.resolveRawContentType(config.getBody());
        List<Header> autoHeaders = defaultHeaderProvider.computeAutoHeaders(bodyType, rawCt);
        List<Header> merged = defaultHeaderProvider.mergeEffective(autoHeaders, config.getHeaders());
        // form-data / x-www-form-urlencoded 的 Content-Type 由 OkHttp 自动带 boundary, 跳过避免冲突
        boolean skipContentType = "form-data".equals(bodyType) || "x-www-form-urlencoded".equals(bodyType);
        for (Header header : merged) {
            if (header.getKey() == null || header.getKey().trim().isEmpty()) {
                continue;
            }
            if (skipContentType && "content-type".equalsIgnoreCase(header.getKey())) {
                continue;
            }
            builder.header(header.getKey(), header.getValue());
        }

        // 5. Cookie 自动管理(用户未手动设置 Cookie 且未禁用 Cookie 时,附带当前集合匹配的 cookie)
        if (config.isIncludeCookies()) {
            boolean userHasCookie = config.getHeaders().stream()
                    .anyMatch(h -> h.isEnabled() && h.getKey() != null
                            && "cookie".equalsIgnoreCase(h.getKey()));
            if (!userHasCookie) {
                String cookieValue = cookieService.getCookiesForUrl(config.getUrl());
                if (cookieValue != null && !cookieValue.isEmpty()) {
                    builder.header("Cookie", cookieValue);
                    log.debug("自动附加 Cookie: {}", cookieValue);
                }
            }
        }

        // 6. Body + Method (GET/HEAD 允许携带 body, 见 applyMethod)
        String method = config.getMethod().toUpperCase();
        RequestBody body = buildBody(config.getBody(), method);
        applyMethod(builder, method, body);

        return builder.build();
    }

    /**
     * 构建请求 URL。
     * <p>
     * Query 以 Params 表为唯一权威源: 表中存在有效条目时, 直接依据表重建 query
     * (GUI 中 URL query 与 Params 表是双向实时同步的同一份数据, 冲突时以表为准,
     * 保证发送的 query 与用户看到的表完全一致, 不会出现重复或旧值)。
     * 仅当表中没有任何有效条目 (如 CLI 直接在 URL 里键入 ?a=1, 不填参数表) 时,
     * 保留 URL 自带的 query 原样发送。
     */
    private HttpUrl buildUrl(String url, java.util.List<QueryParam> params) {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) {
            // URL 不合法时尝试补全 http://
            parsed = HttpUrl.parse("http://" + url);
        }
        if (parsed == null) {
            throw new IllegalArgumentException("无效的 URL: " + url);
        }

        // fragment 是客户端片段, 按 RFC 3986 与 curl 行为不随请求发送
        HttpUrl noFragment = parsed.fragment() != null
                ? parsed.newBuilder().fragment(null).build() : parsed;

        boolean tableHasEntries = params != null && params.stream()
                .anyMatch(p -> p != null && p.isEnabled() && p.getKey() != null && !p.getKey().trim().isEmpty());
        if (!tableHasEntries) {
            // 表为空: URL 自带 query 原样保留 (CLI 场景)
            return noFragment;
        }

        HttpUrl.Builder urlBuilder = noFragment.newBuilder().query(null);
        for (QueryParam param : params) {
            if (param != null && param.isEnabled() && param.getKey() != null && !param.getKey().trim().isEmpty()) {
                urlBuilder.addQueryParameter(param.getKey(),
                        param.getValue() != null ? param.getValue() : "");
            }
        }
        return urlBuilder.build();
    }

    /**
     * 构建请求体。
     * <p>
     * 对全部方法(含 GET/HEAD)构建 body: 作为 API 测试工具, GET/HEAD 允许携带 body
     * (测试场景常见), 由 {@link #applyMethod} 通过反射让 OkHttp 放行。
     */
    private RequestBody buildBody(com.jcurl.plugin.model.component.RequestBody bodyConfig, String method) {
        String type = bodyConfig.getType();
        if (type == null || "none".equals(type)) {
            // POST/PUT/PATCH 用空 body (OkHttp 要求非 null); 其余方法无 body
            boolean needsEmptyBody = "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method);
            return needsEmptyBody ? RequestBody.create("", null) : null;
        }
        switch (type) {
            case "form-data":
                return buildMultipartBody(bodyConfig);
            case "x-www-form-urlencoded":
                return buildFormBody(bodyConfig);
            case "raw":
                return buildRawBody(bodyConfig);
            case "binary":
                return buildBinaryBody(bodyConfig);
            default:
                return RequestBody.create("", null);
        }
    }

    /**
     * 设置 HTTP 方法与 body。
     * <p>
     * OkHttp 的 {@link Request.Builder#method(String, RequestBody)} 不允许 GET/HEAD 携带 body
     * (会抛 {@link IllegalArgumentException})。作为 API 测试工具, GET/HEAD 允许携带 body
     * (部分测试场景会构造带 body 的 GET/HEAD 请求), 因此这里通过反射直接写入
     * {@code Request.Builder} 的 {@code method}/{@code body} 私有字段, 绕过该限制。
     * 反射失败时回退为不带 body 发送并记录警告。
     */
    private void applyMethod(Request.Builder requestBuilder, String method, RequestBody requestBody) {
        boolean bodyRestricted = "GET".equals(method) || "HEAD".equals(method);
        if (!bodyRestricted) {
            requestBuilder.method(method, requestBody);
            return;
        }
        if (requestBody == null) {
            requestBuilder.method(method, null);
            return;
        }
        try {
            Field methodField = Request.Builder.class.getDeclaredField("method");
            methodField.setAccessible(true);
            methodField.set(requestBuilder, method);
            Field bodyField = Request.Builder.class.getDeclaredField("body");
            bodyField.setAccessible(true);
            bodyField.set(requestBuilder, requestBody);
        } catch (Exception e) {
            log.warn("GET/HEAD 反射设置 body 失败, 回退为无 body: {}", e.getMessage());
            requestBuilder.method(method, null);
        }
    }

    /** form-data: MultipartBody(键值对 + 文件) */
    private RequestBody buildMultipartBody(com.jcurl.plugin.model.component.RequestBody bodyConfig) {
        MultipartBody.Builder builder = new MultipartBody.Builder().setType(MultipartBody.FORM);
        for (FormItem item : bodyConfig.getFormItems()) {
            if (!item.isEnabled() || item.getKey() == null || item.getKey().trim().isEmpty()) {
                continue;
            }
            if ("file".equals(item.getType())) {
                // 文件 MIME: 优先使用 FormItem.mimeType,缺省 application/octet-stream
                MediaType fileMt = item.getMimeType() != null && !item.getMimeType().trim().isEmpty()
                        ? MediaType.parse(item.getMimeType())
                        : MediaType.parse("application/octet-stream");
                // 优先使用 Base64 文件内容,其次使用文件路径
                if (item.getFileContent() != null && !item.getFileContent().isEmpty()) {
                    byte[] bytes = Base64.getDecoder().decode(item.getFileContent());
                    String name = item.getFileName() != null ? item.getFileName() : item.getKey();
                    builder.addFormDataPart(item.getKey(), name,
                            RequestBody.create(bytes, fileMt));
                } else if (item.getFilePath() != null) {
                    File file = new File(item.getFilePath());
                    if (!file.exists()) {
                        // curl 语义: -F name=@missing 是错误(curl exit 26), 不应静默跳过
                        throw new IllegalArgumentException("表单文件不存在: " + item.getFilePath());
                    }
                    builder.addFormDataPart(item.getKey(), file.getName(),
                            RequestBody.create(file, fileMt));
                }
            } else {
                builder.addFormDataPart(item.getKey(), item.getValue() != null ? item.getValue() : "");
            }
        }
        return builder.build();
    }

    /** x-www-form-urlencoded: FormBody */
    private RequestBody buildFormBody(com.jcurl.plugin.model.component.RequestBody bodyConfig) {
        FormBody.Builder builder = new FormBody.Builder();
        for (FormItem item : bodyConfig.getFormItems()) {
            if (item.isEnabled() && item.getKey() != null && !item.getKey().trim().isEmpty()) {
                builder.add(item.getKey(), item.getValue() != null ? item.getValue() : "");
            }
        }
        return builder.build();
    }

    /** raw: 纯文本,按 rawType/rawContentType 设置 Content-Type */
    private RequestBody buildRawBody(com.jcurl.plugin.model.component.RequestBody bodyConfig) {
        String mediaType = defaultHeaderProvider.resolveRawContentType(bodyConfig);
        if (mediaType == null) {
            mediaType = "text/plain; charset=utf-8";
        }
        String content = bodyConfig.getContent() != null ? bodyConfig.getContent() : "";
        return RequestBody.create(content, MediaType.parse(mediaType));
    }

    /** binary: 单文件二进制流 */
    private RequestBody buildBinaryBody(com.jcurl.plugin.model.component.RequestBody bodyConfig) {
        // 优先使用 Base64 文件内容
        if (bodyConfig.getFileContent() != null && !bodyConfig.getFileContent().isEmpty()) {
            byte[] bytes = Base64.getDecoder().decode(bodyConfig.getFileContent());
            return RequestBody.create(bytes, MediaType.parse("application/octet-stream"));
        }
        if (bodyConfig.getFilePath() == null) {
            return RequestBody.create("", null);
        }
        File file = new File(bodyConfig.getFilePath());
        if (!file.exists()) {
            // curl 语义: -T missing 是错误(curl exit 26), 不应静默发送空 body
            throw new IllegalArgumentException("上传文件不存在: " + bodyConfig.getFilePath());
        }
        return RequestBody.create(file, MediaType.parse("application/octet-stream"));
    }

    /** 认证注入 */
    private void applyAuth(Request.Builder builder, HttpUrl httpUrl, AuthConfig auth) {
        if (auth == null || auth.getType() == null) {
            return;
        }

        switch (auth.getType()) {
            case "basic":
                String user = auth.getUsername() != null ? auth.getUsername() : "";
                String pass = auth.getPassword() != null ? auth.getPassword() : "";
                String credential = user + ":" + pass;
                String encoded = Base64.getEncoder().encodeToString(credential.getBytes(StandardCharsets.UTF_8));
                builder.header("Authorization", "Basic " + encoded);
                break;
            case "bearer":
                if (auth.getToken() != null && !auth.getToken().trim().isEmpty()) {
                    builder.header("Authorization", "Bearer " + auth.getToken());
                }
                break;
            case "apikey":
                if (auth.getKey() != null && !auth.getKey().trim().isEmpty()) {
                    if ("query".equals(auth.getAddTo())) {
                        HttpUrl newUrl = httpUrl.newBuilder()
                                .addQueryParameter(auth.getKey(), auth.getValue() != null ? auth.getValue() : "")
                                .build();
                        builder.url(newUrl);
                    } else {
                        builder.header(auth.getKey(), auth.getValue() != null ? auth.getValue() : "");
                    }
                }
                break;
            case "none":
            case "inherit":
            default:
                // 无操作
                break;
        }
    }

    // ==================== 响应解析 ====================

    /** 解析 OkHttp Response 为 ResponseData */
    private ResponseData parseResponse(Response response, TimingMetrics metrics) {
        ResponseData data = new ResponseData();
        data.setTiming(metrics);

        try {
            data.setStatusCode(response.code());
            data.setStatusText(response.message());
            data.setProtocol(response.protocol().toString());
            // 最终 URL(重定向链末端), 供 %{url_effective} 等使用
            data.setFinalUrl(response.request().url().toString());

            // 响应头
            Headers headers = response.headers();
            for (int i = 0; i < headers.size(); i++) {
                data.getHeaders().add(new Header(headers.name(i), headers.value(i)));
            }

            // Content-Type
            String contentType = response.header("Content-Type");
            data.setContentType(contentType);

            // 响应体
            if (response.body() != null) {
                byte[] bytes = response.body().bytes();
                // 手动解压 gzip/deflate: 默认头发送了 Accept-Encoding, OkHttp 不再自动解压
                DecompressResult dr = decompressIfNeeded(bytes, response.header("Content-Encoding"));
                bytes = dr.bytes;
                data.setSize(bytes.length);
                // 判断是否为文本内容(非二进制)
                if (isTextContent(contentType)) {
                    // 按 Content-Type 声明的 charset 解码(缺省 UTF-8), 避免 GBK 等响应乱码
                    data.setBody(new String(bytes, charsetOf(contentType)));
                } else {
                    // 二进制内容(图片等): 存 Base64 供 UI 渲染图片预览
                    data.setBody("[Binary Content]");
                    data.setBinaryBase64(Base64.getEncoder().encodeToString(bytes));
                }
                if (dr.failed) {
                    data.setError("响应体解压失败: " + dr.message);
                }
            }
        } catch (IOException e) {
            data.setError("读取响应体失败: " + e.getMessage());
            log.error("读取响应体失败", e);
        } finally {
            response.close();
        }

        return data;
    }

    /** 判断 Content-Type 是否为文本内容 */
    private boolean isTextContent(String contentType) {
        if (contentType == null) {
            return true; // 默认按文本处理
        }
        String lower = contentType.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("text") || lower.contains("json") || lower.contains("xml")
                || lower.contains("html") || lower.contains("javascript") || lower.contains("form-data")
                || lower.contains("x-www-form-urlencoded");
    }

    /**
     * 从 Content-Type 头解析字符集。
     * 未声明或无法识别时回退 UTF-8。
     */
    private static java.nio.charset.Charset charsetOf(String contentType) {
        if (contentType != null) {
            String lower = contentType.toLowerCase(java.util.Locale.ROOT);
            int idx = lower.indexOf("charset=");
            if (idx >= 0) {
                String name = contentType.substring(idx + "charset=".length()).trim();
                // 去掉可能的引号与分号后的参数
                int end = name.indexOf(';');
                if (end >= 0) {
                    name = name.substring(0, end);
                }
                name = name.replace("\"", "").trim();
                if (!name.isEmpty()) {
                    try {
                        return java.nio.charset.Charset.forName(name);
                    } catch (Exception ignored) {
                        // 无法识别的字符集名称, 回退 UTF-8
                    }
                }
            }
        }
        return StandardCharsets.UTF_8;
    }

    /** 解压结果: 字节 + 是否解压失败(失败时保留原始压缩字节供排查) */
    private static final class DecompressResult {
        final byte[] bytes;
        final boolean failed;
        final String message;

        DecompressResult(byte[] bytes, boolean failed, String message) {
            this.bytes = bytes;
            this.failed = failed;
            this.message = message;
        }
    }

    /**
     * 按响应头 Content-Encoding 解压响应体。
     * 由于默认请求头带上了 Accept-Encoding: gzip, deflate, OkHttp 不再自动解压, 需手动处理。
     * deflate 既可能是 zlib 封装(带 2 字节头)也可能是裸 deflate, 此处两种都尝试。
     * 支持级联编码(如 "gzip, deflate"), 逐层解压; 任一层解压失败时返回原始字节并标记 failed。
     */
    private DecompressResult decompressIfNeeded(byte[] bytes, String contentEncoding) {
        if (bytes == null || bytes.length == 0 || contentEncoding == null || contentEncoding.trim().isEmpty()) {
            return new DecompressResult(bytes, false, null);
        }
        // 级联编码按服务端应用顺序(逗号分隔, 从右到左解压)
        String[] layers = contentEncoding.split(",");
        byte[] current = bytes;
        for (int i = layers.length - 1; i >= 0; i--) {
            String enc = layers[i].trim().toLowerCase(java.util.Locale.ROOT);
            if (enc.isEmpty()) {
                continue;
            }
            try {
                if (enc.contains("gzip")) {
                    try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(current))) {
                        current = readAllBytes(gis);
                    }
                } else if (enc.contains("deflate")) {
                    byte[] out = inflateDeflate(current, false);
                    if (out == null) {
                        out = inflateDeflate(current, true);
                    }
                    if (out == null) {
                        return new DecompressResult(bytes, true,
                                "deflate 数据与 zlib/裸流两种封装均不匹配");
                    }
                    current = out;
                }
                // 其他编码(如 br/identity)不处理, 保留原字节
            } catch (IOException e) {
                log.warn("解压响应体失败 ({}): {}", enc, e.getMessage());
                return new DecompressResult(bytes, true, e.getMessage());
            }
        }
        return new DecompressResult(current, false, null);
    }

    /**
     * 用 {@link Inflater} 解压 deflate 字节。
     *
     * @param zlib true 表示数据带 zlib 封装(带 2 字节头), false 表示裸 deflate
     * @return 解压后的字节; 数据与该封装方式不符(截断/错配)时返回 null
     */
    private static byte[] inflateDeflate(byte[] bytes, boolean zlib) {
        Inflater inflater = new Inflater(zlib);
        inflater.setInput(bytes);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            while (!inflater.finished()) {
                int n = inflater.inflate(buf);
                if (n == 0) {
                    break; // 输入耗尽或未结束 → 数据截断或封装错配
                }
                out.write(buf, 0, n);
            }
            return inflater.finished() ? out.toByteArray() : null;
        } catch (java.util.zip.DataFormatException e) {
            return null;
        } finally {
            inflater.end();
        }
    }

    /** 读取输入流的全部字节(Java 8 兼容版,等价于 Java 11 的 {@code InputStream#readAllBytes()})。 */
    private static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** 构建错误响应 */
    private ResponseData buildErrorResponse(Exception e, TimingMetrics metrics, boolean cancelled) {
        ResponseData data = new ResponseData();
        data.setTiming(metrics);
        data.setCancelled(cancelled);
        if (cancelled) {
            data.setError("请求已取消");
        } else {
            data.setError(e.getMessage() != null ? e.getMessage() : e.getClass().getSimpleName());
        }
        log.debug("请求失败: {}", data.getError());
        return data;
    }

    /**
     * 取响应的最终生效 URL(重定向链末端), 供 Cookie 存储归属使用。
     * 自定义执行器插件的 ResponseData 无 finalUrl 字段, 回退到请求 URL。
     */
    private static String effectiveUrl(Response response, String fallbackUrl) {
        try {
            return response.request().url().toString();
        } catch (Exception e) {
            return fallbackUrl;
        }
    }

    /** 同上, 从插件 ResponseData 取 finalUrl, 无则回退 */
    private static String effectiveUrl(com.jcurl.plugin.model.dto.ResponseData responseData, String fallbackUrl) {
        String fu = responseData.getFinalUrl();
        return fu != null && !fu.isEmpty() ? fu : fallbackUrl;
    }

    // ==================== HttpClient 构建 ====================

    /** 引擎默认超时(毫秒) */
    private static final long DEFAULT_CONNECT_TIMEOUT_MS = 30_000L;
    private static final long DEFAULT_READ_TIMEOUT_MS = 60_000L;
    private static final long DEFAULT_WRITE_TIMEOUT_MS = 60_000L;

    /**
     * 按请求配置派生 OkHttpClient。
     * <p>
     * 在共享客户端基础上覆盖:超时(connect/read/call)、重定向策略、
     * --resolve 自定义 DNS、insecure(信任所有证书),并挂载本次调用的
     * 性能采集监听器。未提供覆盖项时沿用默认配置。
     */
    private OkHttpClient clientFor(RequestConfig config, com.jcurl.http.TimingEventListener listener) {
        long connectMs = config.getConnectTimeoutMs() != null
                ? config.getConnectTimeoutMs() : DEFAULT_CONNECT_TIMEOUT_MS;
        long readMs = config.getReadTimeoutMs() != null
                ? config.getReadTimeoutMs() : DEFAULT_READ_TIMEOUT_MS;

        OkHttpClient.Builder builder = client.newBuilder()
                .connectTimeout(connectMs, TimeUnit.MILLISECONDS)
                .readTimeout(readMs, TimeUnit.MILLISECONDS)
                .writeTimeout(DEFAULT_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .followRedirects(config.isFollowRedirects())
                .eventListener(listener);
        if (config.getCallTimeoutMs() != null) {
            builder.callTimeout(config.getCallTimeoutMs(), TimeUnit.MILLISECONDS);
        }
        Dns dns = dnsFor(config.getResolve());
        if (dns != null) {
            builder.dns(dns);
        }
        if (config.isInsecure()) {
            applyInsecureSsl(builder);
        }
        return builder.build();
    }

    /**
     * 构建 --resolve 指定的 DNS 解析器。
     * <p>
     * 格式 {@code host:port:address}:主机名与 {@code host} 相同(大小写不敏感)时返回钉住的地址,
     * 其余主机名回退系统解析。IPv6 地址须使用方括号(如 {@code [::1]});
     * 端口仅用于校验,匹配按主机名进行(各引擎的 DNS 回调只接收主机名)。
     * 格式非法时抛出 {@link IllegalArgumentException}。
     *
     * @param resolve 形如 "example.com:443:127.0.0.1" 或 "localhost:0:[::1]"; null/空返回 null
     * @return 自定义 Dns 实现,或 null(不启用)
     */
    static Dns dnsFor(String resolve) {
        ResolveDns.Spec spec = ResolveDns.parse(resolve);
        if (spec == null) {
            return null;
        }
        final InetAddress pinned = spec.getAddressInet();
        final String host = spec.getHost();
        Dns system = Dns.SYSTEM;
        return (hostname) -> {
            if (hostname != null && hostname.equalsIgnoreCase(host)) {
                return java.util.Arrays.asList(pinned);
            }
            return system.lookup(hostname);
        };
    }

    /** 构建默认 OkHttpClient(标准 TLS 验证) */
    private OkHttpClient buildHttpClient() {
        return buildHttpClient(null, false);
    }

    /**
     * 构建 OkHttpClient。
     *
     * @param resolve  自定义 DNS 三元组, null 表示不启用
     * @param insecure 是否信任所有证书(curl -k)
     */
    private OkHttpClient buildHttpClient(String resolve, boolean insecure) {
        OkHttpClient.Builder builder = new OkHttpClient.Builder()
                .connectTimeout(DEFAULT_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(DEFAULT_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(DEFAULT_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(true);

        Dns dns = dnsFor(resolve);
        if (dns != null) {
            builder.dns(dns);
        }
        if (insecure) {
            applyInsecureSsl(builder);
        }

        return builder.build();
    }

    /** 为构建器安装信任所有证书的 SSL 配置 */
    private static void applyInsecureSsl(OkHttpClient.Builder builder) {
        try {
            X509TrustManager trustAllManager = new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) {}

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) {}

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            };

            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[]{trustAllManager}, new SecureRandom());

            builder.sslSocketFactory(sslContext.getSocketFactory(), trustAllManager);
            builder.hostnameVerifier((String hostname, SSLSession session) -> true);
        } catch (NoSuchAlgorithmException | KeyManagementException e) {
            log.warn("SSL 信任配置失败,回退默认验证", e);
        }
    }
}
