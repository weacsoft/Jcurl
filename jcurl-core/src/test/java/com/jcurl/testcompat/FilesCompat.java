package com.jcurl.testcompat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 文件读写辅助 — 将 Java 11 的 {@code Files.readString}/{@code Files.writeString}
 * 降级为 Java 8 可用形式 (基于 {@code Files.readAllBytes}/{@code Files.write})。
 * <p>
 * 测试代码统一以 {@code maven.compiler.release=8} 编译, 保证 JDK 8 下可完整构建。
 */
public final class FilesCompat {

    private FilesCompat() {}

    /** {@code Files.readString(path)} 的 Java 8 等价实现 (UTF-8)。 */
    public static String readString(Path path) throws IOException {
        byte[] bytes = Files.readAllBytes(path);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** {@code Files.writeString(path, content)} 的 Java 8 等价实现 (UTF-8)。 */
    public static void writeString(Path path, String content) throws IOException {
        Files.write(path, content.getBytes(StandardCharsets.UTF_8));
    }
}