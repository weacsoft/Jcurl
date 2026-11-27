package com.jcurl.plugin.net;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * DNS 查询工具 — 纯 JDK 实现,等价于 {@code nslookup}。
 * <p>
 * 通过 {@link InetAddress} 执行系统 DNS 解析,返回主机名的全部 A/AAAA 记录。
 * 不做 DNS-over-TLS 等扩展;解析行为与操作系统解析器一致。
 */
public final class DnsLookup {

    /** 单个 DNS 解析结果 */
    public static class DnsRecord {
        private final String hostName;
        private final String canonicalName;
        private final String address;
        private final boolean loopback;
        private final boolean anyLocal;
        private final boolean linkLocal;
        private final boolean siteLocal;
        private final boolean multicast;

        DnsRecord(String hostName, InetAddress addr) {
            this.hostName = hostName;
            this.canonicalName = addr.getCanonicalHostName();
            this.address = addr.getHostAddress();
            this.loopback = addr.isLoopbackAddress();
            this.anyLocal = addr.isAnyLocalAddress();
            this.linkLocal = addr.isLinkLocalAddress();
            this.siteLocal = addr.isSiteLocalAddress();
            this.multicast = addr.isMulticastAddress();
        }

        public String getHostName() { return hostName; }
        public String getCanonicalName() { return canonicalName; }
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

    private DnsLookup() {}

    /**
     * 解析主机名的全部地址记录。
     *
     * @param host 主机名或点分 IP 字面量
     * @return 全部解析结果(至少一条);无法解析时抛出 {@link UnknownHostException}
     */
    public static List<DnsRecord> resolve(String host) throws UnknownHostException {
        String h = host.trim();
        if (h.isEmpty()) {
            throw new UnknownHostException("主机名为空");
        }
        InetAddress[] addrs = InetAddress.getAllByName(h);
        List<DnsRecord> out = new ArrayList<>(addrs.length);
        for (InetAddress a : addrs) {
            out.add(new DnsRecord(h, a));
        }
        return out;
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
}
