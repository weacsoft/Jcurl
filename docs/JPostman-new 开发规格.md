# Jcurl 开发规格(JavaFX 版)

> 本文档最初于 2026-07 以 "JPostman-new" 之名编写;2026-11 项目更名为 Jcurl 并完成架构调整,本文档已同步更新为实际实现。

本文档供 Jcurl 的 JavaFX 界面版(模块 `jcurl-javafx`)开发者使用。Jcurl 另有 Swing 界面版(模块 `jcurl-swing`,兼容 Windows 7 / JDK 8)。JavaFX 版采用 JavaFX 21.0.2 + JDK 21,提供更现代的交互体验(多选项卡、拖拽排序、CSS 主题等);核心 HTTP 引擎、存储与插件逻辑由 `jcurl-core` 模块提供,JavaFX 层只负责界面,不重复造轮子。

## 1. 项目定位

| 维度 | Swing 版 (jcurl-swing) | JavaFX 版 (jcurl-javafx) |
|------|------------------------|--------------------------|
| 界面技术 | Swing + FlatLaf 3.8 | JavaFX 21.0.2 |
| JDK | JDK 8(目标字节码) | JDK 21(`--release 21`) |
| 目标系统 | Windows 7 / Server 2012+ | Windows 10/11 / Linux / macOS |
| 容器 | 无(Spring 已移除,`AppContext` 手动装配) | 无(Spring 已移除,`AppContext` + `JavaFxAppContext` 手动装配) |
| 核心逻辑 | 自带 `service/`、`model/` 副本(JDK 8 兼容) | 依赖 `jcurl-core` 模块 |
| 选项卡 | 不支持(单请求模式) | 支持(TabPane, 可关闭、可拖拽) |
| 拖拽排序 | 不支持 | 支持(集合树、选项卡) |
| 主题 | FlatLaf 内置 | CSS 自定义(dark.css) |

## 2. 架构方案: Maven 多模块

```
JCurl/(Git 仓库根目录,D:\0code\Java\JCurl)
├── pom.xml                     (父 POM: 聚合 5 模块, groupId=com.jcurl, version=0.1.0)
├── jcurl-plugin-api/          (共享插件 API, JDK 8, 所有模块依赖)
│   └── src/main/java/com/jcurl/plugin/
│       ├── JcurlPlugin.java  ExtensionPoint.java  PluginContext.java
│       ├── extension/        (RequestInterceptor / ResponseInterceptor / VariableFunctionExtension / MetricsCollectorExtension)
│       ├── model/dto/        (RequestConfig / ResponseData / TimingMetrics)
│       ├── model/component/  (Header / QueryParam / RequestBody / FormItem / AuthConfig)
│       └── net/              (DnsLookup / TcpPing / TelnetClient — 纯 JDK 网络工具)
├── jcurl-core/               (核心后端 + curl 兼容 CLI, 无 Spring / 目标字节码 JDK 8)
│   └── src/main/java/com/jcurl/
│       ├── cli/              (CurlArgParser / CliLauncher — 含 nslookup/ping/tcping/telnet)
│       ├── service/          (HttpEngineService / CookieService / VariableResolver /
│       │                      EnvironmentService / CollectionService / HistoryService ...)
│       └── model/  config/  store/  plugin/  perf/  http/
│           (config/AppContext.java — 手动装配全部单例, 无 Spring)
├── jcurl-swing/              (Swing 界面, JDK 8 / Win7 兼容, 纯手动装配, 无 Spring)
│   └── src/main/java/com/jcurl/
│       ├── JcurlApplication.java  config/AppContext.java
│       ├── model/  service/(含自有 HttpEngineService 副本)  store/  plugin/  util/
│       └── ui/                 (frame/MainFrame + panel/ + dialog/ 含 NetToolsDialog)
├── jcurl-javafx/             (JavaFX 界面, JavaFX 21.0.2 / JDK 21, 无 Spring) ← 本文档主体
│   └── src/main/java/com/jcurl/
│       ├── JcurlApplication.java   Launcher.java   javafx/JavaFxAppContext.java
│       └── ui/                   (MainView / RequestBuilderView / ResponseView /
│                                CollectionTreeView / HistoryView / NetworkToolsView ...)
└── jcurl-plugin-demo/          (示例 JAR 插件, JDK 8)
```

### 2.1 模块依赖关系

```
jcurl-swing  ──→  jcurl-plugin-api
jcurl-core   ──→  jcurl-plugin-api
jcurl-javafx ──→  jcurl-core ──→  jcurl-plugin-api
jcurl-plugin-demo ──→  jcurl-plugin-api
```

各 UI 模块各自独立装配,不存在共享上下文(见 §2.3)。

### 2.2 核心层约束

`jcurl-core` 的 `service`、`model`、`store`、`plugin`、`config`、`cli` 包零 `javax.swing` / `java.awt` / `javafx` 依赖(UI 无关)。JavaFX 版只需调用 core 层的 Service Bean,不需要修改任何核心逻辑。

注意:`jcurl-swing` 为保持 JDK 8 兼容,自带一份 `service/`、`model/` 代码副本(与 core 同源但独立编译),不依赖 `jcurl-core`;两者的共享部分通过 `jcurl-plugin-api` 对齐(请求 DTO / 插件 API / 网络工具)。

### 2.3 依赖装配

两个 UI 版的装配方式独立,互不共享上下文:

- Swing 版:`jcurl-swing` 的 `JcurlApplication.main()` 不调用任何容器:由 `AppContext.create()` 手动装配全部单例(2026-11 起已去除 Spring 依赖,启动时间减半),并在后台线程预热 Jackson 与 OkHttp 类加载,最后在 EDT 中直接 `new MainFrame(...)` 显示窗口。
- JavaFX 版:`jcurl-javafx` 的 `JcurlApplication.main()` 直接 `launch(args)`;`start()` 先 `AppContext.prewarmJackson()` 后台预热,再由 `JavaFxAppContext.create()` 装配后端单例(内部调用 `AppContext.create()`)与全部 UI 组件(组件构造需 JavaFX Toolkit 就绪),随后 `prewarmEngine()` 预热 OkHttp,显示主窗口;`stop()` 释放视图资源(WebView 引擎 / 网络工具会话)。

core 层与 UI 层的服务均由手动装配容器构造,不使用 Spring 注解:`AppContext.create()` 按拓扑顺序构造 15+ 个单例(OkHttp 客户端、Jackson `ObjectMapper`、各 Service、`PluginService` 等),`HttpEngineService` 懒加载并支持 `prewarmEngine()`;`JavaFxAppContext.create()` 在其之上构造 11 个 UI 组件与 `MainView`。JavaFX 版启动代码:

```java
public class JcurlApplication extends Application {
    private JavaFxAppContext ui;

    public static void main(String[] args) {
        launch(args);                      // 标准 JavaFX 启动
    }

    @Override
    public void start(Stage stage) throws Exception {
        AppContext.prewarmJackson();       // 后台预热 Jackson 类加载
        ui = JavaFxAppContext.create();    // 装配 AppContext + 11 个 UI 组件 + MainView
        ui.core.prewarmEngine();           // 预热 OkHttp 类加载
        // 构建 BorderPane 根 + Scene(1280x820) + dark.css,显示窗口,调 mainView.initialize()
    }

    @Override
    public void stop() {
        // 窗口关闭时释放视图资源(WebView 引擎 / 网络工具会话)
        if (ui != null && ui.mainView != null) ui.mainView.dispose();
    }
}
```

## 3. 核心层服务接口规范

以下为 `jcurl-core` 中各 Service 的公开方法签名。所有 Service 由 `AppContext` 手动装配(无 Spring 注解),JavaFX UI 层经 `JavaFxAppContext` 持有,直接调用。

### 3.1 HttpEngineService — HTTP 请求执行

```java
public class HttpEngineService {
    // 同步执行, 返回响应数据 (含状态码/响应头/响应体/性能指标/finalUrl)
    ResponseData execute(RequestConfig config, String executionId);
    // 异步执行 (CompletableFuture)
    CompletableFuture<ResponseData> executeAsync(RequestConfig config, String executionId);
}
```

> 注:`jcurl-swing` 的 `HttpEngineService` 因 JDK 8 兼容,签名略有差异(`ResponseData execute(RequestConfig config)`),行为一致。

`execute` 内部行为:
- 合并默认头(DefaultHeaderProvider): 5 个静态头(Accept, User-Agent, Accept-Encoding, Accept-Language, Cache-Control)+ body 推导的 Content-Type; 用户同名头覆盖默认头
- 认证头处理: Basic/Bearer/APIKey, 用户手动设置同名头时不覆盖
- Cookie 自动管理: 从 CookieService 取当前集合的 Cookie 附带; 响应 Set-Cookie 自动存储
- 重定向控制: `config.isFollowRedirects()`(**默认 false**,对应 curl 不带 `-L`;勾选/`-L` 才跟随)
- TLS:**默认执行证书验证**;`config.isInsecure()`(对应 curl `-k`)开启后信任所有证书
- 超时: 按请求 `connectTimeoutMs` / `readTimeoutMs` / `callTimeoutMs`(整体超时,对应 curl `--max-time`)覆盖;`--resolve` 自定义 DNS 通过 OkHttp `Dns` 注入
- Query 参数: URL 的 query 与 Params 表是**双向实时同步的同一份数据** (改 URL 表跟着变, 改表 URL 跟着变); 发送时以 Params 表为唯一权威源重建 query (冲突时表的值胜出, 不会出现重复或旧值); 仅当表无有效条目 (CLI 直接在 URL 键入 ?a=1 的场景) 时保留 URL 自带 query 原样
- GET/HEAD 带 body: 作为 API 测试工具, 通过反射直接写入 `Request.Builder` 的私有字段放行 body(测试场景常见); 反射失败时回退为无 body 并记录警告。注意: OkHttp 4.12.1 的 MockWebServer 服务端会拒绝 GET/HEAD 携带 body(`readRequest` 抛 `IllegalArgumentException`), 故相关回归测试在构造层(而非端到端)验证 body 未被丢弃; 真实服务端大多忽略 GET body 并正常响应。
- gzip/deflate 响应自动解压
- 插件拦截器链: RequestInterceptor → 发送 → ResponseInterceptor
- 性能采集: DNS/TCP/TTFB/总时间, 存入 `ResponseData.timing`; 重定向后的最终 URL 存入 `ResponseData.finalUrl`(供 `%{url_effective}`)
- 记录历史: 调用 `HistoryService.record()`

### 3.2 DefaultHeaderProvider — 默认头计算与合并

```java
public class DefaultHeaderProvider {
    // 5 个静态默认头
    List<Header> getStaticDefaults();
    // 根据 body 类型推导 Content-Type
    String getBodyContentType(String bodyType, String rawContentType);
    // 计算发送用的自动头 (静态默认 + body Content-Type, 不含认证头)
    List<Header> computeAutoHeaders(String bodyType, String rawContentType);
    // 计算认证派生头 (Basic/Bearer/APIKey in=header)
    Header getAuthHeader(AuthConfig auth);
    // 计算界面展示用的自动头 (发送自动头 + 认证派生头)
    List<Header> computeDisplayAutoHeaders(String bodyType, String rawContentType, AuthConfig auth);
    // 合并默认头与用户头 (用户同名头覆盖默认头, 键名忽略大小写)
    List<Header> mergeEffective(List<Header> autoHeaders, List<Header> userHeaders);
}
```

### 3.3 CookieService — 按集合隔离的 Cookie 管理

```java
public class CookieService {
    // 切换当前集合上下文 (从磁盘加载该集合的 Cookie)
    void setCurrentCollection(String collectionId);
    String getCurrentCollectionId();

    // 自动 Cookie 管理 (引擎层调用)
    void storeFromResponse(String url, List<Header> responseHeaders);
    String getCookiesForUrl(String url);

    // CRUD (供 UI 树形表格管理)
    Map<String, Map<String, CookieEntry>> getAllCookies();       // domain -> (name -> cookie)
    List<CookieEntry> getAllCookiesFlat();                        // 扁平列表
    void addCookie(CookieEntry cookie);
    void updateCookie(String oldDomain, String oldName, CookieEntry newEntry);
    void deleteCookie(String domain, String name);
    void deleteDomain(String domain);
    void clearAll();
}
```

CookieEntry 内部类:
```java
public static class CookieEntry {
    String name;
    String value;
    String domain;
    String path;       // 默认 "/"
    long expiry;       // 0 = session cookie; >0 = 过期时间戳 (毫秒)
    boolean secure;
    boolean httpOnly;
}
```

Cookie 持久化路径: `.api-client/cookies/{collectionId}.json`(数据目录同 §3.9)

### 3.4 EnvironmentService — 环境变量与全局变量

```java
public class EnvironmentService {
    // 环境 CRUD
    Environment createEnvironment(String name);
    List<Environment> listEnvironments();
    Environment loadEnvironment(String environmentId);
    void saveEnvironment(Environment environment);
    void deleteEnvironment(String environmentId);

    // 激活环境 (同时只有一个; 切换后变量立即生效)
    Environment getActiveEnvironment();
    void setActiveEnvironment(String environmentId);

    // 全局变量
    GlobalVariables loadGlobals();
    void saveGlobals(GlobalVariables globals);

    // 构建变量解析作用域 (4 级: 本地 > 环境 > 集合 > 全局)
    VariableScope buildScope(Collection collection);
    VariableScope buildEmptyScope();
}
```

Variable 模型(`com.jcurl.plugin.model.component.Variable`):
```java
public class Variable {
    String key;
    String value;
    boolean secret;        // 敏感变量: 界面掩码显示 ******, 存储时 Base64 编码
    String description;
    boolean enabled;       // 默认 true; false 时不参与解析
}
```

### 3.5 VariableResolver — 变量解析

```java
public class VariableResolver {
    // 解析 {{key}} 占位符, 按 VariableScope 的 4 级作用域取值
    // (优先级: 本地 > 环境 > 集合 > 全局)
    String resolve(String raw, VariableScope scope);

    // 获取可用变量名 (用于自动补全), 返回带作用域标注的条目
    List<VariableEntry> listAvailable(VariableScope scope);

    // 敏感变量编解码 (存储时 Base64, 界面掩码显示 ******)
    static String encodeSecret(String plainValue);
    static String decodeSecret(String encodedValue);
}
```

VariableScope 为不可变对象,构造函数一次性传入 4 级变量来源:`new VariableScope(Map<String,String> local, Environment activeEnvironment, Collection collection, GlobalVariables globals)`。

动态变量函数 ({{$funcName}} 语法):
- `{{$timestamp}}` — Unix 时间戳 (秒)
- `{{$uuid}}` — 随机 UUID
- `{{$randomInt}}` — 随机整数 0 到上限(默认 1000,可用第 2 个参数指定上限)
- `{{$datetime}}` — ISO 日期时间

### 3.6 CollectionService — 集合管理

```java
public class CollectionService {
    // 集合 CRUD
    Collection createCollection(String name);
    List<Collection> listCollections();
    Collection loadCollection(String collectionId);
    void saveCollection(Collection collection);
    void deleteCollection(String collectionId);

    // 文件夹/请求操作 (parentId 为 null 表示集合根级)
    FolderNode addFolder(Collection collection, String parentId, String folderName);
    RequestNode addRequest(Collection collection, String parentId,
                           String requestName, String method, String url);
    void moveNode(Collection collection, String nodeId,
                  String targetParentId, int targetIndex);   // targetIndex=-1 追加到末尾
    void renameNode(Collection collection, String nodeId, String newName);
    void deleteNode(Collection collection, String nodeId);
    RequestNode duplicateRequest(Collection collection, String nodeId);   // 深拷贝, 名称追加 "(副本)"
    void reorderNodes(Collection collection, String parentId, List<String> nodeIds);
}
```

Collection 模型(`com.jcurl.model.Collection`):
```java
public class Collection {
    String id;
    String name;
    String description;
    String baseUrl;                    // 集合级 Base URL
    List<Header> headers;              // 集合级默认头
    List<Variable> variables;          // 集合变量
    AuthConfig auth;                   // 集合级认证
    List<CollectionItem> items;        // 递归嵌套 (文件夹/请求)
    LocalDateTime createdAt;
    LocalDateTime updatedAt;
}
```

CollectionItem 是抽象基类(`@JsonTypeInfo` 多态,`type` 区分 folder/request),子类:
- `FolderNode`: id, name, description, List<CollectionItem> items
- `RequestNode`: id, name, description, method, url, params, headers, body, auth, preScript, postScript

> Swing 版的 `VariableResolver` 保留了旧版签名(`resolve(String)`、`resolveKeyValues(...)` 等),因为 Swing 模块自带一套 `model/`/`service/` 副本,以 `com.jcurl.model.Variable` 与 `KeyValue` 工作;上表是 core 版签名,JavaFX 版跟随 core。

### 3.7 HistoryService — 历史记录

```java
public class HistoryService {
    HistoryRecord record(RequestConfig config, ResponseData response);
    List<HistoryRecord> listHistory();
    HistoryRecord getHistory(String id);
    List<HistoryRecord> searchHistory(String keyword);
    List<HistoryRecord> filterHistory(String method, Integer statusCode,
                                       LocalDateTime startTime, LocalDateTime endTime);
    boolean deleteHistory(String id);
    void clearHistory();
    int getHistoryCount();
}
```

HistoryRecord 模型(请求快照 + 响应摘要,含 2026-11 新增的请求配置字段):
```java
public class HistoryRecord {
    String id;
    String name;                  // 请求名称
    String method;
    String url;
    List<QueryParam> params;
    List<Header> headers;
    RequestBody body;
    AuthConfig auth;
    // 请求配置快照 (2026-11 新增, 供"重新发送"还原):
    boolean followRedirects;      // 默认 false
    boolean insecure;             // curl -k
    Integer connectTimeoutMs;
    Integer readTimeoutMs;
    Integer callTimeoutMs;
    String resolve;               // host:port:address
    // 响应:
    int statusCode;
    String statusText;
    List<Header> responseHeaders;
    String responseBody;          // 超长截断 (默认 1MB)
    String responseContentType;
    long responseSize;            // 字节
    long responseTime;            // 毫秒
    long ttfb;
    LocalDateTime timestamp;
}
```

### 3.8 PluginService — 插件管理

```java
public class PluginService {
    // 调用入口 (引擎层)
    RequestConfig beforeRequest(RequestConfig config);
    ResponseData afterResponse(ResponseData response, RequestConfig config);
    String resolveCustomFunction(String functionName, String args);
    RequestExecutorExtension findRequestExecutor(RequestConfig config);
    Map<String, Double> collectMetrics(RequestConfig config, ResponseData response);

    // 管理
    List<Plugin> listPlugins();
    int reloadAll();
    void reloadPlugin(String pluginId);
    void enablePlugin(String pluginId);
    void disablePlugin(String pluginId);
    Plugin installPlugin(Path sourceFile);   // 仅 .java / .jar; .java 需编译器可用
    void unloadPlugin(String pluginId);      // 从注册表移除, 源文件保留
    Path getPluginsDir();
    ExtensionRegistry getRegistry();
    PluginContext getPluginContext();
}
```

Plugin 元数据(`com.jcurl.plugin.Plugin`):
```java
public class Plugin {
    String id, name, description, version, author;
    String sourceFile;                  // 源文件路径
    boolean enabled;
    LoadStatus status;                 // UNLOADED / LOADED / FAILED / DISABLED
    String errorMessage;
    List<String> extensionPoints;
    LocalDateTime loadedAt;
}
```

### 3.9 数据存储层

所有数据存储在数据目录 `.api-client/`(默认位于当前工作目录;可通过 JVM 属性 `jcurl.data-dir` 或环境变量 `JCURL_DATA_DIR` 覆盖,由 `AppContext.resolveDataDir()` 决定)。应用启动时自动创建以下子目录:

```
.api-client/
├── collections/
│   └── {collectionId}.json       (集合文件, 含请求树)
├── environments/
│   └── {environmentId}.json      (每个环境一个文件)
├── globals.json                  (全局变量)
├── history.json                  (历史记录, 默认保留 500 条)
├── settings.json                 (应用设置: 激活环境、历史数量限制等)
├── reports/                      (性能测试报告导出)
├── cookies/
│   ├── {collectionId}.json       (按集合隔离的 Cookie)
│   └── __global__.json           (无集合上下文时的全局 Cookie)
└── plugins/
    ├── *.java / *.jar            (插件源文件直接位于 plugins/ 根目录, 启动时扫描加载)
    ├── loaded/                   (存储层自动创建, 预留)
    ├── disabled/                 (存储层自动创建, 预留)
    └── logs/                     (存储层自动创建, 预留)
```

## 4. 数据模型定义

### 4.1 RequestConfig(请求配置 DTO,位于 `jcurl-plugin-api`)

```java
public class RequestConfig {
    String method = "GET";             // GET/POST/PUT/DELETE/PATCH/HEAD/OPTIONS
    String url;
    List<QueryParam> params;            // URL 查询参数
    List<Header> headers;               // 用户自定义头 (不含默认头)
    RequestBody body = new RequestBody("none");  // none/form-data/x-www-form-urlencoded/raw/binary
    AuthConfig auth = AuthConfig.none();
    boolean includeCookies = true;
    boolean followRedirects = false;     // 自动重定向 (默认 false, 对应 curl 不带 -L)
    boolean insecure = false;            // 信任所有证书 (对应 curl -k)
    Integer connectTimeoutMs;            // 连接超时 (ms)
    Integer readTimeoutMs;               // 读取超时 (ms)
    Integer callTimeoutMs;               // 整体超时 (ms, 对应 curl --max-time)
    String resolve;                      // 自定义 DNS: host:port:address (IPv6 地址用 [::1] 括号)
}
```

RequestBody(请求体):
```java
public class RequestBody {
    String type = "none";        // none / form-data / x-www-form-urlencoded / raw / binary
    String content;              // raw 文本
    String rawType = "json";     // raw 模式格式 (json / xml / html / text)
    String rawContentType;       // 完整 Content-Type (如 application/json; charset=utf-8, 留空按 rawType 推导)
    List<FormItem> formItems;    // form-data 项 (key/value/type/filePath/fileContent/fileName/mimeType/enabled/description)
    String filePath;             // binary: 文件路径
    String fileContent;          // binary/form-data 文件: base64 内容 (与 filePath 二选一)
    String fileName;
}
```

### 4.2 ResponseData(响应数据 DTO,位于 `jcurl-plugin-api`)

```java
public class ResponseData {
    int statusCode;
    String statusText;
    String protocol;              // HTTP/1.1 等
    String finalUrl;              // 重定向后的最终 URL (供 %{url_effective})
    List<Header> headers;
    String body;
    String contentType;
    long size;                    // 字节
    TimingMetrics timing;         // dnsTime / connectTime / ttfbTime / totalTime
    boolean cancelled;
    String error;                 // 网络错误时非 null
    String binaryBase64;          // 二进制响应 (图片预览等)
}
```

### 4.3 AuthConfig

```java
public class AuthConfig {
    String type = "none";               // none / basic / bearer / apikey / inherit(仅 RequestNode 用)
    String username;                    // basic
    String password;                    // basic
    String token;                       // bearer
    String key;                         // apikey: 头名或参数名
    String value;                       // apikey: 值
    String addTo = "header";            // apikey: header / query

    static AuthConfig none();
    static AuthConfig inherit();
}
```

> 认证派生头由引擎层在发送时添加:Basic → `Authorization: Basic <base64(username:password)>`;Bearer → `Authorization: Bearer <token>`;APIKey in=header → `<key>: <value>`;APIKey in=query → 追加同名 query 参数。

### 4.4 Header / QueryParam

core 层不使用独立的 `KeyValue` 类型,请求参数与请求头直接使用 `jcurl-plugin-api` 的 `Header` 与 `QueryParam`(两者字段相同:key、value、description、enabled,enabled 默认 true)。仅 Swing 模块自带一个 `com.jcurl.model.KeyValue`(key/value/description/enabled),供其 UI 表格使用。

## 5. 功能详情

### 5.1 请求构建

| 功能 | 行为 |
|------|------|
| 方法选择 | GET/POST/PUT/DELETE/PATCH/HEAD/OPTIONS |
| URL 输入 | 支持 `{{variable}}` 变量占位符, 输入时自动补全可用变量 |
| Params 面板 | 键值表格 (启用/键/值/描述), 修改后实时同步到 URL query string; 支持文本模式切换 |
| Headers 面板 | 键值表格, 用户只输入自定义头; "显示默认头"按钮展示自动头 (只读, 灰色); 用户同名头覆盖默认头 |
| Body 面板 | 5 种类型: none / form-data / x-www-form-urlencoded / raw / binary; 类型切换时刷新默认 Content-Type |
| form-data | 表格 (启用/键/值/类型/描述), 类型=文本/文件, 文件类型弹出文件选择器; 空表单允许提交 |
| x-www-form-urlencoded | 键值表格 |
| raw | 文本编辑器 + Content-Type 下拉 (JSON/XML/HTML/Text); "格式化"按钮格式化 JSON/XML |
| binary | 文件路径输入 + 浏览按钮 |
| Auth 面板 | 4 种: none/basic/bearer/apikey; apikey 的 in 可选 header/query; 输入内容时实时刷新默认头展示 |
| 自动重定向 | 复选框(**默认不勾选**), 勾选后跟随 301/302; 取消则返回原始重定向响应 |
| GET/HEAD 带 body | 允许输入 body 并通过反射发送(测试工具特例; 部分服务端会忽略 GET body, MockWebServer 则拒绝) |
| 发送按钮 | 点击后在后台线程执行, 按钮禁用 + 进度提示; 发送完成后展示响应; 支持 跳过证书校验(-k) 勾选 |

### 5.2 默认头管理

默认头由 `DefaultHeaderProvider` (核心层) 计算, UI 层只负责展示:

- 5 个静态默认头 (始终自动发送):
  - `Accept: */*`
  - `User-Agent: Jcurl/0.1`
  - `Accept-Encoding: gzip, deflate`
  - `Accept-Language: zh-CN,zh;q=0.9`
  - `Cache-Control: no-cache`
- body 推导的 Content-Type (根据 body 类型自动设置):
  - x-www-form-urlencoded → `application/x-www-form-urlencoded`
  - form-data → `multipart/form-data` (含 boundary, 由 OkHttp 自动生成)
  - raw → 用户选择的 Content-Type
  - binary → `application/octet-stream`
- 认证派生头 (界面展示用, 实际由引擎层在发送时添加):
  - Basic → `Authorization: Basic <base64(user:pass)>`
  - Bearer → `Authorization: Bearer <token>`
  - APIKey in=header → `<keyName>: <keyValue>`

合并规则: 用户同名头覆盖默认头 (键名忽略大小写); 用户禁用同名头等价于不发送该头。合并发生在引擎层 `HttpEngineService.buildRequest()`, UI 层的 headers 数据只包含用户输入。

### 5.3 集合管理

树形结构: 集合 → 文件夹 (递归嵌套) → 请求

| 操作 | 说明 |
|------|------|
| 新建集合 | 输入名称, 创建在 collections/ 目录 |
| 新建文件夹 | 在集合或父文件夹下创建 |
| 新建请求 | 在集合或文件夹下创建, 默认 GET |
| 重命名 | 集合/文件夹/请求均可 |
| 删除 | 集合删除会级联删除所有子项; 确认对话框 |
| 复制 | 深拷贝, 重新生成 ID, 名称追加 "(副本)" |
| 拖拽排序 | Jcurl JavaFX 版应支持拖拽调整节点顺序和层级 |
| 集合配置 | 集合级 Base URL、默认头、变量、认证 (在集合属性面板编辑) |

选中请求时加载到请求构建区; 选中集合时切换 Cookie 上下文 (`cookieService.setCurrentCollection(collectionId)`)。

### 5.4 环境变量

| 功能 | 说明 |
|------|------|
| 环境列表 | 多个环境 (如 dev/staging/prod), 每个含一组变量 |
| 激活环境 | 同时只有一个激活环境; 切换环境后变量立即生效 |
| 变量编辑 | 键/值/描述/敏感(掩码); 敏感变量值在界面显示为 ******, 可切换显示 |
| 右键菜单 | 复制键/值/键值对, 插入行, 删除行 |
| 变量作用域 | 本地 > 环境 > 集合 > 全局 (高优先级覆盖低优先级) |
| 变量引用 | URL/Headers/Body 中使用 `{{varName}}` 语法 |
| 动态函数 | `{{$timestamp}}` / `{{$uuid}}` / `{{$randomInt}}` / `{{$datetime}}` |

### 5.5 全局变量

全局变量在所有环境中生效, 优先级最低。界面与操作同环境变量 (键/值/描述/敏感 + 右键菜单)。

### 5.6 历史记录

| 功能 | 说明 |
|------|------|
| 记录 | 每次请求自动记录 (请求+响应), 默认保留 500 条 |
| 列表显示 | `[METHOD] url - statusCode statusText - responseTime ms` |
| 搜索 | 按 URL 关键字模糊搜索 |
| 重新发送 | 选中历史记录可加载到请求构建区 |
| 删除 | 单条删除 / 清空全部 |

### 5.7 Cookie 管理

| 功能 | 说明 |
|------|------|
| 自动管理 | 响应 Set-Cookie 自动存储; 请求时按域名/路径匹配自动附带 |
| 按集合隔离 | Cookie 跟随项目 (集合) 走, 切换集合切换 Cookie 上下文 |
| 持久化 | 存储到 `cookies/{collectionId}.json` |
| 树形管理 | 左侧域名树 (集合→域名→Cookie), 右侧明细表格 |
| 增删改查 | 新增 Cookie、编辑后保存、删除单条/整域/全部 |

### 5.8 响应展示

| 功能 | 说明 |
|------|------|
| 状态行 | `200 OK · 234ms · 12.3KB` + 性能指标 (DNS/TCP/TTFB) |
| 响应头 | 键值表格, 支持文本模式切换, 右键复制 |
| 响应体 | 自动检测格式: JSON/XML/HTML/Image/Text |
| JSON | 语法高亮 + 折叠 + 格式化 |
| XML | 语法高亮 + 格式化 |
| HTML | 预览 (注入 `<base href>`) + 源码切换 + "在浏览器中打开" |
| Image | 图片预览 (从响应字节渲染) |
| 复制 | 一键复制响应体到剪贴板 |
| 选项卡 | Jcurl JavaFX 版应支持多请求选项卡, 每个选项卡独立展示请求+响应 |

### 5.9 插件系统

| 功能 | 说明 |
|------|------|
| 插件接口 | 基类注解 `@JcurlPlugin` + 4 个可选扩展点接口: `RequestInterceptor` / `ResponseInterceptor` / `VariableFunctionExtension` / `MetricsCollectorExtension`(另有 core 层的 `RequestExecutorExtension`) |
| 加载方式 | 类扫描(查找 `@JcurlPlugin` 注解且实现扩展点接口的类, 不使用 ServiceLoader SPI), 每个 JAR 独立 ClassLoader |
| 安装 | 文件选择器选 .java / .jar, 后台线程加载 (SwingWorker/Task), 进度提示 |
| 卸载 | 选中插件确认后卸载, 后台线程执行;源文件保留,下次启动会重新加载 |
| 管理界面 | 表格: 名称/版本/状态/描述/ID/文件路径 + 右键卸载/启用/禁用 |

### 5.10 性能测试

| 功能 | 说明 |
|------|------|
| 配置 | 负载模型(恒定/渐增/阶梯/波浪)、最大并发数(VU)、持续时间、请求间隔、超时 |
| 执行 | 后台线程池按 VU 并发执行, 每秒采样, 实时显示进度 |
| 结果 | 总请求数、成功/失败数、RPS、平均/最小/最大延迟、P50/P90/P95/P99 分位 |
| 导出 | JavaFX 版支持 HTML / JSON / CSV 报告导出(`ReportExporter`);Swing 版为固定 VU 模型, 暂不支持报告导出 |

### 5.11 主题与设置

| 功能 | 说明 |
|------|------|
| 主题 | Swing 版用 FlatLaf (浅色/深色); JavaFX 版用 CSS 自定义 |
| 设置 | 历史记录数量限制、默认超时、代理配置 |
| 快捷键 | Ctrl+Enter 发送, Ctrl+S 保存请求, Ctrl+T 新建选项卡 (JavaFX 版) |

## 6. UI 层需要实现的内容

Jcurl JavaFX 版需要实现的 UI 组件, 对应 Swing 版的每个 Panel/Dialog:

### 6.1 主界面布局

```
┌─────────────────────────────────────────────────┐
│ MenuBar: 文件 / 编辑 / 视图 / 插件 / 帮助           │
├──────────┬──────────────────────────────────────┤
│          │ TabPane (多请求选项卡)                  │
│ Sidebar  │ ┌──────────────────────────────────┐ │
│          │ │ Request Panel                     │ │
│ - 集合树   │ │   (URL + Method + Send)           │ │
│ - 历史列表 │ │   (TabPane: 参数/请求头/请求体/认证)│ │
│          │ ├──────────────────────────────────┤ │
│          │ │ Response Panel                    │ │
│          │ │   (状态行 + TabPane: 响应体/响应头)│ │
│          │ └──────────────────────────────────┘ │
├──────────┴──────────────────────────────────────┤
│ StatusBar: 当前集合 · Cookie数量 · 环境变量         │
└─────────────────────────────────────────────────┘
```

### 6.2 组件清单

| JavaFX 组件 | 对应 Swing 组件 | 说明 |
|-------------|----------------|------|
| MainView | MainFrame | 主窗口, BorderPane 布局; 侧栏含 集合树 + 历史列表 + 网络工具 Tab |
| CollectionTreeView | SidebarPanel 集合树 | TreeView, 支持拖拽排序 |
| HistoryView | SidebarPanel 历史列表 | ListView, 搜索框 |
| RequestBuilderView | RequestPanel | 请求构建区(含 自动重定向 / 跳过证书校验 勾选) |
| ResponseView | ResponsePanel | 响应展示区(WebView HTML 预览 / 响应头 / 最终 URL) |
| NetworkToolsView | NetToolsDialog | 网络工具(DNS / TCP 探测 / Telnet) |
| EnvironmentView | EnvironmentDialog | 环境变量 |
| CookieManagerDialog | CookieManagerDialog | Cookie 管理对话框 |
| PluginManagerDialog | PluginManagerDialog | 插件管理对话框 |
| PerformanceTestView | LoadTestDialog | 性能测试 |

### 6.3 JavaFX 版增强功能 (相对 Swing 版)

| 功能 | 实现方式 |
|------|---------|
| 多请求选项卡 | `TabPane` + 可关闭 Tab + Ctrl+T 新建 |
| 拖拽排序 | 集合树 `TreeView` 支持拖拽调整层级和顺序 |
| CSS 主题 | `.root` 类切换 light/dark CSS 文件 |
| 变量自动补全 | `Popup` + `ListView`, 输入 `{{` 时弹出可用变量列表 |
| 响应体语法高亮 | `RichTextFX` 库或 `WebView` + highlight.js |
| JSON 树形浏览 | `TreeView` 渲染 JSON 节点, 可折叠 |
| HTML 预览 | `WebView` (JavaFX 内置, 比 Swing JEditorPane 强得多) |

## 7. 打包方式

两个 UI 版是独立 Maven 模块,各自产出可执行 fat-jar(BOOT-INF 布局,供插件系统的 JavaSourceCompiler 提取 classpath;spring-boot-maven-plugin 仅用作打包器,项目本身不依赖 Spring),无需 Profile 切换。

### 7.1 Win7 版(Swing, JDK 8)

```bash
mvn -pl jcurl-swing -am package
# 产物: jcurl-swing/target/jcurl-swing-0.1.0.jar
# 运行: java -jar jcurl-swing-0.1.0.jar (JRE 8+)
```

### 7.2 Win11 版(JavaFX, JDK 21)

```bash
# 注: 本模块 --release 21, 需用 JDK 21 构建; 产物为 Java 21 字节码
mvn -pl jcurl-javafx -am package
# 产物: jcurl-javafx/target/jcurl-javafx-0.1.0.jar
# 运行: java -jar jcurl-javafx-0.1.0.jar (JDK 21+)
```

### 7.3 CLI(jcurl-core)

```bash
mvn -pl jcurl-core -am package -DskipTests
# 产物: jcurl-core/target/jcurl-core-0.1.0-exec.jar(curl 兼容 CLI)
# 运行: java -jar ...-exec.jar <url> [选项]  |  java -jar ...-exec.jar nslookup|ping|tcping|telnet ...
```

## 8. 迁移步骤(已完成)

原 2026-07 规划"单体 → 多模块"迁移已于 2026-11 完成, 最终结构为 5 个 Maven 模块(见 §2):

1. `jcurl-plugin-api` — 抽出的共享插件 API(JDK 8, 含请求 DTO / 网络工具)
2. `jcurl-core` — 核心后端 + curl 兼容 CLI(无 Spring, AppContext 手动装配, 目标字节码 JDK 8)
3. `jcurl-swing` — Swing 界面, 保留独立 `service/`/`model/` 副本(JDK 8 / Win7 兼容, 纯手动装配, 无 Spring)
4. `jcurl-javafx` — JavaFX 界面, 依赖 `jcurl-core`(JavaFX 21.0.2 / JDK 21, 无 Spring)
5. `jcurl-plugin-demo` — 示例 JAR 插件

说明: 早期规划设想两个 UI 共享同一个 `jpostman-core` + `jpostman-app` 启动器 + Profile 切换。实际落地时, `jcurl-swing` 保留一份独立的 `service/`/`model/` 代码副本, 不依赖 `jcurl-core`;两个 UI 的共享部分收敛到 `jcurl-plugin-api`(请求 DTO / 插件 API / 网络工具)。因此没有 `jpostman-app` 聚合启动器, 也没有 Profile。

