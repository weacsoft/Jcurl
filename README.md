<div align="center">

# Jcurl

**A lightweight, cross-platform HTTP API client with CLI, JavaFX GUI, and Swing GUI**

**轻量级跨平台 HTTP API 客户端 — 支持 CLI 命令行、JavaFX 图形界面、Swing 图形界面**

[![Java](https://img.shields.io/badge/Java-8%20%7C%2017%20%7C%2021-orange.svg)](https://openjdk.org/)
[![OkHttp](https://img.shields.io/badge/OkHttp-4.12.1-green.svg)](https://square.github.io/okhttp/)
[![JavaFX](https://img.shields.io/badge/JavaFX-21-blue.svg)](https://openjfx.io/)
[![License](https://img.shields.io/badge/License-MIT-yellow.svg)](LICENSE)

</div>

---

## English | [中文](#中文)

## English

### Overview

Jcurl is a desktop HTTP API client inspired by Postman, with a curl-compatible CLI mode. It is built as a multi-module Maven project:

| Module | Description | Tech Stack |
|--------|-------------|------------|
| `jcurl-plugin-api` | Shared plugin API (JDK 8) | JDK 8, Jackson annotations |
| `jcurl-core` | Core backend + CLI | OkHttp 4.12.1, Jackson, JDK 8 (no Spring) |
| `jcurl-javafx` | Modern GUI (Win10+) | JavaFX 21, RichTextFX, JDK 17+ |
| `jcurl-swing` | Legacy GUI (Win7+) | Swing, FlatLaf, JDK 8 (no Spring) |
| `jcurl-plugin-demo` | Demo JAR plugin | JDK 8 |

> **Plugin compatibility**: Plugins are built against the shared plugin-api, and the four core extension points behave consistently across Swing/JavaFX/CLI. The core-only `RequestExecutorExtension` takes effect only in `jcurl-core`.

### Features

- **curl-compatible CLI** — 30+ curl options (`-X`, `-H`, `-d`, `-F`, `-u`, `-b`, `-o`, `-i`, `-s`, `-v`, `-w`, `-L`, etc.)
- **Dual GUI** — JavaFX (modern) + Swing (legacy Win7-compatible)
- **Syntax highlighting** — JSON / XML / HTML via RichTextFX
- **Cookie management** — Per-collection cookie isolation, auto Set-Cookie parsing
- **Environment variables** — `{{variable}}` with auto-completion, built-in `{{$timestamp}}`, `{{$uuid}}`, `{{$randomInt}}`, `{{$datetime}}`
- **Plugin system** — Java source plugins compiled at runtime, 4 shared extension points (plus a core-only `RequestExecutorExtension`)
- **Performance testing** — Concurrent requests, percentile stats (p50/p90/p99)
- **Collection management** — Drag-and-drop reordering, import (Postman v2.1, OpenAPI 3.0, cURL) / export (Postman v2.1, cURL)
- **Auto headers** — 5 static default headers plus a body-derived Content-Type; automatic headers shown read-only in the UI
- **Network diagnostics** — CLI subcommands `nslookup` (DNS), `ping`/`tcping` (TCP connect probe), `telnet` (interactive session); the Swing GUI provides the same tools via "工具 → 网络工具", and the JavaFX GUI has a dedicated network-tools tab
- **curl semantics** — no redirect following unless `-L`; TLS certificate verification by default (`-k` to skip); `--resolve` custom DNS; decimal-second `--max-time`/`--connect-timeout`; `%{url_effective}` reports the final URL after redirects

### Screenshots

**Swing GUI (Win7-compatible, FlatLaf dark theme):**

![Swing GUI](docs/screenshots/swing-gui.png)

**JavaFX GUI (Modern, Win11 Fluent style):**

![JavaFX GUI](docs/screenshots/javafx-gui.png)

### Build from Source

#### Prerequisites

- **JDK 17+** required for a full reactor build that includes the JavaFX module. On JDK 8 or 11 the reactor automatically skips `jcurl-javafx` and builds the remaining modules.
- **Maven 3.6+**
- Set `JAVA_HOME` to your JDK installation directory (JDK 17 or 21 recommended; JDK 8 builds everything except the JavaFX module)

#### Steps

```bash
# 1. Clone the repository
git clone https://github.com/weacsoft/Jcurl.git
cd Jcurl

# 2. Build all modules (skip tests for faster build)
mvn clean package -DskipTests

# 3. Verify build output — JAR files are generated in each module's target/ directory:
#    jcurl-core/target/jcurl-core-0.1.3-exec.jar     (CLI)
#    jcurl-javafx/target/jcurl-javafx-0.1.3.jar       (JavaFX GUI)
#    jcurl-swing/target/jcurl-swing-0.1.3.jar         (Swing GUI)
#    jcurl-plugin-demo/target/jcurl-plugin-demo-0.1.3.jar  (Demo JAR plugin)
```

> **Note**: `jcurl-plugin-api`, `jcurl-core` and `jcurl-swing` are compiled with `--release 8` (Java 8 bytecode), so they run on JDK 8 and later. `jcurl-javafx` is compiled with `--release 17` (Java 17 bytecode) and requires JDK 17+ at runtime; it is only built when the JDK is 17 or newer.

> **Tip**: If you only need the Swing version and have JDK 8, you can build individual modules: `mvn clean package -DskipTests -pl jcurl-plugin-api,jcurl-swing -am`

### Quick Start

```bash
# CLI mode (curl-compatible) — requires JDK 8+
java --add-modules jdk.compiler -jar jcurl-core/target/jcurl-core-0.1.3-exec.jar https://httpbin.org/get

# JavaFX GUI — requires JDK 17+
java --add-modules jdk.compiler -jar jcurl-javafx/target/jcurl-javafx-0.1.3.jar

# Swing GUI — requires JDK 8+ (use JDK for .java plugin compilation)
java -jar jcurl-swing/target/jcurl-swing-0.1.3.jar
# Or with JDK for plugin compilation support:
java --add-modules jdk.compiler -jar jcurl-swing/target/jcurl-swing-0.1.3.jar
```

Or use the launch scripts (auto-detects JDK and `--add-modules`):
```bash
run-jcurl-cli.bat    -i https://httpbin.org/get
run-jcurl-javafx.bat
run-jcurl-swing.bat
```

### CLI Examples

```bash
# GET with response headers
java -jar jcurl-core.jar -i https://httpbin.org/get

# POST JSON
java -jar jcurl-core.jar -X POST -d '{"key":"value"}' -H "Content-Type: application/json" https://httpbin.org/post

# Basic auth
java -jar jcurl-core.jar -u user:pass https://httpbin.org/basic-auth/user/pass

# Custom output format
java -jar jcurl-core.jar -s -o response.json -w "%{http_code} %{time_total}s\n" https://httpbin.org/get

# Multipart form upload
java -jar jcurl-core.jar -F "file=@photo.jpg" -F "name=hello" https://httpbin.org/post

# Network diagnostics (no HTTP request is made)
java -jar jcurl-core.jar nslookup example.com
java -jar jcurl-core.jar nslookup example.com 8.8.8.8,223.5.5.5
java -jar jcurl-core.jar ping 1.1.1.1
java -jar jcurl-core.jar ping 1.1.1.1 8
java -jar jcurl-core.jar tcping 1.1.1.1 443
java -jar jcurl-core.jar tracert 1.1.1.1
java -jar jcurl-core.jar telnet 127.0.0.1 25
```

### Plugin Development

Create a `.java` file implementing any of the 4 shared extension points:

```java
@JcurlPlugin(name = "My Plugin", version = "1.0.0")
public class MyPlugin implements RequestInterceptor, ResponseInterceptor,
        VariableFunctionExtension, MetricsCollectorExtension {

    @Override
    public RequestConfig beforeRequest(RequestConfig config, PluginContext ctx) {
        ctx.log("info", "Sending: " + config.getUrl());
        return config;
    }
    // ... implement other extension points
}
```

Install via the Plugin Manager dialog, or copy to `.api-client/plugins/` under the working directory (the default data dir; override with the `jcurl.data-dir` system property or `JCURL_DATA_DIR` environment variable).

See [DemoPlugin.java](plugins/DemoPlugin.java) for a complete example.

### Project Structure

```
jcurl/
├── pom.xml                  # Parent POM (aggregates 5 modules)
├── jcurl-plugin-api/        # Shared plugin API (JDK 8)
│   └── src/main/java/com/jcurl/
│       ├── plugin/model/    # Header, RequestConfig, ResponseData, TimingMetrics
│       ├── plugin/          # ExtensionPoint, JcurlPlugin, PluginContext, 4 extension interfaces
│       └── plugin/net/      # DnsLookup, ResolveDns, TcpPing, TelnetClient (pure-JDK network tools)
├── jcurl-core/              # Core + CLI
│   └── src/main/java/com/jcurl/
│       ├── cli/             # CurlArgParser, CliLauncher
│       ├── config/          # AppContext, AppProperties
│       ├── model/           # DTOs, components
│       ├── plugin/          # PluginManager, JavaSourceCompiler, PluginService
│       ├── service/         # HttpEngineService, CookieService, etc.
│       └── store/           # JSON file storage
├── jcurl-javafx/            # JavaFX GUI
│   └── src/main/java/com/jcurl/ui/
├── jcurl-swing/             # Swing GUI (standalone desktop application)
│   └── src/main/java/com/jcurl/
├── jcurl-plugin-demo/       # Demo JAR plugin
├── plugins/                 # Demo source plugin
└── run-jcurl-*.bat          # Launch scripts
```

### Requirements

- **Build**: JDK 17+ (or JDK 8/11 for all modules except JavaFX) and Maven 3.6+
- **CLI runtime**: JDK 8+
- **JavaFX runtime**: JDK 17+
- **Swing runtime**: JDK 8+ (Win7 compatible)
- **Plugin compilation**: JDK required (JRE cannot compile `.java` plugins; `.jar` plugins work in JRE)

### License

MIT


---

## 中文

### 项目简介

Jcurl 是一个受 Postman 启发的桌面 HTTP API 客户端，同时提供 curl 兼容的命令行模式。采用多模块 Maven 架构：

| 模块 | 说明 | 技术栈 |
|------|------|--------|
| `jcurl-plugin-api` | 共享插件 API (JDK 8) | JDK 8, Jackson annotations |
| `jcurl-core` | 核心后端 + CLI 命令行 | OkHttp 4.12.1, Jackson, JDK 8 (无 Spring) |
| `jcurl-javafx` | 新版图形界面 (Win10+) | JavaFX 21, RichTextFX, JDK 17+ |
| `jcurl-swing` | 旧版图形界面 (Win7+) | Swing, FlatLaf, JDK 8 (无 Spring) |
| `jcurl-plugin-demo` | JAR 插件示例 | JDK 8 |

> **插件兼容性**：插件基于共享的 plugin-api 开发，4 个核心扩展点在 Swing/JavaFX/CLI 各版本中行为一致；core 专属的 `RequestExecutorExtension` 扩展点仅在 `jcurl-core` 生效。

### 功能特性

- **curl 兼容 CLI** — 支持 30+ curl 选项（`-X`、`-H`、`-d`、`-F`、`-u`、`-b`、`-o`、`-i`、`-s`、`-v`、`-w`、`-L` 等）
- **双图形界面** — JavaFX（现代版）+ Swing（旧版 Win7 兼容）
- **语法高亮** — RichTextFX 实现 JSON / XML / HTML 语法高亮
- **Cookie 管理** — 按集合隔离，自动解析 Set-Cookie 并在后续请求中携带
- **环境变量** — `{{variable}}` 自动补全，内置 `{{$timestamp}}`、`{{$uuid}}`、`{{$randomInt}}`、`{{$datetime}}` 动态函数
- **插件系统** — 运行时编译 Java 源码插件，支持 4 个共享扩展点；另有 1 个仅 core 生效的请求执行器扩展点（RequestExecutorExtension）
- **性能测试** — 并发请求，百分位统计（p50/p90/p99）
- **集合管理** — 拖拽排序，支持导入（Postman v2.1、OpenAPI 3.0、cURL）/导出（Postman v2.1、cURL）
- **自动请求头** — 5 个静态默认头 + 按 body 类型推导的 Content-Type；自动头在界面中只读展示
- **网络诊断** — CLI 子命令 `nslookup`（DNS 解析，支持指定多个 DNS 服务器）、`ping`（ICMP 回显探测）、`tcping`（TCP 连通探测）、`tracert`（路由追踪）、`telnet`（交互式会话）；Swing 界面"工具 → 网络工具"对话框与 JavaFX 界面网络工具页均提供同等功能
- **curl 语义** — 未提供 `-L` 时不自动跟随重定向；默认执行 TLS 证书验证（`-k` 跳过）；`--resolve` 自定义 DNS；`--max-time`/`--connect-timeout` 支持小数秒；`%{url_effective}` 返回重定向后的最终 URL

### 运行截图

**Swing 图形界面（Win7 兼容, FlatLaf 暗色主题）：**

![Swing GUI](docs/screenshots/swing-gui.png)

**JavaFX 图形界面（现代版, Win11 Fluent 风格）：**

![JavaFX GUI](docs/screenshots/javafx-gui.png)

### 从源码编译

#### 前置条件

- **JDK 17+**（编译包含 JavaFX 模块的完整工程所需；JDK 8/11 下工程自动跳过 JavaFX 模块，其余模块照常构建。JavaFX 模块目标为 JDK 17 字节码，JDK 8 模块使用 `--release 8` 交叉编译）
- **Maven 3.6+**
- 设置 `JAVA_HOME` 指向 JDK 安装目录（推荐 JDK 17 或 21；JDK 8 可构建除 JavaFX 外的全部模块）

#### 编译步骤

```bash
# 1. 克隆仓库
git clone https://github.com/weacsoft/Jcurl.git
cd Jcurl

# 2. 编译所有模块（跳过测试以加快速度）
mvn clean package -DskipTests

# 3. 验证编译产物 — JAR 文件生成在各模块的 target/ 目录下：
#    jcurl-core/target/jcurl-core-0.1.3-exec.jar       (CLI 命令行)
#    jcurl-javafx/target/jcurl-javafx-0.1.3.jar         (JavaFX 图形界面)
#    jcurl-swing/target/jcurl-swing-0.1.3.jar           (Swing 图形界面)
#    jcurl-plugin-demo/target/jcurl-plugin-demo-0.1.3.jar  (JAR 插件示例)
```

> **说明**：`jcurl-plugin-api`、`jcurl-swing` 与 `jcurl-core` 均使用 `--release 8` 编译，确保 JDK 8 运行时兼容；`jcurl-javafx` 模块使用 `--release 17` 编译，运行时需要 JDK 17+，且仅在 JDK 17+ 环境下构建。

> **提示**：如果只需要 Swing 版本且只有 JDK 8，可以单独编译：`mvn clean package -DskipTests -pl jcurl-plugin-api,jcurl-swing -am`

### 快速开始

```bash
# CLI 模式 (curl 兼容) — 需要 JDK 8+
java --add-modules jdk.compiler -jar jcurl-core/target/jcurl-core-0.1.3-exec.jar https://httpbin.org/get

# JavaFX 图形界面 — 需要 JDK 17+
java --add-modules jdk.compiler -jar jcurl-javafx/target/jcurl-javafx-0.1.3.jar

# Swing 图形界面 — 需要 JDK 8+（使用 JDK 可获得 .java 插件编译能力）
java -jar jcurl-swing/target/jcurl-swing-0.1.3.jar
# 或使用 JDK 以支持插件编译：
java --add-modules jdk.compiler -jar jcurl-swing/target/jcurl-swing-0.1.3.jar
```

或使用启动脚本（自动检测 JDK 和 `--add-modules`）：
```bash
run-jcurl-cli.bat    -i https://httpbin.org/get
run-jcurl-javafx.bat
run-jcurl-swing.bat
```

### CLI 示例

```bash
# GET 请求并显示响应头
java -jar jcurl-core.jar -i https://httpbin.org/get

# POST JSON
java -jar jcurl-core.jar -X POST -d '{"key":"value"}' -H "Content-Type: application/json" https://httpbin.org/post

# Basic 认证
java -jar jcurl-core.jar -u user:pass https://httpbin.org/basic-auth/user/pass

# 自定义输出格式
java -jar jcurl-core.jar -s -o response.json -w "%{http_code} %{time_total}s\n" https://httpbin.org/get

# Multipart 表单上传
java -jar jcurl-core.jar -F "file=@photo.jpg" -F "name=hello" https://httpbin.org/post
```

### 插件开发

创建一个 `.java` 文件，实现 4 个共享扩展点中的任意一个：

```java
@JcurlPlugin(name = "我的插件", version = "1.0.0")
public class MyPlugin implements RequestInterceptor, ResponseInterceptor,
        VariableFunctionExtension, MetricsCollectorExtension {

    @Override
    public RequestConfig beforeRequest(RequestConfig config, PluginContext ctx) {
        ctx.log("info", "发送请求: " + config.getUrl());
        return config;
    }
    // ... 实现其他扩展点
}
```

通过插件管理对话框安装，或复制到工作目录下的 `.api-client/plugins/`（默认数据目录；可用系统属性 `jcurl.data-dir` 或环境变量 `JCURL_DATA_DIR` 覆盖）。

完整示例见 [DemoPlugin.java](plugins/DemoPlugin.java)。

### 环境要求

- **编译**：JDK 17+ 和 Maven 3.6+（JDK 8/11 可构建除 JavaFX 外的全部模块）
- **CLI 运行**：JDK 8+
- **JavaFX 运行**：JDK 17+
- **Swing 运行**：JDK 8+（兼容 Win7）
- **插件编译**：需要 JDK 环境（JRE 无法编译 `.java` 插件，但 `.jar` 插件可在 JRE 中运行）

### 开源协议

MIT
