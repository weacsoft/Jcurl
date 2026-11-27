package com.jcurl.ui.dialog;

import com.jcurl.plugin.net.DnsLookup;
import com.jcurl.plugin.net.TcpPing;
import com.jcurl.plugin.net.TelnetClient;
import net.miginfocom.swing.MigLayout;

import javax.swing.JButton;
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
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Font;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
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
 * 底层实现复用 jcurl-plugin-api 的 {@code com.jcurl.plugin.net} 包 (纯 JDK, 不依赖网络栈)。
 * 所有网络操作在后台单线程执行, 结果回投 Swing 事件线程, 不阻塞界面。
 * 非 Spring 管理的组件, 由 MainFrame 通过 new 创建, 模态显示。
 */
public class NetToolsDialog extends JDialog {

    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "jcurl-net-tools");
        t.setDaemon(true);
        return t;
    });

    private final JTabbedPane tabbedPane = new JTabbedPane();

    private final JTextArea outputArea = new JTextArea(14, 56);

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

        outputArea.setEditable(false);
        outputArea.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        outputArea.setBackground(new Color(24, 26, 28));
        outputArea.setForeground(new Color(220, 224, 228));
        JScrollPane outputScroll = new JScrollPane(outputArea);
        outputScroll.setBorder(new EmptyBorder(6, 6, 6, 6));

        tabbedPane.addTab("域名解析", createNslookupTab());
        tabbedPane.addTab("TCP 探测", createTcpPingTab());
        tabbedPane.addTab("Telnet 会话", createTelnetTab());

        JPanel root = new JPanel(new BorderLayout(8, 8));
        root.setBorder(new EmptyBorder(10, 10, 10, 10));
        root.add(tabbedPane, BorderLayout.CENTER);
        root.add(outputScroll, BorderLayout.SOUTH);
        setContentPane(root);
        setSize(640, 520);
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
        final JTextField hostField = new JTextField(30);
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
        return buildTab("主机名", hostField, runButton);
    }

    // ==================== TCP 探测 ====================

    private JPanel createTcpPingTab() {
        final JTextField hostField = new JTextField(18);
        final JTextField portField = new JTextField(8);
        portField.setText("443");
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
        final JPanel panel = new JPanel(new MigLayout("insets 8", "[40][220][]", "center"));
        panel.add(new JLabel("主机名:"), "");
        panel.add(hostField, "");
        panel.add(new JLabel(""), "");
        panel.add(new JLabel("端口:"), "");
        panel.add(portField, "");
        panel.add(runButton, "");
        return panel;
    }

    // ==================== Telnet 会话 ====================

    private JPanel createTelnetTab() {
        final JTextField hostField = new JTextField(18);
        final JTextField portField = new JTextField(8);
        portField.setText("25");
        final JButton connectButton = new JButton("连接");
        final JButton sendButton = new JButton("发送");
        final JButton closeButton = new JButton("断开");
        final JTextField commandField = new JTextField(24);
        telnetHostField = hostField;
        telnetPortField = portField;
        telnetConnectButton = connectButton;
        telnetSendButton = sendButton;
        telnetCloseButton = closeButton;
        telnetCommandField = commandField;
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

        final JPanel panel = new JPanel(new MigLayout("insets 8", "[40][220][]", "center"));
        panel.add(new JLabel("主机名:"), "");
        panel.add(hostField, "");
        panel.add(new JLabel(""), "");
        panel.add(new JLabel("端口:"), "");
        panel.add(portField, "");
        panel.add(connectButton, "");
        panel.add(new JLabel("命令:"), "");
        panel.add(commandField, "");
        panel.add(sendButton, "");
        panel.add(closeButton, "");
        return panel;
    }

    /**
     * 启动后台读取循环: 从会话输入流按 SO 超时窗口逐段读取, 回投到 Swing 线程显示。
     * 会话断开或窗口关闭时循环退出。
     */
    private void startTelnetReader(final TelnetClient.Session session) {
        executor.submit(() -> {
            try {
                BufferedReader reader = new BufferedReader(new InputStreamReader(session.getInputStream()));
                while (session.isOpen() && isShowing()) {
                    StringBuilder buf = new StringBuilder();
                    int ch;
                    while ((ch = reader.read()) != -1) {
                        buf.append((char) ch);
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
        });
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
        outputArea.append(text);
        outputArea.setCaretPosition(outputArea.getDocument().getLength());
    }

    private JPanel buildTab(String label, JTextField field, JButton button) {
        final JPanel panel = new JPanel(new MigLayout("insets 8", "[40][grow][]", "center"));
        panel.add(new JLabel(label + ":"), "");
        panel.add(field, "");
        panel.add(button, "");
        return panel;
    }
}
