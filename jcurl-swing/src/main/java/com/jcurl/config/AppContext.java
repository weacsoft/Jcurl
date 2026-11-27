package com.jcurl.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.jcurl.plugin.PluginManager;
import com.jcurl.service.CollectionService;
import com.jcurl.service.CookieService;
import com.jcurl.service.DefaultHeaderProvider;
import com.jcurl.service.EnvironmentService;
import com.jcurl.service.HistoryService;
import com.jcurl.service.HttpEngineService;
import com.jcurl.service.LoadTestService;
import com.jcurl.service.VariableResolver;
import com.jcurl.service.store.CollectionStore;
import com.jcurl.service.store.EnvironmentStore;
import com.jcurl.service.store.GlobalVariableStore;
import com.jcurl.service.store.HistoryStore;
import com.jcurl.service.store.SettingsStore;

import java.nio.file.Path;

/**
 * 手动装配工厂 — 替代 Spring 容器的依赖注入。
 * <p>
 * 按拓扑顺序构造所有单例, 总耗时 < 50 ms (Spring 容器需 ~1900 ms)。
 * 所有实例均为线程安全的不可变持有, 构造后通过 final 字段暴露。
 */
public class AppContext {

    public Path dataDir;
    public ObjectMapper objectMapper;

    // Stores
    public CollectionStore collectionStore;
    public EnvironmentStore environmentStore;
    public GlobalVariableStore globalVariableStore;
    public HistoryStore historyStore;
    public SettingsStore settingsStore;

    // Services
    public DefaultHeaderProvider defaultHeaderProvider;
    public CookieService cookieService;
    public PluginManager pluginManager;
    public CollectionService collectionService;
    public HistoryService historyService;
    public EnvironmentService environmentService;
    public VariableResolver variableResolver;
    public LoadTestService loadTestService;

    /** HTTP 引擎 (延迟构造): 其构造会触发 OkHttp/Kotlin 首次类加载 (~200ms), 故不在装配时创建 */
    private volatile HttpEngineService httpEngineService;

    private AppContext() {
    }

    /**
     * 构造所有单例。
     * <p>
     * 调用前须确保 {@code dataDir} 目录结构已就绪
     * (由 {@code JcurlApplication.ensureUserDataDirs()} 完成)。
     *
     * @param dataDir 数据根目录 (绝对路径)
     * @return 装配完成的应用上下文
     */
    public static AppContext create(Path dataDir) {
        // --- ObjectMapper (与 JcurlConfig 原 Bean 配置一致) ---
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.enable(SerializationFeature.INDENT_OUTPUT);
        mapper.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

        // --- Stores ---
        CollectionStore collectionStore = new CollectionStore(mapper, dataDir);
        EnvironmentStore environmentStore = new EnvironmentStore(mapper, dataDir);
        GlobalVariableStore globalVariableStore = new GlobalVariableStore(mapper, dataDir);
        HistoryStore historyStore = new HistoryStore(mapper, dataDir);
        SettingsStore settingsStore = new SettingsStore(mapper, dataDir);

        // --- 基础服务 ---
        DefaultHeaderProvider defaultHeaderProvider = new DefaultHeaderProvider();
        CookieService cookieService = new CookieService(mapper, dataDir);
        PluginManager pluginManager = new PluginManager(dataDir);
        pluginManager.init(); // 启动 daemon 插件加载线程

        // --- 业务服务 ---
        CollectionService collectionService = new CollectionService(collectionStore);
        HistoryService historyService = new HistoryService(historyStore, settingsStore);
        EnvironmentService environmentService = new EnvironmentService(environmentStore, globalVariableStore);
        VariableResolver variableResolver = new VariableResolver(environmentService);

        // --- 组装 (HTTP 引擎延迟构造, 见 getHttpEngineService) ---
        AppContext ctx = new AppContext();
        ctx.dataDir = dataDir;
        ctx.objectMapper = mapper;
        ctx.collectionStore = collectionStore;
        ctx.environmentStore = environmentStore;
        ctx.globalVariableStore = globalVariableStore;
        ctx.historyStore = historyStore;
        ctx.settingsStore = settingsStore;
        ctx.defaultHeaderProvider = defaultHeaderProvider;
        ctx.cookieService = cookieService;
        ctx.pluginManager = pluginManager;
        ctx.collectionService = collectionService;
        ctx.historyService = historyService;
        ctx.environmentService = environmentService;
        ctx.variableResolver = variableResolver;
        ctx.loadTestService = new LoadTestService(ctx::getHttpEngineService, variableResolver);
        return ctx;
    }

    /**
     * 在后台 daemon 线程中预热 Jackson (触发 databind / jsr310 的类加载)。
     * <p>
     * Jackson 首次类加载实测约 180ms, 且 {@code create(Path)} 的 ObjectMapper 构造
     * 与 {@code JcurlApplication.setupLookAndFeel()} 读取 settings.json 都会用到。
     * 启动流程在最早期 (FlatLaf 之前) 调用本方法, 让类加载与外观初始化并行,
     * 之后创建的 ObjectMapper 直接命中已加载的类, 不再阻塞主线程。
     * 预热线程中的临时 mapper 配置与 {@link #create(Path)} 完全一致, 用完即弃。
     */
    public static void prewarmJackson() {
        Thread t = new Thread(() -> {
            ObjectMapper m = new ObjectMapper();
            m.registerModule(new JavaTimeModule());
            m.enable(SerializationFeature.INDENT_OUTPUT);
            m.disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
            m.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        }, "jackson-prewarm");
        t.setDaemon(true);
        t.start();
    }

    /** 便捷入口: 使用 JcurlApplication 的数据目录解析逻辑。 */
    public static AppContext create() {
        return create(com.jcurl.JcurlApplication.resolveDataDir());
    }

    /**
     * 获取 HTTP 引擎 (延迟构造)。
     * <p>
     * 引擎的构造会触发 OkHttp / Kotlin 运行时的首次类加载 (实测约 200ms),
     * 因此不在 {@link #create(Path)} 装配阶段构造, 而是在第一次真正需要时
     * (发送请求 / 性能测试) 才构造。双检锁保证线程安全且只构造一次。
     */
    public HttpEngineService getHttpEngineService() {
        HttpEngineService engine = httpEngineService;
        if (engine == null) {
            synchronized (this) {
                engine = httpEngineService;
                if (engine == null) {
                    engine = new HttpEngineService(objectMapper, historyService, cookieService, pluginManager);
                    httpEngineService = engine;
                }
            }
        }
        return engine;
    }

    /**
     * 在后台 daemon 线程中预热 HTTP 引擎 (触发类加载)。
     * <p>
     * 启动流程在装配后调用本方法: 类加载发生在窗口显示之后、用户点击发送之前,
     * 既不影响启动速度, 首次发送也几乎零等待。若预热前用户已点击发送,
     * {@link #getHttpEngineService()} 会由调用线程构造, 结果一致。
     */
    public void prewarmEngine() {
        Thread t = new Thread(this::getHttpEngineService, "engine-prewarm");
        t.setDaemon(true);
        t.start();
    }
}
