package com.jcurl;

import com.jcurl.javafx.JavaFxAppContext;
import com.jcurl.ui.MainView;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.layout.BorderPane;
import javafx.stage.Stage;

/**
 * Jcurl 启动类 — 承担 JavaFX Application 职责。
 * <p>
 * 启动流程:
 * <ol>
 *   <li>main() 启动 JavaFX(阻塞直到窗口关闭)</li>
 *   <li>start() 在 JavaFX 线程装配后端(AppContext)与 UI 组件(JavaFxAppContext),显示主窗口</li>
 *   <li>stop() 窗口关闭时释放视图资源(WebView 引擎 / 网络工具会话)</li>
 * </ol>
 * 后端装配已从 Spring 容器切换为核心模块的手动装配容器 {@code com.jcurl.config.AppContext}
 * (2026-11 去 Spring 化),启动时后台预热 OkHttp / Jackson 类加载。
 */
public class JcurlApplication extends Application {

    /** UI 装配上下文,在 start() 中创建,供 stop() 释放视图资源。 */
    private JavaFxAppContext ui;

    public static void main(String[] args) {
        launch(args);
    }

    @Override
    public void start(Stage stage) throws Exception {
        // 1. 后台预热后端类加载(OkHttp / Jackson),与 UI 构造并行,不阻塞窗口显示
        com.jcurl.config.AppContext.prewarmJackson();

        // 2. 在 JavaFX 线程装配后端单例与全部 UI 组件(组件构造需要 JavaFX Toolkit 已初始化)
        ui = JavaFxAppContext.create();
        MainView mainView = ui.mainView;
        ui.core.prewarmEngine();

        BorderPane root = mainView.getRoot();

        Scene scene = new Scene(root, 1280, 820);
        scene.getStylesheets().add(getClass().getResource("/css/dark.css").toExternalForm());
        stage.setScene(scene);

        // 将 Scene 传递给 MainView(用于主题切换和快捷键)
        mainView.setScene(scene);
        stage.setTitle("Jcurl - JavaFX API 客户端 (Win11)");
        stage.setMinWidth(960);
        stage.setMinHeight(640);

        // 窗口关闭时退出应用
        stage.setOnCloseRequest(event -> {
            stage.close();
            Platform.exit();
        });

        stage.show();

        // 加载集合树数据(在 UI 显示后调用,确保 TreeView 已就绪)
        mainView.initialize();
    }

    @Override
    public void stop() {
        // 窗口关闭时释放视图资源(WebView 引擎 / 网络工具会话)
        if (ui != null && ui.mainView != null) {
            ui.mainView.dispose();
        }
    }
}
