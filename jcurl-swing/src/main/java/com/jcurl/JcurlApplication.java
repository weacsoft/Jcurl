package com.jcurl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.formdev.flatlaf.FlatDarculaLaf;
import com.formdev.flatlaf.FlatIntelliJLaf;
import com.formdev.flatlaf.FlatLaf;
import com.jcurl.config.AppContext;
import com.jcurl.model.Settings;
import com.jcurl.ui.frame.MainFrame;
import com.jcurl.ui.panel.RequestPanel;
import com.jcurl.ui.panel.ResponsePanel;
import com.jcurl.ui.panel.SidebarPanel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.SwingUtilities;
import javax.swing.UIDefaults;
import javax.swing.UIManager;
import java.awt.Font;
import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Jcurl 启动类。
 * <p>
 * 手动装配所有单例 (AppContext) 并创建 Swing 窗口, 不再依赖 Spring 容器。
 * <p>
 * 启动流程:
 * 1. 后台预热 Jackson 类加载 (与外观初始化并行)
 * 2. 设置 FlatLaf 外观 (在创建任何 Swing 组件之前)
 * 3. 确保数据目录存在 (./.api-client/)
 * 4. 手动装配所有单例 (AppContext), 并在后台预热 OkHttp 引擎
 * 5. 在 EDT 中创建 UI 面板与主窗口并显示
 * 6. 注册关闭钩子
 */
public class JcurlApplication {

    private static final Logger log = LoggerFactory.getLogger(JcurlApplication.class);

    /** 数据根目录名 */
    private static final String DATA_DIR_NAME = ".api-client";

    /**
     * 解析数据目录路径 (在 AppContext 装配前使用)。
     * <p>
     * 优先级:
     * 1. 系统属性 jcurl.data-dir
     * 2. 环境变量 JCURL_DATA_DIR
     * 3. 默认: 当前工作目录下 .api-client
     *
     * @return 数据目录路径
     */
    public static Path resolveDataDir() {
        String sysProp = System.getProperty("jcurl.data-dir");
        if (sysProp != null && !sysProp.trim().isEmpty()) {
            return Paths.get(sysProp);
        }
        String envVar = System.getenv("JCURL_DATA_DIR");
        if (envVar != null && !envVar.trim().isEmpty()) {
            return Paths.get(envVar);
        }
        return Paths.get(System.getProperty("user.dir"), DATA_DIR_NAME);
    }

    public static void main(String[] args) {
        final long t0 = System.nanoTime();
        // 0. 后台预热 Jackson 类加载 (与后面的 FlatLaf 初始化并行, 不阻塞)
        AppContext.prewarmJackson();

        // 1. 设置 FlatLaf 外观 (必须在创建任何 Swing 组件之前)
        setupLookAndFeel();
        log.info("[boot] FlatLaf 初始化完成: {} ms", (System.nanoTime() - t0) / 1_000_000);

        // 2. 确保用户数据目录结构存在
        ensureUserDataDirs();
        log.info("[boot] 数据目录就绪: {} ms", (System.nanoTime() - t0) / 1_000_000);

        // 3. 手动装配所有单例 (替代 Spring 容器, 省去 ~1.9s 启动开销)
        AppContext ctx = AppContext.create();
        ctx.prewarmEngine(); // 后台线程预加载 OkHttp/Kotlin 类, 不阻塞启动
        log.info("[boot] 依赖装配完成: {} ms", (System.nanoTime() - t0) / 1_000_000);

        // 4. 注册关闭钩子
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            log.info("Jcurl 退出");
        }, "shutdown-hook"));

        // 5. 在 EDT 中创建 UI 面板与主窗口
        SwingUtilities.invokeLater(() -> {
            long t1 = System.nanoTime();
            RequestPanel requestPanel = new RequestPanel(
                    ctx.variableResolver, ctx.objectMapper,
                    ctx.defaultHeaderProvider, ctx.cookieService);
            ResponsePanel responsePanel = new ResponsePanel(ctx.objectMapper);
            SidebarPanel sidebarPanel = new SidebarPanel(
                    ctx.collectionService, ctx.historyService);
            MainFrame mainFrame = new MainFrame(
                    ctx.collectionService, ctx::getHttpEngineService, ctx.loadTestService,
                    ctx.environmentService, ctx.historyService, ctx.variableResolver,
                    ctx.cookieService, ctx.objectMapper, ctx.settingsStore,
                    ctx.pluginManager, sidebarPanel, requestPanel, responsePanel);
            log.info("[boot] MainFrame 构造完成 (含侧边栏数据加载): {} ms", (System.nanoTime() - t1) / 1_000_000);
            mainFrame.setVisible(true);
            log.info("[boot] 窗口已显示: {} ms (累计)", (System.nanoTime() - t0) / 1_000_000);
        });
    }

    /**
     * 启动时设置 FlatLaf 外观。
     * <p>
     * 此时 AppContext 尚未装配, 直接读取 {@code .api-client/settings.json}:
     * <ul>
     *   <li>theme = "dark" → 使用 FlatDarculaLaf, 否则使用 FlatIntelliJLaf</li>
     *   <li>fontSize &gt; 0 → 覆盖 FlatLaf 默认字体大小</li>
     * </ul>
     * 文件不存在或解析失败时, 默认使用 FlatIntelliJLaf 且不覆盖字体。
     */
    private static void setupLookAndFeel() {
        String theme = "light";
        int fontSize = -1;

        Path settingsFile = resolveDataDir().resolve("settings.json");
        File file = settingsFile.toFile();
        if (file.isFile()) {
            try {
                ObjectMapper mapper = new ObjectMapper();
                Settings settings = mapper.readValue(file, Settings.class);
                if (settings != null) {
                    if (settings.getTheme() != null) {
                        theme = settings.getTheme();
                    }
                    if (settings.getFontSize() > 0) {
                        fontSize = settings.getFontSize();
                    }
                }
            } catch (Exception e) {
                log.warn("解析设置文件失败 {}: {}", settingsFile, e.getMessage());
            }
        }

        if ("dark".equalsIgnoreCase(theme)) {
            FlatLaf.setup(new FlatDarculaLaf());
        } else {
            FlatLaf.setup(new FlatIntelliJLaf());
        }

        // 应用字体大小 (覆盖 FlatLaf 默认字体)
        if (fontSize > 0) {
            UIDefaults defaults = UIManager.getLookAndFeelDefaults();
            Font baseFont = defaults.getFont("defaultFont");
            Font newFont = baseFont != null
                    ? baseFont.deriveFont((float) fontSize)
                    : new Font(Font.SANS_SERIF, Font.PLAIN, fontSize);
            defaults.put("defaultFont", newFont);
        }
    }

    /**
     * 确保数据目录结构存在。
     * <pre>
     * .api-client/
     *   ├── collections/      (集合 JSON 文件)
     *   ├── environments/     (环境 JSON 文件)
     *   ├── plugins/loaded/   (已加载插件)
     *   ├── plugins/disabled/ (已禁用插件)
     *   ├── plugins/logs/     (插件日志)
     *   └── reports/          (性能测试报告)
     * </pre>
     */
    private static void ensureUserDataDirs() {
        Path dataDir = resolveDataDir();
        String[] subDirs = {
                "collections",
                "environments",
                "plugins/loaded",
                "plugins/disabled",
                "plugins/logs",
                "reports"
        };
        for (String sub : subDirs) {
            File dir = dataDir.resolve(sub).toFile();
            if (!dir.exists()) {
                dir.mkdirs();
            }
        }
    }
}
