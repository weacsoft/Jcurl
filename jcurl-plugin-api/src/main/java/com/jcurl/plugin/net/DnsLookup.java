package com.jcurl.plugin.net;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * DNS 查询工具 — 纯 JDK 实现, 等价于 {@code nslookup}, 支持指定 DNS 提供商。
 * <p>
 * 两种解析方式:
 * <ul>
 *   <li>系统解析 ({@link InetAddress#getByName}): 使用操作系统配置的 DNS;</li>
 *   <li>指定服务器解析: 自行构造 DNS 查询报文并通过 UDP/53 发送至指定服务器
 *       (如 8.8.8.8、1.1.1.1、223.5.5.5), 不依赖系统 DNS 配置。</li>
 * </ul>
 * 支持同时指定多个 DNS 服务器, 逐一查询后按列表汇总。
 */
public final class DnsLookup {

    /** 单个 DNS 解析结果 */
    public static class DnsRecord {
        private final String hostName;
        private final String address;
        private final boolean loopback;
        private final boolean anyLocal;
        private final boolean linkLocal;
        private final boolean siteLocal;
        private final boolean multicast;

        DnsRecord(String hostName, InetAddress addr) {
            this.hostName = hostName;
            this.address = addr.getHostAddress();
            this.loopback = addr.isLoopbackAddress();
            this.anyLocal = addr.isAnyLocalAddress();
            this.linkLocal = addr.isLinkLocalAddress();
            this.siteLocal = addr.isSiteLocalAddress();
            this.multicast = addr.isMulticastAddress();
        }

        /** 由指定 DNS 服务器返回的原始记录(仅地址文本, 无 InetAddress 属性)。 */
        DnsRecord(String hostName, String address) {
            this.hostName = hostName;
            this.address = address;
            this.loopback = false;
            this.anyLocal = false;
            this.linkLocal = false;
            this.siteLocal = false;
            this.multicast = false;
        }

        public String getHostName() { return hostName; }
        public String getAddress() { return address; }
        public boolean isLoopback() { return loopback; }
        public boolean isAnyLocal() { return anyLocal; }
        public boolean isLinkLocal() { return linkLocal; }
        public boolean isSiteLocal() { return siteLocal; }
        public boolean isMulticast() { return multicast; }

        /** 地址族: "ipv4" 或 "ipv6" */
        public String family() {
            int len = address.indexOf(':');
            return len < 0 ? "ipv4" : "ipv6";
        }
    }

    /** 针对单个 DNS 服务器的查询结果。 */
    public static class ServerResult {
        private final String server;
        private final List<DnsRecord> records;
        private final String error;
        private final long elapsedMs;

        ServerResult(String server, List<DnsRecord> records, String error, long elapsedMs) {
            this.server = server;
            this.records = records;
            this.error = error;
            this.elapsedMs = elapsedMs;
        }

        public String getServer() { return server; }
        /** 解析成功时的记录列表; 失败时为空列表。 */
        public List<DnsRecord> getRecords() { return records; }
        /** 失败原因; 成功时为 null。 */
        public String getError() { return error; }
        public long getElapsedMs() { return elapsedMs; }
        public boolean isSuccess() { return error == null; }
    }

    private DnsLookup() {}

    /**
     * 通过系统 DNS 解析主机名的全部地址记录。
     *
     * @param host 主机名或点分 IP 字面量
     * @return 全部解析结果(至少一条); 无法解析时抛出 {@link UnknownHostException}
     */
    public static List<DnsRecord> resolve(String host) throws UnknownHostException {
        String h = host == null ? "" : host.trim();
        if (h.isEmpty()) {
            throw new UnknownHostException("主机名为空");
        }
        // IP 字面量直接返回, 不发起解析
        if (isIpLiteral(h)) {
            List<DnsRecord> out = new ArrayList<>(1);
            out.add(new DnsRecord(h, InetAddress.getByName(h)));
            return out;
        }
        InetAddress[] addrs = InetAddress.getAllByName(h);
        List<DnsRecord> out = new ArrayList<>(addrs.length);
        for (InetAddress a : addrs) {
            out.add(new DnsRecord(h, a));
        }
        return out;
    }

    /** 判断是否为点分十进制 IPv4 或含冒号的 IPv6 字面量 (纯字面量校验, 不触发 DNS)。 */
    private static boolean isIpLiteral(String host) {
        if (host.indexOf(':') >= 0) {
            return true;
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }
        for (String p : parts) {
            if (p.isEmpty() || p.length() > 3) {
                return false;
            }
            for (int i = 0; i < p.length(); i++) {
                char c = p.charAt(i);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            if (Integer.parseInt(p) > 255) {
                return false;
            }
        }
        return true;
    }

    /**
     * 解析并只取第一个地址。
     *
     * @param host 主机名或点分 IP 字面量
     * @return 解析出的 {@link InetSocketAddress} 所需的地址
     * @throws UnknownHostException 无法解析时
     */
    public static InetAddress resolveFirst(String host) throws UnknownHostException {
        return InetAddress.getByName(host.trim());
    }

    /**
     * 向指定 DNS 服务器逐一查询主机名的 A/AAAA 记录。
     * <p>
     * 每个服务器独立查询并记录耗时; 单个服务器失败不影响其余服务器, 失败原因记入对应结果的 error 字段。
     * 主机名为 IP 字面量时直接返回, 不发起网络查询。
     *
     * @param host       主机名或点分 IP 字面量
     * @param servers    DNS 服务器地址列表 (如 "8.8.8.8", "223.5.5.5"), 顺序即查询顺序
     * @param timeoutMs  单次查询超时毫秒数; &lt;=0 时使用默认 3000
     * @return 与 servers 顺序一致的结果列表
     */
    public static List<ServerResult> resolveViaServers(String host, List<String> servers, int timeoutMs) {
        String h = host == null ? "" : host.trim();
        if (h.isEmpty()) {
            throw new IllegalArgumentException("主机名为空");
        }
        int t = timeoutMs > 0 ? timeoutMs : 3000;
        List<ServerResult> out = new ArrayList<>();
        if (servers == null || servers.isEmpty()) {
            return out;
        }
        for (String server : servers) {
            if (server == null || server.trim().isEmpty()) {
                continue;
            }
            String s = server.trim();
            long start = System.nanoTime();
            try {
                List<DnsRecord> records = queryServer(h, s, t);
                long ms = (System.nanoTime() - start) / 1_000_000L;
                out.add(new ServerResult(s, records, null, ms));
            } catch (Exception e) {
                long ms = (System.nanoTime() - start) / 1_000_000L;
                out.add(new ServerResult(s, new ArrayList<DnsRecord>(), humanize(e), ms));
            }
        }
        return out;
    }

    /** 向单个 DNS 服务器发送查询报文并解析响应 (先查 A, 无结果或失败再查 AAAA)。 */
    private static List<DnsRecord> queryServer(String host, String serverIp, int timeoutMs) throws IOException {
        InetAddress serverAddr = InetAddress.getByName(serverIp);
        byte[] queryA = buildQuery(host, TYPE_A);
        byte[] queryAaaa = buildQuery(host, TYPE_AAAA);
        List<DnsRecord> aRecords;
        try {
            aRecords = sendQuery(serverAddr, queryA, timeoutMs, host);
        } catch (IOException e) {
            throw new IOException("A 记录查询失败: " + e.getMessage());
        }
        if (!aRecords.isEmpty()) {
            return aRecords;
        }
        try {
            return sendQuery(serverAddr, queryAaaa, timeoutMs, host);
        } catch (IOException e) {
            throw new IOException("该服务器未返回 A/AAAA 记录");
        }
    }

    private static List<DnsRecord> sendQuery(InetAddress serverAddr, byte[] query, int timeoutMs, String host) throws IOException {
        byte[] buf = new byte[512];
        DatagramSocket socket = new DatagramSocket();
        try {
            socket.setSoTimeout(timeoutMs);
            socket.send(new DatagramPacket(query, query.length,
                    new InetSocketAddress(serverAddr, 53)));
            DatagramPacket response = new DatagramPacket(buf, buf.length);
            socket.receive(response);
            return parseResponse(response.getData(), response.getLength(), host);
        } finally {
            socket.close();
        }
    }

    // ==================== DNS 报文构造与解析 ====================

    private static final int TYPE_A = 1;
    private static final int TYPE_AAAA = 28;
    private static final int CLASS_IN = 1;

    /** 构造标准 DNS 查询报文 (RD=1)。 */
    private static byte[] buildQuery(String host, int type) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        // 报文头: ID 随机, flags=0x0100 (RD), QDCOUNT=1
        int id = (int) (System.nanoTime() & 0x7FFFFFFF);
        writeShort(out, id);
        writeShort(out, 0x0100);
        writeShort(out, 1);
        writeShort(out, 0);
        writeShort(out, 0);
        writeShort(out, 0);
        // 问题段: QNAME (label 编码) + QTYPE + QCLASS=IN
        writeName(out, host);
        writeShort(out, type);
        writeShort(out, CLASS_IN);
        return out.toByteArray();
    }

    private static void writeName(ByteArrayOutputStream out, String host) {
        String[] labels = host.split("\\.");
        for (String label : labels) {
            byte[] b = label.getBytes(StandardCharsets.UTF_8);
            out.write(b.length);
            out.write(b, 0, b.length);
        }
        out.write(0);
    }

    private static void writeShort(ByteArrayOutputStream out, int v) {
        out.write((v >> 8) & 0xFF);
        out.write(v & 0xFF);
    }

    /** 解析 DNS 响应报文, 提取 A/AAAA 记录。 */
    private static List<DnsRecord> parseResponse(byte[] data, int len, String host) throws IOException {
        if (len < 12) {
            throw new IOException("DNS 响应报文过短");
        }
        int rcode = data[3] & 0x0F;
        if (rcode != 0) {
            throw new IOException("DNS 服务器返回错误码: " + rcodeName(rcode));
        }
        int qdcount = readShort(data, 4);
        int ancount = readShort(data, 6);
        int[] pos = {12};
        // 跳过问题段
        for (int i = 0; i < qdcount; i++) {
            skipName(data, pos);
            pos[0] += 4; // QTYPE + QCLASS
        }
        List<DnsRecord> out = new ArrayList<>();
        for (int i = 0; i < ancount; i++) {
            skipName(data, pos);
            if (pos[0] + 10 > len) {
                break;
            }
            // 资源记录固定 10 字节: TYPE(2) + CLASS(2) + TTL(4) + RDLENGTH(2)
            int type = readShort(data, pos[0]);
            int rdLength = readShort(data, pos[0] + 8);
            pos[0] += 10;
            if (pos[0] + rdLength > len) {
                break;
            }
            if (type == TYPE_A && rdLength == 4) {
                String addr = (data[pos[0]] & 0xFF) + "." + (data[pos[0] + 1] & 0xFF) + "."
                        + (data[pos[0] + 2] & 0xFF) + "." + (data[pos[0] + 3] & 0xFF);
                out.add(new DnsRecord(host, addr));
            } else if (type == TYPE_AAAA && rdLength == 16) {
                StringBuilder sb = new StringBuilder();
                for (int g = 0; g < 8; g++) {
                    int seg = ((data[pos[0] + g * 2] & 0xFF) << 8) | (data[pos[0] + g * 2 + 1] & 0xFF);
                    if (g > 0) {
                        sb.append(':');
                    }
                    sb.append(Integer.toHexString(seg));
                }
                out.add(new DnsRecord(host, sb.toString()));
            }
            pos[0] += rdLength;
        }
        return out;
    }

    private static int readShort(byte[] data, int pos) {
        return ((data[pos] & 0xFF) << 8) | (data[pos + 1] & 0xFF);
    }

    /** 跳过名称字段 (处理 DNS 压缩指针)。 */
    private static void skipName(byte[] data, int[] pos) {
        while (pos[0] < data.length) {
            int l = data[pos[0]] & 0xFF;
            if (l == 0) {
                pos[0]++;
                return;
            }
            if ((l & 0xC0) == 0xC0) {
                // 压缩指针: 占 2 字节, 跳过后结束
                pos[0] += 2;
                return;
            }
            pos[0] += 1 + l;
        }
    }

    private static String rcodeName(int rcode) {
        switch (rcode) {
            case 1: return "格式错误";
            case 2: return "服务器失败";
            case 3: return "域名不存在";
            case 4: return "未实现";
            case 5: return "被拒绝";
            default: return String.valueOf(rcode);
        }
    }

    private static String humanize(Exception e) {
        if (e instanceof SocketTimeoutException) {
            return "查询超时";
        }
        if (e instanceof UnknownHostException) {
            return "DNS 服务器地址无法解析: " + e.getMessage();
        }
        String m = e.getMessage();
        return m != null ? m : e.getClass().getSimpleName();
    }
}