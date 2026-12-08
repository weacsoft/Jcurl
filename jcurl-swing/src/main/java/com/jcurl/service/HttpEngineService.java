package com.jcurl.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcurl.model.AuthConfig;
import com.jcurl.model.KeyValue;
import com.jcurl.model.dto.RequestConfig;
import com.jcurl.model.dto.ResponseData;
import com.jcurl.plugin.net.ResolveDns;
import okhttp3.Call;
import okhttp3.Credentials;
import okhttp3.Dns;
import okhttp3.EventListener;
import okhttp3.FormBody;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;

/**
 * HTTP 请求引擎 — 基于 OkHttp 封装的请求执行服务。
 * <p>
 * 接收 {@link RequestConfig} 配置, 构建并执行 HTTP 请求, 返回 {@link ResponseData}。
 * <p>
 * 特性:
 * <ul>
 *   <li>默认执行 TLS 证书验证; 请求配置 insecure 开启后信任所有证书 (对应 curl -k, 适用于自签名证书场景)</li>
 *   <li>支持 query 参数、headers、多种 body 类型 (none/form-data/urlencoded/raw/binary)</li>
 *   <li>支持多种认证方式 (none/basic/bearer/apikey), 通过 {@link AuthConfig} 配置</li>
 *   <li>请求级覆盖: 跟随重定向、连接/读取/整体超时、--resolve 自定义 DNS、insecure</li>
 *   <li>性能指标采集: DNS 解析时间、TCP 连接时间、首字节时间 TTFB (基于 OkHttp {@link EventListener})</li>
 *   <li>请求取消: {@link #cancelCurrentRequest()}</li>
 *   <li>响应体限制读取 10MB, 同时保留原始字节 ({@code responseBytes}) 用于图片预览</li>
 *   <li>网络错误时 statusCode=0, errorMessage 填充错误信息</li>
 *   <li>请求执行后自动存储 Set-Cookie 并记录历史</li>
 * </ul>
 */
public class HttpEngineService {

    private static final Logger log = LoggerFactory.getLogger(HttpEngineService.class);

    /** 响应体最大读取字节数 (10MB) */
    private static final long MAX_RESPONSE_BYTES = 10L * 1024 * 1024;

    /** 默认 raw body Content-Type */
    private static final String DEFAULT_CONTENT_TYPE = "application/json";

    private final ObjectMapper objectMapper;
    private final OkHttpClient client;
    private final HistoryService historyService;
    private final CookieService cookieService;
    private final com.jcurl.plugin.PluginManager pluginManager;

    /** 默认请求头提供者 (核心层, 无状态), 负责自动默认头与用户头的合并。 */
    private final DefaultHeaderProvider defaultHeaderProvider = new DefaultHeaderProvider();

    /** 取消功能登记进行中的 Call (volatile 保证多线程可见性); 并发调用不互相覆盖, 仅登记最近一个。 */
    private volatile Call currentCall;

    public HttpEngineService(ObjectMapper objectMapper, HistoryService historyService,
                             CookieService cookieService,
                             com.jcurl.plugin.PluginManager pluginManager) {
        this.objectMapper = objectMapper;
        this.historyService = historyService;
        this.cookieService = cookieService;
        this.pluginManager = pluginManager;
        this.client = buildClient();
    }

    /**
     * 取消当前正在执行的请求。
     * <p>
     * 取消对象是 {@link #execute(RequestConfig)} 登记的最近一个调用
     * (登记策略为「仅当前无登记 Call 时才登记」, 并发调用不互相覆盖,
     * 见 execute 内登记处注释)。若没有正在执行的请求则不做任何操作。
     * 取消后 {@link #execute(RequestConfig)} 会收到 IOException ("Canceled") 并将 statusCode 置为 0。
     */
    public void cancelCurrentRequest() {
        Call call = currentCall;
        if (call != null) {
            call.cancel();
        }
    }

    /**
     * 构建基础 OkHttpClient: 30 秒超时, 默认执行 TLS 证书验证。
     * <p>
     * 该 client 作为基础 client, 每次请求通过 {@code newBuilder()} 派生出带独立 {@link EventListener}
     * 的子 client, 以采集 per-call 性能指标 (复用同一连接池); 请求级配置
     * (insecure/超时/--resolve) 在派生时按需覆盖。
     */
    private OkHttpClient buildClient() {
        return new OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(true)
                .build();
    }

    /**
     * 为单次请求派生 OkHttpClient: 应用 insecure (信任所有证书, 对应 curl -k)、
     * 连接/读取/整体超时与 --resolve 自定义 DNS 等请求级覆盖。
     */
    private OkHttpClient buildPerCallClient(RequestConfig config, EventListener listener) {
        OkHttpClient.Builder builder = client.newBuilder()
                .followRedirects(config.isFollowRedirects())
                .eventListener(listener);

        if (config.getConnectTimeoutMs() != null && config.getConnectTimeoutMs() > 0) {
            builder.connectTimeout(config.getConnectTimeoutMs(), TimeUnit.MILLISECONDS);
        }
        if (config.getReadTimeoutMs() != null && config.getReadTimeoutMs() > 0) {
            builder.readTimeout(config.getReadTimeoutMs(), TimeUnit.MILLISECONDS);
        }
        if (config.getCallTimeoutMs() != null && config.getCallTimeoutMs() > 0) {
            builder.callTimeout(config.getCallTimeoutMs(), TimeUnit.MILLISECONDS);
        }
        if (config.getResolve() != null && !config.getResolve().trim().isEmpty()) {
            builder.dns(buildResolveDns(config.getResolve().trim()));
        }
        if (config.isInsecure()) {
            applyInsecureSsl(builder);
        }
        return builder.build();
    }

    /**
     * 构建 --resolve 自定义 DNS: 主机名与 {@code host} 相同(大小写不敏感)时返回钉住的地址,
     * 其余主机名回退系统解析。IPv6 地址须使用方括号(如 {@code [::1]});
     * 端口仅用于校验,匹配按主机名进行。格式非法时抛出 {@link IllegalArgumentException}。
     */
    static Dns buildResolveDns(String resolve) {
        ResolveDns.Spec spec = ResolveDns.parse(resolve);
        if (spec == null) {
            return Dns.SYSTEM;
        }
        final InetAddress pinned = spec.getAddressInet();
        final String host = spec.getHost();
        Dns system = Dns.SYSTEM;
        return hostname -> {
            if (hostname != null && hostname.equalsIgnoreCase(host)) {
                return java.util.Collections.singletonList(pinned);
            }
            return system.lookup(hostname);
        };
    }

    /**
     * 配置信任所有证书 (对应 curl -k): 跳过证书链与主机名校验。
     */
    private static void applyInsecureSsl(OkHttpClient.Builder builder) {
        X509TrustManager trustManager = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        try {
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[]{trustManager}, new SecureRandom());
            builder.sslSocketFactory(sslContext.getSocketFactory(), trustManager);
            builder.hostnameVerifier((hostname, session) -> true);
        } catch (Exception e) {
            log.warn("配置信任所有 SSL 证书失败, 回退到默认 SSL 配置", e);
        }
    }

    /**
     * 执行 HTTP 请求。
     * <p>
     * 根据 {@link RequestConfig} 构建请求, 同步执行, 返回 {@link ResponseData}。
     * 网络错误时 statusCode=0, errorMessage 填充错误信息。
     *
     * @param config 请求配置, 不能为 null
     * @return 响应数据
     */
    public ResponseData execute(RequestConfig config) {
        ResponseData response = new ResponseData();

        if (config == null) {
            response.setErrorMessage("请求配置不能为空");
            return response;
        }

        // method 转大写处理
        String method = config.getMethod();
        if (method == null || method.trim().isEmpty()) {
            method = "GET";
        } else {
            method = method.trim().toUpperCase(Locale.ROOT);
        }

        // URL 为空检查
        String url = config.getUrl();
        if (url == null || url.trim().isEmpty()) {
            response.setErrorMessage("请求 URL 不能为空");
            return response;
        }
        // 记录请求 URL, 供响应面板推导 <base href> 以渲染 HTML 中的相对资源
        response.setRequestUrl(url);

        // 插件: 请求拦截器 (Swing 模型 ↔ 共享模型 适配)
        // 将 Swing RequestConfig 转换为共享 RequestConfig, 调用插件拦截器,
        // 再将插件修改 (主要是 headers) 应用回 Swing RequestConfig。
        com.jcurl.plugin.model.dto.RequestConfig sharedRequest = null;
        if (pluginManager != null) {
            try {
                sharedRequest = toSharedRequest(config);
                sharedRequest = pluginManager.applyRequestInterceptors(sharedRequest);
                applySharedToSwing(sharedRequest, config);
            } catch (Exception e) {
                log.error("请求拦截器执行失败", e);
            }
        }

        // 构建请求
        Request request;
        try {
            request = buildRequest(config, method, url);
        } catch (IllegalArgumentException e) {
            response.setStatusCode(0);
            response.setErrorMessage(e.getMessage());
            return response;
        } catch (Exception e) {
            response.setStatusCode(0);
            response.setErrorMessage("请求构建失败: " + e.getMessage());
            return response;
        }

        // 性能指标采集: 为每个请求创建独立的 OkHttpClient (复用基础 client 的连接池与配置),
        // 通过 EventListener 记录 DNS 解析时间、TCP 连接时间、首字节时间 (TTFB) 到局部 Timing 容器。
        // 同时根据 RequestConfig.followRedirects 控制是否自动跟随重定向, 并应用请求级覆盖
        // (insecure/超时/--resolve)。
        final Timing timing = new Timing();
        OkHttpClient perCallClient = buildPerCallClient(config, new EventListener() {
                    @Override
                    public void dnsStart(Call call, String domain) {
                        timing.dnsStart = System.nanoTime();
                    }

                    @Override
                    public void dnsEnd(Call call, String domain, List<InetAddress> addressList) {
                        timing.dnsTime = (System.nanoTime() - timing.dnsStart) / 1_000_000L;
                    }

                    @Override
                    public void connectStart(Call call, InetSocketAddress inetSocketAddress, Proxy proxy) {
                        timing.connectStart = System.nanoTime();
                    }

                    @Override
                    public void connectEnd(Call call, InetSocketAddress inetSocketAddress,
                                           Proxy proxy, Protocol protocol) {
                        timing.tcpConnectTime = (System.nanoTime() - timing.connectStart) / 1_000_000L;
                    }

                    @Override
                    public void responseHeadersStart(Call call) {
                        timing.firstByteTime = System.nanoTime();
                    }

                    @Override
                    public void responseHeadersEnd(Call call, Response resp) {
                        timing.ttfb = (System.nanoTime() - timing.firstByteTime) / 1_000_000L;
                    }
                });

        // 执行请求
        long startNanos = System.nanoTime();
        Call myCall = perCallClient.newCall(request);
        // 取消功能只登记本引擎手动发起的调用: 并发调用 (如负载测试多 VU) 不互相
        // 覆盖 currentCall, cancelCurrentRequest 始终作用于最近登记的那个调用;
        // finally 中仅清理自己登记的 Call, 不误清其他调用登记的 Call。
        if (currentCall == null) {
            currentCall = myCall;
        }
        try (Response okResponse = myCall.execute()) {
            response.setResponseTime((System.nanoTime() - startNanos) / 1_000_000L);
            response.setStatusCode(okResponse.code());
            response.setStatusText(okResponse.message());
            response.setProtocolVersion(okResponse.protocol().toString());
            response.setFinalUrl(okResponse.request().url().toString());
            response.setDnsTime(timing.dnsTime);
            response.setTcpConnectTime(timing.tcpConnectTime);
            response.setTtfb(timing.ttfb);

            // 收集响应头
            // 同名多值头合并, 避免后值覆盖前值丢失:
            // - Set-Cookie 以 "\n" 分隔 (CookieService 按行解析多个 cookie);
            // - 其余头按 RFC 7230 以 ", " 分隔 (适用于 Link/WWW-Authenticate/Vary 等)。
            Map<String, String> headerMap = new HashMap<>();
            Headers headers = okResponse.headers();
            for (int i = 0; i < headers.size(); i++) {
                String name = headers.name(i);
                String value = headers.value(i);
                if ("Set-Cookie".equalsIgnoreCase(name)) {
                    String existing = headerMap.get("Set-Cookie");
                    headerMap.put("Set-Cookie", existing == null ? value : existing + "\n" + value);
                } else {
                    String existing = headerMap.get(name);
                    headerMap.put(name, existing == null ? value : existing + ", " + value);
                }
            }
            response.setResponseHeaders(headerMap);

            // 读取响应体 (限制 10MB), 保留原始字节用于图片预览
            ResponseBody body = okResponse.body();
            if (body != null) {
                byte[] bytes = readBodyLimited(body.byteStream());
                // 由于默认发送 Accept-Encoding: gzip, deflate, OkHttp 不再自动解压,
                // 这里根据 Content-Encoding 自行解压, 保证响应体可读 (修复服务器场景下 HTML 预览空白)。
                String contentEncoding = getHeaderIgnoreCase(headerMap, "Content-Encoding");
                bytes = decompressIfNeeded(bytes, contentEncoding);
                response.setResponseBytes(bytes);
                response.setResponseBody(new String(bytes, StandardCharsets.UTF_8));
                response.setResponseSize(bytes.length);
            }
        } catch (IOException e) {
            response.setStatusCode(0);
            response.setErrorMessage("网络错误: " + e.getMessage());
            response.setResponseTime((System.nanoTime() - startNanos) / 1_000_000L);
            response.setDnsTime(timing.dnsTime);
            response.setTcpConnectTime(timing.tcpConnectTime);
            response.setTtfb(timing.ttfb);
            log.warn("HTTP 请求失败: {}", e.getMessage());
        } finally {
            // 仅清理自己登记的 Call, 不误清其他并发调用登记的 Call
            if (currentCall == myCall) {
                currentCall = null;
            }
        }

        // 自动存储响应中的 Set-Cookie
        try {
            cookieService.storeFromResponse(config.getUrl(), response.getResponseHeaders());
        } catch (Exception e) {
            log.warn("存储 Cookie 失败", e);
        }

        // 记录历史 (如果 historyService 可用)
        if (historyService != null) {
            try {
                historyService.record(config, response);
            } catch (Exception e) {
                log.warn("记录历史失败, 不影响请求结果", e);
            }
        }

        // 插件: 响应拦截器 (Swing 模型 ↔ 共享模型 适配)
        // 将 Swing ResponseData 转换为共享 ResponseData, 调用插件响应拦截器,
        // 再将插件修改 (headers / body) 应用回 Swing ResponseData。
        if (pluginManager != null && sharedRequest != null) {
            try {
                com.jcurl.plugin.model.dto.ResponseData sharedResponse = toSharedResponse(response);
                sharedResponse = pluginManager.applyResponseProcessors(sharedResponse, sharedRequest);
                applySharedToSwing(sharedResponse, response);
            } catch (Exception e) {
                log.error("响应拦截器执行失败", e);
            }
        }

        return response;
    }

    /**
     * 构建 OkHttp Request。
     * <p>
     * 处理顺序: URL + query params → apikey in query → headers → auth → cookie → body → method。
     *
     * @param config 请求配置
     * @param method HTTP 方法 (已转大写)
     * @param url    请求 URL
     * @return OkHttp Request
     * @throws IOException 当 body JSON 解析失败或文件不存在时
     */
    private Request buildRequest(RequestConfig config, String method, String url) throws IOException {
        HttpUrl httpUrl = HttpUrl.parse(url);
        if (httpUrl == null) {
            throw new IllegalArgumentException("无效的 URL: " + url);
        }
        // fragment 是客户端片段, 按 RFC 3986 与 curl 行为不随请求发送
        if (httpUrl.fragment() != null) {
            httpUrl = httpUrl.newBuilder().fragment(null).build();
        }
        HttpUrl.Builder urlBuilder = httpUrl.newBuilder();

        // 1. 拼接 query 参数 (enabled=true)
        // Query 以 Params 表为唯一权威源: 表中存在有效条目时直接依据表重建 query
        // (GUI 中 URL query 与 Params 表是双向实时同步的同一份数据, 冲突时以表为准),
        // 仅当表无有效条目 (如 CLI 直接在 URL 里键入 ?a=1) 时保留 URL 自带 query 原样。
        List<KeyValue> params = config.getParams();
        boolean tableHasEntries = false;
        if (params != null) {
            for (KeyValue p : params) {
                if (p != null && p.isEnabled() && p.getKey() != null && !p.getKey().trim().isEmpty()) {
                    tableHasEntries = true;
                    break;
                }
            }
        }
        if (tableHasEntries) {
            urlBuilder.query(null);
            for (KeyValue param : params) {
                if (param != null && param.isEnabled() && param.getKey() != null && !param.getKey().trim().isEmpty()) {
                    urlBuilder.addQueryParameter(param.getKey(),
                            param.getValue() != null ? param.getValue() : "");
                }
            }
        }

        // 认证配置 (统一从 AuthConfig 读取)
        AuthConfig auth = config.getAuth();

        // 2. apikey in=query 时添加到 URL query
        if (auth != null && !auth.isEmpty() && "apikey".equalsIgnoreCase(auth.getType())) {
            String in = auth.getApiKeyIn();
            if ("query".equalsIgnoreCase(in) && auth.getApiKeyName() != null) {
                urlBuilder.addQueryParameter(auth.getApiKeyName(),
                        auth.getApiKeyValue() != null ? auth.getApiKeyValue() : "");
            }
        }

        HttpUrl finalUrl = urlBuilder.build();
        Request.Builder requestBuilder = new Request.Builder().url(finalUrl);

        // 3. 合并默认头与用户头 —— 用户同名头覆盖默认头 (核心层统一决定"发送什么头")
        // 对于 form-data 和 urlencoded, OkHttp 的 RequestBody 会自动设置
        // Content-Type (含 boundary), 因此跳过合并结果中的 Content-Type 以避免冲突。
        String bodyType = config.getBodyType();
        boolean skipContentType = bodyType != null
                && ("form-data".equalsIgnoreCase(bodyType.trim())
                    || "urlencoded".equalsIgnoreCase(bodyType.trim()));

        List<KeyValue> autoHeaders = defaultHeaderProvider.computeAutoHeaders(bodyType, config.getRawContentType());
        List<KeyValue> effectiveHeaders = defaultHeaderProvider.mergeEffective(autoHeaders, config.getHeaders());
        Set<String> existingHeaderKeys = new HashSet<>();
        for (KeyValue header : effectiveHeaders) {
            if (header.getKey() == null) {
                continue;
            }
            if (skipContentType && "content-type".equalsIgnoreCase(header.getKey().trim())) {
                continue;
            }
            requestBuilder.addHeader(header.getKey(),
                    header.getValue() != null ? header.getValue() : "");
            existingHeaderKeys.add(header.getKey().trim().toLowerCase(Locale.ROOT));
        }

        // 4. 认证处理 - header 方式 (basic / bearer / apikey in=header)
        // 若用户已手动设置同名头 (Authorization 或 apikey 名称), 则跳过自动认证, 避免重复。
        if (auth != null && !auth.isEmpty()) {
            String type = auth.getType().toLowerCase(Locale.ROOT);
            if ("basic".equals(type)) {
                if (!existingHeaderKeys.contains("authorization")) {
                    String username = auth.getBasicUsername() != null ? auth.getBasicUsername() : "";
                    String password = auth.getBasicPassword() != null ? auth.getBasicPassword() : "";
                    requestBuilder.addHeader("Authorization", Credentials.basic(username, password));
                }
            } else if ("bearer".equals(type)) {
                if (!existingHeaderKeys.contains("authorization")) {
                    String token = auth.getBearerToken() != null ? auth.getBearerToken() : "";
                    requestBuilder.addHeader("Authorization", "Bearer " + token);
                }
            } else if ("apikey".equals(type)) {
                String in = auth.getApiKeyIn();
                if (in == null || "header".equalsIgnoreCase(in)) {
                    if (auth.getApiKeyName() != null
                            && !existingHeaderKeys.contains(auth.getApiKeyName().trim().toLowerCase(Locale.ROOT))) {
                        requestBuilder.addHeader(auth.getApiKeyName(),
                                auth.getApiKeyValue() != null ? auth.getApiKeyValue() : "");
                    }
                }
                // cookie 模式暂不实现
            }
        }

        // 5. 自动添加 Cookie (用户未手动设置 Cookie 头且未禁用 Cookie 时)
        if (config.isIncludeCookies()) {
            String cookies = cookieService.getCookiesForUrl(url);
            if (cookies != null && !cookies.isEmpty()) {
                if (!existingHeaderKeys.contains("cookie")) {
                    requestBuilder.addHeader("Cookie", cookies);
                    log.debug("自动附加 Cookie: {}", cookies);
                } else {
                    log.debug("用户已手动设置 Cookie 头, 跳过自动附加");
                }
            } else {
                log.debug("无匹配的 Cookie 可附加 (url={})", url);
            }
        } else {
            log.debug("已禁用 Cookie 自动附带 (includeCookies=false)");
        }

        // 6. 构建 body 并设置 method (GET/HEAD 带 body 时通过反射绕过 OkHttp 限制)
        RequestBody requestBody = buildBody(config, method);
        applyMethod(requestBuilder, method, requestBody);

        return requestBuilder.build();
    }

    /**
     * 根据 bodyType 构建请求体。
     * <p>
     * none/null: POST/PUT/PATCH 加空 body, 其余方法无 body。
     * form-data: MultipartBody (允许空表单, 等价于空提交)。
     * urlencoded: FormBody (允许空表单)。
     * raw: 原始文本, Content-Type 优先取 {@link RequestConfig#getRawContentType()},
     *      其次从 headers 解析, 默认 application/json。
     * binary: 文件, Content-Type 为 application/octet-stream。
     * 对全部方法(含 GET/HEAD)构建 body: 作为 API 测试工具, GET/HEAD 允许携带 body
     * (测试场景常见), 由 {@link #applyMethod} 通过反射让 OkHttp 放行。
     */
    private RequestBody buildBody(RequestConfig config, String method) throws IOException {
        String bodyType = config.getBodyType();
        String bodyContent = config.getBodyContent();

        if (bodyType == null || bodyType.trim().isEmpty() || "none".equalsIgnoreCase(bodyType.trim())) {
            // POST/PUT/PATCH 用空 body (OkHttp 要求非 null); 其余方法无 body
            boolean needsEmptyBody = "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method);
            return needsEmptyBody ? RequestBody.create("", null) : null;
        }

        String normalized = bodyType.trim().toLowerCase(Locale.ROOT);
        if ("form-data".equals(normalized)) {
            return buildMultipartBody(bodyContent);
        }
        if ("urlencoded".equals(normalized)) {
            return buildFormBody(bodyContent);
        }
        if ("raw".equals(normalized)) {
            return buildRawBody(config, bodyContent);
        }
        if ("binary".equals(normalized)) {
            return buildBinaryBody(bodyContent);
        }
        // 未知 bodyType, 按 none 处理
        boolean needsEmptyBody = "POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method);
        return needsEmptyBody ? RequestBody.create("", null) : null;
    }

    /**
     * 构建 multipart/form-data 请求体。
     * <p>
     * bodyContent 为 JSON 数组:
     * {@code [{"key":"k1","value":"v1","type":"text"},{"key":"k2","value":"/path/file","type":"file"}]}
     * <p>
     * type=file 时优先使用 Base64 文件内容 (fileContent), 否则从路径 (value) 读取文件;
     * MIME 类型取条目的 mimeType 字段, 为空时回退 application/octet-stream。
     * type=text (默认) 为普通表单字段。
     */
    private RequestBody buildMultipartBody(String bodyContent) throws IOException {
        MultipartBody.Builder builder = new MultipartBody.Builder().setType(MultipartBody.FORM);
        int partCount = 0;
        if (bodyContent != null && !bodyContent.trim().isEmpty()) {
            List<Map<String, String>> parts = objectMapper.readValue(bodyContent,
                    new TypeReference<List<Map<String, String>>>() {});
            for (Map<String, String> part : parts) {
                String key = part.get("key");
                if (key == null || key.trim().isEmpty()) {
                    continue;
                }
                // 跳过 disabled 条目
                String enabledStr = part.get("enabled");
                if (enabledStr != null && !"true".equalsIgnoreCase(enabledStr)) {
                    continue;
                }
                String type = part.get("type");
                if ("file".equalsIgnoreCase(type)) {
                    if (addFileFormDataPart(builder, key, part)) {
                        partCount++;
                    }
                } else {
                    String value = part.get("value");
                    builder.addFormDataPart(key, value != null ? value : "");
                    partCount++;
                }
            }
        }
        // 空 form-data: MultipartBody 要求至少一个 part, 无 part 时返回空 body (等价于空提交)
        if (partCount == 0) {
            return RequestBody.create("", null);
        }
        return builder.build();
    }

    /**
     * 添加文件类型的 form-data part。
     * <p>
     * 优先使用 Base64 编码的文件内容 (fileContent 字段, 解码后发送);
     * 未提供时回退到文件路径 (value 字段, 从磁盘读取)。
     * MIME 类型取条目的 mimeType 字段 (如 "text/plain", "application/pdf"),
     * 为空或非法时回退 application/octet-stream。
     *
     * @return 是否成功加入 part (文件缺失或解码失败时为 false)
     */
    private boolean addFileFormDataPart(MultipartBody.Builder builder, String key, Map<String, String> part) {
        String mimeType = part.get("mimeType");
        MediaType mediaType = (mimeType != null && !mimeType.trim().isEmpty())
                ? MediaType.parse(mimeType.trim())
                : null;
        if (mediaType == null) {
            mediaType = MediaType.parse("application/octet-stream");
        }
        // 1. 优先 Base64 文件内容
        String fileContent = part.get("fileContent");
        if (fileContent != null && !fileContent.trim().isEmpty()) {
            try {
                byte[] bytes = Base64.getDecoder().decode(fileContent.trim());
                String fileName = part.get("fileName");
                if (fileName == null || fileName.trim().isEmpty()) {
                    fileName = key;
                }
                builder.addFormDataPart(key, fileName, RequestBody.create(bytes, mediaType));
                return true;
            } catch (IllegalArgumentException e) {
                log.warn("文件内容 Base64 解码失败 (key={}), 回退文件路径: {}", key, e.getMessage());
            }
        }
        // 2. 回退: 从磁盘路径读取
        String value = part.get("value");
        if (value != null && !value.trim().isEmpty()) {
            File file = new File(value.trim());
            if (file.exists() && file.isFile()) {
                builder.addFormDataPart(key, file.getName(), RequestBody.create(file, mediaType));
                return true;
            }
            log.warn("文件不存在, 跳过该 part (key={}, path={})", key, value);
        }
        return false;
    }

    /**
     * 构建 application/x-www-form-urlencoded 请求体。
     * <p>
     * bodyContent 为 JSON 数组: {@code [{"key":"k1","value":"v1"}]}
     */
    private RequestBody buildFormBody(String bodyContent) throws IOException {
        FormBody.Builder builder = new FormBody.Builder();
        if (bodyContent != null && !bodyContent.trim().isEmpty()) {
            List<Map<String, String>> parts = objectMapper.readValue(bodyContent,
                    new TypeReference<List<Map<String, String>>>() {});
            for (Map<String, String> part : parts) {
                String key = part.get("key");
                if (key != null && !key.trim().isEmpty()) {
                    // 跳过 disabled 条目
                    String enabledStr = part.get("enabled");
                    if (enabledStr != null && !"true".equalsIgnoreCase(enabledStr)) {
                        continue;
                    }
                    String value = part.get("value");
                    builder.add(key, value != null ? value : "");
                }
            }
        }
        return builder.build();
    }

    /**
     * 构建原始文本请求体。
     * <p>
     * Content-Type 优先取 {@link RequestConfig#getRawContentType()};
     * 为空时从 headers 中查找 Content-Type; 仍为空时回退到 {@value #DEFAULT_CONTENT_TYPE}。
     */
    private RequestBody buildRawBody(RequestConfig config, String bodyContent) {
        String contentType = config.getRawContentType();
        if (contentType == null || contentType.trim().isEmpty()) {
            contentType = resolveContentType(config);
        }
        if (contentType == null || contentType.trim().isEmpty()) {
            contentType = DEFAULT_CONTENT_TYPE;
        }
        MediaType mediaType = MediaType.parse(contentType);
        String content = bodyContent != null ? bodyContent : "";
        return RequestBody.create(content, mediaType);
    }

    /**
     * 构建二进制文件请求体。
     * <p>
     * bodyContent 为文件路径, Content-Type 为 application/octet-stream。
     * 文件不存在时抛出 IllegalArgumentException。
     */
    private RequestBody buildBinaryBody(String bodyContent) throws IOException {
        if (bodyContent == null || bodyContent.trim().isEmpty()) {
            throw new IllegalArgumentException("二进制请求体需要指定文件路径");
        }
        File file = new File(bodyContent.trim());
        if (!file.exists() || !file.isFile()) {
            throw new IllegalArgumentException("文件不存在: " + bodyContent);
        }
        return RequestBody.create(file, MediaType.parse("application/octet-stream"));
    }

    /**
     * 从 config headers 中解析 Content-Type。
     * <p>
     * 查找 enabled=true 且 key 为 Content-Type (不区分大小写) 的 header。
     * 未找到时返回默认值 {@value #DEFAULT_CONTENT_TYPE}。
     */
    private String resolveContentType(RequestConfig config) {
        List<KeyValue> headers = config.getHeaders();
        if (headers != null) {
            for (KeyValue header : headers) {
                if (header.isEnabled() && header.getKey() != null
                        && "content-type".equalsIgnoreCase(header.getKey().trim())) {
                    return header.getValue() != null ? header.getValue() : DEFAULT_CONTENT_TYPE;
                }
            }
        }
        return DEFAULT_CONTENT_TYPE;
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

    /**
     * 根据响应头 Content-Encoding 对响应字节做解压 (gzip / deflate)。
     * <p>
     * 由于默认发送 Accept-Encoding: gzip, deflate, 服务端可能返回压缩体, 而 OkHttp 在
     * 透明压缩被手动声明头时不会自动解压, 因此这里自行解压, 保证响应体可读 (修复服务器场景
     * 下 HTML 预览空白问题)。解压失败时返回原始字节, 不影响请求结果展示。
     */
    private byte[] decompressIfNeeded(byte[] bytes, String contentEncoding) {
        if (bytes == null || bytes.length == 0 || contentEncoding == null) {
            return bytes;
        }
        String encoding = contentEncoding.trim().toLowerCase(Locale.ROOT);
        try {
            if ("gzip".equals(encoding)) {
                try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(bytes));
                     ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int read;
                    while ((read = gis.read(buffer)) != -1) {
                        out.write(buffer, 0, read);
                    }
                    return out.toByteArray();
                }
            } else if ("deflate".equals(encoding)) {
                // deflate 可能是 zlib 封装(带 2 字节头)也可能是裸 deflate, 两种都尝试
                byte[] out = inflateDeflate(bytes, false);
                if (out == null) {
                    out = inflateDeflate(bytes, true);
                }
                if (out != null) {
                    return out;
                }
            }
        } catch (IOException e) {
            log.warn("响应体解压失败 ({}), 返回原始字节: {}", encoding, e.getMessage());
        }
        return bytes;
    }

    /**
     * 用 {@link Inflater} 解压 deflate 字节。
     *
     * @param zlib true 表示数据带 zlib 封装, false 表示裸 deflate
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
                    break; // 输入耗尽但未结束 → 数据截断或封装错配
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

    /**
     * 从响应头 Map 中按名称 (忽略大小写) 取值。
     */
    private String getHeaderIgnoreCase(Map<String, String> headers, String name) {
        if (headers == null || name == null) {
            return null;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (name.equalsIgnoreCase(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }

    /**
     * 读取输入流, 限制最大 MAX_RESPONSE_BYTES 字节。
     * <p>
     * 超过限制时截断, 不抛异常。
     *
     * @param inputStream 响应体输入流
     * @return 读取的字节数组 (最多 10MB)
     * @throws IOException 读取失败时
     */
    private byte[] readBodyLimited(InputStream inputStream) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        long total = 0;
        while ((read = inputStream.read(buffer)) != -1) {
            if (total + read > MAX_RESPONSE_BYTES) {
                int toWrite = (int) (MAX_RESPONSE_BYTES - total);
                if (toWrite > 0) {
                    baos.write(buffer, 0, toWrite);
                }
                break;
            }
            baos.write(buffer, 0, read);
            total += read;
        }
        return baos.toByteArray();
    }

    // ==================== 插件模型适配器 ====================
    // Swing 模型类 (com.jcurl.plugin.model.dto.*) 与共享插件模型类 (com.jcurl.plugin.model.dto.*)
    // 字段结构不同, 插件使用共享模型, 这里负责双向转换。
    // 适配器只转换插件需要用到的字段 (method/url/headers/body/statusCode/timing 等)。

    /**
     * Swing 的 bodyType 取值与共享模型不一致: Swing 用 "urlencoded",
     * 共享模型用 "x-www-form-urlencoded"。此处集中做双向映射, 不扩散到 buildBody 各处。
     */
    private static String toSharedBodyType(String swingType) {
        if (swingType == null) {
            return null;
        }
        String t = swingType.trim().toLowerCase(Locale.ROOT);
        if ("urlencoded".equals(t)) {
            return "x-www-form-urlencoded";
        }
        return swingType;
    }

    private static String toSwingBodyType(String sharedType) {
        if (sharedType == null) {
            return null;
        }
        String t = sharedType.trim().toLowerCase(Locale.ROOT);
        if ("x-www-form-urlencoded".equals(t)) {
            return "urlencoded";
        }
        return sharedType;
    }

    /**
     * 由 raw 语言类型推导默认媒体类型 (与 jcurl-core 的 RAW_MEDIA_TYPES 保持一致)。
     */
    private static String rawTypeToMediaType(String rawType) {
        if (rawType == null) {
            return "text/plain; charset=utf-8";
        }
        String t = rawType.trim().toLowerCase(Locale.ROOT);
        if ("json".equals(t)) {
            return "application/json; charset=utf-8";
        }
        if ("xml".equals(t)) {
            return "application/xml; charset=utf-8";
        }
        if ("html".equals(t)) {
            return "text/html; charset=utf-8";
        }
        return "text/plain; charset=utf-8";
    }

    /**
     * 由完整媒体类型字符串推导 raw 语言类型 (json 类→json, xml 类→xml,
     * html 类→html, 其余→text)。
     */
    private static String mediaTypeToRawType(String mediaType) {
        if (mediaType == null) {
            return "text";
        }
        String t = mediaType.toLowerCase(Locale.ROOT);
        int semi = t.indexOf(';');
        String mime = (semi >= 0 ? t.substring(0, semi) : t).trim();
        if (mime.contains("json")) {
            return "json";
        }
        if (mime.contains("xml")) {
            return "xml";
        }
        if (mime.contains("html") || "text/x-c".equals(mime)) {
            return "html";
        }
        return "text";
    }

    /**
     * Swing RequestConfig → 共享 RequestConfig。
     * 转换 method、url、headers、body (type/content/rawType/rawContentType),
     * 以及 per-request 的超时 / resolve / insecure 覆盖字段。
     */
    private com.jcurl.plugin.model.dto.RequestConfig toSharedRequest(RequestConfig swing) {
        com.jcurl.plugin.model.dto.RequestConfig shared = new com.jcurl.plugin.model.dto.RequestConfig();
        shared.setMethod(swing.getMethod());
        shared.setUrl(swing.getUrl());
        // headers: List<KeyValue> → List<Header> (仅复制启用的头, 保留 enabled 与 description)
        if (swing.getHeaders() != null) {
            for (KeyValue h : swing.getHeaders()) {
                if (h.isEnabled()) {
                    shared.getHeaders().add(new com.jcurl.plugin.model.component.Header(
                            h.getKey(), h.getValue(), h.isEnabled()));
                }
            }
        }
        // body: Swing 使用 bodyType/bodyContent/rawContentType 字符串, 共享使用 RequestBody 对象。
        // bodyType 在此做双向映射 (urlencoded ↔ x-www-form-urlencoded), 避免键不一致污染共享模型。
        com.jcurl.plugin.model.component.RequestBody sharedBody = shared.getBody();
        sharedBody.setType(toSharedBodyType(swing.getBodyType()));
        sharedBody.setContent(swing.getBodyContent());
        // 完整媒体类型写入 rawContentType (如 "application/json; charset=utf-8");
        // rawType 仅按语义推导 (json/xml/html/text), 不把完整媒体类型塞进 rawType。
        if (swing.getRawContentType() != null && !swing.getRawContentType().trim().isEmpty()) {
            sharedBody.setRawContentType(swing.getRawContentType().trim());
            sharedBody.setRawType(mediaTypeToRawType(swing.getRawContentType()));
        } else {
            // 未指定媒体类型时保留共享模型默认 rawType (json)
            sharedBody.setRawType("json");
        }
        // per-request 覆盖字段: 仅当 Swing 侧显式设置时写入共享模型
        if (swing.isInsecure()) {
            shared.setInsecure(true);
        }
        if (swing.getConnectTimeoutMs() != null) {
            shared.setConnectTimeoutMs(swing.getConnectTimeoutMs());
        }
        if (swing.getReadTimeoutMs() != null) {
            shared.setReadTimeoutMs(swing.getReadTimeoutMs());
        }
        if (swing.getCallTimeoutMs() != null) {
            shared.setCallTimeoutMs(swing.getCallTimeoutMs());
        }
        if (swing.getResolve() != null && !swing.getResolve().trim().isEmpty()) {
            shared.setResolve(swing.getResolve().trim());
        }
        return shared;
    }

    /**
     * 将插件修改的共享 RequestConfig 应用回 Swing RequestConfig。
     * 主要应用 headers 的变化 (插件最常修改的就是 headers)。
     * <p>
     * headers 按 key (忽略大小写) 做合并: 已存在的行保留其 enabled/description,
     * 仅更新 value; 共享配置中新增的行 append 到末尾; 不丢弃任何已有行。
     * 避免旧实现 "clear + 重新 add" 导致用户禁用的头与描述被销毁 (数据损坏)。
     */
    private void applySharedToSwing(com.jcurl.plugin.model.dto.RequestConfig shared, RequestConfig swing) {
        List<KeyValue> swingHeaders = swing.getHeaders();
        // 以 key (小写) 为索引, 保留原有行的位置与 enabled/description
        Map<String, KeyValue> existingByKey = new java.util.LinkedHashMap<>();
        for (KeyValue kv : swingHeaders) {
            if (kv != null && kv.getKey() != null) {
                existingByKey.put(kv.getKey().trim().toLowerCase(Locale.ROOT), kv);
            }
        }
        for (com.jcurl.plugin.model.component.Header h : shared.getHeaders()) {
            if (h == null || h.getKey() == null) {
                continue;
            }
            String keyLower = h.getKey().trim().toLowerCase(Locale.ROOT);
            KeyValue existing = existingByKey.get(keyLower);
            if (existing != null) {
                // 已有行: 仅更新 value, 保留 enabled/description
                existing.setValue(h.getValue());
            } else {
                // 新增行: append 到末尾
                KeyValue kv = new KeyValue(h.getKey(), h.getValue(), h.getDescription(), h.isEnabled());
                swingHeaders.add(kv);
                existingByKey.put(keyLower, kv);
            }
        }
        // body 内容 (插件可能修改了 raw 文本 / bodyType / 媒体类型)
        com.jcurl.plugin.model.component.RequestBody sharedBody = shared.getBody();
        if (sharedBody.getType() != null) {
            // 反向映射 bodyType (x-www-form-urlencoded → urlencoded)
            swing.setBodyType(toSwingBodyType(sharedBody.getType()));
        }
        if (sharedBody.getContent() != null) {
            swing.setBodyContent(sharedBody.getContent());
        }
        // 媒体类型回填: 优先取共享侧完整媒体类型 rawContentType;
        // 否则由共享侧 rawType 推回默认媒体类型 (避免把 json/xml/html/text 当成完整媒体类型回填)。
        String sharedCt = sharedBody.getRawContentType();
        if (sharedCt != null && !sharedCt.trim().isEmpty()) {
            swing.setRawContentType(sharedCt.trim());
        } else {
            swing.setRawContentType(rawTypeToMediaType(sharedBody.getRawType()));
        }
    }

    /**
     * Swing ResponseData → 共享 ResponseData。
     * 转换 statusCode、statusText、headers、body、contentType、size、error、timing。
     */
    private com.jcurl.plugin.model.dto.ResponseData toSharedResponse(ResponseData swing) {
        com.jcurl.plugin.model.dto.ResponseData shared = new com.jcurl.plugin.model.dto.ResponseData();
        shared.setStatusCode(swing.getStatusCode());
        shared.setStatusText(swing.getStatusText());
        shared.setBody(swing.getResponseBody());
        shared.setSize(swing.getResponseSize());
        shared.setError(swing.getErrorMessage());
        // headers: Map<String,String> → List<Header>
        if (swing.getResponseHeaders() != null) {
            for (Map.Entry<String, String> e : swing.getResponseHeaders().entrySet()) {
                if (e.getKey() != null) {
                    shared.getHeaders().add(new com.jcurl.plugin.model.component.Header(
                            e.getKey(), e.getValue() != null ? e.getValue() : ""));
                }
            }
        }
        // contentType 从响应头推导
        String contentType = getHeaderIgnoreCase(swing.getResponseHeaders(), "Content-Type");
        shared.setContentType(contentType);
        // timing: Swing 各耗时字段 → 共享 TimingMetrics
        com.jcurl.plugin.model.dto.TimingMetrics timing = new com.jcurl.plugin.model.dto.TimingMetrics();
        timing.setTotalMs(swing.getResponseTime());
        timing.setDnsMs(swing.getDnsTime());
        timing.setTcpMs(swing.getTcpConnectTime());
        timing.setTtfbMs(swing.getTtfb());
        shared.setTiming(timing);
        return shared;
    }

    /**
     * 将插件修改的共享 ResponseData 应用回 Swing ResponseData。
     * 应用 headers 与 body 的变化。
     */
    private void applySharedToSwing(com.jcurl.plugin.model.dto.ResponseData shared, ResponseData swing) {
        // headers: List<Header> → Map<String,String>
        swing.getResponseHeaders().clear();
        for (com.jcurl.plugin.model.component.Header h : shared.getHeaders()) {
            if (h.getKey() != null) {
                swing.getResponseHeaders().put(h.getKey(),
                        h.getValue() != null ? h.getValue() : "");
            }
        }
        // body 可能被插件修改
        swing.setResponseBody(shared.getBody());
    }

    /**
     * 单次请求的性能指标采集容器, 由 per-call {@link EventListener} 回调写入,
     * {@link #execute(RequestConfig)} 在请求结束后读取并填充到 {@link ResponseData}。
     * <p>
     * 仅在同步单线程调用场景下使用, 无需同步。
     */
    private static final class Timing {
        /** DNS 解析开始时间戳 (纳秒) */
        long dnsStart;
        /** TCP 连接开始时间戳 (纳秒) */
        long connectStart;
        /** 响应头开始到达时间戳 (纳秒) */
        long firstByteTime;
        /** DNS 解析耗时 (毫秒) */
        long dnsTime;
        /** TCP 连接耗时 (毫秒) */
        long tcpConnectTime;
        /** 首字节时间 TTFB (毫秒) */
        long ttfb;
    }
}
