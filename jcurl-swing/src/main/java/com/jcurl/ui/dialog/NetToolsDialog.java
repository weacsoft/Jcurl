package com.jcurl.ui.dialog;

import com.jcurl.plugin.net.DnsLookup;
import com.jcurl.plugin.net.IcmpPing;
import com.jcurl.plugin.net.TcpPing;
import com.jcurl.plugin.net.TelnetClient;
import com.jcurl.plugin.net.Traceroute;
import net.miginfocom.swing.MigLayout;

import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import java.awt.Color;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 网络工具对话框 — 提供三项基础网络诊断功能:
 * <ul>
 *   <li>域名解析 (nslookup 等价): 解析主机名的全部 IPv4/IPv6 记录</li>
 *   <li>TCP 探测 (tcping 等价): 测量到目标 TCP 端口的连接建立耗时</li>
 *   <li>Telnet 会话: 与目标 TCP 端口建立交互式字符会话</li>
 * </ul>
 * <p>
 * 每个标签页顶部为参数输入区, 其下为独占的输出区(占满剩余高度), 两者之间无空隙。
 * 底层实现复用 jcurl-plugin-api 的 {@code com.jcurl.plugin.net} 包 (纯 JDK, 不依赖网络栈)。
 * 所有网络操作在后台单线程执行, 结果回投 Swing 事件线程, 不阻塞界面。
 * 由 MainFrame 通过 new 创建, 模态显示。
 */
public class NetToolsDialog extends JDialog {

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "jcurl-net-tools");
        t.setDaemon(true);
        return t;
    });

    private final JTabbedPane tabbedPane = new JTabbedPane();

    /** 标签页索引常量: 与构造方法中 addTab 的顺序一一对应 */
    private static final int TAB_NSLOOKUP = 0;
    private static final int TAB_TCP_PING = 1;
    private static final int TAB_TELNET = 2;
    private static final int TAB_ICMP_PING = 3;
    private static final int TAB_TRACEROUTE = 4;

    /** 各标签页的输出区 (与 tabbedPane 的标签一一对应) */
    private final List<JTextArea> tabOutputs = new ArrayList<>();

    private TelnetClient.Session telnetSession;

    // Telnet 会话页控件 (提升到实例字段, 供 closeTelnet 复位)
    private JTextField telnetHostField;
    private JTextField telnetPortField;
    private JTextField telnetCommandField;
    private JButton telnetConnectButton;
    private JButton telnetSendButton;
    private JButton telnetCloseButton;

    public NetToolsDialog(JFrame parent) {
        super(parent, "网络工具", true);
        setResizable(true);

        tabbedPane.addTab("域名解析", createNslookupTab());
        tabbedPane.addTab("TCP 探测", createTcpPingTab());
        tabbedPane.addTab("Telnet 会话", createTelnetTab());
        tabbedPane.addTab("ICMP Ping", createIcmpPingTab());
        tabbedPane.addTab("路由追踪", createTracerouteTab());

        // fill 使 JTabbedPane 占满整个对话框 (push 在本版本 MigLayout 下不会拉伸组件)
        JPanel root = new JPanel(new MigLayout("insets 10", "[grow, fill]", "[grow, fill]"));
        root.add(tabbedPane);
        setContentPane(root);
        setSize(680, 540);
        setLocationRelativeTo(parent);

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent e) {
                closeTelnet();
                executor.shutdownNow();
            }
        });
    }

    /**
     * 解析端口文本: 必须是 1-65535 的整数, 否则返回 null (调用方据此提示并中止)。
     */
    private static Integer parsePort(String portText) {
        if (portText == null || portText.isEmpty()) {
            return null;
        }
        try {
            int port = Integer.parseInt(portText.trim());
            if (port >= 1 && port <= 65535) {
                return port;
            }
            return null;
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    // ==================== 域名解析 ====================

    /** DNS 提供商列表模型: 支持多服务器逐一查询, 结果按列表输出。 */
    private final DefaultListModel<String> dnsServerModel = new DefaultListModel<>();

    private JPanel createNslookupTab() {
        final JTextField hostField = new JTextField(24);
        hostField.getAccessibleContext().setAccessibleDescription("要解析的主机名或 IP 地址");
        final JTextField serverField = new JTextField(20);
        serverField.getAccessibleContext().setAccessibleDescription("DNS 服务器地址, 回车或点击添加加入列表");
        final JList<String> serverList = new JList<>(dnsServerModel);
        serverList.getAccessibleContext().setAccessibleDescription("已添加的 DNS 服务器列表");
        serverList.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        // 预置常用公共 DNS, 便于直接体验多提供商对比
        dnsServerModel.addElement("8.8.8.8");
        dnsServerModel.addElement("1.1.1.1");
        dnsServerModel.addElement("223.5.5.5");
        final JScrollPane serverListScroll = new JScrollPane(serverList);
        serverListScroll.setBorder(new EmptyBorder(2, 2, 2, 2));

        final JButton addServerButton = new JButton("添加");
        addServerButton.addActionListener(e -> {
            String s = serverField.getText() == null ? "" : serverField.getText().trim();
            if (s.isEmpty()) {
                return;
            }
            if (!dnsServerModel.contains(s)) {
                dnsServerModel.addElement(s);
            }
            serverField.setText("");
        });
        serverField.addActionListener(e -> addServerButton.doClick());
        final JButton removeServerButton = new JButton("移除选中");
        removeServerButton.addActionListener(e -> {
            int idx = serverList.getSelectedIndex();
            if (idx >= 0) {
                dnsServerModel.remove(idx);
            }
        });

        final JButton runButton = new JButton("解析");
        runButton.addActionListener(e -> async(TAB_NSLOOKUP, () -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            if (host.isEmpty()) {
                append("请输入主机名。\n", TAB_NSLOOKUP);
                return;
            }
            List<String> servers = new ArrayList<>();
            for (int i = 0; i < dnsServerModel.size(); i++) {
                servers.add(dnsServerModel.get(i));
            }
            StringBuilder sb = new StringBuilder();
            sb.append("名称: ").append(host).append('\n');
            if (servers.isEmpty()) {
                sb.append("(未指定 DNS 服务器, 使用系统默认解析)\n");
                try {
                    List<DnsLookup.DnsRecord> records = DnsLookup.resolve(host);
                    for (DnsLookup.DnsRecord record : records) {
                        sb.append("          ").append(record.getAddress())
                                .append("    [").append(record.family()).append(']').append('\n');
                    }
                } catch (Exception ex) {
                    sb.append("无法解析主机: ").append(ex.getMessage()).append('\n');
                }
                append(sb.toString(), TAB_NSLOOKUP);
                return;
            }
            sb.append("DNS 服务器 (").append(servers.size()).append(" 个):\n");
            List<DnsLookup.ServerResult> results = DnsLookup.resolveViaServers(host, servers, 3000);
            for (DnsLookup.ServerResult result : results) {
                sb.append("  [").append(result.getServer()).append("]");
                if (result.isSuccess()) {
                    sb.append("  ").append(result.getElapsedMs()).append("ms\n");
                    for (DnsLookup.DnsRecord record : result.getRecords()) {
                        sb.append("        ").append(record.getAddress())
                                .append("    [").append(record.family()).append(']').append('\n');
                    }
                } else {
                    sb.append("  失败: ").append(result.getError()).append('\n');
                }
            }
            append(sb.toString(), TAB_NSLOOKUP);
        }));

        JPanel serverRow = panelRow(new JLabel("DNS 服务器:"), serverField, addServerButton, removeServerButton);
        JPanel listPanel = new JPanel(new MigLayout("insets 0, gap 6", "[grow, fill]", "[grow, fill]"));
        listPanel.add(serverListScroll, "grow, push, wrap");
        return wrapTab(
                panelRow(new JLabel("主机名:"), hostField),
                serverRow,
                fullRow(listPanel),
                panelRow(runButton));
    }

    // ==================== ICMP Ping ====================

    private JPanel createIcmpPingTab() {
        final JTextField hostField = new JTextField(24);
        hostField.getAccessibleContext().setAccessibleDescription("目标主机名或 IP 地址");
        final JTextField countField = new JTextField(6);
        countField.setText("4");
        countField.getAccessibleContext().setAccessibleDescription("探测次数 (1-100)");
        final JButton runButton = new JButton("Ping");
        runButton.addActionListener(e -> async(TAB_ICMP_PING, () -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            if (host.isEmpty()) {
                append("请输入主机名或 IP 地址。\n", TAB_ICMP_PING);
                return;
            }
            int count = 4;
            try {
                count = Integer.parseInt(countField.getText().trim());
            } catch (NumberFormatException ignored) {
                // 非法输入回退默认 4 次
            }
            if (count < 1 || count > 100) {
                append("探测次数必须为 1-100 的整数。\n", TAB_ICMP_PING);
                return;
            }
            IcmpPing.PingSummary summary = IcmpPing.ping(host, count, 3000);
            append(summary.toString() + "\n", TAB_ICMP_PING);
        }));
        return wrapTab(
                panelRow(new JLabel("主机名:"), hostField, new JLabel("次数:"), countField),
                panelRow(runButton));
    }

    // ==================== 路由追踪 ====================

    private JPanel createTracerouteTab() {
        final JTextField hostField = new JTextField(24);
        hostField.getAccessibleContext().setAccessibleDescription("目标主机名或 IP 地址");
        final JTextField hopField = new JTextField(6);
        hopField.setText("30");
        hopField.getAccessibleContext().setAccessibleDescription("最大跳数 (1-64)");
        final JButton runButton = new JButton("追踪");
        runButton.addActionListener(e -> async(TAB_TRACEROUTE, () -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            if (host.isEmpty()) {
                append("请输入主机名或 IP 地址。\n", TAB_TRACEROUTE);
                return;
            }
            int maxHops = 30;
            try {
                maxHops = Integer.parseInt(hopField.getText().trim());
            } catch (NumberFormatException ignored) {
                // 非法输入回退默认 30 跳
            }
            if (maxHops < 1 || maxHops > 64) {
                append("最大跳数必须为 1-64 的整数。\n", TAB_TRACEROUTE);
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("追踪到 ").append(host).append(" 的路由 (最多 ").append(maxHops).append(" 跳):\n");
            List<Traceroute.HopResult> hops = Traceroute.trace(host, maxHops, 3000);
            for (Traceroute.HopResult hop : hops) {
                sb.append(hop.toString()).append('\n');
            }
            append(sb.toString(), TAB_TRACEROUTE);
        }));
        return wrapTab(
                panelRow(new JLabel("主机名:"), hostField, new JLabel("最大跳数:"), hopField),
                panelRow(runButton));
    }

    // ==================== TCP 探测 ====================

    private JPanel createTcpPingTab() {
        final JTextField hostField = new JTextField(24);
        final JTextField portField = new JTextField(8);
        portField.setText("443");
        portField.getAccessibleContext().setAccessibleDescription("TCP 端口 (1-65535)");
        final JButton runButton = new JButton("探测");
        runButton.addActionListener(e -> async(TAB_TCP_PING, () -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            String portText = portField.getText() == null ? "" : portField.getText().trim();
            if (host.isEmpty()) {
                append("请输入主机名或 IP 地址。\n", TAB_TCP_PING);
                return;
            }
            Integer port = parsePort(portText);
            if (port == null) {
                append("端口必须为 1-65535 的整数。\n", TAB_TCP_PING);
                return;
            }
            TcpPing.PingResult result = TcpPing.ping(host, port, 5000);
            append(result.toString() + "\n", TAB_TCP_PING);
        }));
        return wrapTab(
                panelRow(new JLabel("主机名:"), hostField, new JLabel("端口:"), portField),
                panelRow(runButton));
    }

    // ==================== Telnet 会话 ====================

    private JPanel createTelnetTab() {
        final JTextField hostField = new JTextField(24);
        final JTextField portField = new JTextField(8);
        portField.setText("25");
        portField.getAccessibleContext().setAccessibleDescription("TCP 端口 (1-65535)");
        final JTextField commandField = new JTextField(24);
        commandField.getAccessibleContext().setAccessibleDescription("要发送的命令 (输入 quit 结束会话)");
        final JButton connectButton = new JButton("连接");
        final JButton sendButton = new JButton("发送");
        final JButton closeButton = new JButton("断开");
        telnetHostField = hostField;
        telnetPortField = portField;
        telnetCommandField = commandField;
        telnetConnectButton = connectButton;
        telnetSendButton = sendButton;
        telnetCloseButton = closeButton;
        closeButton.setEnabled(false);
        sendButton.setEnabled(false);
        commandField.setEnabled(false);

        connectButton.addActionListener(e -> async(TAB_TELNET, () -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            String portText = portField.getText() == null ? "" : portField.getText().trim();
            if (host.isEmpty()) {
                append("请输入主机名或 IP 地址。\n", TAB_TELNET);
                return;
            }
            Integer port = parsePort(portText);
            if (port == null) {
                append("端口必须为 1-65535 的整数。\n", TAB_TELNET);
                return;
            }
            TelnetClient.Session session;
            try {
                session = TelnetClient.connect(host, port, 10000, StandardCharsets.UTF_8);
            } catch (Exception ex) {
                append("连接失败: " + ex.getMessage() + "\n", TAB_TELNET);
                return;
            }
            telnetSession = session;
            try {
                session.setSoTimeout(500);
            } catch (Exception ignored) {
            }
            append("已连接到 " + host + ":" + port + " — 在下方输入命令并点击发送; 输入 quit 结束会话。\n", TAB_TELNET);
            SwingUtilities.invokeLater(() -> {
                connectButton.setEnabled(false);
                sendButton.setEnabled(true);
                closeButton.setEnabled(true);
                commandField.setEnabled(true);
                commandField.requestFocusInWindow();
            });
            startTelnetReader(session);
        }));

        sendButton.addActionListener(e -> async(TAB_TELNET, () -> {
            TelnetClient.Session s = telnetSession;
            String line = commandField.getText() == null ? "" : commandField.getText().trim();
            if (s == null || !s.isOpen()) {
                append("当前没有活动会话。\n", TAB_TELNET);
                return;
            }
            if (line.isEmpty()) {
                return;
            }
            try {
                s.sendLine(line);
                append("> " + line + "\n", TAB_TELNET);
            } catch (Exception ex) {
                append("发送失败: " + ex.getMessage() + "\n", TAB_TELNET);
            }
            commandField.setText("");
        }));

        closeButton.addActionListener(e -> async(TAB_TELNET, this::closeTelnet));

        return wrapTab(
                panelRow(new JLabel("主机名:"), hostField, new JLabel("端口:"), portField),
                panelRow(commandField, connectButton, sendButton, closeButton));
    }

    // ==================== 布局辅助 ====================

    /**
     * 构造一个标签页: 顶部为若干参数行, 其下为独占的输出区。
     * wrap 1 强制组件逐行换行 (本版本 MigLayout 下行规格里无 wrap 会被当作列规格);
     * 末行 grow, fill 使输出区占满剩余垂直空间, 参数区与输出区之间无空隙。
     */
    private JPanel wrapTab(JPanel... rows) {
        StringBuilder rowSpec = new StringBuilder();
        for (int i = 0; i < rows.length; i++) {
            rowSpec.append("[]");
        }
        rowSpec.append("[grow, fill]");
        JPanel tab = new JPanel(new MigLayout("insets 0, gap 8, wrap 1", "[grow, fill]", rowSpec.toString()));
        for (JPanel row : rows) {
            tab.add(row);
        }
        JTextArea area = newOutputArea();
        tabOutputs.add(area);
        JScrollPane out = new JScrollPane(area);
        out.setBorder(new EmptyBorder(4, 4, 4, 4));
        tab.add(out);
        return tab;
    }

    /** 一行水平排列的参数/按钮: 标签列 56px 定宽, 其余控件等宽增长 */
    private JPanel panelRow(JComponent... comps) {
        StringBuilder cols = new StringBuilder("[56][grow, fill]");
        for (int i = 2; i < comps.length; i++) {
            cols.append(i % 2 == 0 ? "[56]" : "[grow, fill]");
        }
        JPanel row = new JPanel(new MigLayout("insets 0, gap 6", cols.toString(), "center"));
        for (JComponent c : comps) {
            row.add(c);
        }
        return row;
    }

    /** 构造一个仅含列表/面板的无标签行: 组件占满整行宽度 */
    private JPanel fullRow(JComponent... comps) {
        JPanel row = new JPanel(new MigLayout("insets 0, gap 6", "[grow, fill]", "center"));
        for (JComponent c : comps) {
            row.add(c, "grow, fill");
        }
        return row;
    }

    private JTextArea newOutputArea() {
        JTextArea area = new JTextArea();
        area.setEditable(false);
        area.setLineWrap(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        area.setBackground(new Color(24, 26, 28));
        area.setForeground(new Color(220, 224, 228));
        area.setCaretColor(new Color(220, 224, 228));
        return area;
    }

    /**
     * 启动后台读取循环: 从会话输入流按 SO 超时窗口逐段读取, 回投到 Swing 线程显示。
     * 会话断开或窗口关闭时循环退出。
     *
     * <p><b>必须使用独立线程而非共享 {@link #executor}:</b> 该读循环在会话存活期间永不返回,
     * 若提交到单线程共享池, 会永久占住唯一线程, 导致发送/断开/其它标签页的操作全部排队得不到执行
     * (整个对话框死锁)。故读循环单独跑在一个守护线程里, 与共享池解耦。</p>
     *
     * <p>读流固定使用 UTF-8, 与 {@code TelnetClient.connect(host, port, timeout, UTF_8)} 的写侧一致,
     * 避免平台默认字符集 (中文 Windows 为 GBK) 与 UTF-8 多字节内容不匹配导致的乱码。</p>
     */
    private void startTelnetReader(final TelnetClient.Session session) {
        Thread readerThread = new Thread(() -> {
            try {
                // 固定 UTF-8, 与连接时写侧字符集对称
                BufferedReader reader = new BufferedReader(new InputStreamReader(session.getInputStream(), StandardCharsets.UTF_8));
                while (session.isOpen() && isShowing()) {
                    StringBuilder buf = new StringBuilder();
                    int ch;
                    try {
                        while ((ch = reader.read()) != -1) {
                            buf.append((char) ch);
                        }
                    } catch (java.net.SocketTimeoutException timeout) {
                        // SO 超时: 本窗口内无数据, 继续轮询
                    }
                    if (buf.length() > 0) {
                        append(buf.toString(), TAB_TELNET);
                    }
                    if (!session.isOpen()) {
                        break;
                    }
                }
                append("\n[连接已断开]\n", TAB_TELNET);
            } catch (Exception ignored) {
                // 会话结束
            }
        }, "jcurl-telnet-reader");
        readerThread.setDaemon(true);
        readerThread.start();
    }

    private void closeTelnet() {
        if (telnetSession != null) {
            try {
                telnetSession.close();
            } catch (Exception ignored) {
            }
            telnetSession = null;
            append("会话已断开。\n", TAB_TELNET);
        }
        if (telnetSendButton == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            telnetConnectButton.setEnabled(true);
            telnetSendButton.setEnabled(false);
            telnetCloseButton.setEnabled(false);
            telnetCommandField.setEnabled(false);
            telnetCommandField.setText("");
        });
    }

    // ==================== 公共 ====================

    /**
     * 在后台线程执行任务, 输出固定路由到 {@code tabIndex} 对应的标签页。
     * <p>
     * tabIndex 在任务提交时 (EDT) 捕获, 而非任务完成时读取当前选中标签:
     * 后台任务完成时用户可能已切换到别的标签页, 按当前选中索引路由会把
     * 结果写进错误的输出区。
     */
    private void async(final int tabIndex, final Runnable task) {
        executor.submit(() -> {
            try {
                task.run();
            } catch (Exception e) {
                append("操作失败: " + e.getMessage() + "\n", tabIndex);
            }
        });
    }

    private void append(final String text, final int tabIndex) {
        if (SwingUtilities.isEventDispatchThread()) {
            doAppend(text, tabIndex);
        } else {
            SwingUtilities.invokeLater(() -> doAppend(text, tabIndex));
        }
    }

    private void doAppend(String text, int tabIndex) {
        if (tabIndex < 0 || tabIndex >= tabOutputs.size()) {
            return;
        }
        JTextArea area = tabOutputs.get(tabIndex);
        area.append(text);
        area.setCaretPosition(area.getDocument().getLength());
    }
}
