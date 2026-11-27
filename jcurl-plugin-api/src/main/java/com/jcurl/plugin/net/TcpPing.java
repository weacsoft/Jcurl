package com.jcurl.plugin.net;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;

/**
 * TCP 层连通性探测 — 等价于 Windows {@code tcping}。
 * <p>
 * 对指定 主机:端口 发起一次 TCP 三次握手并立即关闭,测量连接建立耗时(RTT)。
 * 与 ICMP ping 不同,它探测的是某个具体端口是否可达,不受 ICMP 防火墙过滤影响。
 */
public final class TcpPing {

    /** 单次 TCP 探测结果 */
    public static class PingResult {
        private final String host;
        private final int port;
        private final boolean reachable;
        /** 连接建立耗时(毫秒),不可达时为 -1 */
        private long connectMs;
        /** 失败原因(不可达时) */
        private String error;

        PingResult(String host, int port, boolean reachable, long connectMs, String error) {
            this.host = host;
            this.port = port;
            this.reachable = reachable;
            this.connectMs = connectMs;
            this.error = error;
        }

        public String getHost() { return host; }
        public int getPort() { return port; }
        public boolean isReachable() { return reachable; }
        public long getConnectMs() { return connectMs; }
        public String getError() { return error; }

        @Override
        public String toString() {
            if (reachable) {
                return host + ":" + port + " 可达, 连接耗时 " + connectMs + " ms";
            }
            return host + ":" + port + " 不可达 — " + error;
        }
    }

    private TcpPing() {}

    /**
     * 单次 TCP 探测。
     *
     * @param host  主机名或 IP
     * @param port  TCP 端口 (1-65535)
     * @param timeoutMs 连接超时毫秒数, &lt;=0 时使用系统默认
     * @return 探测结果
     */
    public static PingResult ping(String host, int port, int timeoutMs) {
        if (host == null || host.trim().isEmpty()) {
            return new PingResult(host, port, false, -1, "主机名为空");
        }
        if (port < 1 || port > 65535) {
            return new PingResult(host, port, false, -1, "端口超出有效范围 (1-65535)");
        }
        try {
            long start = System.nanoTime();
            Socket socket = new Socket();
            try {
                int t = timeoutMs > 0 ? timeoutMs : 5000;
                socket.connect(new InetSocketAddress(host.trim(), port), t);
            } finally {
                closeQuietly(socket);
            }
            long elapsed = (System.nanoTime() - start) / 1_000_000L;
            return new PingResult(host, port, true, elapsed, null);
        } catch (UnknownHostException e) {
            return new PingResult(host, port, false, -1, "主机无法解析: " + e.getMessage());
        } catch (IOException e) {
            return new PingResult(host, port, false, -1, humanize(e));
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
            // 关闭阶段的异常不影响探测结果
        }
    }

    private static String humanize(IOException e) {
        String m = e.getClass().getSimpleName();
        if (e instanceof java.net.SocketTimeoutException) {
            return "连接超时";
        }
        return e.getMessage() != null ? m + ": " + e.getMessage() : m;
    }
}
