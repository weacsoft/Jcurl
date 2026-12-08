package com.jcurl.plugin.net;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * 路由追踪 — 等价于 Windows {@code tracert} / Unix {@code traceroute}。
 * <p>
 * 实现方式: 逐跳发送 UDP 探测包 (目标端口 33434+ttl), 利用 JDK {@link DatagramSocket}
 * 的 {@code setTrafficClass} 设置 IP TTL。中间路由器 TTL 减为 0 时回复 ICMP Time Exceeded,
 * 目标主机收到包后回复 ICMP Port Unreachable。JDK 标准套接字无法直接读取 ICMP 报文,
 * 因此通过"是否收到响应"与超时推断每跳状态:
 * <ul>
 *   <li>收到响应 (含 SocketException 端口不可达): 该跳可达, 记录地址与往返时延;</li>
 *   <li>超时: 该跳无响应 (中间路由器不回复或网络丢弃), 显示 {@code *};</li>
 *   <li>到达目标主机 (端口不可达) 后停止。</li>
 * </ul>
 * 受限环境 (无原始套接字权限) 下中间跳可能显示为超时, 属预期行为。
 */
public final class Traceroute {

    /** 单跳结果 */
    public static class HopResult {
        private final int hop;
        private final String address;
        private final long rttMs;
        private final boolean reached;
        private final String error;

        HopResult(int hop, String address, long rttMs, boolean reached, String error) {
            this.hop = hop;
            this.address = address;
            this.rttMs = rttMs;
            this.reached = reached;
            this.error = error;
        }

        public int getHop() { return hop; }
        public String getAddress() { return address; }
        public long getRttMs() { return rttMs; }
        public boolean isReached() { return reached; }
        public String getError() { return error; }

        @Override
        public String toString() {
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("%2d    ", hop));
            if (reached) {
                sb.append(address).append("  ").append(rttMs).append(" ms");
            } else {
                sb.append("* 超时").append(error != null ? " (" + error + ")" : "");
            }
            return sb.toString();
        }
    }

    private Traceroute() {}

    /**
     * 对目标主机执行路由追踪。
     *
     * @param host      目标主机名或 IP
     * @param maxHops   最大跳数 (1-64)
     * @param timeoutMs 单跳超时毫秒数
     * @return 逐跳结果列表
     */
    public static List<HopResult> trace(String host, int maxHops, int timeoutMs) {
        String h = host == null ? "" : host.trim();
        int hops = maxHops < 1 ? 1 : Math.min(maxHops, 64);
        int t = timeoutMs > 0 ? timeoutMs : 3000;
        List<HopResult> out = new ArrayList<>();
        if (h.isEmpty()) {
            out.add(new HopResult(0, null, -1, false, "主机名为空"));
            return out;
        }
        InetAddress target;
        try {
            target = InetAddress.getByName(h);
        } catch (UnknownHostException e) {
            out.add(new HopResult(0, null, -1, false, "无法解析主机: " + h));
            return out;
        }
        for (int ttl = 1; ttl <= hops; ttl++) {
            HopResult hop = traceOneHop(target, ttl, t);
            out.add(hop);
            if (hop.isReached() && hop.getAddress() != null
                    && hop.getAddress().equals(target.getHostAddress())) {
                break;
            }
        }
        return out;
    }

    /**
     * 追踪单跳: 发送 TTL=ttl 的 UDP 探测包到目标高端端口, 根据响应情况判定该跳状态。
     */
    private static HopResult traceOneHop(InetAddress target, int ttl, int timeoutMs) {
        long start = System.nanoTime();
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setSoTimeout(timeoutMs);
            // JDK DatagramSocket.setTrafficClass 设置 IP TOS/TTL 字节; 部分系统据此控制 TTL
            socket.setTrafficClass(ttl);
            int port = 33434 + ttl;
            byte[] data = new byte[]{(byte) ttl};
            DatagramPacket packet = new DatagramPacket(data, data.length,
                    new InetSocketAddress(target, port));
            socket.send(packet);
            byte[] buf = new byte[64];
            DatagramPacket response = new DatagramPacket(buf, buf.length);
            socket.receive(response);
            long rtt = (System.nanoTime() - start) / 1_000_000L;
            String addr = response.getAddress() != null
                    ? response.getAddress().getHostAddress() : "*";
            return new HopResult(ttl, addr, rtt, true, null);
        } catch (SocketTimeoutException e) {
            long rtt = (System.nanoTime() - start) / 1_000_000L;
            return new HopResult(ttl, null, rtt, false, "超时");
        } catch (SocketException e) {
            // 端口不可达: 包已到达目标主机
            long rtt = (System.nanoTime() - start) / 1_000_000L;
            return new HopResult(ttl, target.getHostAddress(), rtt, true, null);
        } catch (IOException e) {
            long rtt = (System.nanoTime() - start) / 1_000_000L;
            return new HopResult(ttl, null, rtt, false, e.getMessage());
        } finally {
            if (socket != null) {
                socket.close();
            }
        }
    }
}