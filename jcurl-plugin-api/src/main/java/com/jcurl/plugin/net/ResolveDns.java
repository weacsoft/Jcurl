package com.jcurl.plugin.net;

import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * curl 风格 {@code --resolve} 三元组解析器 — 纯 JDK 实现, 供 CLI / Swing / JavaFX 各引擎共用。
 * <p>
 * 解析形如 {@code host:port:address} 的值:
 * <ul>
 *   <li>{@code host} — 主机名, 不含冒号;</li>
 *   <li>{@code port} — 十进制端口, {@code 0} 表示不限定端口(等价 curl 的 0); 省略时按 0 处理;</li>
 *   <li>{@code address} — IP 字面量, IPv6 须使用方括号(如 {@code [::1]}), 裸 IPv6(含未括号的冒号)一律拒绝。</li>
 * </ul>
 * 匹配按主机名进行(大小写不敏感): 仅当请求主机名与 {@code host} 相同时返回钉住的地址, 其余主机名回退系统解析。
 * 由于各 HTTP 引擎的 DNS 回调只接收主机名、不接收端口, 此处解析的端口用于校验而非匹配。
 * 格式非法时抛出 {@link IllegalArgumentException}。
 */
public final class ResolveDns {

    private ResolveDns() {}

    /** 解析后的三元组。 */
    public static final class Spec {
        private final String host;
        private final int port;
        private final String address;
        private final InetAddress addressInet;

        Spec(String host, int port, String address, InetAddress addressInet) {
            this.host = host;
            this.port = port;
            this.address = address;
            this.addressInet = addressInet;
        }

        public String getHost() { return host; }
        public int getPort() { return port; }
        /** 地址字面量原样返回(IPv6 保留方括号)。 */
        public String getAddress() { return address; }
        /** 解析出的 {@link InetAddress}(IPv6 方括号已去除)。 */
        public InetAddress getAddressInet() { return addressInet; }
    }

    /**
     * 解析 {@code host:port:address}。
     *
     * @param resolve 形如 {@code "example.com:443:127.0.0.1"}、{@code "localhost:80:[::1]"}、
     *                {@code "example.com:0:10.0.0.1"} 或 {@code "example.com:[::1]"} 的值;
     *                {@code null}/空白返回 {@code null}
     * @return 解析后的三元组; {@code null} 表示未启用
     * @throws IllegalArgumentException 格式非法时
     */
    public static Spec parse(String resolve) {
        if (resolve == null || resolve.trim().isEmpty()) {
            return null;
        }
        String s = resolve.trim();

        int firstColon = s.indexOf(':');
        if (firstColon < 0) {
            throw new IllegalArgumentException("无效的 --resolve 值(应为 host:port:address): " + resolve);
        }
        String host = s.substring(0, firstColon).trim();
        if (host.isEmpty()) {
            throw new IllegalArgumentException("无效的 --resolve 值(主机名不能为空): " + resolve);
        }

        String tail = s.substring(firstColon + 1);
        String portPart;
        String addrPart;
        if (tail.startsWith("[")) {
            // 括号 IPv6: host:[::1] 或 host:[::1]:443
            int close = tail.indexOf(']');
            if (close < 0) {
                throw new IllegalArgumentException("无效的 --resolve 地址(缺少右方括号): " + resolve);
            }
            String afterBracket = tail.substring(close + 1);
            if (afterBracket.isEmpty()) {
                portPart = "";
                addrPart = tail.substring(0, close + 1);
            } else if (afterBracket.startsWith(":")) {
                // host:[::1]:443 — 括号后接端口
                portPart = afterBracket.substring(1);
                addrPart = tail.substring(0, close + 1);
            } else {
                throw new IllegalArgumentException(
                        "无效的 --resolve 地址(右方括号后只允许冒号加端口): " + resolve);
            }
        } else {
            int secondColon = tail.indexOf(':');
            if (secondColon >= 0) {
                portPart = tail.substring(0, secondColon);
                addrPart = tail.substring(secondColon + 1);
            } else {
                // 无第二个冒号: 整段视为端口或地址, 无法构成三元组
                portPart = tail;
                addrPart = "";
            }
        }

        int port = 0;
        if (!portPart.trim().isEmpty()) {
            try {
                port = Integer.parseInt(portPart.trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("无效的 --resolve 端口: " + portPart.trim());
            }
        }
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("无效的 --resolve 端口: " + portPart.trim());
        }

        String address = validateAddress(addrPart, resolve);
        InetAddress inet = toInetAddress(address);
        return new Spec(host, port, address, inet);
    }

    /**
     * 校验地址段为合法 IP 字面量: IPv6 须为 {@code [::1]} 括号形式, 裸 IPv6(含冒号)与主机名一律拒绝。
     * 校验仅做字面量模式匹配, 不触发 DNS 解析。
     *
     * @param addrPart 地址段原始文本
     * @param original 原始 --resolve 值(用于错误信息)
     * @return 规范化后的地址字面量
     */
    private static String validateAddress(String addrPart, String original) {
        String a = addrPart.trim();
        if (a.isEmpty()) {
            throw new IllegalArgumentException("无效的 --resolve 值(缺少 address 段): " + original);
        }
        if (a.startsWith("[") && a.endsWith("]")) {
            String inner = a.substring(1, a.length() - 1);
            if (inner.isEmpty() || inner.indexOf(':') < 0) {
                throw new IllegalArgumentException("无效的 --resolve 地址(方括号内须为 IPv6 字面量): " + original);
            }
            return a;
        }
        // 裸地址: 含冒号视为未括号的 IPv6, 一律拒绝。
        if (a.indexOf(':') >= 0) {
            throw new IllegalArgumentException("无效的 --resolve 地址(IPv6 须用 [::1] 括号形式): " + original);
        }
        // 必须是 IP 字面量(点分十进制 IPv4), 主机名一律拒绝 — 不触发 DNS
        if (!isIpv4Literal(a)) {
            throw new IllegalArgumentException(
                    "无效的 --resolve 地址(须为 IP 字面量, 不接受主机名): " + a);
        }
        return a;
    }

    /** 判断是否为合法的点分十进制 IPv4 字面量(纯字面量校验, 不触发 DNS)。 */
    private static boolean isIpv4Literal(String a) {
        String[] parts = a.split("\\.", -1);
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
            int v = Integer.parseInt(p);
            if (v > 255) {
                return false;
            }
        }
        return true;
    }

    /** 将地址字面量解析为 {@link InetAddress}(IPv6 方括号已去除)。 */
    private static InetAddress toInetAddress(String address) {
        String raw = address.startsWith("[") && address.endsWith("]")
                ? address.substring(1, address.length() - 1)
                : address;
        try {
            return InetAddress.getByName(raw);
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("无效的 --resolve 地址: " + address);
        }
    }
}
