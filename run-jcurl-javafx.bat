@echo off
chcp 65001 >nul 2>&1
REM Jcurl (JavaFX) launcher
REM Requires JDK 17+ (jcurl-javafx 代码以 release 17 编译; JavaFX 21.0.2 本身仅需 JDK 17+)

if "%JAVA_HOME%"=="" (
    echo [ERROR] JAVA_HOME is not set.
    echo Please set JAVA_HOME to your JDK installation directory.
    pause
    exit /b 1
)

set "JAVA_EXE=%JAVA_HOME%\bin\java.exe"
if not exist "%JAVA_EXE%" (
    echo [ERROR] java.exe not found at: %JAVA_EXE%
    pause
    exit /b 1
)

set "JAR_DIR=%~dp0"
set "JAR_FILE=%JAR_DIR%jcurl-javafx\target\jcurl-javafx-0.1.2.jar"

if not exist "%JAR_FILE%" (
    echo [ERROR] JAR not found: %JAR_FILE%
    echo Please run: mvn clean package -DskipTests
    pause
    exit /b 1
)

REM For Java 9+ JDK, add --add-modules jdk.compiler so ToolProvider can find the compiler.
REM Java 8 JDK: ToolProvider works via tools.jar (no --add-modules needed).
REM JRE (any version): jdk.compiler module absent, --add-modules would fail, so skip it.
set "JAVA_OPTS="
"%JAVA_EXE%" --list-modules 2>nul | findstr "jdk.compiler" >nul && set "JAVA_OPTS=--add-modules jdk.compiler"

echo Starting Jcurl (JavaFX)...
"%JAVA_EXE%" %JAVA_OPTS% -jar "%JAR_FILE%"
