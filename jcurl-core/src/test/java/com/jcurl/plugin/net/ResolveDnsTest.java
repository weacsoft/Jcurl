package com.jcurl.plugin.net;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link ResolveDns} 解析测试 — 覆盖 IPv4 / IPv6(括号) / 端口省略与 0 / 非法输入。
 */
class ResolveDnsTest {

    @Test
    void shouldParseIpv4Triple() {
        ResolveDns.Spec spec = ResolveDns.parse("example.com:443:127.0.0.1");
        assertNotNull(spec);
        assertEquals("example.com", spec.getHost());
        assertEquals(443, spec.getPort());
        assertEquals("127.0.0.1", spec.getAddress());
        assertEquals("127.0.0.1", spec.getAddressInet().getHostAddress());
    }

    @Test
    void shouldParseBracketedIpv6() {
        ResolveDns.Spec spec = ResolveDns.parse("localhost:80:[::1]");
        assertNotNull(spec);
        assertEquals("localhost", spec.getHost());
        assertEquals(80, spec.getPort());
        // getHostAddress 返回展开形式
        assertEquals("0:0:0:0:0:0:0:1", spec.getAddressInet().getHostAddress());
    }

    @Test
    void shouldParseIpv6WithoutPort() {
        ResolveDns.Spec spec = ResolveDns.parse("example.com:[2001:db8::1]");
        assertNotNull(spec);
        assertEquals("example.com", spec.getHost());
        assertEquals(0, spec.getPort());
        assertEquals("2001:db8:0:0:0:0:0:1", spec.getAddressInet().getHostAddress());
    }

    @Test
    void shouldParsePortZero() {
        ResolveDns.Spec spec = ResolveDns.parse("example.com:0:10.0.0.1");
        assertNotNull(spec);
        assertEquals(0, spec.getPort());
        assertEquals("10.0.0.1", spec.getAddress());
    }

    @Test
    void shouldReturnNullForEmpty() {
        assertNull(ResolveDns.parse(null));
        assertNull(ResolveDns.parse("   "));
    }

    @Test
    void shouldRejectNoColon() {
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("not-a-resolve"));
    }

    @Test
    void shouldRejectEmptyHost() {
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse(":443:127.0.0.1"));
    }

    @Test
    void shouldRejectNonNumericPort() {
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:abc:127.0.0.1"));
    }

    @Test
    void shouldRejectPortOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:70000:127.0.0.1"));
    }

    @Test
    void shouldRejectBareIpv6Address() {
        // 未用方括号包裹的 IPv6 含多个冒号, 无法可靠切分 host/port/address
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:443:::1"));
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:443:2001:db8::1"));
    }

    @Test
    void shouldRejectMissingAddress() {
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:443"));
    }

    @Test
    void shouldRejectNonIpAddress() {
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:443:999.999.999.999"));
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:443:not an ip"));
    }

    @Test
    void shouldTolerateWhitespace() {
        ResolveDns.Spec spec = ResolveDns.parse("  example.com : 443 : 127.0.0.1 ");
        assertNotNull(spec);
        assertEquals("example.com", spec.getHost());
        assertEquals("127.0.0.1", spec.getAddress());
    }

    @Test
    void shouldRejectNegativePort() {
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:-1:127.0.0.1"));
    }

    @Test
    void shouldRejectMalformedBracket() {
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:[::1"));
        // 方括号内无冒号, 不是合法的 IPv6 字面量
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:[1.2.3.4]"));
    }

    @Test
    void shouldParsePortOnlyTailAsMissingAddress() {
        // host:port 两段形式: 缺少 address, 必须拒绝
        assertThrows(IllegalArgumentException.class, () -> ResolveDns.parse("example.com:443:"));
    }
}
