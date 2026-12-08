package com.jcurl.service;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcurl.model.AuthConfig;
import com.jcurl.model.KeyValue;
import com.jcurl.model.dto.RequestConfig;
import com.jcurl.model.dto.ResponseData;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HttpEngineService 单元测试。
 * <p>
 * 使用 MockWebServer 模拟 HTTP 服务器, 验证请求构建和响应处理。
 * HttpEngineService 直接 new 创建实例, 纯 JUnit 5 单元测试。
 */
class HttpEngineServiceTest {

    private MockWebServer mockWebServer;
    private HttpEngineService service;

    @BeforeEach
    void setUp() throws IOException {
        mockWebServer = new MockWebServer();
        mockWebServer.start();
        service = new HttpEngineService(new ObjectMapper(), null, new CookieService(), null);
    }

    @AfterEach
    void tearDown() throws IOException {
        mockWebServer.shutdown();
    }

    @Test
    void shouldSendGetRequest() {
        String responseBody = "{\"message\":\"hello\"}";
        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Type", "application/json")
                .setBody(responseBody));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());

        ResponseData response = service.execute(config);

        assertThat(response.getStatusCode()).isEqualTo(200);
        assertThat(response.getStatusText()).isEqualTo("OK");
        assertThat(response.getResponseBody()).isEqualTo(responseBody);
        assertThat(response.getResponseTime()).isGreaterThan(0L);
        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getResponseHeaders()).containsKey("Content-Type");
    }

    @Test
    void shouldSendPostRequestWithRawBody() throws Exception {
        String jsonBody = "{\"name\":\"test\",\"value\":123}";
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("{}"));

        RequestConfig config = new RequestConfig();
        config.setMethod("POST");
        config.setUrl(mockWebServer.url("/").toString());
        config.setBodyType("raw");
        config.setBodyContent(jsonBody);

        ResponseData response = service.execute(config);

        assertThat(response.getStatusCode()).isEqualTo(200);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        assertThat(recordedRequest.getMethod()).isEqualTo("POST");
        assertThat(recordedRequest.getBody().readUtf8()).isEqualTo(jsonBody);
        assertThat(recordedRequest.getHeader("Content-Type")).contains("application/json");
    }

    @Test
    void shouldSendGetWithQueryParams() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        config.setParams(Arrays.asList(
                new KeyValue("foo", "bar", null, true),
                new KeyValue("disabled", "value", null, false),
                new KeyValue("baz", "qux", null, true)
        ));

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        assertThat(recordedRequest.getPath()).contains("foo=bar");
        assertThat(recordedRequest.getPath()).contains("baz=qux");
        assertThat(recordedRequest.getPath()).doesNotContain("disabled");
    }

    @Test
    void shouldSendWithHeaders() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        config.setHeaders(Arrays.asList(
                new KeyValue("X-Custom-Header", "custom-value", null, true),
                new KeyValue("X-Disabled", "no", null, false)
        ));

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        assertThat(recordedRequest.getHeader("X-Custom-Header")).isEqualTo("custom-value");
        assertThat(recordedRequest.getHeader("X-Disabled")).isNull();
    }

    @Test
    void shouldSendWithBasicAuth() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        AuthConfig auth = new AuthConfig();
        auth.setType("basic");
        auth.setBasicUsername("user");
        auth.setBasicPassword("pass");
        config.setAuth(auth);

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        assertThat(recordedRequest.getHeader("Authorization")).startsWith("Basic ");
    }

    @Test
    void shouldSendWithBearerToken() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        AuthConfig auth = new AuthConfig();
        auth.setType("bearer");
        auth.setBearerToken("my-token");
        config.setAuth(auth);

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        assertThat(recordedRequest.getHeader("Authorization")).isEqualTo("Bearer my-token");
    }

    @Test
    void shouldHandleNotFoundError() {
        mockWebServer.enqueue(new MockResponse().setResponseCode(404).setBody("Not Found"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());

        ResponseData response = service.execute(config);

        assertThat(response.getStatusCode()).isEqualTo(404);
        assertThat(response.isSuccess()).isFalse();
        assertThat(response.getResponseBody()).isEqualTo("Not Found");
        assertThat(response.getErrorMessage()).isNull();
    }

    @Test
    void shouldHandleConnectionError() {
        String url = mockWebServer.url("/").toString();
        try {
            mockWebServer.shutdown();
        } catch (IOException e) {
            // 忽略关闭异常
        }

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(url);

        ResponseData response = service.execute(config);

        assertThat(response.getStatusCode()).isEqualTo(0);
        assertThat(response.getErrorMessage()).isNotEmpty();
        assertThat(response.isSuccess()).isFalse();
    }

    @Test
    void shouldSendFormUrlencodedBody() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("POST");
        config.setUrl(mockWebServer.url("/").toString());
        config.setBodyType("urlencoded");
        config.setBodyContent("[{\"key\":\"name\",\"value\":\"john\"},{\"key\":\"age\",\"value\":\"30\"}]");

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        String body = recordedRequest.getBody().readUtf8();
        assertThat(body).contains("name=john");
        assertThat(body).contains("age=30");
        assertThat(recordedRequest.getHeader("Content-Type"))
                .contains("application/x-www-form-urlencoded");
    }

    @Test
    void shouldApplyApiKeyToHeader() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        AuthConfig auth = new AuthConfig();
        auth.setType("apikey");
        auth.setApiKeyName("X-Api-Key");
        auth.setApiKeyValue("secret-key");
        auth.setApiKeyIn("header");
        config.setAuth(auth);

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        assertThat(recordedRequest.getHeader("X-Api-Key")).isEqualTo("secret-key");
    }

    @Test
    void shouldApplyApiKeyToQuery() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        AuthConfig auth = new AuthConfig();
        auth.setType("apikey");
        auth.setApiKeyName("api_key");
        auth.setApiKeyValue("query-secret");
        auth.setApiKeyIn("query");
        config.setAuth(auth);

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        assertThat(recordedRequest.getPath()).contains("api_key=query-secret");
    }

    // ===== 回归: GUI 双向同步 — query 以 Params 表为唯一权威源 =====

    @Test
    void shouldNotDuplicateQueryParamsFromUrl() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        // 模拟 GUI 双向同步: URL 字符串已带 ?dup=1, params 表里又有 dup=1
        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/api/test?dup=1").toString());
        config.setParams(Arrays.asList(new KeyValue("dup", "1", "", true)));

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        // query 只由 params 表重建, 不得叠加成 dup=1&dup=1
        assertThat(recordedRequest.getPath()).isEqualTo("/api/test?dup=1");
    }

    @Test
    void shouldPreferParamsTableValueOverUrlQuery() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        // 冲突场景: URL query 里是旧值 page=1, 用户在 Params 表里已改成 page=2
        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/api/list?page=1").toString());
        config.setParams(Arrays.asList(new KeyValue("page", "2", "", true)));

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        // 表的值胜出: query 只含一次且为表中的新值
        assertThat(recordedRequest.getPath()).isEqualTo("/api/list?page=2");
    }

    // ===== 新增: 验证默认头自动带上 (问题1/3) =====

    @Test
    void shouldSendDefaultHeadersAutomatically() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        // 不设置任何 header

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        // 5 个静态默认头应自动带上
        assertThat(recordedRequest.getHeader("Accept")).isEqualTo("*/*");
        assertThat(recordedRequest.getHeader("User-Agent")).isEqualTo("Jcurl/0.1");
        assertThat(recordedRequest.getHeader("Accept-Encoding")).isEqualTo("gzip, deflate");
        assertThat(recordedRequest.getHeader("Accept-Language")).isEqualTo("zh-CN,zh;q=0.9");
        assertThat(recordedRequest.getHeader("Cache-Control")).isEqualTo("no-cache");
    }

    // ===== 新增: 用户同名头覆盖默认头 (问题3) =====

    @Test
    void shouldUserHeaderOverrideDefault() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        config.setHeaders(Arrays.asList(
                new KeyValue("User-Agent", "MyApp/2.0", null, true)
        ));

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        // 用户自定义 User-Agent 应覆盖默认值
        assertThat(recordedRequest.getHeader("User-Agent")).isEqualTo("MyApp/2.0");
        // 其他默认头仍应存在
        assertThat(recordedRequest.getHeader("Accept")).isEqualTo("*/*");
    }

    // ===== GET 携带 body: 测试工具特例, 通过反射放行 (不丢弃) =====
    // 构造层验证: MockWebServer 服务端拒绝 GET+body (readRequest 抛
    // IllegalArgumentException), 故端到端走不通; 真实服务端大多忽略 GET body
    // 并正常响应, 抓包可见 Content-Length 已随请求发出。

    @Test
    void shouldSendGetWithBody() throws Exception {
        // 构造层验证: GET 带 body 时引擎必须真正构造 body (不丢弃)。
        // OkHttp 4.12.1 的 MockWebServer 服务端会拒绝 GET+body (readRequest 抛
        // IllegalArgumentException), 故不用 execute() 端到端, 直接验证 buildRequest
        // 产出的 OkHttp Request 保留了 body。
        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl("http://127.0.0.1:1/search");
        config.setBodyType("raw");
        config.setBodyContent("{\"query\":\"all\"}");

        java.lang.reflect.Method m = HttpEngineService.class
                .getDeclaredMethod("buildRequest",
                        RequestConfig.class, String.class, String.class);
        m.setAccessible(true);
        okhttp3.Request request = (okhttp3.Request) m.invoke(service, config, "GET",
                config.getUrl());

        assertThat(request.method()).isEqualTo("GET");
        // GET/HEAD 允许携带 body: body 必须被真正构造 (不能丢弃)
        assertThat(request.body()).isNotNull();
        okio.Buffer buf = new okio.Buffer();
        request.body().writeTo(buf);
        assertThat(buf.readUtf8()).isEqualTo("{\"query\":\"all\"}");
    }

    // ===== 新增: 空 form-data 提交 (问题5) =====

    @Test
    void shouldSendEmptyFormData() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("POST");
        config.setUrl(mockWebServer.url("/upload").toString());
        config.setBodyType("form-data");
        config.setBodyContent("[]"); // 空 form

        ResponseData response = service.execute(config);

        // 空 form-data 应允许提交 (不抛异常), 等价于空提交
        assertThat(response.isSuccess()).isTrue();
        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        assertThat(recordedRequest.getMethod()).isEqualTo("POST");
    }

    // ===== 新增: gzip 响应解压 (问题6) =====

    @Test
    void shouldDecompressGzipResponse() throws Exception {
        String originalBody = "<html><body><h1>Hello Server</h1></body></html>";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gos = new java.util.zip.GZIPOutputStream(bos)) {
            gos.write(originalBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] gzipped = bos.toByteArray();

        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Encoding", "gzip")
                .setHeader("Content-Type", "text/html")
                .setBody(new okio.Buffer().write(gzipped)));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/page").toString());

        ResponseData response = service.execute(config);

        assertThat(response.isSuccess()).isTrue();
        // 解压后应得到原始 HTML
        assertThat(response.getResponseBody()).isEqualTo(originalBody);
    }

    // ===== 新增: requestUrl 被记录到响应 (问题6基础) =====

    @Test
    void shouldRecordRequestUrl() {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        String url = mockWebServer.url("/api/test?key=val").toString();
        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(url);

        ResponseData response = service.execute(config);

        assertThat(response.getRequestUrl()).isEqualTo(url);
    }

    // ===== 新增: 用户自定义 Authorization 不被认证覆盖 (问题4) =====

    @Test
    void shouldNotOverrideManualAuthHeader() throws Exception {
        mockWebServer.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/").toString());
        // 用户手动设置 Authorization
        config.setHeaders(Arrays.asList(
                new KeyValue("Authorization", "Bearer manual-token", null, true)
        ));
        AuthConfig auth = new AuthConfig();
        auth.setType("bearer");
        auth.setBearerToken("auto-token");
        config.setAuth(auth);

        service.execute(config);

        RecordedRequest recordedRequest = mockWebServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(recordedRequest).isNotNull();
        // 应保留用户手动设置的头, 不被自动认证覆盖
        assertThat(recordedRequest.getHeader("Authorization")).isEqualTo("Bearer manual-token");
    }

    // ===== 新增: --resolve 自定义 DNS (此前实现存在解析 bug, 补测试) =====

    @Test
    void shouldBuildResolveDnsIpv4() throws Exception {
        // 回归: 此前 buildResolveDns 对所有合法值都抛异常 (host 吞并了端口段)
        okhttp3.Dns dns = HttpEngineService.buildResolveDns("example.com:443:127.0.0.1");
        java.util.List<java.net.InetAddress> pinned = dns.lookup("example.com");
        assertThat(pinned).hasSize(1);
        assertThat(pinned.get(0).getHostAddress()).isEqualTo("127.0.0.1");
    }

    @Test
    void shouldBuildResolveDnsIpv6Bracketed() throws Exception {
        okhttp3.Dns dns = HttpEngineService.buildResolveDns("localhost:80:[::1]");
        java.util.List<java.net.InetAddress> pinned = dns.lookup("localhost");
        assertThat(pinned).hasSize(1);
        // getHostAddress 返回展开形式
        assertThat(pinned.get(0).getHostAddress()).isEqualTo("0:0:0:0:0:0:0:1");
    }

    @Test
    void shouldRejectMalformedResolveDns() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> HttpEngineService.buildResolveDns("not-a-resolve"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> HttpEngineService.buildResolveDns("example.com:443:2001:db8::1"));
    }

    // ===== 新增: deflate 两种封装 (zlib 与裸 deflate) =====

    @Test
    void shouldDecompressDeflateZlib() throws Exception {
        // deflate 带 zlib 封装 (常见于部分中间件)
        String originalBody = "<html><body>zlib-deflate</body></html>";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream dos = new java.util.zip.DeflaterOutputStream(bos)) {
            dos.write(originalBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] zlib = bos.toByteArray();

        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Encoding", "deflate")
                .setHeader("Content-Type", "text/html")
                .setBody(new okio.Buffer().write(zlib)));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/zlib").toString());

        ResponseData response = service.execute(config);
        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getResponseBody()).isEqualTo(originalBody);
    }

    @Test
    void shouldDecompressDeflateRaw() throws Exception {
        // 裸 deflate (无 zlib 头): Java 8 没有 Deflater(boolean nowrap), 用标准 Deflater 再剥头
        String originalBody = "<html><body>raw-deflate</body></html>";
        java.io.ByteArrayOutputStream zlibOut = new java.io.ByteArrayOutputStream();
        java.util.zip.Deflater d = new java.util.zip.Deflater();
        d.setInput(originalBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        d.finish();
        byte[] tmp = new byte[4096];
        int n;
        while ((n = d.deflate(tmp)) > 0) {
            zlibOut.write(tmp, 0, n);
        }
        d.end();
        byte[] zlibBytes = zlibOut.toByteArray();
        byte[] raw = new byte[zlibBytes.length - 6];
        System.arraycopy(zlibBytes, 2, raw, 0, raw.length);

        mockWebServer.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Encoding", "deflate")
                .setHeader("Content-Type", "text/html")
                .setBody(new okio.Buffer().write(raw)));

        RequestConfig config = new RequestConfig();
        config.setMethod("GET");
        config.setUrl(mockWebServer.url("/raw").toString());

        ResponseData response = service.execute(config);
        assertThat(response.isSuccess()).isTrue();
        assertThat(response.getResponseBody()).isEqualTo(originalBody);
    }
}
