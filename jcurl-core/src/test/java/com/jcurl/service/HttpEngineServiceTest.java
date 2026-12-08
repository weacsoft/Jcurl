package com.jcurl.service;
import com.jcurl.testcompat.FilesCompat;
import java.util.List;
import com.jcurl.config.AppContext;
import org.junit.jupiter.api.io.TempDir;

import com.jcurl.plugin.model.component.AuthConfig;
import com.jcurl.plugin.model.component.FormItem;
import com.jcurl.plugin.model.component.QueryParam;
import com.jcurl.plugin.model.component.RequestBody;
import com.jcurl.plugin.model.dto.RequestConfig;
import com.jcurl.plugin.model.dto.ResponseData;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HttpEngineService 测试 — 用 MockWebServer 验证各方法/Body类型/认证/性能指标。
 */
class HttpEngineServiceTest {

    @TempDir
    Path tempDir;

    private HttpEngineService httpEngine;

    private MockWebServer server;

    @BeforeEach
    void setUp() throws IOException {
        httpEngine = AppContext.create(tempDir).getHttpEngineService();
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws IOException {
        server.shutdown();
    }

    @Test
    void shouldSendGetRequestWithQueryParams() throws Exception {
        server.enqueue(new MockResponse().setBody("hello world").setResponseCode(200));

        RequestConfig config = new RequestConfig("GET", server.url("/api/test").toString());
        config.getParams().add(new QueryParam("page", "1"));
        config.getParams().add(new QueryParam("size", "10"));

        ResponseData response = httpEngine.execute(config, "test-get");

        assertEquals(200, response.getStatusCode());
        assertEquals("hello world", response.getBody());
        assertTrue(response.getSize() > 0);

        // 验证收到的请求
        RecordedRequest recorded = server.takeRequest();
        assertEquals("GET", recorded.getMethod());
        assertTrue(recorded.getPath().contains("page=1"));
        assertTrue(recorded.getPath().contains("size=10"));
    }

    // ===== 回归: GUI 双向同步 — query 以 Params 表为唯一权威源 =====

    @Test
    void shouldNotDuplicateQueryParamsFromUrl() throws Exception {
        server.enqueue(new MockResponse().setBody("ok").setResponseCode(200));

        // 模拟 GUI 双向同步: URL 字符串已带 ?dup=1, params 表里又有 dup=1
        RequestConfig config = new RequestConfig("GET", server.url("/api/test?dup=1").toString());
        config.getParams().add(new QueryParam("dup", "1"));

        httpEngine.execute(config, "test-dup");

        RecordedRequest recorded = server.takeRequest();
        // query 只由 params 表重建, 不得与 URL 自带 query 叠加成 dup=1&dup=1
        assertEquals("/api/test?dup=1", recorded.getPath());
    }

    @Test
    void shouldPreferParamsTableValueOverUrlQuery() throws Exception {
        server.enqueue(new MockResponse().setBody("ok").setResponseCode(200));

        // 冲突场景: URL query 里是旧值 page=1, 用户在 Params 表里已改成 page=2
        // (GUI 中表 → URL 的镜像同步会随之更新 URL; 引擎层必须按表发送)
        RequestConfig config = new RequestConfig("GET", server.url("/api/list?page=1").toString());
        config.getParams().add(new QueryParam("page", "2"));

        httpEngine.execute(config, "test-table-wins");

        RecordedRequest recorded = server.takeRequest();
        // 表的值胜出: query 只含一次且为表中的新值
        assertEquals("/api/list?page=2", recorded.getPath());
    }

    // ===== 回归: CLI 路径 params 表为空时, URL 自带 query 必须保留 =====
    // (CLI 不填充 params 表, query 仅存在于 URL 字符串中; 引擎不得丢弃)

    @Test
    void shouldPreserveUrlQueryWhenParamsEmpty() throws Exception {
        server.enqueue(new MockResponse().setBody("ok").setResponseCode(200));

        // CLI 路径: params 表为空, query 只存在于 URL 字符串中
        RequestConfig config = new RequestConfig("GET", server.url("/api/test?keep=1").toString());

        httpEngine.execute(config, "test-cli-query");

        RecordedRequest recorded = server.takeRequest();
        assertEquals("/api/test?keep=1", recorded.getPath());
    }

    // ===== 回归: GET 允许携带 body (构造层验证, 不丢弃) =====

    @Test
    void shouldSendGetWithBody() throws Exception {
        // 构造层验证: GET 带 body 时引擎必须真正构造 body (不丢弃)。
        // OkHttp 4.12.1 的 MockWebServer 服务端会拒绝 GET+body (readRequest 抛
        // IllegalArgumentException), 故不用 execute() 端到端断言, 直接验证
        // buildRequest 产出的 OkHttp Request 保留了 body。
        RequestConfig config = new RequestConfig("GET", "http://127.0.0.1:1/search");
        config.setBody(new RequestBody("raw"));
        config.getBody().setRawType("json");
        config.getBody().setContent("{\"query\":\"all\"}");

        java.lang.reflect.Method m = HttpEngineService.class
                .getDeclaredMethod("buildRequest", RequestConfig.class);
        m.setAccessible(true);
        okhttp3.Request request = (okhttp3.Request) m.invoke(httpEngine, config);

        assertEquals("GET", request.method());
        // GET/HEAD 允许携带 body: body 必须被真正构造 (不能丢弃)
        assertNotNull(request.body(), "GET 请求的 body 不应被丢弃");
        okio.Buffer buf = new okio.Buffer();
        request.body().writeTo(buf);
        assertEquals("{\"query\":\"all\"}", buf.readUtf8());
    }

    @Test
    void shouldSendPostWithRawJsonBody() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"result\":\"ok\"}").setResponseCode(201));

        RequestConfig config = new RequestConfig("POST", server.url("/api/users").toString());
        config.getHeaders().add(new com.jcurl.plugin.model.component.Header("Content-Type", "application/json"));
        config.setBody(new RequestBody("raw"));
        config.getBody().setRawType("json");
        config.getBody().setContent("{\"name\":\"test\",\"age\":18}");

        ResponseData response = httpEngine.execute(config, "test-post-json");

        assertEquals(201, response.getStatusCode());
        assertEquals("{\"result\":\"ok\"}", response.getBody());

        RecordedRequest recorded = server.takeRequest();
        assertEquals("POST", recorded.getMethod());
        assertEquals("{\"name\":\"test\",\"age\":18}", recorded.getBody().readUtf8());
        assertTrue(recorded.getHeader("Content-Type").contains("application/json"));
    }

    @Test
    void shouldSendPostWithFormUrlEncoded() throws Exception {
        server.enqueue(new MockResponse().setBody("created").setResponseCode(200));

        RequestConfig config = new RequestConfig("POST", server.url("/api/form").toString());
        config.setBody(new RequestBody("x-www-form-urlencoded"));
        config.getBody().getFormItems().add(new FormItem("username", "admin"));
        config.getBody().getFormItems().add(new FormItem("password", "123456"));

        ResponseData response = httpEngine.execute(config, "test-form");

        assertEquals(200, response.getStatusCode());

        RecordedRequest recorded = server.takeRequest();
        String body = recorded.getBody().readUtf8();
        assertTrue(body.contains("username=admin"));
        assertTrue(body.contains("password=123456"));
        assertTrue(recorded.getHeader("Content-Type").contains("x-www-form-urlencoded"));
    }

    @Test
    void shouldSendPostWithMultipartFormData() throws Exception {
        server.enqueue(new MockResponse().setBody("uploaded").setResponseCode(200));

        // 创建临时文件用于上传测试
        Path tempFile = Files.createTempFile("test-upload", ".txt");
        FilesCompat.writeString(tempFile, "file content here");

        try {
            RequestConfig config = new RequestConfig("POST", server.url("/api/upload").toString());
            config.setBody(new RequestBody("form-data"));
            config.getBody().getFormItems().add(new FormItem("name", "myfile"));
            config.getBody().getFormItems().add(FormItem.file("file", tempFile.toString()));

            ResponseData response = httpEngine.execute(config, "test-multipart");

            assertEquals(200, response.getStatusCode());

            RecordedRequest recorded = server.takeRequest();
            String body = recorded.getBody().readUtf8();
            assertTrue(body.contains("name=\"name\""));
            assertTrue(body.contains("myfile"));
            assertTrue(body.contains("name=\"file\""));
            assertTrue(body.contains("file content here"));
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void shouldSendPutRequest() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("updated"));

        RequestConfig config = new RequestConfig("PUT", server.url("/api/users/1").toString());
        config.setBody(new RequestBody("raw"));
        config.getBody().setRawType("json");
        config.getBody().setContent("{\"name\":\"updated\"}");

        ResponseData response = httpEngine.execute(config, "test-put");

        assertEquals(200, response.getStatusCode());
        assertEquals("updated", response.getBody());

        RecordedRequest recorded = server.takeRequest();
        assertEquals("PUT", recorded.getMethod());
    }

    @Test
    void shouldSendDeleteRequest() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(204));

        RequestConfig config = new RequestConfig("DELETE", server.url("/api/users/1").toString());

        ResponseData response = httpEngine.execute(config, "test-delete");

        assertEquals(204, response.getStatusCode());

        RecordedRequest recorded = server.takeRequest();
        assertEquals("DELETE", recorded.getMethod());
    }

    @Test
    void shouldApplyBearerTokenAuth() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig("GET", server.url("/api/secure").toString());
        AuthConfig auth = new AuthConfig("bearer");
        auth.setToken("my-secret-token");
        config.setAuth(auth);

        httpEngine.execute(config, "test-bearer");

        RecordedRequest recorded = server.takeRequest();
        assertEquals("Bearer my-secret-token", recorded.getHeader("Authorization"));
    }

    @Test
    void shouldApplyBasicAuth() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig("GET", server.url("/api/secure").toString());
        AuthConfig auth = new AuthConfig("basic");
        auth.setUsername("admin");
        auth.setPassword("pass123");
        config.setAuth(auth);

        httpEngine.execute(config, "test-basic");

        RecordedRequest recorded = server.takeRequest();
        String expected = "Basic " + Base64.getEncoder().encodeToString("admin:pass123".getBytes());
        assertEquals(expected, recorded.getHeader("Authorization"));
    }

    @Test
    void shouldApplyApiKeyInHeader() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig("GET", server.url("/api/secure").toString());
        AuthConfig auth = new AuthConfig("apikey");
        auth.setKey("X-API-Key");
        auth.setValue("key123");
        auth.setAddTo("header");
        config.setAuth(auth);

        httpEngine.execute(config, "test-apikey-header");

        RecordedRequest recorded = server.takeRequest();
        assertEquals("key123", recorded.getHeader("X-API-Key"));
    }

    @Test
    void shouldApplyApiKeyInQuery() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(200).setBody("ok"));

        RequestConfig config = new RequestConfig("GET", server.url("/api/secure").toString());
        AuthConfig auth = new AuthConfig("apikey");
        auth.setKey("api_key");
        auth.setValue("querykey456");
        auth.setAddTo("query");
        config.setAuth(auth);

        httpEngine.execute(config, "test-apikey-query");

        RecordedRequest recorded = server.takeRequest();
        assertTrue(recorded.getPath().contains("api_key=querykey456"));
    }

    @Test
    void shouldCollectTimingMetrics() throws Exception {
        server.enqueue(new MockResponse().setBody("timing test").setResponseCode(200));

        RequestConfig config = new RequestConfig("GET", server.url("/api/test").toString());

        ResponseData response = httpEngine.execute(config, "test-timing");

        assertNotNull(response.getTiming());
        assertTrue(response.getTiming().getTotalMs() >= 0, "总耗时应 >= 0");
        assertTrue(response.getTiming().getTtfbMs() >= 0, "TTFB 应 >= 0");
    }

    @Test
    void shouldHandleErrorResponse() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(500).setBody("Internal Server Error"));

        RequestConfig config = new RequestConfig("GET", server.url("/api/error").toString());

        ResponseData response = httpEngine.execute(config, "test-error");

        assertEquals(500, response.getStatusCode());
        assertEquals("Internal Server Error", response.getBody());
        // 5xx 视为失败(isSuccess 口径: 2xx-3xx 为成功)
        assertFalse(response.isSuccess());
    }

    @Test
    void shouldHandleConnectionFailure() throws Exception {
        // 关闭服务器后请求,模拟连接失败
        int port = server.getPort();
        server.shutdown();

        RequestConfig config = new RequestConfig("GET", "http://127.0.0.1:" + port + "/api/test");

        ResponseData response = httpEngine.execute(config, "test-failure");

        assertNotNull(response.getError());
        assertFalse(response.isSuccess());
    }

    @Test
    void shouldParseResponseHeaders() throws Exception {
        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setBody("ok")
                .setHeader("Content-Type", "application/json; charset=utf-8")
                .setHeader("X-Custom-Header", "custom-value"));

        RequestConfig config = new RequestConfig("GET", server.url("/api/test").toString());

        ResponseData response = httpEngine.execute(config, "test-headers");

        assertEquals(200, response.getStatusCode());
        assertTrue(response.getHeaders().size() >= 2);
        boolean foundCustom = response.getHeaders().stream()
                .anyMatch(h -> "X-Custom-Header".equals(h.getKey()) && "custom-value".equals(h.getValue()));
        assertTrue(foundCustom, "应能解析自定义响应头");
        assertTrue(response.getContentType().contains("application/json"));
    }

    @Test
    void shouldCancelRequest() throws Exception {
        // 不 enqueue 任何响应,MockWebServer 会让请求一直等待,确保取消时请求仍在进行中
        RequestConfig config = new RequestConfig("GET", server.url("/api/slow").toString());

        // 异步发起请求
        java.util.concurrent.CompletableFuture<ResponseData> future = httpEngine.executeAsync(config, "test-cancel");

        // 等待确保请求已发出并在进行中
        Thread.sleep(500);

        // 取消请求
        boolean cancelled = httpEngine.cancel("test-cancel");
        assertTrue(cancelled, "应能取消进行中的请求");

        ResponseData response = future.get(5, TimeUnit.SECONDS);
        assertTrue(response.isCancelled(), "响应应标记为已取消");
    }

    // ==================== 新增: 按请求配置 / 网络工具 ====================

    @Test
    void shouldSetFinalUrlAfterRedirect() throws Exception {
        // 302 → /api/landed,验证 finalUrl 记录重定向链末端
        server.enqueue(new MockResponse()
                .setResponseCode(302)
                .setHeader("Location", "/api/landed"));
        server.enqueue(new MockResponse().setResponseCode(200).setBody("landed"));

        RequestConfig config = new RequestConfig("GET", server.url("/api/start").toString());
        config.setFollowRedirects(true);

        ResponseData response = httpEngine.execute(config, "test-redirect");

        assertEquals(200, response.getStatusCode());
        assertEquals("landed", response.getBody());
        assertNotNull(response.getFinalUrl(), "finalUrl 应被设置");
        assertTrue(response.getFinalUrl().endsWith("/api/landed"),
                "finalUrl 应为重定向后地址, 实际: " + response.getFinalUrl());
    }

    @Test
    void shouldApplyPerRequestCallTimeout() throws Exception {
        // 服务端延迟 5s 返回, 但调用整体超时设为 800ms, 应触发超时错误
        server.enqueue(new MockResponse().setResponseCode(200)
                .setBody("slow")
                .setBodyDelay(5, TimeUnit.SECONDS));

        RequestConfig config = new RequestConfig("GET", server.url("/api/slow").toString());
        config.setCallTimeoutMs(800);

        ResponseData response = httpEngine.execute(config, "test-timeout");

        assertNotNull(response.getError(), "整体超时应产生错误");
        assertFalse(response.isSuccess());
    }

    @Test
    void shouldHonorMultipartFileMimeType() throws Exception {
        server.enqueue(new MockResponse().setBody("ok").setResponseCode(200));

        Path tempFile = Files.createTempFile("test-img", ".png");
        FilesCompat.writeString(tempFile, "fake-png-bytes");
        try {
            RequestConfig config = new RequestConfig("POST", server.url("/api/upload").toString());
            config.setBody(new RequestBody("form-data"));
            // 指定 image/png MIME
            config.getBody().getFormItems().add(FormItem.file("image", tempFile.toString(), "image/png"));

            httpEngine.execute(config, "test-mime");

            RecordedRequest recorded = server.takeRequest();
            String body = recorded.getBody().readUtf8();
            assertTrue(body.contains("Content-Type: image/png"),
                    "multipart 文件部分应使用指定 MIME, 实际: " + body);
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    void shouldParseResolvePinning() throws Exception {
        // 验证 dnsFor 对匹配的 host 返回固定地址 (IPv4)
        okhttp3.Dns dns = HttpEngineService.dnsFor("example.com:443:127.0.0.1");
        assertNotNull(dns);
        java.util.List<java.net.InetAddress> pinned = dns.lookup("example.com");
        assertEquals(1, pinned.size());
        assertEquals("127.0.0.1", pinned.get(0).getHostAddress());
        // 未匹配的主机名回退系统解析
        assertNotNull(dns.lookup("other.com"));
    }

    @Test
    void shouldParseBracketedIpv6Resolve() throws Exception {
        // IPv6 地址须使用方括号; 匹配主机名返回钉住地址
        okhttp3.Dns dns = HttpEngineService.dnsFor("localhost:80:[::1]");
        assertNotNull(dns);
        java.util.List<java.net.InetAddress> pinned = dns.lookup("localhost");
        assertEquals(1, pinned.size());
        // getHostAddress 返回展开形式
        assertEquals("0:0:0:0:0:0:0:1", pinned.get(0).getHostAddress());
    }

    @Test
    void shouldRejectMalformedResolve() {
        assertThrows(IllegalArgumentException.class, () -> HttpEngineService.dnsFor("not-a-resolve"));
        // 端口段非法
        assertThrows(IllegalArgumentException.class,
                () -> HttpEngineService.dnsFor("example.com:abc:127.0.0.1"));
        // 未用方括号包裹的裸 IPv6 (含冒号, 无法可靠切分)
        assertThrows(IllegalArgumentException.class,
                () -> HttpEngineService.dnsFor("example.com:443:2001:db8::1"));
        // 缺少 address 段
        assertThrows(IllegalArgumentException.class,
                () -> HttpEngineService.dnsFor("example.com:443"));
    }

    // ===== 回归: deflate 两种封装 (zlib 与裸 deflate) 都必须能解压 =====

    @Test
    void shouldDecompressDeflateZlib() throws Exception {
        String originalBody = "<html><body>zlib-deflate</body></html>";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.DeflaterOutputStream dos = new java.util.zip.DeflaterOutputStream(bos)) {
            dos.write(originalBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] zlib = bos.toByteArray();

        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Encoding", "deflate")
                .setHeader("Content-Type", "text/html")
                .setBody(new okio.Buffer().write(zlib)));

        ResponseData response = httpEngine.execute(new RequestConfig("GET", server.url("/zlib").toString()), "test");
        assertEquals(200, response.getStatusCode());
        assertEquals(originalBody, response.getBody());
    }

    @Test
    void shouldDecompressDeflateRaw() throws Exception {
        String originalBody = "<html><body>raw-deflate</body></html>";
        // Java 8 没有 Deflater(boolean nowrap); 用标准 Deflater(zlib) 输出, 再剥掉 2 字节头 + 4 字节 Adler-32 校验得到裸 deflate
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
        // 校验 zlib 封装完整 (首字节 0x78 = CM 8 + CINFO 7; 末尾 4 字节为 Adler-32)
        assertEquals((byte) 0x78, zlibBytes[0], "zlib 头 CMF 应为 0x78");
        byte[] raw = new byte[zlibBytes.length - 6];
        System.arraycopy(zlibBytes, 2, raw, 0, raw.length);

        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Encoding", "deflate")
                .setHeader("Content-Type", "text/html")
                .setBody(new okio.Buffer().write(raw)));

        ResponseData response = httpEngine.execute(new RequestConfig("GET", server.url("/raw").toString()), "test");
        assertEquals(200, response.getStatusCode());
        assertEquals(originalBody, response.getBody());
    }

    @Test
    void shouldDecompressGzip() throws Exception {
        String originalBody = "<html><body>gzip-body</body></html>";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (java.util.zip.GZIPOutputStream gos = new java.util.zip.GZIPOutputStream(bos)) {
            gos.write(originalBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        byte[] gz = bos.toByteArray();

        server.enqueue(new MockResponse()
                .setResponseCode(200)
                .setHeader("Content-Encoding", "gzip")
                .setHeader("Content-Type", "text/html")
                .setBody(new okio.Buffer().write(gz)));

        ResponseData response = httpEngine.execute(new RequestConfig("GET", server.url("/gz").toString()), "test");
        assertEquals(200, response.getStatusCode());
        assertEquals(originalBody, response.getBody());
    }

    // ===== 回归: URL fragment 不随请求发送 (RFC 3986 / curl 行为) =====

    @Test
    void shouldStripFragmentFromRequestLine() throws Exception {
        server.enqueue(new MockResponse().setBody("ok").setResponseCode(200));

        // URL 带 fragment: #frag 是客户端片段, 不应出现在请求行
        RequestConfig config = new RequestConfig("GET", server.url("/api/test?a=1").toString() + "#frag");
        ResponseData response = httpEngine.execute(config, "test-fragment");

        assertEquals(200, response.getStatusCode());
        RecordedRequest recorded = server.takeRequest();
        assertFalse(recorded.getPath().contains("#"),
                "请求行不应包含 fragment: " + recorded.getPath());
        assertTrue(recorded.getPath().contains("/api/test?a=1"),
                "query 应原样保留: " + recorded.getPath());
    }

    @Test
    void shouldStripFragmentWhenParamsTableHasEntries() throws Exception {
        server.enqueue(new MockResponse().setBody("ok").setResponseCode(200));

        // 参数表非空时重建 query, fragment 同样应被剥离
        RequestConfig config = new RequestConfig("GET", server.url("/api/test?old=1").toString() + "#frag");
        config.getParams().add(new QueryParam("new", "2"));
        ResponseData response = httpEngine.execute(config, "test-fragment-params");

        assertEquals(200, response.getStatusCode());
        RecordedRequest recorded = server.takeRequest();
        assertFalse(recorded.getPath().contains("#"),
                "请求行不应包含 fragment: " + recorded.getPath());
        assertTrue(recorded.getPath().contains("new=2"),
                "应以参数表重建 query: " + recorded.getPath());
    }
}
