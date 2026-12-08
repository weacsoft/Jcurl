package com.jcurl.plugin.net;
import java.util.List;

import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 网络工具测试 — DnsLookup / TcpPing / TelnetClient。
 * <p>
 * 不依赖 OkHttp 引擎; TCP 类用例使用本地 TCP 回显服务作为端点。
 */
class NetToolsTest {

    private MockWebServer server;

    @BeforeEach
    void setUp() throws Exception {
        server = new MockWebServer();
        server.start();
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    // ---------- DnsLookup ----------

    @Test
    void shouldResolveLoopback() throws Exception {
        List<DnsLookup.DnsRecord> records = DnsLookup.resolve("localhost");
        assertFalse(records.isEmpty(), "localhost 应至少解析出一条记录");
        boolean anyLoopback = records.stream().anyMatch(r -> r.getAddress().equals("127.0.0.1")
                || r.getAddress().equals("0:0:0:0:0:0:0:1"));
        assertTrue(anyLoopback, "应包含回环地址");
    }

    @Test
    void shouldResolveIpLiteral() throws Exception {
        List<DnsLookup.DnsRecord> records = DnsLookup.resolve("127.0.0.1");
        assertEquals(1, records.size());
        assertEquals("127.0.0.1", records.get(0).getAddress());
        assertEquals("ipv4", records.get(0).family());
    }

    @Test
    void shouldThrowForUnresolvableHost() {
        // 不存在的域名, 触发 UnknownHostException
        assertThrows(java.net.UnknownHostException.class,
                () -> DnsLookup.resolve("jcurl-nonexistent-host.invalid"));
    }

    @Test
    void shouldQueryViaSpecifiedServers() {
        // 指定服务器列表逐一查询: 每个服务器独立成一条结果, 顺序与输入一致
        java.util.List<String> servers = new java.util.ArrayList<>();
        servers.add("8.8.8.8");
        servers.add("1.1.1.1");
        java.util.List<DnsLookup.ServerResult> results =
                DnsLookup.resolveViaServers("example.com", servers, 3000);
        assertEquals(2, results.size(), "结果条数应与服务器数一致");
        assertEquals("8.8.8.8", results.get(0).getServer());
        assertEquals("1.1.1.1", results.get(1).getServer());
        for (DnsLookup.ServerResult r : results) {
            assertNotNull(r.getElapsedMs());
        }
    }

    @Test
    void shouldReturnEmptyForEmptyServerList() {
        java.util.List<DnsLookup.ServerResult> results =
                DnsLookup.resolveViaServers("example.com", new java.util.ArrayList<String>(), 3000);
        assertTrue(results.isEmpty(), "空服务器列表应返回空结果");
    }

    @Test
    void shouldPingLoopback() {
        IcmpPing.PingSummary summary = IcmpPing.ping("127.0.0.1", 2, 1000);
        assertEquals(2, summary.getSent());
        assertTrue(summary.getReceived() >= 0);
    }

    @Test
    void shouldTraceToLoopback() {
        java.util.List<Traceroute.HopResult> hops = Traceroute.trace("127.0.0.1", 4, 1000);
        assertFalse(hops.isEmpty(), "应至少产生一跳");
        assertEquals(1, hops.get(0).getHop(), "首跳应为 1");
    }

    // ---------- TcpPing ----------

    @Test
    void shouldReachOpenPort() {
        // MockWebServer 监听端口即为可达的 TCP 端点
        TcpPing.PingResult result = TcpPing.ping("127.0.0.1", server.getPort(), 3000);
        assertTrue(result.isReachable(), "开放端口应可达: " + result.getError());
        assertTrue(result.getConnectMs() >= 0);
    }

    @Test
    void shouldRejectInvalidPort() {
        TcpPing.PingResult result = TcpPing.ping("127.0.0.1", 0, 3000);
        assertFalse(result.isReachable());
        assertNotNull(result.getError());
    }

    // ---------- TelnetClient ----------

    @Test
    void shouldRunInteractiveLoopUntilQuit() throws Exception {
        try (EchoServer echo = new EchoServer()) {
            TelnetClient.Session session = TelnetClient.connect("127.0.0.1", echo.getPort(), 3000, null);
            try {
                String input = "PING\r\nquit\r\n";
                ByteArrayInputStream fromUser = new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8));
                ByteArrayOutputStream toConsole = new ByteArrayOutputStream();
                TelnetClient.interactiveLoop(session, fromUser, toConsole, 500);
                String console = toConsole.toString("UTF-8");
                assertTrue(console.contains("PING"), "控制台应回显用户输入");
                assertTrue(console.contains("echo: PING"), "应收到服务器回显");
            } finally {
                session.close();
            }
        }
    }

    @Test
    void shouldFailToConnectClosedPort() throws Exception {
        int freePort;
        try (ServerSocket ss = new ServerSocket(0)) {
            freePort = ss.getLocalPort();
        }
        assertThrows(java.io.IOException.class,
                () -> TelnetClient.connect("127.0.0.1", freePort, 1500, null));
    }

    /** 本地 TCP 回显服务: 接收一行后以 "echo: <行>" 回送,并暴露端口 */
    private static class EchoServer implements Closeable {
        private final ServerSocket socket;

        EchoServer() throws IOException {
            this.socket = new ServerSocket(0);
            Thread t = new Thread(() -> {
                try (Socket s = socket.accept()) {
                    InputStream in = s.getInputStream();
                    OutputStream out = s.getOutputStream();
                    ByteArrayOutputStream line = new ByteArrayOutputStream();
                    int b;
                    while ((b = in.read()) != -1) {
                        line.write(b);
                        if (b == '\n') {
                            break;
                        }
                    }
                    String text = line.toString("UTF-8").trim();
                    if (!text.isEmpty()) {
                        out.write(("echo: " + text + "\r\n").getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                } catch (IOException ignored) {
                    // 对端关闭时退出
                }
            });
            t.setDaemon(true);
            t.start();
        }

        int getPort() {
            return socket.getLocalPort();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
