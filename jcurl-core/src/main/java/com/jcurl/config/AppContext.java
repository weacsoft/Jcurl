package com.jcurl.config;

import com.jcurl.plugin.PluginService;
import com.jcurl.service.CookieService;
import com.jcurl.service.CollectionService;
import com.jcurl.service.DefaultHeaderProvider;
import com.jcurl.service.EnvironmentService;
import com.jcurl.service.HistoryService;
import com.jcurl.service.HttpEngineService;
import com.jcurl.service.ImportExportService;
import com.jcurl.service.InheritanceMerger;
import com.jcurl.perf.PerformanceTestService;
import com.jcurl.perf.ReportExporter;
import com.jcurl.service.VariableFunctionProvider;
import com.jcurl.service.VariableResolver;
import com.jcurl.store.JsonStoreService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * 手动依赖装配容器(2026-11 起替代 Spring Boot 容器)。
 * <p>
 * 按拓扑序构造全部单例;HttpEngineService 惰性构造(首次发送/压测时才建 OkHttp 客户端),
 * 启动时以守护线程后台预热。数据目录解析优先级:
 * 系统属性 {@code jcurl.data-dir} > 环境变量 {@code JCURL_DATA_DIR} > {@code user.dir/.api-client}。
 */
public class AppContext {

    private static final Logger log = LoggerFactory.getLogger(AppContext.class);

    public final Path dataDir;
    public final AppProperties appProperties;
    public final ObjectMapper objectMapper;
    public final JsonStoreService jsonStore;
    public final CollectionService collectionService;
    public final EnvironmentService environmentService;
    public final HistoryService historyService;
    public final VariableFunctionProvider variableFunctionProvider;
    public final VariableResolver variableResolver;
    public final DefaultHeaderProvider defaultHeaderProvider;
    public final InheritanceMerger inheritanceMerger;
    public final CookieService cookieService;
    public final PluginService pluginService;
    public final ImportExportService importExportService;
    public final PerformanceTestService performanceTestService;
    public final ReportExporter reportExporter;

    private volatile HttpEngineService httpEngineService;

    private AppContext(Path dataDir,
                       AppProperties appProperties,
                       ObjectMapper objectMapper,
                       JsonStoreService jsonStore,
                       CollectionService collectionService,
                       EnvironmentService environmentService,
                       HistoryService historyService,
                       VariableFunctionProvider variableFunctionProvider,
                       VariableResolver variableResolver,
                       DefaultHeaderProvider defaultHeaderProvider,
                       InheritanceMerger inheritanceMerger,
                       CookieService cookieService,
                       PluginService pluginService,
                       ImportExportService importExportService,
                       PerformanceTestService performanceTestService,
                       ReportExporter reportExporter) {
        this.dataDir = dataDir;
        this.appProperties = appProperties;
        this.objectMapper = objectMapper;
        this.jsonStore = jsonStore;
        this.collectionService = collectionService;
        this.environmentService = environmentService;
        this.historyService = historyService;
        this.variableFunctionProvider = variableFunctionProvider;
        this.variableResolver = variableResolver;
        this.defaultHeaderProvider = defaultHeaderProvider;
        this.inheritanceMerger = inheritanceMerger;
        this.cookieService = cookieService;
        this.pluginService = pluginService;
        this.importExportService = importExportService;
        this.performanceTestService = performanceTestService;
        this.reportExporter = reportExporter;
    }

    /** 解析数据目录(优先级:系统属性 > 环境变量 > user.dir/.api-client)。 */
    public static Path resolveDataDir() {
        String sysProp = System.getProperty("jcurl.data-dir");
        if (sysProp != null && !sysProp.trim().isEmpty()) {
            return Paths.get(sysProp);
        }
        String envVar = System.getenv("JCURL_DATA_DIR");
        if (envVar != null && !envVar.trim().isEmpty()) {
            return Paths.get(envVar);
        }
        return Paths.get(System.getProperty("user.dir"), ".api-client");
    }

    public static AppContext create() {
        return create(resolveDataDir());
    }

    /** 按拓扑序装配全部单例。 */
    public static AppContext create(Path dataDir) {
        AppProperties props = new AppProperties();
        props.setDataDir(dataDir.toString());

        ObjectMapper mapper = buildMapper();

        JsonStoreService store = new JsonStoreService(mapper, props);
        store.init();

        CollectionService collectionService = new CollectionService(store);
        EnvironmentService environmentService = new EnvironmentService(store);
        HistoryService historyService = new HistoryService(store, props);
        VariableFunctionProvider functionProvider = new VariableFunctionProvider();
        VariableResolver variableResolver = new VariableResolver(functionProvider);
        DefaultHeaderProvider defaultHeaderProvider = new DefaultHeaderProvider();
        InheritanceMerger inheritanceMerger = new InheritanceMerger();
        CookieService cookieService = new CookieService(mapper, props);

        PluginService pluginService = new PluginService(
                props, collectionService, environmentService, historyService, variableResolver, mapper);
        pluginService.init();
        // 打断循环依赖: PluginService → VariableResolver → VariableFunctionProvider → PluginService
        functionProvider.setPluginService(pluginService);

        HttpEngineService engine = new HttpEngineService(pluginService, defaultHeaderProvider, cookieService);
        engine.init();

        ImportExportService importExportService = new ImportExportService(mapper, collectionService);
        PerformanceTestService performanceTestService = new PerformanceTestService(engine, mapper);
        ReportExporter reportExporter = new ReportExporter(mapper);

        AppContext ctx = new AppContext(dataDir, props, mapper, store, collectionService,
                environmentService, historyService, functionProvider, variableResolver,
                defaultHeaderProvider, inheritanceMerger, cookieService, pluginService,
                importExportService, performanceTestService, reportExporter);
        ctx.httpEngineService = engine;
        return ctx;
    }

    /** 构建 ObjectMapper(JavaTimeModule + 缩进输出 + 忽略未知字段)。测试与运行时共用同一配置。 */
    public static ObjectMapper buildMapper() {
        ObjectMapper m = new ObjectMapper();
        m.registerModule(new JavaTimeModule());
        m.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        m.enable(SerializationFeature.INDENT_OUTPUT);
        m.configure(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return m;
    }

    /** 惰性获取 HttpEngineService(双检锁)。 */
    public HttpEngineService getHttpEngineService() {
        HttpEngineService local = this.httpEngineService;
        if (local == null) {
            synchronized (this) {
                local = this.httpEngineService;
                if (local == null) {
                    local = new HttpEngineService(pluginService, defaultHeaderProvider, cookieService);
                    local.init();
                    this.httpEngineService = local;
                }
            }
        }
        return local;
    }

    /** 后台预热 OkHttp 客户端(首次构造涉及 Kotlin stdlib 类加载,在守护线程完成,不阻塞 UI)。 */
    public void prewarmEngine() {
        Thread t = new Thread(() -> {
            try {
                getHttpEngineService();
            } catch (Throwable e) {
                log.warn("引擎预热失败: {}", e.getMessage());
            }
        }, "jcurl-engine-prewarm");
        t.setDaemon(true);
        t.start();
    }

    /** 后台预热 Jackson 类加载(与 {@link #buildMapper()} 相同配置的临时实例)。 */
    public static void prewarmJackson() {
        Thread t = new Thread(() -> {
            try {
                ObjectMapper m = buildMapper();
                m.writeValueAsString("jcurl-prewarm");
            } catch (Throwable ignored) {
            }
        }, "jcurl-jackson-prewarm");
        t.setDaemon(true);
        t.start();
    }
}
