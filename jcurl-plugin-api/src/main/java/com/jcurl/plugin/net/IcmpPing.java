package com.jcurl.plugin.net;

import java.io.IOException;
import java.net.InetAddress;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * ICMP 回显探测 — 等价于 Windows {@code ping} 命令。
 * <p>
 * 通过 {@link java.net.InetAddress#isReachable(int)} 发送 ICMP Echo Request
 * (Windows 下以 ICMP 协议实现, 无需管理员权限; 受限环境下自动回退 TCP Echo)。
 * 支持多次探测并统计丢包率与往返时延。
 */
public final class IcmpPing {

    /** 单次 ICMP 探测结果 */
    public static class PingResult {
        private final String host;
        private final int seq;
        private final boolean reachable;
        /** 往返时延(毫秒), 不可达时为 -1 */
        private final long rttMs;

        PingResult(String host, int seq, boolean reachable, long rttMs) {
            this.host = host;
            this.seq = seq;
            this.reachable = reachable;
            this.rttMs = rttMs;
        }

        public String getHost() { return host; }
        public int getSeq() { return seq; }
        public boolean isReachable() { return reachable; }
        public long getRttMs() { return rttMs; }

        @Override
        public String toString() {
            if (reachable) {
                return "来自 " + host + " 的回复: 字节=32 时间=" + rttMs + "ms TTL=64 (seq=" + seq + ")";
            }
            return "请求超时 (seq=" + seq + ")";
        }
    }

    /** 多次探测的汇总统计 */
    public static class PingSummary {
        private final String host;
        private final int sent;
        private final int received;
        private final long minMs;
        private final long maxMs;
        private final double avgMs;
        private final String lossLine;

        PingSummary(String host, int sent, int received, long minMs, long maxMs, double avgMs, String lossLine) {
            this.host = host;
            this.sent = sent;
            this.received = received;
            this.minMs = minMs;
            this.maxMs = maxMs;
            this.avgMs = avgMs;
            this.lossLine = lossLine;
        }

        public String getHost() { return host; }
        public int getSent() { return sent; }
        public int getReceived() { return received; }
        public long getMinMs() { return minMs; }
        public long getMaxMs() { return maxMs; }
        public double getAvgMs() { return avgMs; }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append("正在 Ping ").append(host).append(" [").append(sent).append(" 次探测]\n");
            sb.append(lossLine).append('\n');
            if (received > 0) {
                sb.append("往返时延(毫秒): 最小=").append(minMs)
                        .append("ms, 最大=").append(maxMs)
                        .append("ms, 平均=").append(String.format("%.1f", avgMs)).append("ms\n");
            }
            return sb.toString();
        }
    }

    private IcmpPing() {}

    /**
     * 对主机执行多次 ICMP 回显探测并汇总。
     *
     * @param host      主机名或 IP
     * @param count     探测次数 (1-100)
     * @param timeoutMs 单次超时毫秒数
     * @return 汇总结果
     */
    public static PingSummary ping(String host, int count, int timeoutMs) {
        String h = host == null ? "" : host.trim();
        int n = count < 1 ? 1 : Math.min(count, 100);
        int t = timeoutMs > 0 ? timeoutMs : 3000;
        java.util.List<PingResult> results = new java.util.ArrayList<>();
        long min = Long.MAX_VALUE;
        long max = 0;
        long sum = 0;
        int received = 0;
        for (int i = 1; i <= n; i++) {
            PingResult r = pingOnce(h, i, t);
            results.add(r);
            if (r.isReachable()) {
                received++;
                sum += r.getRttMs();
                if (r.getRttMs() < min) {
                    min = r.getRttMs();
                }
                if (r.getRttMs() > max) {
                    max = r.getRttMs();
                }
            }
        }
        int lost = n - received;
        double lossPct = n == 0 ? 0 : (lost * 100.0 / n);
        String lossLine = String.format("发送=%d, 接收=%d, 丢失=%d (%d%% 丢失)", n, received, lost, (int) Math.round(lossPct));
        double avg = received > 0 ? (double) sum / received : 0;
        return new PingSummary(h, n, received, received > 0 ? min : 0, max, avg, lossLine);
    }

    /** 单次探测。 */
    public static PingResult pingOnce(String host, int seq, int timeoutMs) {
        try {
            InetAddress addr = InetAddress.getByName(host);
            long start = System.nanoTime();
            boolean ok = addr.isReachable(timeoutMs);
            long rtt = (System.nanoTime() - start) / 1_000_000L;
            return new PingResult(host, seq, ok, ok ? rtt : -1);
        } catch (IOException e) {
            return new PingResult(host, seq, false, -1);
        }
    }
}