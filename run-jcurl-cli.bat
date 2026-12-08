@echo off
chcp 65001 >nul 2>&1
REM Jcurl CLI (curl-compatible) launcher
REM Requires JDK 8+ (JDK required for .java plugin compilation; JRE also runs the engine)

if "%JAVA_HOME%"=="" (
    echo [ERROR] JAVA_HOME is not set.
    echo Please set JAVA_HOME to your JDK installation directory.
    exit /b 1
)

set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
set "JAR_DIR=%~dp0"
set "JAR_FILE=%JAR_DIR%jcurl-core\target\jcurl-core-0.1.2-exec.jar"

if not exist "%JAR_FILE%" (
    echo [ERROR] JAR not found: %JAR_FILE%
    echo Please run: mvn clean package -DskipTests
    exit /b 1
)

REM For Java 9+ JDK, add --add-modules jdk.compiler so ToolProvider can find the compiler.
REM Java 8 JDK: ToolProvider works via tools.jar (no --add-modules needed).
REM JRE (any version): jdk.compiler module absent, --add-modules would fail, so skip it.
set "JAVA_OPTS="
"%JAVA_EXE%" --list-modules 2>nul | findstr "jdk.compiler" >nul && set "JAVA_OPTS=--add-modules jdk.compiler"

"%JAVA_EXE%" %JAVA_OPTS% -jar "%JAR_FILE%" %*
