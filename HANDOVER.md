# Jcurl 项目交接文档(Swing 模块)

> 最后更新: 2026-12-08(2026-12 第三轮全仓审计修复、GUI/CLI 实测验证、v0.1.1 发布)
> 项目路径: `D:\0code\Java\JCurl`(本文档描述其中的 Swing 模块 `jcurl-swing`,JDK 8 / Win7 兼容;项目另含 core / javafx / plugin-api / plugin-demo 模块)

---

## 一、项目定位

Jcurl(Swing 模块)是一款基于 Java 的轻量级、纯本地、低内存占用的 API 调试工具,对标 Postman 的核心调试功能。数据全部存储在本地 JSON 文件中,天然支持 Git 版本管理。

**技术规格书**: 用户提供的《Java 版轻量级 API 客户端功能规格说明书(第二版)》,包含 6 大功能模块、辅助功能与排除清单。

## 二、技术栈

| 组件 | 选型 | 版本 |
|------|------|------|
| GUI 框架 | Swing + FlatLaf | FlatLaf 3.8 |
| 布局管理器 | MigLayout | 11.5.2 |
| 依赖装配 | AppContext 手动工厂 (2026-11 起无 Spring) | 替代原 SpringBoot 2.7.18 容器 |
| HTTP 客户端 | OkHttp | 4.12.1 |
| JSON 处理 | Jackson + jsr310 | 2.15.4 |
| 编译目标 | `--release 8` (JRE 8 兼容) | 以 JDK 8 为目标字节码 |
| 构建工具 | Maven | - |
| 测试 | JUnit 5 + Mockito + MockWebServer | 39 个测试 |

### 硬性约束
- **必须兼容 Windows 7 和 Windows Server 2012**
- Swing + FlatLaf（不用 JavaFX，避免 JDK 版本绑定）
- 无 Spring 依赖 (2026-11 去 Spring 化: AppContext 手动装配; 保留 spring-boot-maven-plugin 仅用于 fat-jar 打包)
- `Path.of()` 是 Java 11+，必须用 `Paths.get()`
- `sorter.setSortKey()` 不存在于 Java 8，用 `sorter.setSortKeys(Collections.singletonList(...))`

## 三、项目结构

> 下表为 `jcurl-swing` 模块的源码树(JDK 8 / Win7 兼容)。整个 Jcurl 为多模块 Maven 工程,另含 `jcurl-core`(核心后端 + curl 兼容 CLI,JDK 8,无 Spring)、`jcurl-javafx`(JavaFX 21 / JDK 17+)、`jcurl-plugin-api`(JDK 8 共享插件 API)、`jcurl-plugin-demo`(示例 JAR 插件)。

```
D:\0code\Java\JCurl\
├── pom.xml                                    # 父 POM(聚合 5 个模块)
├── jcurl-plugin-api/                          # 共享插件 API (JDK 8, 各模块共用)
│   └── src/main/java/com/jcurl/
│       ├── plugin/
│       │   ├── JcurlPlugin.java               # 插件声明注解
│       │   ├── ExtensionPoint.java            # 扩展点标记
│       │   ├── PluginContext.java             # 插件上下文
│       │   └── extension/                     # 4 个扩展点接口
│       ├── plugin/model/
│       │   ├── dto/                           # RequestConfig / ResponseData 等
│       │   └── component/                     # Header / QueryParam / RequestBody / FormItem / AuthConfig
│       └── plugin/net/                        # DnsLookup / ResolveDns / TcpPing / TelnetClient (纯 JDK 网络工具)
├── jcurl-core/                                # 核心后端 + curl 兼容 CLI (JDK 8, 无 Spring)
│   └── src/main/java/com/jcurl/
│       ├── cli/                               # CurlArgParser / CliLauncher (含网络工具子命令)
│       ├── model/                             # HistoryRecord / CollectionFile 等
│       ├── service/                           # HttpEngineService / CookieService / VariableResolver 等
│       ├── plugin/                            # PluginManager / JavaSourceCompiler
│       └── store/                             # JSON 文件存储层
├── jcurl-javafx/                              # 现代 GUI (JavaFX 21, JDK 17+)
│   └── src/main/java/com/jcurl/
│       ├── JcurlApplication.java
│       └── ui/                                # MainView / RequestBuilderView / NetworkToolsView 等
├── jcurl-swing/                               # 旧版 GUI (Swing, JDK 8, Win7 兼容) ← 本交接文档主体
│   └── src/main/java/com/jcurl/
│       ├── JcurlApplication.java              # 启动类
│       ├── config/
│       │   └── AppContext.java                # 手动装配工厂 (替代原 JcurlConfig / Spring 容器)
│       ├── model/
│       │   ├── KeyValue.java                  # 键值对 (key/value/description/enabled)
│       │   ├── Variable.java                  # 变量 (增加 secret 字段)
│       │   ├── AuthConfig.java                # 认证配置 (none/apikey/bearer/basic)
│       │   ├── CollectionItem.java            # 集合树节点抽象基类 (@JsonSubTypes 多态)
│       │   ├── FolderNode.java                # 文件夹节点 (递归嵌套)
│       │   ├── RequestNode.java               # 请求节点 (完整请求定义)
│       │   ├── CollectionFile.java            # 集合文件 (对应一个 .json)
│       │   ├── EnvironmentFile.java           # 环境文件 (对应一个 .json)
│       │   ├── HistoryRecord.java             # 历史记录
│       │   ├── Settings.java                  # 用户设置
│       │   ├── LoadTestConfig.java            # 性能测试配置
│       │   ├── LoadTestResult.java            # 性能测试结果 (含 MetricPoint 内部类)
│       │   └── dto/
│       │       ├── RequestConfig.java         # 请求配置 DTO (HttpEngine 输入)
│       │       └── ResponseData.java          # 响应数据 DTO (含性能指标)
│       ├── service/
│       │   ├── CollectionService.java         # 集合 CRUD + 树操作
│       │   ├── EnvironmentService.java        # 环境管理 + 变量合并
│       │   ├── HistoryService.java            # 历史记录管理
│       │   ├── HttpEngineService.java         # HTTP 引擎 (OkHttp + 性能指标 + Cookie)
│       │   ├── VariableResolver.java          # 变量解析 (4级作用域 + 动态函数)
│       │   ├── CookieService.java             # Cookie 自动管理
│       │   ├── DefaultHeaderProvider.java     # 自动请求头 (Content-Type 推导)
│       │   ├── LoadTestService.java           # 性能测试引擎
│       │   └── store/                         # JSON 文件存储层
│       │       ├── CollectionStore.java
│       │       ├── EnvironmentStore.java
│       │       ├── HistoryStore.java
│       │       ├── GlobalVariableStore.java
│       │       └── SettingsStore.java
│       ├── plugin/
│       │   ├── PluginManager.java             # 插件管理器 (类扫描 + ClassLoader 隔离)
│       │   └── SwingPluginContext.java        # Swing 侧插件上下文实现
│       ├── util/
│       │   ├── CurlParser.java                # cURL 命令解析器
│       │   ├── PostmanImporter.java           # Postman v2.1 导入
│       │   └── CollectionExporter.java        # 集合导出
│       └── ui/
│           ├── frame/
│           │   └── MainFrame.java             # 主窗口 (工具菜单含 网络工具)
│           ├── panel/
│           │   ├── SidebarPanel.java          # 侧边栏 (集合树 + 历史列表)
│           │   ├── RequestPanel.java          # 请求构建面板 (含 自动重定向/跳过证书校验)
│           │   ├── ResponsePanel.java         # 响应展示面板
│           │   ├── KeyValueTablePanel.java    # 键值对表格 (复用组件)
│           │   └── FormDataPanel.java         # form-data 专用面板 (Text/File + MIME)
│           └── dialog/
│               ├── EnvironmentDialog.java     # 环境管理对话框
│               ├── GlobalVariableDialog.java  # 全局变量对话框
│               ├── CookieManagerDialog.java   # Cookie 管理对话框
│               ├── PluginManagerDialog.java   # 插件管理对话框
│               ├── LoadTestDialog.java        # 性能测试对话框
│               └── NetToolsDialog.java        # 网络工具对话框 (DNS/TCP探测/Telnet)
└── jcurl-plugin-demo/                         # 示例 JAR 插件 (JDK 8)
```

**源文件统计**(jcurl-swing): 46 个 Java 文件 (main) + 2 个 Java 文件 (test)

## 四、数据存储

### 目录结构
```
.api-client/          # 位于当前工作目录(可用 jcurl.data-dir / JCURL_DATA_DIR 覆盖)
├── collections/          # 每个集合一个 .json 文件 (如 订单服务.json)
├── environments/         # 每个环境一个 .json 文件 (如 dev.json)
├── plugins/
│   ├── loaded/           # 已加载插件 JAR
│   ├── disabled/         # 已禁用插件
│   └── logs/             # 插件日志
├── reports/              # 性能测试报告
├── globals.json          # 全局变量
├── history.json          # 历史记录 (默认上限500条)
└── settings.json         # 用户设置 (主题/字体/历史上限)
```

### JSON 序列化
- ObjectMapper 在 `AppContext` 装配时构建: `INDENT_OUTPUT` + `FAIL_ON_UNKNOWN_PROPERTIES=false` + `JavaTimeModule`
- 数据目录解析优先级: 系统属性 `jcurl.data-dir` > 环境变量 `JCURL_DATA_DIR` > 当前工作目录下的 `.api-client`(默认根目录, 以下结构相对于该根目录)
- `CollectionItem` 使用 Jackson 多态序列化: `@JsonTypeInfo(property="type")` + `@JsonSubTypes({folder, request})`
- 文件名安全化: `[^a-zA-Z0-9\u4e00-\u9fa5]` 替换为 `_` (保留字母、数字、汉字)

## 五、核心架构设计

### 5.1 数据模型

**集合树结构** (CollectionFile → FolderNode/RequestNode):
```
CollectionFile (集合)
├── baseUrl: String                    # 集合级公共前置 URL
├── headers: List<KeyValue>            # 集合级公共请求头
├── auth: AuthConfig                   # 集合级公共认证
├── variables: List<Variable>          # 集合级变量
└── items: List<CollectionItem>        # 树形结构 (递归嵌套)
    ├── FolderNode (文件夹)
    │   ├── items: List<CollectionItem>  # 可继续嵌套
    │   └── ...
    └── RequestNode (请求)
        ├── method, url, description
        ├── params: List<KeyValue>
        ├── headers: List<KeyValue>
        ├── bodyType: String            # none/form-data/urlencoded/raw/binary
        ├── bodyContent: String         # raw为文本, form-data/urlencoded为JSON数组, binary为文件路径
        ├── rawContentType: String      # raw模式的Content-Type
        └── auth: AuthConfig
```

### 5.2 变量系统 (4级优先级)

优先级从高到低:
1. **本地变量 (Local)** — 请求执行期间临时生成，不持久化
2. **环境变量 (Environment)** — 绑定当前激活环境
3. **集合变量 (Collection)** — 绑定请求所属集合
4. **全局变量 (Global)** — 跨所有集合和环境生效

**变量语法**: `{{variableName}}`
**动态函数**: `{{$timestamp}}`, `{{$uuid}}`, `{{$randomInt}}`, `{{$datetime}}`

`VariableResolver.resolve(raw, collectionVariables, localVariables)` 方法合并全部作用域后替换。

### 5.3 HTTP 引擎 (HttpEngineService)

- 使用 OkHttp 4.12.1；默认执行 TLS 证书验证，`insecure` 配置开启后信任所有证书（对应 curl -k）
- **性能指标**: 通过 EventListener 捕获 DNS时间、TCP连接时间、TTFB
- **请求取消**: `volatile Call currentCall` + `cancelCurrentRequest()`
- **Cookie 自动管理**: 请求前自动添加 Cookie 头，响应后自动存储 Set-Cookie
- **Content-Type 自动管理**: 在 `buildConfig()` 中计算，仅当用户未手动设置时添加，不修改 headers 面板数据
- **空 body 处理**: POST/PUT/PATCH 使用 `RequestBody.create("", null)`
- **插件集成**: 请求前应用 `RequestInterceptor`，响应后应用 `ResponseInterceptor`

### 5.4 插件系统

- **发现机制**: 类扫描 — 在插件目录中查找带 `@JcurlPlugin` 注解且实现扩展点接口的类(不使用 ServiceLoader SPI)
- **类隔离**: 每个 JAR 使用独立 `URLClassLoader`
- **扩展点**(共 4 个):
  - `RequestInterceptor` — 请求发送前修改请求
  - `ResponseInterceptor` — 收到响应后处理数据
  - `VariableFunctionExtension` — 扩展动态变量函数
  - `MetricsCollectorExtension` — 性能测试中采集自定义指标
- **生命周期**: 加载(运行时编译 .java 或 URLClassLoader 加载 .jar) / 卸载 / 重载; 插件无回调钩子, 以加载状态(UNLOADED/LOADED/FAILED/DISABLED)管理

### 5.5 性能测试 (LoadTestService)

- 使用 `ExecutorService` 线程池模拟虚拟用户
- 每个 VU 循环执行请求序列
- **负载模型**: fixed / rampup / spike / peak (目前 fixed 已完整实现)
- **实时监控**: 每秒采集 `MetricPoint` (VU数/平均RT/错误率/吞吐量)
- **结果统计**: P50/P90/P95/P99 百分位计算
- **断言**: 平均RT上限、错误率上限

## 六、UI 架构

### MainFrame (主窗口)
- **NORTH**: 工具栏 (method + url + 发送 + 取消 + 保存请求 + 环境)
- **CENTER**: JSplitPane 水平分割 (SidebarPanel | JSplitPane垂直分割(RequestPanel / ResponsePanel))
- **SOUTH**: 状态栏 (状态文本 + Cookie计数)
- **菜单栏**: 文件(导入cURL/导入Postman/导出集合) + 编辑(环境管理/全局变量/Cookie管理/插件管理) + 视图(亮色/暗色主题/字体大小) + 工具(性能测试) + 帮助

### 关键 UI 组件

| 组件 | 功能 |
|------|------|
| KeyValueTablePanel | 可复用键值对表格，支持表格/文本双模式切换、右键菜单(复制键/值/键值对等)、表头排序、常见Header下拉建议 |
| FormDataPanel | form-data专用，支持Text/File类型，文本模式路径自动识别 |
| RequestPanel | 请求构建，含Params/Headers/Body/Auth标签页，Params↔URL双向同步 |
| ResponsePanel | 响应展示，含Body/Headers/Cookie标签页，性能指标面板，JSON/XML美化，HTML预览，图片预览 |
| SidebarPanel | 集合树(右键菜单CRUD) + 历史列表(搜索/过滤) |

### 快捷键
- `Ctrl+Enter`: 发送请求
- `Ctrl+S`: 保存请求
- `Ctrl+N`: 新建请求

## 七、当前状态

### 编译与测试
```
mvn clean test
→ jcurl-swing: Tests run: 39, Failures: 0, Errors: 0, Skipped: 0
→ jcurl-core:  Tests run: 186, Failures: 0, Errors: 0, Skipped: 0
→ BUILD SUCCESS
```

### 启动
```
java -jar target/jcurl-swing-0.1.2.jar
→ 窗口显示约 0.8~0.9 秒 (2026-11 去 Spring 化并预热后)
→ 无异常
```

### 打包
```
mvn package
→ target/jcurl-swing-0.1.2.jar
→ java -jar target/jcurl-swing-0.1.2.jar
```

## 八、已实现 vs 待实现

### 已完成
- [x] 模块一: HTTP 请求构建与发送 (7种方法/Params/Headers/Body 5种类型/Auth 4种类型/取消/性能指标)
- [x] 模块二: 集合与项目管理 (树形CRUD/集合继承配置/Postman导入/cURL导入/JSON导出)
- [x] 模块三: 环境与变量管理 (4级作用域/动态变量/Secret变量/环境切换)
- [x] 模块四: 请求历史 (自动记录/搜索/过滤/删除/清空)
- [x] 模块五: 插件系统 (类扫描发现/4个扩展点/管理界面)
- [x] 模块六: 性能测试 (VU配置/fixed负载模型/实时监控/百分位/断言)
- [x] 辅助: 主题切换/快捷键/字体调节/Cookie管理/右键菜单/表头排序
- [x] v2架构迁移: SQLite→JSON文件存储

### 待实现 / 可改进
- [ ] 请求标签页 (多 Tab 同时打开多个请求)
- [x] OpenAPI 3.0 导入
- [ ] OpenAPI 3.0 导出
- [ ] 负载模型 rampup/spike/peak 的完整实现 (目前 fixed 已完成)
- [ ] 数据驱动测试 (CSV/JSON 数据文件映射到变量)
- [ ] 性能测试报告导出 (HTML/JSON/CSV)
- [ ] 变量自动补全弹窗 (输入 `{{` 时弹出可选变量列表)
- [ ] 拖拽排序 (集合树中请求/文件夹拖拽移动)
- [ ] Path Variables (`{{variable}}` 占位符在URL路径中的识别和高亮)
- [ ] 集合级继承配置的 UI 编辑界面 (baseUrl/公共headers/公共auth的编辑入口)
- [ ] 插件的热卸载 UI 操作 (目前代码支持 unloadPlugin，但界面只有刷新)
- [ ] 性能测试 CLI 模式 (规格中标注暂不实现)
- [ ] 响应体搜索 (Ctrl+F 在响应体中搜索)
- [ ] 历史记录保存到集合 (弹窗选择 Collection 和 Folder)

## 九、关键设计决策与教训

1. **存储从 SQLite 迁移到 JSON**: v1 用 SQLite+JPA，v2 改为纯 JSON 文件存储，每个 Collection/Environment 一个文件，天然支持 Git
2. **Content-Type 自动管理**: 不要在 headers 面板中修改数据，而是在 `buildConfig()` 时计算并合并，避免切换 body 类型时 Content-Type 累积
3. **Content-Type 累积 bug 修复**: 彻底移除 `updateAutoContentType()` 方法，改为构建时计算
4. **LazyInitializationException**: v1 用 JPA 时 @OneToMany 默认 LAZY 导致问题，v2 已移除 JPA，改用 JSON 文件存储
5. **Jackson 多态序列化**: `CollectionItem` 使用 `@JsonTypeInfo` + `@JsonSubTypes` 实现文件夹/请求的多态序列化
6. **JavaTimeModule**: HistoryRecord 含 LocalDateTime，必须注册 `jackson-datatype-jsr310`
7. **KeyValueTablePanel 复用**: Params、Headers、urlencoded Body 都复用此组件，通过 `setKeySuggestions()` 和 `setData()` 定制
8. **BorderLayout 而非 MigLayout**: 按钮区域必须用 BorderLayout.SOUTH 确保可见，MigLayout 的 grow 会隐藏按钮
9. **不要用 JScrollPane 包裹 RequestPanel**: 会破坏 BorderLayout.SOUTH 的按钮可见性

## 十、用户偏好

- 沟通语言: **中文**
- UI 语言: **全中文**
- 技术栈: PHP, Java(熟练),jblade/jaravel 框架
- 文档: 不要引用未上传到 GitHub 的文件
- 插件分类: 远程执行与热重载应为独立插件组(历史偏好,2026-11 前)
- 插件依赖: 热重载和远程执行插件应依赖 SpringBoot,但不强依赖 jaravel 相关函数(历史偏好,2026-11 前)
- jblade 开发: 增强原生表达式编译能力，而非添加 PHP 转换层
- 迁移系统: 参考 weacsoft/database-all-support 仓库的实现方式

## 十一、规格排除清单 (不需要实现)

- ❌ 多协议 (WebSocket/gRPC/MQTT/SSE) — 仅 HTTP/HTTPS
- ❌ 自动化功能测试 (Test Runner/断言驱动功能测试)
- ❌ Mock Server
- ❌ 多人协作/实时同步/权限管理
- ❌ 命令行 CLI 工具 — 已在 `jcurl-core` 模块以 curl 兼容 CLI 实现(含 nslookup/ping/tcping/telnet 网络诊断子命令)
- ❌ 数据库直连
- ❌ 代理抓包

## 十二、快速验证命令

```powershell
# 编译(Swing 模块)
cd D:\0code\Java\JCurl; mvn -pl jcurl-swing -am clean compile

# 测试(Swing 模块)
cd D:\0code\Java\JCurl; mvn -pl jcurl-swing test

# 启动(Swing 模块)
cd D:\0code\Java\JCurl; java -jar jcurl-swing\target\jcurl-swing-0.1.2.jar

# 打包(Swing 模块)
cd D:\0code\Java\JCurl; mvn -pl jcurl-swing -am package

# 检查编译错误
cd D:\0code\Java\JCurl; mvn -pl jcurl-swing -am compile 2>&1 | Select-String "ERROR"

# 注: jcurl-javafx 模块目标字节码为 JDK 17(--release 17),需 JDK 17+ 构建;其余模块目标字节码为 JDK 8,用 JDK 8 即可完整构建(JDK 8/11 下工程自动跳过 javafx 模块)
```
