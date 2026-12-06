package com.jcurl.plugin.net;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;

/**
 * Telnet 客户端 — 基于原始 TCP 套接字,等价于 {@code telnet}。
 * <p>
 * 不实现 IETF Telnet 协议(WSP/SP)的协商与转义,只做裸 TCP 收发;
 * 适用于对开放端口进行交互式调试(设备控制台、邮件/数据库服务端口探测等)。
 * 需要协议协商的服务请改用专门客户端。
 */
public final class TelnetClient {

    /** 已建立的 Telnet 会话 */
    public static class Session {
        private final Socket socket;
        private final String host;
        private final int port;
        private final Charset charset;
        private InputStream in;
        private OutputStream out;
        /** 远端关闭(EOF)标志: 对端 FIN 后 isConnected() 仍为 true, 需显式记录 */
        private volatile boolean remoteClosed;

        Session(Socket socket, String host, int port, Charset charset) {
            this.socket = socket;
            this.host = host;
            this.port = port;
            this.charset = charset;
        }

        public String getHost() { return host; }
        public int getPort() { return port; }
        public Charset getCharset() { return charset; }

        /** 读取端流(服务器回显);延迟打开,只返回一次 */
        public InputStream getInputStream() throws IOException {
            if (in == null) in = socket.getInputStream();
            return in;
        }

        /** 写入端流(客户端发送);延迟打开,只返回一次 */
        public OutputStream getOutputStream() throws IOException {
            if (out == null) out = socket.getOutputStream();
            return out;
        }

        /** 设置读取超时;0 表示阻塞直至有数据 */
        public void setSoTimeout(int ms) throws IOException {
            socket.setSoTimeout(ms);
        }

        /** 发送一行文本(自动追加 CRLF) */
        public void sendLine(String line) throws IOException {
            OutputStream o = getOutputStream();
            o.write((line + "\r\n").getBytes(charset));
            o.flush();
        }

        /** 发送原始字节 */
        public void send(byte[] data) throws IOException {
            OutputStream o = getOutputStream();
            o.write(data);
            o.flush();
        }

        /** 标记远端已关闭(EOF), 使 {@link #isOpen()} 返回 false */
        public void markRemoteClosed() {
            remoteClosed = true;
            close();
        }

        /** 关闭会话 */
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }

        public boolean isOpen() {
            return socket != null && socket.isConnected() && !socket.isClosed() && !remoteClosed;
        }
    }

    private TelnetClient() {}

    /**
     * 建立到 主机:端口 的 TCP 连接并返回会话。
     *
     * @param host      主机名或 IP
     * @param port      TCP 端口 (1-65535)
     * @param timeoutMs 连接超时毫秒, &lt;=0 使用系统默认(10s)
     * @param charset   文本编解码字符集, null 表示 UTF-8
     * @return 已建立的会话
     * @throws UnknownHostException 主机无法解析
     * @throws IOException          连接失败或参数非法
     */
    public static Session connect(String host, int port, int timeoutMs, Charset charset) throws IOException {
        if (host == null || host.trim().isEmpty()) {
            throw new IOException("主机名为空");
        }
        if (port < 1 || port > 65535) {
            throw new IOException("端口超出有效范围 (1-65535)");
        }
        Charset cs = charset != null ? charset : StandardCharsets.UTF_8;
        Socket socket = new Socket();
        int t = timeoutMs > 0 ? timeoutMs : 10000;
        try {
            socket.connect(new InetSocketAddress(host.trim(), port), t);
        } catch (IOException e) {
            closeQuietly(socket);
            throw e;
        }
        socket.setSoTimeout(0);
        return new Session(socket, host.trim(), port, cs);
    }

    /** 便捷方法: UTF-8 编码, 10s 连接超时 */
    public static Session connect(String host, int port) throws IOException {
        return connect(host, port, 10000, StandardCharsets.UTF_8);
    }

    /**
     * 交互式回显循环:把 {@code fromUser} 的字节原样转发到 {@code toConsole},
     * 并按行识别 quit/exit 以结束;对每一非空行向会话发送(追加 CRLF),
     * 随后把会话回显读取到 {@code toConsole}(受 {@code readTimeoutMs} 约束)。
     *
     * @param session       已建立会话
     * @param fromUser      用户输入流
     * @param toConsole     回显输出流
     * @param readTimeoutMs 回显读取超时, &lt;=0 表示持续读取直至流结束
     */
    public static void interactiveLoop(Session session, InputStream fromUser,
                                       OutputStream toConsole, int readTimeoutMs) throws IOException {
        byte[] buf = new byte[4096];
        StringBuilder lineBuf = new StringBuilder();
        outer:
        while (session.isOpen()) {
            int n;
            try {
                n = fromUser.read(buf);
            } catch (IOException e) {
                // 远端已关闭或连接中断: 标记会话关闭, 退出循环
                session.markRemoteClosed();
                break;
            }
            if (n < 0) {
                // 输入流结束(EOF): 会话不再可用
                session.markRemoteClosed();
                break;
            }
            if (n == 0) {
                continue;
            }
            // 回显整块原始输入到控制台
            toConsole.write(buf, 0, n);
            toConsole.flush();

            // 按行拆分(兼容管道/脚本一次性送入多行的情况),逐行处理
            lineBuf.append(new String(buf, 0, n, session.getCharset()));
            int nl;
            while ((nl = indexOfNewline(lineBuf)) >= 0) {
                String line = lineBuf.substring(0, nl).trim();
                String rest = nl + 1 < lineBuf.length() ? lineBuf.substring(nl + 1) : "";
                lineBuf.setLength(0);
                lineBuf.append(rest);
                if (line.equalsIgnoreCase("quit") || line.equalsIgnoreCase("exit")) {
                    break outer;
                }
                if (line.isEmpty()) {
                    continue;
                }
                sendAndEcho(session, toConsole, line, readTimeoutMs);
            }
        }
    }

    /** 找到缓冲中第一个换行符的位置(CR 或 LF), 无则返回 -1 */
    private static int indexOfNewline(CharSequence s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\r' || c == '\n') {
                return i;
            }
        }
        return -1;
    }

    /** 发送一行(追加 CRLF)并把会话回显读入控制台, 受 {@code readTimeoutMs} 约束 */
    private static void sendAndEcho(TelnetClient.Session session, OutputStream toConsole,
                                    String line, int readTimeoutMs) throws IOException {
        session.sendLine(line);
        if (readTimeoutMs > 0) {
            session.setSoTimeout(readTimeoutMs);
        }
        byte[] buf = new byte[4096];
        int m;
        try {
            while ((m = session.getInputStream().read(buf)) > 0) {
                toConsole.write(buf, 0, m);
                toConsole.flush();
                // 保持 readTimeoutMs:流式回显逐块放行,数据停止 readTimeoutMs 后回到输入
            }
        } catch (SocketTimeoutException e) {
            // 本次回显窗口结束,继续等待下一行输入
        }
        // 注: read() 返回 -1(远端关闭)时循环自然退出, 由 interactiveLoop 的外层
        // session.isOpen() 检查与 markRemoteClosed 协作终止会话
    }

    private static void closeQuietly(Socket socket) {
        try {
            if (socket != null) socket.close();
        } catch (IOException ignored) {
        }
    }
}
