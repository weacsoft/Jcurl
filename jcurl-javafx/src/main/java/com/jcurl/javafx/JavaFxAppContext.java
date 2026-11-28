package com.jcurl.javafx;

import com.jcurl.config.AppContext;
import com.jcurl.ui.CollectionTreeView;
import com.jcurl.ui.CookieManagerDialog;
import com.jcurl.ui.EnvironmentView;
import com.jcurl.ui.HistoryView;
import com.jcurl.ui.MainView;
import com.jcurl.ui.NetworkToolsView;
import com.jcurl.ui.PerformanceTestView;
import com.jcurl.ui.PluginManagerDialog;
import com.jcurl.ui.RequestBuilderView;
import com.jcurl.ui.ResponseView;

/**
 * JavaFX UI 装配容器 — 替代原 Spring 容器对 UI 层组件的依赖注入。
 * <p>
 * 后端单例直接复用核心模块的 {@link com.jcurl.config.AppContext}(手动装配,
 * 已去 Spring 化);本类在其之上按拓扑序构造 11 个 JavaFX UI 组件与 {@link MainView}。
 * 所有 UI 组件在 JavaFX Toolkit 初始化之后才构造(即在 {@code Application.start} 中),
 * 避免在 Toolkit 就绪前创建控件导致的空指针或崩溃。
 */
public class JavaFxAppContext {

    /** 核心后端装配容器(所有 service 单例的来源)。 */
    public final AppContext core;

    // ---- UI 组件(拓扑序) ----
    public final CollectionTreeView collectionTreeView;
    public final CookieManagerDialog cookieManagerDialog;
    public final EnvironmentView environmentView;
    public final HistoryView historyView;
    public final NetworkToolsView networkToolsView;
    public final PerformanceTestView performanceTestView;
    public final PluginManagerDialog pluginManagerDialog;
    public final RequestBuilderView requestBuilderView;
    public final ResponseView responseView;

    /** 主视图(依赖全部 17 个组件)。 */
    public final MainView mainView;

    /**
     * 在 JavaFX Toolkit 已就绪后调用(即 {@code Application.start} 内)。
     * 构造全部 UI 组件与主视图,返回装配完成的上下文。
     */
    public static JavaFxAppContext create() {
        AppContext core = AppContext.create();
        return create(core);
    }

    /**
     * 用给定的核心上下文装配 UI。
     *
     * @param core 核心后端装配容器
     * @return 装配完成的 UI 上下文
     */
    public static JavaFxAppContext create(AppContext core) {
        CollectionTreeView collectionTreeView = new CollectionTreeView(core.collectionService);
        CookieManagerDialog cookieManagerDialog = new CookieManagerDialog(core.cookieService);
        EnvironmentView environmentView = new EnvironmentView(core.environmentService);
        HistoryView historyView = new HistoryView(core.historyService);
        NetworkToolsView networkToolsView = new NetworkToolsView();
        PerformanceTestView performanceTestView =
                new PerformanceTestView(core.performanceTestService, core.reportExporter);
        PluginManagerDialog pluginManagerDialog = new PluginManagerDialog(core.pluginService);
        ResponseView responseView = new ResponseView(core.objectMapper);
        RequestBuilderView requestBuilderView = new RequestBuilderView(
                core.getHttpEngineService(), core.variableResolver, core.inheritanceMerger,
                core.collectionService, core.historyService, core.environmentService,
                core.defaultHeaderProvider, core.cookieService);

        MainView mainView = new MainView(
                core.jsonStore, collectionTreeView, requestBuilderView, responseView,
                environmentView, historyView, performanceTestView, networkToolsView,
                core.objectMapper, core.importExportService, core.collectionService,
                core.pluginService, core.cookieService, cookieManagerDialog,
                pluginManagerDialog, core.historyService, core.environmentService);

        return new JavaFxAppContext(core, collectionTreeView, cookieManagerDialog,
                environmentView, historyView, networkToolsView, performanceTestView,
                pluginManagerDialog, requestBuilderView, responseView, mainView);
    }

    private JavaFxAppContext(AppContext core,
                             CollectionTreeView collectionTreeView,
                             CookieManagerDialog cookieManagerDialog,
                             EnvironmentView environmentView,
                             HistoryView historyView,
                             NetworkToolsView networkToolsView,
                             PerformanceTestView performanceTestView,
                             PluginManagerDialog pluginManagerDialog,
                             RequestBuilderView requestBuilderView,
                             ResponseView responseView,
                             MainView mainView) {
        this.core = core;
        this.collectionTreeView = collectionTreeView;
        this.cookieManagerDialog = cookieManagerDialog;
        this.environmentView = environmentView;
        this.historyView = historyView;
        this.networkToolsView = networkToolsView;
        this.performanceTestView = performanceTestView;
        this.pluginManagerDialog = pluginManagerDialog;
        this.requestBuilderView = requestBuilderView;
        this.responseView = responseView;
        this.mainView = mainView;
    }
}
