package com.jcurl.ui;

import com.jcurl.plugin.net.DnsLookup;
import com.jcurl.plugin.net.IcmpPing;
import com.jcurl.plugin.net.TcpPing;
import com.jcurl.plugin.net.TelnetClient;
import com.jcurl.plugin.net.Traceroute;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;

/**
 * 网络工具视图 — 提供 DNS 查询、TCP 探测、Telnet 三类网络诊断工具。
 * <p>
 * 所有网络 I/O 均在后台线程执行, UI 更新统一经由 JavaFX 应用线程,
 * 以避免阻塞用户交互。
 * <ul>
 *   <li>DNS 查询: 解析主机名, 展示规范名 / 地址 / 地址族</li>
 *   <li>TCP 探测: 建立一次 TCP 连接以判定端口可达性并测量连接耗时</li>
 *   <li>Telnet: 建立交互式 TCP 会话, 实时回显远端数据并支持发送</li>
 * </ul>
 */
public class NetworkToolsView {

    private static final Logger log = LoggerFactory.getLogger(NetworkToolsView.class);

    /** Telnet 回显轮询窗口(毫秒): 通过 setSoTimeout 使阻塞读在超时时返回, 形成非阻塞轮询 */
    private static final int ECHO_WINDOW_MS = 500;

    private TabPane root;

    // ===== DNS 查询 =====
    private TextField dnsHostField;
    private TextField dnsServerField;
    private Button dnsQueryButton;
    private Label dnsStatusLabel;
    private final ObservableList<DnsRow> dnsData = FXCollections.observableArrayList();
    private final ObservableList<String> dnsServers = FXCollections.observableArrayList();
    private ListView<String> dnsServerList;

    // ===== TCP 探测 =====
    private TextField tcpHostField;
    private TextField tcpPortField;
    private TextField tcpTimeoutField;
    private Button tcpPingButton;
    private TextArea tcpResultArea;

    // ===== Ping =====
    private TextField pingHostField;
    private TextField pingCountField;
    private Button pingButton;
    private TextArea pingResultArea;

    // ===== 路由追踪 =====
    private TextField traceHostField;
    private TextField traceHopField;
    private Button traceButton;
    private TextArea traceResultArea;

    // ===== Telnet =====
    private TextField telnetHostField;
    private TextField telnetPortField;
    private TextField telnetTimeoutField;
    private Button telnetConnectButton;
    private Button telnetDisconnectButton;
    private TextArea telnetEchoArea;
    private TextField telnetInputField;
    private Button telnetSendButton;

    private final ExecutorService ioExecutor = Executors.newCachedThreadPool(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "jcurl-net-io");
            t.setDaemon(true);
            return t;
        }
    });

    private volatile boolean telnetConnected = false;
    private volatile TelnetClient.Session telnetSession;
    private Thread telnetReaderThread;

    public NetworkToolsView() {
        buildView();
    }

    /** 返回根布局(三工具 TabPane) */
    public TabPane getRoot() {
        return root;
    }

    /** 释放资源: 断开 Telnet 会话并关闭后台线程池(应用退出时调用) */
    public void dispose() {
        if (telnetSession != null) {
            telnetSession.close();
        }
        telnetConnected = false;
        ioExecutor.shutdownNow();
    }

    private void buildView() {
        root = new TabPane();
        root.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        root.getStyleClass().add("network-tools");

        Tab dnsTab = new Tab("DNS 查询");
        dnsTab.setContent(buildDnsTab());

        Tab tcpTab = new Tab("TCP 探测");
        tcpTab.setContent(buildTcpTab());

        Tab telnetTab = new Tab("Telnet");
        telnetTab.setContent(buildTelnetTab());

        Tab pingTab = new Tab("Ping");
        pingTab.setContent(buildPingTab());

        Tab traceTab = new Tab("路由追踪");
        traceTab.setContent(buildTraceTab());

        root.getTabs().addAll(dnsTab, tcpTab, telnetTab, pingTab, traceTab);
    }

    // ==================== DNS 查询 ====================

    private VBox buildDnsTab() {
        VBox container = new VBox(8);
        container.setPadding(new Insets(10));

        HBar bar = new HBar();
        dnsHostField = new TextField();
        dnsHostField.setPromptText("输入主机名, 如 example.com");
        dnsHostField.setPrefColumnCount(32);
        dnsQueryButton = new Button("查询");
        dnsQueryButton.setOnAction(e -> queryDns());
        dnsStatusLabel = new Label("");
        dnsStatusLabel.getStyleClass().add("net-status");

        // DNS 服务器列表: 支持指定多个提供商, 结果按列表逐一输出
        HBar serverBar = new HBar();
        dnsServerField = new TextField();
        dnsServerField.setPromptText("DNS 服务器地址, 如 8.8.8.8");
        dnsServerField.setPrefColumnCount(18);
        dnsServerList = new ListView<>(dnsServers);
        dnsServerList.setPrefHeight(80);
        dnsServerList.setPlaceholder(new Label("未指定服务器时使用系统默认 DNS"));
        dnsServers.addAll("8.8.8.8", "1.1.1.1", "223.5.5.5");
        Button addServerButton = new Button("添加");
        addServerButton.setOnAction(e -> {
            String s = trimToEmpty(dnsServerField.getText());
            if (!s.isEmpty() && !dnsServers.contains(s)) {
                dnsServers.add(s);
            }
            dnsServerField.clear();
        });
        dnsServerField.setOnAction(e -> addServerButton.fire());
        Button removeServerButton = new Button("移除选中");
        removeServerButton.setOnAction(e -> {
            int idx = dnsServerList.getSelectionModel().getSelectedIndex();
            if (idx >= 0) {
                dnsServers.remove(idx);
            }
        });
        serverBar.getChildren().addAll(new Label("DNS 服务器:"), dnsServerField, addServerButton, removeServerButton);

        TableView<DnsRow> table = new TableView<>(dnsData);
        table.setEditable(false);
        table.setPlaceholder(new Label("尚无查询结果"));
        table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY);

        TableColumn<DnsRow, String> serverCol = new TableColumn<>("DNS 服务器");
        serverCol.setCellValueFactory(p -> p.getValue().serverProperty());
        serverCol.setPrefWidth(140);

        TableColumn<DnsRow, String> canonicalCol = new TableColumn<>("规范名");
        canonicalCol.setCellValueFactory(p -> p.getValue().canonicalProperty());
        canonicalCol.setPrefWidth(200);

        TableColumn<DnsRow, String> addressCol = new TableColumn<>("地址");
        addressCol.setCellValueFactory(p -> p.getValue().addressProperty());
        addressCol.setPrefWidth(200);

        TableColumn<DnsRow, String> familyCol = new TableColumn<>("地址族");
        familyCol.setCellValueFactory(p -> p.getValue().familyProperty());
        familyCol.setPrefWidth(80);

        TableColumn<DnsRow, String> elapsedCol = new TableColumn<>("耗时(ms)");
        elapsedCol.setCellValueFactory(p -> p.getValue().elapsedProperty());
        elapsedCol.setPrefWidth(80);

        table.getColumns().addAll(serverCol, canonicalCol, addressCol, familyCol, elapsedCol);
        VBox.setVgrow(table, Priority.ALWAYS);

        bar.getChildren().addAll(new Label("主机名:"), dnsHostField, dnsQueryButton);
        container.getChildren().addAll(bar, serverBar, dnsServerList, dnsStatusLabel, table);
        return container;
    }

    private void queryDns() {
        String host = trimToEmpty(dnsHostField.getText());
        if (host.isEmpty()) {
            dnsStatusLabel.setText("请输入主机名");
            return;
        }
        dnsQueryButton.setDisable(true);
        dnsStatusLabel.setText("正在解析 " + host + " ...");
        final List<String> servers = new java.util.ArrayList<>(dnsServers);
        ioExecutor.submit(() -> {
            try {
                dnsData.clear();
                if (servers.isEmpty()) {
                    // 未指定服务器: 使用系统默认解析
                    List<DnsLookup.DnsRecord> records = DnsLookup.resolve(host);
                    runLater(() -> {
                        for (DnsLookup.DnsRecord r : records) {
                            dnsData.add(new DnsRow("系统默认", host, r.getAddress(), r.family(), ""));
                        }
                        dnsStatusLabel.setText("解析成功, 共 " + records.size() + " 条记录");
                    });
                } else {
                    List<DnsLookup.ServerResult> results = DnsLookup.resolveViaServers(host, servers, 3000);
                    runLater(() -> {
                        for (DnsLookup.ServerResult result : results) {
                            if (result.isSuccess()) {
                                for (DnsLookup.DnsRecord r : result.getRecords()) {
                                    dnsData.add(new DnsRow(result.getServer(), host, r.getAddress(),
                                            r.family(), String.valueOf(result.getElapsedMs())));
                                }
                            } else {
                                dnsData.add(new DnsRow(result.getServer(), host, "失败: " + result.getError(),
                                        "-", String.valueOf(result.getElapsedMs())));
                            }
                        }
                        dnsStatusLabel.setText("查询完成, 共 " + results.size() + " 个服务器");
                    });
                }
            } catch (UnknownHostException e) {
                runLater(() -> {
                    dnsData.clear();
                    dnsStatusLabel.setText("无法解析: " + e.getMessage());
                });
            } catch (Exception e) {
                log.warn("DNS 查询失败: {}", host, e);
                runLater(() -> dnsStatusLabel.setText("查询失败: " + e.getMessage()));
            } finally {
                runLater(() -> dnsQueryButton.setDisable(false));
            }
        });
    }

    // ==================== Ping ====================

    private VBox buildPingTab() {
        VBox container = new VBox(8);
        container.setPadding(new Insets(10));

        HBar bar = new HBar();
        pingHostField = new TextField();
        pingHostField.setPromptText("主机名或 IP, 如 example.com");
        pingHostField.setPrefColumnCount(24);
        pingCountField = new TextField("4");
        pingCountField.setPrefColumnCount(5);
        pingButton = new Button("Ping");
        pingButton.setOnAction(e -> runPing());

        pingResultArea = new TextArea();
        pingResultArea.setEditable(false);
        pingResultArea.setWrapText(true);
        pingResultArea.setPromptText("Ping 结果将显示在此处");
        pingResultArea.setStyle("-fx-font-family: 'Consolas, monospace';");
        VBox.setVgrow(pingResultArea, Priority.ALWAYS);

        bar.getChildren().addAll(new Label("主机:"), pingHostField,
                new Label("次数:"), pingCountField, pingButton);
        container.getChildren().addAll(bar, pingResultArea);
        return container;
    }

    private void runPing() {
        String host = trimToEmpty(pingHostField.getText());
        if (host.isEmpty()) {
            pingResultArea.setText("请输入主机");
            return;
        }
        int count;
        try {
            count = Integer.parseInt(trimToEmpty(pingCountField.getText()));
        } catch (NumberFormatException e) {
            pingResultArea.setText("次数格式无效: 请输入 1–100 的整数");
            return;
        }
        if (count < 1 || count > 100) {
            pingResultArea.setText("次数必须为 1–100 的整数");
            return;
        }
        pingButton.setDisable(true);
        pingResultArea.setText("正在 Ping " + host + " (" + count + " 次) ...");
        ioExecutor.submit(() -> {
            IcmpPing.PingSummary summary = IcmpPing.ping(host, count, 3000);
            runLater(() -> pingResultArea.setText(summary.toString()));
            runLater(() -> pingButton.setDisable(false));
        });
    }

    // ==================== 路由追踪 ====================

    private VBox buildTraceTab() {
        VBox container = new VBox(8);
        container.setPadding(new Insets(10));

        HBar bar = new HBar();
        traceHostField = new TextField();
        traceHostField.setPromptText("主机名或 IP, 如 example.com");
        traceHostField.setPrefColumnCount(24);
        traceHopField = new TextField("30");
        traceHopField.setPrefColumnCount(5);
        traceButton = new Button("追踪");
        traceButton.setOnAction(e -> runTrace());

        traceResultArea = new TextArea();
        traceResultArea.setEditable(false);
        traceResultArea.setWrapText(true);
        traceResultArea.setPromptText("路由追踪结果将显示在此处");
        traceResultArea.setStyle("-fx-font-family: 'Consolas, monospace';");
        VBox.setVgrow(traceResultArea, Priority.ALWAYS);

        bar.getChildren().addAll(new Label("主机:"), traceHostField,
                new Label("最大跳数:"), traceHopField, traceButton);
        container.getChildren().addAll(bar, traceResultArea);
        return container;
    }

    private void runTrace() {
        String host = trimToEmpty(traceHostField.getText());
        if (host.isEmpty()) {
            traceResultArea.setText("请输入主机");
            return;
        }
        int maxHops;
        try {
            maxHops = Integer.parseInt(trimToEmpty(traceHopField.getText()));
        } catch (NumberFormatException e) {
            traceResultArea.setText("最大跳数格式无效: 请输入 1–64 的整数");
            return;
        }
        if (maxHops < 1 || maxHops > 64) {
            traceResultArea.setText("最大跳数必须为 1–64 的整数");
            return;
        }
        traceButton.setDisable(true);
        traceResultArea.setText("正在追踪到 " + host + " 的路由 ...");
        ioExecutor.submit(() -> {
            List<Traceroute.HopResult> hops = Traceroute.trace(host, maxHops, 3000);
            StringBuilder sb = new StringBuilder();
            sb.append("追踪到 ").append(host).append(" 的路由 (最多 ").append(maxHops).append(" 跳):\n");
            for (Traceroute.HopResult hop : hops) {
                sb.append(hop.toString()).append('\n');
            }
            final String text = sb.toString();
            runLater(() -> traceResultArea.setText(text));
            runLater(() -> traceButton.setDisable(false));
        });
    }

    // ==================== TCP 探测 ====================

    private VBox buildTcpTab() {
        VBox container = new VBox(8);
        container.setPadding(new Insets(10));

        HBar bar = new HBar();
        tcpHostField = new TextField();
        tcpHostField.setPromptText("主机名或 IP, 如 127.0.0.1");
        tcpHostField.setPrefColumnCount(20);
        tcpPortField = new TextField();
        tcpPortField.setPromptText("端口, 如 80");
        tcpPortField.setPrefColumnCount(6);
        tcpTimeoutField = new TextField("3000");
        tcpTimeoutField.setPrefColumnCount(6);
        tcpPingButton = new Button("探测");
        tcpPingButton.setOnAction(e -> pingTcp());

        tcpResultArea = new TextArea();
        tcpResultArea.setEditable(false);
        tcpResultArea.setWrapText(true);
        tcpResultArea.setPromptText("探测结果将显示在此处");
        tcpResultArea.setStyle("-fx-font-family: 'Consolas, monospace';");
        VBox.setVgrow(tcpResultArea, Priority.ALWAYS);

        bar.getChildren().addAll(new Label("主机:"), tcpHostField,
                new Label("端口:"), tcpPortField,
                new Label("超时(ms):"), tcpTimeoutField, tcpPingButton);
        container.getChildren().addAll(bar, tcpResultArea);
        return container;
    }

    private void pingTcp() {
        String host = trimToEmpty(tcpHostField.getText());
        if (host.isEmpty()) {
            tcpResultArea.setText("请输入主机");
            return;
        }
        int port;
        try {
            port = Integer.parseInt(trimToEmpty(tcpPortField.getText()));
        } catch (NumberFormatException e) {
            tcpResultArea.setText("端口格式无效: 请输入 1–65535 的整数");
            return;
        }
        int timeout = parseTimeout(tcpTimeoutField.getText(), 3000);
        tcpPingButton.setDisable(true);
        tcpResultArea.setText("正在探测 " + host + ":" + port + " ...");
        ioExecutor.submit(() -> {
            TcpPing.PingResult result = TcpPing.ping(host, port, timeout);
            runLater(() -> {
                tcpResultArea.setText(result.toString());
                String style = result.isReachable()
                        ? "-fx-font-family: 'Consolas, monospace'; -fx-text-fill: #4ec9b0;"
                        : "-fx-font-family: 'Consolas, monospace'; -fx-text-fill: #e06c75;";
                tcpResultArea.setStyle(style);
            });
            runLater(() -> tcpPingButton.setDisable(false));
        });
    }

    // ==================== Telnet ====================

    private VBox buildTelnetTab() {
        VBox container = new VBox(8);
        container.setPadding(new Insets(10));

        HBar bar = new HBar();
        telnetHostField = new TextField();
        telnetHostField.setPromptText("主机名或 IP");
        telnetHostField.setPrefColumnCount(18);
        telnetPortField = new TextField();
        telnetPortField.setPromptText("端口");
        telnetPortField.setPrefColumnCount(6);
        telnetTimeoutField = new TextField("3000");
        telnetTimeoutField.setPrefColumnCount(6);
        telnetConnectButton = new Button("连接");
        telnetConnectButton.setOnAction(e -> connectTelnet());
        telnetDisconnectButton = new Button("断开");
        telnetDisconnectButton.setDisable(true);
        telnetDisconnectButton.setOnAction(e -> disconnectTelnet());

        telnetEchoArea = new TextArea();
        telnetEchoArea.setEditable(false);
        telnetEchoArea.setWrapText(true);
        telnetEchoArea.setPrefRowCount(18);
        telnetEchoArea.setStyle("-fx-font-family: 'Consolas, monospace';");
        telnetEchoArea.setPromptText("会话回显将显示在此处");
        VBox.setVgrow(telnetEchoArea, Priority.ALWAYS);

        HBar inputBar = new HBar();
        telnetInputField = new TextField();
        telnetInputField.setPromptText("输入要发送的内容, 回车发送");
        telnetInputField.setPrefColumnCount(40);
        HBox.setHgrow(telnetInputField, Priority.ALWAYS);
        telnetSendButton = new Button("发送");
        telnetSendButton.setDisable(true);
        telnetSendButton.setOnAction(e -> sendTelnet());
        telnetInputField.setOnAction(e -> sendTelnet());

        bar.getChildren().addAll(new Label("主机:"), telnetHostField,
                new Label("端口:"), telnetPortField,
                new Label("超时(ms):"), telnetTimeoutField,
                telnetConnectButton, telnetDisconnectButton);
        inputBar.getChildren().addAll(telnetInputField, telnetSendButton);
        container.getChildren().addAll(bar, telnetEchoArea, inputBar);
        return container;
    }

    private void connectTelnet() {
        String host = trimToEmpty(telnetHostField.getText());
        if (host.isEmpty()) {
            appendEcho("[错误] 请输入主机");
            return;
        }
        int port;
        try {
            port = Integer.parseInt(trimToEmpty(telnetPortField.getText()));
        } catch (NumberFormatException e) {
            appendEcho("[错误] 端口格式无效: 请输入 1–65535 的整数");
            return;
        }
        int timeout = parseTimeout(telnetTimeoutField.getText(), 3000);
        if (telnetConnected) {
            appendEcho("[提示] 已处于连接状态, 请先断开");
            return;
        }
        telnetConnectButton.setDisable(true);
        appendEcho("[提示] 正在连接 " + host + ":" + port + " ...");
        ioExecutor.submit(() -> {
            try {
                TelnetClient.Session s = TelnetClient.connect(host, port, timeout, StandardCharsets.UTF_8);
                s.setSoTimeout(ECHO_WINDOW_MS);
                telnetSession = s;
                telnetConnected = true;
                runLater(() -> {
                    appendEcho("[已连接] " + host + ":" + port);
                    updateTelnetButtons();
                });
                startReader(s);
            } catch (IOException e) {
                telnetConnected = false;
                log.warn("Telnet 连接失败: {}:{}", host, port, e);
                runLater(() -> {
                    appendEcho("[连接失败] " + e.getMessage());
                    updateTelnetButtons();
                });
            } finally {
                runLater(() -> telnetConnectButton.setDisable(false));
            }
        });
    }

    private void startReader(TelnetClient.Session s) {
        Thread t = new Thread(() -> {
            telnetReaderThread = Thread.currentThread();
            try {
                InputStream in = s.getInputStream();
                byte[] buf = new byte[1024];
                // 跨块增量解码器: 多字节字符 (如中文) 若被 1024 字节块边界切断,
                // 每个块独立 new String 会各自产生 U+FFFD 替换字符; CharsetDecoder 在
                // 未遇 EOF 时保留尾部不完整序列, 与下一块拼接后再解码, 避免乱码。
                java.nio.charset.CharsetDecoder decoder =
                        java.nio.charset.Charset.forName(s.getCharset().name()).newDecoder();
                while (s.isOpen()) {
                    int n;
                    try {
                        n = in.read(buf);
                    } catch (SocketTimeoutException e) {
                        // 回显窗口内无数据, 继续轮询
                        continue;
                    }
                    if (n < 0) {
                        break; // 远端关闭
                    }
                    final java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(buf, 0, n);
                    final StringBuilder sb = new StringBuilder();
                    while (bb.hasRemaining()) {
                        sb.append(decoder.decode(bb));
                    }
                    if (sb.length() > 0) {
                        final String chunk = sb.toString();
                        runLater(() -> appendEcho(chunk));
                    }
                }
                runLater(() -> appendEcho("[连接已结束]"));
            } catch (IOException e) {
                // 会话已被关闭 (用户点「断开」或远端关闭) 时, in.read 抛 SocketException
                // 属正常收尾, 不打「读取失败」; 仅在会话仍处于打开状态时才是真正读取错误。
                if (s.isOpen()) {
                    log.warn("Telnet 读取中断", e);
                    runLater(() -> appendEcho("[读取失败] " + e.getMessage()));
                }
            } finally {
                telnetConnected = false;
                runLater(this::updateTelnetButtons);
            }
        }, "jcurl-telnet-reader");
        t.setDaemon(true);
        t.start();
    }

    private void sendTelnet() {
        TelnetClient.Session s = telnetSession;
        if (s == null || !s.isOpen()) {
            appendEcho("[提示] 当前未连接");
            return;
        }
        final String line = trimToEmpty(telnetInputField.getText());
        if (line.isEmpty()) {
            return;
        }
        ioExecutor.submit(() -> {
            try {
                s.sendLine(line);
                // appendEcho 会修改场景图,必须在 FX 线程执行(不可在 ioExecutor 后台线程直接调用)
                runLater(() -> {
                    appendEcho(">>> " + line + System.lineSeparator());
                    telnetInputField.clear();
                });
            } catch (IOException e) {
                log.warn("Telnet 发送失败", e);
                runLater(() -> appendEcho("[发送失败] " + e.getMessage()));
            }
        });
    }

    private void disconnectTelnet() {
        TelnetClient.Session s = telnetSession;
        telnetConnected = false;
        ioExecutor.submit(() -> {
            if (s != null) {
                s.close();
            }
            runLater(() -> {
                appendEcho("[已断开]");
                updateTelnetButtons();
            });
        });
    }

    private void updateTelnetButtons() {
        boolean connected = telnetConnected && telnetSession != null && telnetSession.isOpen();
        telnetConnectButton.setDisable(connected);
        telnetDisconnectButton.setDisable(!connected);
        telnetSendButton.setDisable(!connected);
        telnetInputField.setDisable(!connected);
    }

    /** 追加回显文本并滚动到底部(在 JavaFX 应用线程执行) */
    private void appendEcho(String text) {
        if (text == null) {
            return;
        }
        telnetEchoArea.appendText(text);
        telnetEchoArea.positionCaret(telnetEchoArea.getLength());
    }

    /** 提交运行到 JavaFX 应用线程(若已在该线程则直接执行) */
    private void runLater(Runnable r) {
        if (Platform.isFxApplicationThread()) {
            r.run();
        } else {
            Platform.runLater(r);
        }
    }

    /** 解析超时输入: 空值或非法值回退为默认 3000 毫秒 */
    private static int parseTimeout(String s, int fallback) {
        if (s == null || s.trim().isEmpty()) {
            return fallback;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String trimToEmpty(String s) {
        return s == null ? "" : s.trim();
    }

    /**
     * DNS 查询结果行。
     */
    public static class DnsRow {
        private final javafx.beans.property.SimpleStringProperty server =
                new javafx.beans.property.SimpleStringProperty("");
        private final javafx.beans.property.SimpleStringProperty canonical =
                new javafx.beans.property.SimpleStringProperty("");
        private final javafx.beans.property.SimpleStringProperty address =
                new javafx.beans.property.SimpleStringProperty("");
        private final javafx.beans.property.SimpleStringProperty family =
                new javafx.beans.property.SimpleStringProperty("");
        private final javafx.beans.property.SimpleStringProperty elapsed =
                new javafx.beans.property.SimpleStringProperty("");

        public DnsRow(String server, String canonical, String address, String family, String elapsed) {
            this.server.set(server);
            this.canonical.set(canonical);
            this.address.set(address);
            this.family.set(family);
            this.elapsed.set(elapsed);
        }

        public javafx.beans.property.SimpleStringProperty serverProperty() { return server; }
        public javafx.beans.property.SimpleStringProperty canonicalProperty() { return canonical; }
        public javafx.beans.property.SimpleStringProperty addressProperty() { return address; }
        public javafx.beans.property.SimpleStringProperty familyProperty() { return family; }
        public javafx.beans.property.SimpleStringProperty elapsedProperty() { return elapsed; }
    }

    /**
     * 横向工具条: 承载标签与输入控件, 自动换行对齐。
     */
    private static class HBar extends HBox {
        HBar() {
            setSpacing(8);
            setAlignment(Pos.CENTER_LEFT);
        }
    }
}
