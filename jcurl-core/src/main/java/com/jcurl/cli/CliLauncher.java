package com.jcurl.cli;

import com.jcurl.config.AppContext;
import com.jcurl.plugin.model.component.Header;
import com.jcurl.plugin.model.dto.RequestConfig;
import com.jcurl.plugin.model.dto.ResponseData;
import com.jcurl.plugin.model.dto.TimingMetrics;
import com.jcurl.plugin.net.DnsLookup;
import com.jcurl.plugin.net.IcmpPing;
import com.jcurl.plugin.net.TcpPing;
import com.jcurl.plugin.net.TelnetClient;
import com.jcurl.plugin.net.Traceroute;
import com.jcurl.service.HttpEngineService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.List;

/**
 * Jcurl CLI 入口点 — curl 兼容的命令行 HTTP 客户端。
 * <p>
 * 使用 {@link CurlArgParser} 解析命令行参数,通过 {@link AppContext} 装配 {@link HttpEngineService} 执行请求,
 * 并按 curl 兼容的方式输出结果。
 * <p>
 * 退出码:
 * <ul>
 *   <li>0 — 成功</li>
 *   <li>1 — 连接错误</li>
 *   <li>2 — 参数错误</li>
 *   <li>22 — HTTP 错误 (4xx/5xx, 对应 curl 的 CURLE_HTTP_RETURNED_ERROR)</li>
 * </ul>
 */
public class CliLauncher {

    private static final Logger log = LoggerFactory.getLogger(CliLauncher.class);

    private static final String VERSION = "0.1.3";

    /**
     * CLI 主入口。
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        // 输出编码策略:
        // - 输出到终端 (System.console() 非 null): 不重新包装, 沿用 JVM 为控制台
        //   选定的编码 (JDK 8 为系统默认编码; JDK 18+ 按 stdout.encoding 匹配终端
        //   代码页)。Windows 中文环境控制台代码页为 GBK, 强制 UTF-8 会导致中文乱码。
        // - 输出重定向到管道/文件: 包装为 UTF-8, 保证下游工具按 UTF-8 解析。
        if (System.console() == null) {
            try {
                System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8.name()));
                System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8.name()));
            } catch (java.io.UnsupportedEncodingException ignored) {
                // UTF-8 在所有 JDK 中均受支持, 此分支不会到达
            }
        }

        // 空参数快速检查
        if (args == null || args.length == 0) {
            printHelp();
            System.exit(0);
        }

        // 先解析参数以检测 --help / --version
        CurlArgParser parser = new CurlArgParser();
        CurlArgParser.CliParseResult parseResult = parser.parse(args);
        CurlArgParser.CliOptions options = parseResult.getOptions();

        // 处理 --help
        if (options.isHelp()) {
            printHelp();
            System.exit(0);
        }

        // 处理 --version
        if (options.isVersion()) {
            printVersion();
            System.exit(0);
        }

        // 网络工具子命令: 不装配 HTTP 引擎, 直接使用纯 JDK 工具
        // 用法: jcurl nslookup <host> / jcurl ping|tcping <host> <port> [timeoutSec] / jcurl telnet <host> <port> [timeoutSec]
        if (args.length >= 1) {
            String sub = args[0];
            if (isNetSubCommand(sub)) {
                int code = runNetSubCommand(args, options.isSilent());
                System.exit(code);
                return;
            }
        }

        // 参数错误检查
        if (parseResult.hasErrors()) {
            for (String error : parseResult.getErrors()) {
                System.err.println("错误: " + error);
            }
            System.err.println("使用 -h 或 --help 查看帮助信息");
            System.exit(2);
        }

        // 手动装配依赖并执行请求
        AppContext ctx = AppContext.create();
        try {
            HttpEngineService engine = ctx.getHttpEngineService();
            RequestConfig config = parseResult.getConfig();

            // 将命令行选项应用到请求配置(超时/重定向/SSL/自定义 DNS)
            applyCliOptions(config, options);

            // 执行请求
            ResponseData response;
            try {
                response = engine.execute(config, null);
            } catch (Exception e) {
                log.error("请求执行失败", e);
                if (!options.isSilent()) {
                    System.err.println("请求执行失败: " + e.getMessage());
                }
                System.exit(1);
                return;
            }

            // 详细模式: 输出请求/响应详情到 stderr
            if (options.isVerbose()) {
                printVerbose(config, response);
            }

            // 输出处理
            outputResponse(response, config, options);

            // 确定退出码
            int exitCode = determineExitCode(response);
            System.exit(exitCode);

        } catch (Exception e) {
            log.error("CLI 启动失败", e);
            if (!options.isSilent()) {
                System.err.println("启动失败: " + e.getMessage());
            }
            System.exit(1);
        }
    }

    // ==================== 网络工具子命令 ====================

    /** 网络工具子命令名 */
    private static boolean isNetSubCommand(String token) {
        return "nslookup".equalsIgnoreCase(token)
                || "ping".equalsIgnoreCase(token)
                || "tcping".equalsIgnoreCase(token)
                || "tracert".equalsIgnoreCase(token)
                || "traceroute".equalsIgnoreCase(token)
                || "telnet".equalsIgnoreCase(token);
    }

    /**
     * 执行网络工具子命令(不依赖 OkHttp)。
     *
     * @return 进程退出码: 0 成功, 1 失败, 2 参数错误
     */
    private static int runNetSubCommand(String[] args, boolean silent) {
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "nslookup":
                return runNslookup(args, silent);
            case "ping":
                return runIcmpPing(args, silent);
            case "tcping":
                return runTcpPing(args, silent);
            case "tracert":
            case "traceroute":
                return runTracert(args, silent);
            case "telnet":
                return runTelnet(args, silent);
            default:
                return 2;
        }
    }

    /** nslookup <host> [dns1,dns2,...]: DNS 解析; 指定服务器时逐一查询并按列表输出 */
    private static int runNslookup(String[] args, boolean silent) {
        if (args.length < 2) {
            if (!silent) {
                System.err.println("用法: jcurl nslookup <host> [dns1,dns2,...]");
            }
            return 2;
        }
        String host = args[1];
        // 可选第二参数: 逗号分隔的 DNS 服务器列表
        if (args.length >= 3) {
            String[] servers = args[2].split(",");
            List<String> serverList = new java.util.ArrayList<>();
            for (String s : servers) {
                if (!s.trim().isEmpty()) {
                    serverList.add(s.trim());
                }
            }
            if (serverList.isEmpty()) {
                System.err.println("用法: jcurl nslookup <host> [dns1,dns2,...]");
                return 2;
            }
            List<DnsLookup.ServerResult> results = DnsLookup.resolveViaServers(host, serverList, 3000);
            for (DnsLookup.ServerResult sr : results) {
                System.out.println("[" + sr.getServer() + "]");
                if (sr.isSuccess()) {
                    for (DnsLookup.DnsRecord r : sr.getRecords()) {
                        System.out.println("  " + r.getAddress() + "  [" + r.family() + "]  (" + sr.getElapsedMs() + " ms)");
                    }
                } else {
                    System.out.println("  失败: " + sr.getError());
                }
            }
            return 0;
        }
        try {
            List<DnsLookup.DnsRecord> records = DnsLookup.resolve(host);
            System.out.println("名称:    " + host);
            for (DnsLookup.DnsRecord r : records) {
                System.out.println(host + " = " + r.getAddress() + "  [" + r.family() + "]");
            }
            return 0;
        } catch (java.net.UnknownHostException e) {
            System.err.println("无法解析主机: " + host + (e.getMessage() != null ? " (" + e.getMessage() + ")" : ""));
            return 1;
        }
    }

    /** ping <host> [-c 次数] [-w 秒]: ICMP 回显探测; 位置参数写法同样接受 */
    private static int runIcmpPing(String[] args, boolean silent) {
        if (args.length < 2) {
            if (!silent) {
                System.err.println("用法: jcurl ping <host> [-c 次数] [-w 秒]");
            }
            return 2;
        }
        String host = args[1];
        int count = 4;
        int timeoutMs = 3000;
        int idx = 2;
        // 兼容系统 ping/tracert 的选项写法: -c/-n 次数, -w/-W 超时(秒), -h/-m/-M 最大跳数
        while (idx < args.length && args[idx].startsWith("-")) {
            String opt = args[idx].toLowerCase();
            if ("-c".equals(opt) || "-n".equals(opt)) {
                if (idx + 1 >= args.length) {
                    System.err.println("选项 " + args[idx] + " 缺少取值");
                    return 2;
                }
                try {
                    count = Integer.parseInt(args[++idx].trim());
                } catch (NumberFormatException e) {
                    System.err.println("无效的探测次数: " + args[idx]);
                    return 2;
                }
                idx++;
            } else if ("-w".equals(opt) || "-W".equals(opt)) {
                if (idx + 1 >= args.length) {
                    System.err.println("选项 " + args[idx] + " 缺少取值");
                    return 2;
                }
                try {
                    timeoutMs = parseTimeoutSec(args[++idx]);
                } catch (NumberFormatException e) {
                    System.err.println("无效的超时值(秒): " + args[idx]);
                    return 2;
                }
                idx++;
            } else {
                System.err.println("不支持的选项: " + args[idx] + " (用法: jcurl ping <host> [-c 次数] [-w 秒])");
                return 2;
            }
        }
        if (idx < args.length) {
            try {
                count = Integer.parseInt(args[idx++].trim());
            } catch (NumberFormatException e) {
                System.err.println("无效的探测次数: " + args[idx - 1]);
                return 2;
            }
        }
        if (idx < args.length) {
            try {
                timeoutMs = parseTimeoutSec(args[idx++]);
            } catch (NumberFormatException e) {
                System.err.println("无效的超时值(秒): " + args[idx - 1]);
                return 2;
            }
        }
        if (count < 1 || count > 100) {
            System.err.println("探测次数超出有效范围 1-100: " + count);
            return 2;
        }
        IcmpPing.PingSummary summary = IcmpPing.ping(host, count, timeoutMs);
        System.out.print(summary.toString());
        return summary.getReceived() > 0 ? 0 : 1;
    }

    /** tracert <host> [-m 跳数] [-w 秒]: 路由追踪; 位置参数写法同样接受 */
    private static int runTracert(String[] args, boolean silent) {
        if (args.length < 2) {
            if (!silent) {
                System.err.println("用法: jcurl tracert <host> [-m 跳数] [-w 秒]");
            }
            return 2;
        }
        String host = args[1];
        int maxHops = 30;
        int timeoutMs = 3000;
        int idx = 2;
        // 兼容系统 tracert 的选项写法: -h/-m/-M 最大跳数, -w/-W 超时(秒)
        while (idx < args.length && args[idx].startsWith("-")) {
            String opt = args[idx].toLowerCase();
            if ("-h".equals(opt) || "-m".equals(opt) || "-M".equals(opt)) {
                if (idx + 1 >= args.length) {
                    System.err.println("选项 " + args[idx] + " 缺少取值");
                    return 2;
                }
                try {
                    maxHops = Integer.parseInt(args[++idx].trim());
                } catch (NumberFormatException e) {
                    System.err.println("无效的最大跳数: " + args[idx]);
                    return 2;
                }
                idx++;
            } else if ("-w".equals(opt) || "-W".equals(opt)) {
                if (idx + 1 >= args.length) {
                    System.err.println("选项 " + args[idx] + " 缺少取值");
                    return 2;
                }
                try {
                    timeoutMs = parseTimeoutSec(args[++idx]);
                } catch (NumberFormatException e) {
                    System.err.println("无效的超时值(秒): " + args[idx]);
                    return 2;
                }
                idx++;
            } else {
                System.err.println("不支持的选项: " + args[idx] + " (用法: jcurl tracert <host> [-m 跳数] [-w 秒])");
                return 2;
            }
        }
        if (idx < args.length) {
            try {
                maxHops = Integer.parseInt(args[idx++].trim());
            } catch (NumberFormatException e) {
                System.err.println("无效的最大跳数: " + args[idx - 1]);
                return 2;
            }
        }
        if (idx < args.length) {
            try {
                timeoutMs = parseTimeoutSec(args[idx++]);
            } catch (NumberFormatException e) {
                System.err.println("无效的超时值(秒): " + args[idx - 1]);
                return 2;
            }
        }
        if (maxHops < 1 || maxHops > 64) {
            System.err.println("最大跳数超出有效范围 1-64: " + maxHops);
            return 2;
        }
        List<Traceroute.HopResult> hops = Traceroute.trace(host, maxHops, timeoutMs);
        for (Traceroute.HopResult hop : hops) {
            System.out.println(hop.toString());
        }
        return 0;
    }

    /** tcping <host> <port> [timeoutSec]: TCP 三次握手探测 */
    private static int runTcpPing(String[] args, boolean silent) {
        if (args.length < 3) {
            if (!silent) {
                System.err.println("用法: jcurl tcping <host> <port> [timeoutSec]");
            }
            return 2;
        }
        String host = args[1];
        int port;
        int timeoutMs;
        try {
            port = Integer.parseInt(args[2].trim());
        } catch (NumberFormatException e) {
            System.err.println("无效的端口: " + args[2]);
            return 2;
        }
        if (port < 1 || port > 65535) {
            System.err.println("端口超出有效范围 1-65535: " + port);
            return 2;
        }
        if (args.length >= 4) {
            try {
                timeoutMs = parseTimeoutSec(args[3]);
            } catch (NumberFormatException e) {
                System.err.println("无效的超时值(秒): " + args[3]);
                return 2;
            }
        } else {
            timeoutMs = 5000;
        }
        TcpPing.PingResult result = TcpPing.ping(host, port, timeoutMs);
        System.out.println(result.toString());
        return result.isReachable() ? 0 : 1;
    }

    /** telnet <host> <port> [timeoutSec]: 交互式 TCP 会话, 输入 quit/exit 退出 */
    private static int runTelnet(String[] args, boolean silent) {
        if (args.length < 3) {
            if (!silent) {
                System.err.println("用法: jcurl telnet <host> <port> [timeoutSec]");
            }
            return 2;
        }
        String host = args[1];
        int port;
        int timeoutMs;
        try {
            port = Integer.parseInt(args[2].trim());
        } catch (NumberFormatException e) {
            System.err.println("无效的端口: " + args[2]);
            return 2;
        }
        if (port < 1 || port > 65535) {
            System.err.println("端口超出有效范围 1-65535: " + port);
            return 2;
        }
        if (args.length >= 4) {
            try {
                timeoutMs = parseTimeoutSec(args[3]);
            } catch (NumberFormatException e) {
                System.err.println("无效的超时值(秒): " + args[3]);
                return 2;
            }
        } else {
            timeoutMs = 10000;
        }
        TelnetClient.Session session;
        try {
            session = TelnetClient.connect(host, port, timeoutMs, null);
        } catch (IOException e) {
            System.err.println("连接失败: " + e.getMessage());
            return 1;
        }
        System.out.println("已连接到 " + host + ":" + port + " — 输入 quit 或 exit 退出, 输入 :quit 强制结束");
        try {
            TelnetClient.interactiveLoop(session, System.in, new FileOutputStream(FileDescriptor.out), 2000);
        } catch (IOException e) {
            if (!silent) {
                System.err.println("会话中断: " + e.getMessage());
            }
        } finally {
            session.close();
        }
        return 0;
    }

    /**
     * 判断输出路径是否为空设备 (Windows 的 NUL 或 Unix 的 /dev/null)。
     */
    private static boolean isNulDevice(String path) {
        if (path == null) {
            return false;
        }
        String normalized = path.trim().replace('/', '\\');
        if ("NUL".equalsIgnoreCase(normalized)) {
            return true;
        }
        return "/dev/null".equals(path.trim());
    }

    /**
     * 解析超时参数(秒, 支持小数)为毫秒。
     *
     * @throws NumberFormatException 取值非数字或为负数
     */
    private static int parseTimeoutSec(String text) {
        double sec = Double.parseDouble(text.trim());
        if (sec < 0) {
            throw new NumberFormatException("negative: " + text);
        }
        return (int) Math.round(sec * 1000.0);
    }

    /**
     * 将命令行选项应用到请求配置。
     * <p>
     * 覆盖: 重定向策略、SSL 验证(-k)、连接超时、整体超时(-m)、自定义 DNS(--resolve)。
     * 未提供的项保持配置默认值。
     */
    private static void applyCliOptions(RequestConfig config, CurlArgParser.CliOptions options) {
        // -L: 跟随重定向(未提供 -L 时保持 curl 默认: 不跟随)
        config.setFollowRedirects(options.isFollowRedirects());
        // -k: 跳过 SSL 证书验证
        config.setInsecure(options.isInsecure());
        // --connect-timeout / -m: 超时(毫秒)
        if (options.getConnectTimeout() != null) {
            config.setConnectTimeoutMs(options.getConnectTimeout().intValue());
        }
        if (options.getMaxTime() != null) {
            config.setCallTimeoutMs(options.getMaxTime().intValue());
        }
        // --resolve: 自定义 DNS
        if (options.getResolve() != null) {
            config.setResolve(options.getResolve());
        }
    }

    // ==================== 输出处理 ====================

    /**
     * 输出响应数据 (响应头 + 响应体 + write-out 格式)。
     */
    private static void outputResponse(ResponseData response, RequestConfig config,
                                       CurlArgParser.CliOptions options) {
        // 错误响应处理: curl 语义下失败请求仍输出 write-out 与已到达的头信息
        boolean failed = response.getError() != null;
        if (failed) {
            if (!options.isSilent()) {
                System.err.println("请求失败: " + response.getError());
            }
        }

        // 确定输出目标: 文件或 stdout
        OutputStream out;
        boolean closeAfter;
        if (options.getOutput() != null) {
            try {
                // Windows 空设备 NUL 与 Unix /dev/null 等价: 丢弃输出而不建文件
                String outName = options.getOutput();
                if (isNulDevice(outName)) {
                    out = new java.io.OutputStream() {
                        @Override
                        public void write(int b) {
                        }

                        @Override
                        public void write(byte[] b, int off, int len) {
                        }
                    };
                    closeAfter = false;
                } else {
                    out = Files.newOutputStream(Paths.get(outName));
                    closeAfter = true;
                }
            } catch (IOException e) {
                log.error("无法打开输出文件: {}", options.getOutput(), e);
                if (!options.isSilent()) {
                    System.err.println("无法打开输出文件: " + options.getOutput());
                }
                // curl 语义: -o 打开失败是错误(curl exit 23)
                System.exit(23);
                return;
            }
        } else {
            out = new FileOutputStream(FileDescriptor.out);
            closeAfter = false;
        }

        try {
            // 输出响应头 (如果 -i)
            if (options.isIncludeHeaders() && !failed) {
                String headersBlock = formatHeadersBlock(response);
                out.write(headersBlock.getBytes(StandardCharsets.UTF_8));
            }

            // 输出响应体
            byte[] bodyBytes = getBodyBytes(response);
            if (bodyBytes.length > 0) {
                out.write(bodyBytes);
            }
            out.flush();
        } catch (IOException e) {
            log.error("输出响应失败", e);
            if (!options.isSilent()) {
                System.err.println("输出响应失败: " + e.getMessage());
            }
        } finally {
            if (closeAfter) {
                try {
                    out.close();
                } catch (IOException ignored) {
                }
            }
        }

        // write-out 格式输出 (始终到 stdout)
        if (options.getWriteOut() != null) {
            String writeOutStr = processWriteOut(options.getWriteOut(), response, config);
            System.out.print(writeOutStr);
            System.out.flush();
        }
    }

    /**
     * 获取响应体的字节数组。
     * 优先使用二进制 Base64 内容,其次使用文本 body。
     */
    private static byte[] getBodyBytes(ResponseData response) {
        if (response.getBinaryBase64() != null && !response.getBinaryBase64().isEmpty()) {
            return Base64.getDecoder().decode(response.getBinaryBase64());
        }
        if (response.getBody() != null) {
            return response.getBody().getBytes(StandardCharsets.UTF_8);
        }
        return new byte[0];
    }

    /**
     * 格式化响应头块 (用于 -i 输出)。
     */
    private static String formatHeadersBlock(ResponseData response) {
        StringBuilder sb = new StringBuilder();
        // 状态行
        String protocol = formatProtocol(response.getProtocol());
        sb.append(protocol).append(" ")
          .append(response.getStatusCode()).append(" ")
          .append(response.getStatusText() != null ? response.getStatusText() : "")
          .append("\r\n");
        // 响应头
        for (Header h : response.getHeaders()) {
            sb.append(h.getKey()).append(": ").append(h.getValue()).append("\r\n");
        }
        sb.append("\r\n");
        return sb.toString();
    }

    /**
     * 格式化 HTTP 协议版本字符串。
     * OkHttp 返回 "http/1.1" 或 "h2", 转换为 "HTTP/1.1" 或 "HTTP/2"。
     */
    private static String formatProtocol(String protocol) {
        if (protocol == null || protocol.isEmpty()) {
            return "HTTP/1.1";
        }
        if (protocol.startsWith("http/")) {
            return "HTTP/" + protocol.substring(5);
        }
        if ("h2".equalsIgnoreCase(protocol)) {
            return "HTTP/2";
        }
        return protocol.toUpperCase();
    }

    // ==================== write-out 格式处理 ====================

    /**
     * 处理 -w/--write-out 格式字符串。
     * <p>
     * 支持变量:
     * <ul>
     *   <li>%{http_code} — HTTP 状态码</li>
     *   <li>%{http_version} — HTTP 版本</li>
     *   <li>%{content_type} — Content-Type</li>
     *   <li>%{size_download} — 下载大小</li>
     *   <li>%{time_total} — 总耗时 (秒)</li>
     *   <li>%{time_connect} — 连接耗时</li>
     *   <li>%{time_starttransfer} — TTFB</li>
     *   <li>%{url_effective} — 最终 URL</li>
     *   <li>%{response_header} — 所有响应头</li>
     * </ul>
     * 支持转义: \n \t \r \\
     */
    private static String processWriteOut(String format, ResponseData response,
                                          RequestConfig config) {
        StringBuilder result = new StringBuilder();
        int i = 0;
        while (i < format.length()) {
            char c = format.charAt(i);

            // 变量 %{...}
            if (c == '%' && i + 1 < format.length() && format.charAt(i + 1) == '{') {
                int end = format.indexOf('}', i + 2);
                if (end >= 0) {
                    String var = format.substring(i + 2, end);
                    result.append(resolveWriteOutVar(var, response, config));
                    i = end + 1;
                    continue;
                }
            }

            // 转义序列
            if (c == '\\' && i + 1 < format.length()) {
                char next = format.charAt(i + 1);
                switch (next) {
                    case 'n': result.append('\n'); break;
                    case 't': result.append('\t'); break;
                    case 'r': result.append('\r'); break;
                    case '\\': result.append('\\'); break;
                    default: result.append(c).append(next); break;
                }
                i += 2;
                continue;
            }

            result.append(c);
            i++;
        }
        return result.toString();
    }

    /**
     * 解析单个 write-out 变量。
     */
    private static String resolveWriteOutVar(String var, ResponseData response,
                                             RequestConfig config) {
        TimingMetrics timing = response.getTiming();
        switch (var) {
            case "http_code":
                return String.valueOf(response.getStatusCode());
            case "http_version":
                return formatProtocol(response.getProtocol());
            case "content_type":
                return response.getContentType() != null ? response.getContentType() : "";
            case "size_download":
                return String.valueOf(response.getSize());
            case "time_total":
                return String.format("%.3f", timing.getTotalMs() / 1000.0);
            case "time_connect":
                return String.format("%.3f", timing.getTcpMs() / 1000.0);
            case "time_starttransfer":
                return String.format("%.3f", timing.getTtfbMs() / 1000.0);
            case "url_effective":
                return response.getFinalUrl() != null && !response.getFinalUrl().trim().isEmpty()
                        ? response.getFinalUrl()
                        : (config.getUrl() != null ? config.getUrl() : "");
            case "response_header": {
                StringBuilder sb = new StringBuilder();
                for (Header h : response.getHeaders()) {
                    sb.append(h.getKey()).append(": ").append(h.getValue()).append("\n");
                }
                return sb.toString();
            }
            default:
                return "%{" + var + "}";
        }
    }

    // ==================== 详细模式输出 ====================

    /**
     * 输出详细的请求/响应信息到 stderr (用于 -v)。
     */
    private static void printVerbose(RequestConfig config, ResponseData response) {
        StringBuilder sb = new StringBuilder();

        // 请求信息
        sb.append("* Connecting to ").append(config.getUrl()).append("\n");
        sb.append("> ").append(config.getMethod()).append(" ")
          .append(extractPath(config.getUrl())).append(" HTTP/1.1\n");
        sb.append("> Host: ").append(extractHost(config.getUrl())).append("\n");
        for (Header h : config.getHeaders()) {
            if (h.isEnabled() && h.getKey() != null) {
                sb.append("> ").append(h.getKey()).append(": ").append(h.getValue()).append("\n");
            }
        }
        sb.append("> \n");

        // 响应信息
        if (response.getError() != null) {
            sb.append("* Error: ").append(response.getError()).append("\n");
        } else {
            sb.append("< ").append(formatProtocol(response.getProtocol())).append(" ")
              .append(response.getStatusCode()).append(" ")
              .append(response.getStatusText() != null ? response.getStatusText() : "")
              .append("\n");
            for (Header h : response.getHeaders()) {
                sb.append("< ").append(h.getKey()).append(": ").append(h.getValue()).append("\n");
            }
            sb.append("< \n");
            // 性能指标
            TimingMetrics timing = response.getTiming();
            sb.append("* DNS: ").append(timing.getDnsMs()).append("ms")
              .append(", TCP: ").append(timing.getTcpMs()).append("ms")
              .append(", TLS: ").append(timing.getTlsMs()).append("ms")
              .append(", TTFB: ").append(timing.getTtfbMs()).append("ms")
              .append(", Total: ").append(timing.getTotalMs()).append("ms\n");
        }

        System.err.print(sb);
        System.err.flush();
    }

    /** 从 URL 中提取路径部分 (含查询参数, 不含 fragment) */
    private static String extractPath(String url) {
        if (url == null) return "/";
        try {
            int schemeEnd = url.indexOf("://");
            int start = schemeEnd >= 0 ? url.indexOf('/', schemeEnd + 3) : url.indexOf('/');
            if (start < 0) return "/";
            String path = url.substring(start);
            // fragment 是客户端片段, 不随请求发送, 显示时同样剥离
            int fragIdx = path.indexOf('#');
            if (fragIdx >= 0) path = path.substring(0, fragIdx);
            return path.isEmpty() ? "/" : path;
        } catch (Exception e) {
            return "/";
        }
    }

    /** 从 URL 中提取 Host 部分 */
    private static String extractHost(String url) {
        if (url == null) return "";
        try {
            int schemeEnd = url.indexOf("://");
            int start = schemeEnd >= 0 ? schemeEnd + 3 : 0;
            int end = url.indexOf('/', start);
            if (end < 0) end = url.length();
            // 去除查询参数和端口后的部分暂保留 (Host 含端口)
            int queryIdx = url.indexOf('?', start);
            if (queryIdx >= 0 && queryIdx < end) end = queryIdx;
            return url.substring(start, end);
        } catch (Exception e) {
            return "";
        }
    }

    // ==================== 退出码 ====================

    /**
     * 确定退出码。
     * <ul>
     *   <li>连接错误 (response.error != null) → 1</li>
     *   <li>HTTP 4xx/5xx → 22 (curl 的 CURLE_HTTP_RETURNED_ERROR, 与 -f 行为一致)</li>
     *   <li>其他 → 0</li>
     * </ul>
     */
    private static int determineExitCode(ResponseData response) {
        if (response.getError() != null) {
            return 1;
        }
        int code = response.getStatusCode();
        if (code >= 400 && code <= 599) {
            return 22; // CURLE_HTTP_RETURNED_ERROR: 4xx/5xx 统一返回 22, 与 curl -f 一致
        }
        return 0;
    }

    // ==================== 帮助与版本 ====================

    /**
     * 打印帮助信息。
     */
    private static void printHelp() {
        String nl = System.lineSeparator();
        StringBuilder sb = new StringBuilder();
        sb.append("Jcurl CLI — curl 兼容的 HTTP 客户端").append(nl);
        sb.append(nl);
        sb.append("用法: java -jar jcurl-core.jar [选项] URL").append(nl);
        sb.append(nl);
        sb.append("选项:").append(nl);
        sb.append("  -X, --request METHOD      指定 HTTP 请求方法 (GET/POST/PUT/DELETE/PATCH/HEAD/OPTIONS)").append(nl);
        sb.append("  -G, --get                 将 -d 数据放入 URL 查询参数").append(nl);
        sb.append("  -H, --header HEADER       添加请求头 (格式: Key: Value)").append(nl);
        sb.append("  -A, --user-agent AGENT    设置 User-Agent").append(nl);
        sb.append("  -e, --referer URL         设置 Referer").append(nl);
        sb.append("      --compressed          请求压缩 (Accept-Encoding: gzip, deflate)").append(nl);
        sb.append("  -d, --data DATA           发送数据 (默认 POST, Content-Type: application/x-www-form-urlencoded)").append(nl);
        sb.append("                            支持 @file 语法读取文件").append(nl);
        sb.append("      --data-raw DATA       同 -d 但不解析 @file").append(nl);
        sb.append("      --data-binary DATA    二进制数据 (@file 读取不处理换行)").append(nl);
        sb.append("      --data-urlencode DATA URL 编码后发送").append(nl);
        sb.append("  -F, --form KEY=VALUE      multipart/form-data (支持 @file)").append(nl);
        sb.append("  -T, --upload-file FILE    上传文件 (PUT 模式)").append(nl);
        sb.append("  -u, --user USER:PASS      Basic 认证").append(nl);
        sb.append("      --bearer TOKEN        Bearer Token 认证").append(nl);
        sb.append("  -b, --cookie COOKIE       发送 Cookie (字符串或 @file)").append(nl);
        sb.append("  -o, --output FILE         输出到文件").append(nl);
        sb.append("  -i, --include             输出中包含响应头").append(nl);
        sb.append("  -s, --silent              静默模式").append(nl);
        sb.append("  -v, --verbose             详细模式").append(nl);
        sb.append("  -w, --write-out FORMAT    自定义输出格式").append(nl);
        sb.append("  -L, --location            跟随重定向").append(nl);
        sb.append("      --connect-timeout SEC 连接超时 (秒)").append(nl);
        sb.append("  -m, --max-time SEC        最大请求时间 (秒)").append(nl);
        sb.append("  -k, --insecure            跳过 SSL 验证").append(nl);
        sb.append("      --resolve HOST:PORT:ADDR  自定义 DNS 解析 (IPv6 地址须用 [::1] 括号形式, 端口 0 表示不限定)").append(nl);
        sb.append("      --url URL             显式指定 URL").append(nl);
        sb.append("  -h, --help                显示帮助信息").append(nl);
        sb.append("      --version             显示版本信息").append(nl);
        sb.append(nl);
        sb.append("网络工具子命令 (不发起 HTTP 请求):").append(nl);
        sb.append("  nslookup <host> [dns1,dns2...]  DNS 解析, 打印全部地址记录 (可指定多个 DNS 服务器)").append(nl);
        sb.append("  ping <host> [-c 次数] [-w 秒]   ICMP 回显探测 (等价 ping)").append(nl);
        sb.append("  tcping <host> <port> [秒]  TCP 端口连通性探测 (等价 tcping)").append(nl);
        sb.append("  tracert <host> [-m 跳数] [-w 秒]  路由追踪 (等价 tracert/traceroute)").append(nl);
        sb.append("  telnet <host> <port> [秒]  交互式 TCP 会话 (输入 quit/exit 退出)").append(nl);
        sb.append(nl);
        sb.append("write-out 变量:").append(nl);
        sb.append("  %{http_code}              HTTP 状态码").append(nl);
        sb.append("  %{http_version}           HTTP 版本").append(nl);
        sb.append("  %{content_type}           Content-Type").append(nl);
        sb.append("  %{size_download}          下载大小").append(nl);
        sb.append("  %{time_total}             总耗时 (秒)").append(nl);
        sb.append("  %{time_connect}           连接耗时").append(nl);
        sb.append("  %{time_starttransfer}     TTFB").append(nl);
        sb.append("  %{url_effective}          最终 URL").append(nl);
        sb.append("  %{response_header}        所有响应头").append(nl);
        sb.append("  \\n                        换行").append(nl);
        sb.append(nl);
        sb.append("退出码:").append(nl);
        sb.append("  0     成功").append(nl);
        sb.append("  1     连接错误").append(nl);
        sb.append("  2     参数错误").append(nl);
        sb.append("  22    HTTP 错误 (4xx/5xx, 对应 curl 的 CURLE_HTTP_RETURNED_ERROR)").append(nl);
        sb.append(nl);
        sb.append("示例:").append(nl);
        sb.append("  java -jar jcurl-core.jar https://httpbin.org/get").append(nl);
        sb.append("  java -jar jcurl-core.jar -X POST -d '{\"key\":\"value\"}' -H \"Content-Type: application/json\" https://httpbin.org/post").append(nl);
        sb.append("  java -jar jcurl-core.jar -u user:pass https://httpbin.org/basic-auth/user/pass").append(nl);
        sb.append("  java -jar jcurl-core.jar -s -o response.json -w \"%{http_code}\\n\" https://httpbin.org/get").append(nl);
        System.out.print(sb);
    }

    /**
     * 打印版本信息。
     */
    private static void printVersion() {
        System.out.println("Jcurl CLI v" + VERSION);
    }
}
