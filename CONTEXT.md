# Jcurl 领域术语表

> 本文件是 Jcurl 项目的领域语言 glossary，以术语定义为主，实现细节仅在与术语边界直接相关处出现。

---

## 组织结构

**Collection（集合）** — 请求的组织单元。一个集合包含一棵由文件夹（Folder）与请求节点（RequestNode）构成的树，并持有集合级配置（变量、认证、请求头、请求体），可被请求节点继承。

**RequestNode（请求节点）** — 集合树中保存的请求定义，包含 HTTP 方法、URL、参数、请求头、请求体、认证方式等。节点为模板，可加载、修改、执行；节点级配置与继承自集合的默认值合并后形成一次执行所用的请求配置。

## 请求执行

**RequestConfig（请求配置）** — 一次请求执行所用的完整配置：经变量解析、集合继承合并后的最终形态，是 HTTP 引擎的输入。

**ResponseData（响应数据）** — 一次请求执行返回的结果：状态码、状态文本、协议版本、响应头、响应体（文本或二进制 Base64）、Content-Type、大小与性能指标，是 HTTP 引擎的输出。

**History（历史记录）** — 一次实际执行的请求及其响应的完整记录，每次执行后自动生成。与 RequestNode 的区别在于：RequestNode 是保存的模板，History 是一次实际发生的执行。

**HttpEngine（HTTP 引擎）** — 接收 RequestConfig、发送 HTTP 请求并返回 ResponseData 的服务，是 Jcurl 的核心深度模块。

## 环境与变量

**Environment（环境）** — 一套命名的变量集合（如“开发环境”“测试环境”），同一时刻至多一个环境处于激活状态。

**GlobalVariable（全局变量）** — 跨所有环境共享的变量。

**VariableResolver（变量解析器）** — 将字符串中的占位符替换为实际值的服务。普通变量采用 `{{key}}` 语法，按 本地变量 > 环境变量 > 集合变量 > 全局变量 的优先级取值；未命中的占位符保留原样。动态变量函数采用 `{{$func}}` 语法，内置 `{{$timestamp}}`、`{{$uuid}}`、`{{$randomInt}}`、`{{$datetime}}`，插件可经 VariableFunctionExtension 扩展。

**Active Environment（激活环境）** — 当前用于变量替换的环境，由用户在界面中切换。

## 插件系统

**Plugin（插件）** — 一个经 `@JcurlPlugin` 注解标注的主类，实现一个或多个扩展点接口，提供插件元数据（名称、描述、版本、作者、启用状态）。插件目录下的 `.java` 源文件在运行时由 JavaSourceCompiler 编译加载，JAR 文件经 URLClassLoader 加载，无需重启应用。

**ExtensionPoint（扩展点）** — 扩展点标记接口，所有扩展点接口均继承之。

**RequestInterceptor（请求拦截器）** — 请求发送前执行的扩展点，可修改请求配置（如注入签名、加密参数、动态 Token）。多个拦截器按插件加载顺序构成责任链。

**ResponseInterceptor（响应拦截器)** — 响应接收后执行的扩展点，可读取并转换响应数据（如数据提取、Token 提取、格式转换）。

**VariableFunctionExtension（变量函数扩展）** — 注册自定义动态变量函数（如 `{{$md5}}`）的扩展点。

**MetricsCollectorExtension（指标采集扩展）** — 在性能测试中采集自定义指标的扩展点。

**PluginContext（插件上下文）** — 向插件暴露宿主能力的最小接口：数据目录访问、插件专属数据目录、日志记录。core 与 Swing 各有实现，JavaFX 复用 core 的实现。

## 设计术语

**Seam（接缝）** — 不修改原地代码即可改变行为的位置。在 Jcurl 中，扩展点接口即为接缝：插件在接缝处插入行为，而不修改 HTTP 引擎的代码。

**Deep Module（深度模块）** — 小接口藏大实现的模块。HttpEngine 与 VariableResolver 均属此类。

**Tracer Bullet（示踪弹）** — 第一个贯穿所有层的垂直切片实现，用于验证端到端通路。

**Vertical Slice（垂直切片）** — 贯穿存储、Service 层、界面与测试各层的功能切片；开发按垂直切片为单位推进。

## 界面层

**Swing Panel（界面面板）** — Swing 的 JPanel 子类，由 AppContext 手动装配后经构造器注入 Service，负责收集用户输入、调用 Service 并将结果渲染到界面组件，不包含业务逻辑。

**FlatLaf** — Swing 的现代扁平外观主题库。应用启动时设置 FlatIntelliJLaf（浅色）或 FlatDarkLaf（深色）作为 LookAndFeel，替代默认的 Metal/Ocean 主题。

**JTextArea（文本编辑区）** — Swing 的多行文本编辑组件，用于请求 Body 编辑与响应 Body 展示，保持纯文本编辑，以等宽字体与 Tab 缩进提供基本的代码编辑体验。

**EDT（Event Dispatch Thread）** — Swing 的事件分发线程。所有 UI 更新必须在此线程执行；耗时操作（如 HTTP 请求）经异步线程执行，结果回到 EDT 后更新界面。
