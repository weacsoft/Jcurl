package com.jcurl.ui.dialog;

import com.jcurl.plugin.net.DnsLookup;
import com.jcurl.plugin.net.TcpPing;
import com.jcurl.plugin.net.TelnetClient;
import net.miginfocom.swing.MigLayout;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextField;
import javax.swing.JTextArea;
import javax.swing.JScrollPane;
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
        tabbedPane.addChangeListener(e -> {
            // 输出按当前选中的标签路由 (append 在后台线程调用, 此处只记录索引)
        });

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

    // ==================== 域名解析 ====================

    private JPanel createNslookupTab() {
        final JTextField hostField = new JTextField(24);
        hostField.getAccessibleContext().setAccessibleDescription("要解析的主机名或 IP 地址");
        final JButton runButton = new JButton("解析");
        runButton.addActionListener(e -> async(() -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            if (host.isEmpty()) {
                append("请输入主机名。\n");
                return;
            }
            try {
                List<DnsLookup.DnsRecord> records = DnsLookup.resolve(host);
                StringBuilder sb = new StringBuilder();
                sb.append("名称:    ").append(host).append('\n');
                for (DnsLookup.DnsRecord record : records) {
                    sb.append("          ").append(record.getAddress())
                            .append("    [").append(record.family()).append(']').append('\n');
                }
                append(sb.toString());
            } catch (Exception ex) {
                append("无法解析主机: " + ex.getMessage() + "\n");
            }
        }));
        return wrapTab(
                panelRow(new JLabel("主机名:"), hostField),
                panelRow(runButton));
    }

    // ==================== TCP 探测 ====================

    private JPanel createTcpPingTab() {
        final JTextField hostField = new JTextField(24);
        final JTextField portField = new JTextField(8);
        portField.setText("443");
        portField.getAccessibleContext().setAccessibleDescription("TCP 端口 (1-65535)");
        final JButton runButton = new JButton("探测");
        runButton.addActionListener(e -> async(() -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            String portText = portField.getText() == null ? "" : portField.getText().trim();
            if (host.isEmpty()) {
                append("请输入主机名或 IP 地址。\n");
                return;
            }
            int port;
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException ex) {
                append("端口必须为 1-65535 的整数。\n");
                return;
            }
            TcpPing.PingResult result = TcpPing.ping(host, port, 5000);
            append(result.toString() + "\n");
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

        connectButton.addActionListener(e -> async(() -> {
            String host = hostField.getText() == null ? "" : hostField.getText().trim();
            String portText = portField.getText() == null ? "" : portField.getText().trim();
            if (host.isEmpty()) {
                append("请输入主机名或 IP 地址。\n");
                return;
            }
            int port;
            try {
                port = Integer.parseInt(portText);
            } catch (NumberFormatException ex) {
                append("端口必须为 1-65535 的整数。\n");
                return;
            }
            TelnetClient.Session session;
            try {
                session = TelnetClient.connect(host, port, 10000, StandardCharsets.UTF_8);
            } catch (Exception ex) {
                append("连接失败: " + ex.getMessage() + "\n");
                return;
            }
            telnetSession = session;
            try {
                session.setSoTimeout(500);
            } catch (Exception ignored) {
            }
            append("已连接到 " + host + ":" + port + " — 在下方输入命令并点击发送; 输入 quit 结束会话。\n");
            SwingUtilities.invokeLater(() -> {
                connectButton.setEnabled(false);
                sendButton.setEnabled(true);
                closeButton.setEnabled(true);
                commandField.setEnabled(true);
                commandField.requestFocusInWindow();
            });
            startTelnetReader(session);
        }));

        sendButton.addActionListener(e -> async(() -> {
            TelnetClient.Session s = telnetSession;
            String line = commandField.getText() == null ? "" : commandField.getText().trim();
            if (s == null || !s.isOpen()) {
                append("当前没有活动会话。\n");
                return;
            }
            if (line.isEmpty()) {
                return;
            }
            try {
                s.sendLine(line);
                append("> " + line + "\n");
            } catch (Exception ex) {
                append("发送失败: " + ex.getMessage() + "\n");
            }
            commandField.setText("");
        }));

        closeButton.addActionListener(e -> async(this::closeTelnet));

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
                        append(buf.toString());
                    }
                    if (!session.isOpen()) {
                        break;
                    }
                }
                append("\n[连接已断开]\n");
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
            append("会话已断开。\n");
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

    /** 在后台线程执行任务 (结果通过 {@link #append} 回投 Swing 线程) */
    private void async(Runnable task) {
        executor.submit(() -> {
            try {
                task.run();
            } catch (Exception e) {
                append("操作失败: " + e.getMessage() + "\n");
            }
        });
    }

    private void append(final String text) {
        if (SwingUtilities.isEventDispatchThread()) {
            doAppend(text);
        } else {
            SwingUtilities.invokeLater(() -> doAppend(text));
        }
    }

    private void doAppend(String text) {
        int idx;
        try {
            idx = tabbedPane.getSelectedIndex();
        } catch (Exception e) {
            return;
        }
        if (idx < 0 || idx >= tabOutputs.size()) {
            return;
        }
        JTextArea area = tabOutputs.get(idx);
        area.append(text);
        area.setCaretPosition(area.getDocument().getLength());
    }
}
