package com.jcurl.service.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcurl.model.EnvironmentFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * 环境文件存储 — 负责 {@link EnvironmentFile} 的 JSON 文件持久化。
 * <p>
 * 每个 EnvironmentFile 对应 environments/ 目录下的一个 .json 文件,
 * 文件名由环境名称安全化后生成 (非字母数字汉字字符替换为下划线)。
 * 文件不存在或解析失败时返回 null/空列表, 不抛异常, 记录 warn 日志。
 */
public class EnvironmentStore {

    private static final Logger log = LoggerFactory.getLogger(EnvironmentStore.class);

    private final ObjectMapper objectMapper;
    private final Path environmentsDir;

    public EnvironmentStore(ObjectMapper objectMapper,
                            Path dataDir) {
        this.objectMapper = objectMapper;
        this.environmentsDir = dataDir.resolve("environments");
    }

    /**
     * 加载所有环境文件。
     * <p>
     * 扫描 environments/ 目录下所有 .json 文件并反序列化。
     * 目录不存在或文件解析失败时跳过并记录警告, 返回已成功加载的列表。
     *
     * @return 环境列表, 不会返回 null
     */
    public List<EnvironmentFile> loadAll() {
        List<EnvironmentFile> result = new ArrayList<>();
        if (!Files.isDirectory(environmentsDir)) {
            return result;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(environmentsDir, "*.json")) {
            for (Path file : stream) {
                EnvironmentFile env = readFile(file);
                if (env != null) {
                    result.add(env);
                }
            }
        } catch (IOException e) {
            log.warn("扫描环境目录失败: {}", e.getMessage());
        }
        return result;
    }

    /**
     * 按 ID 加载环境。
     * <p>
     * 扫描所有环境文件, 返回 id 匹配的环境, 找不到返回 null。
     *
     * @param id 环境 ID
     * @return 环境对象, 或 null
     */
    public EnvironmentFile load(String id) {
        if (id == null) {
            return null;
        }
        for (EnvironmentFile env : loadAll()) {
            if (id.equals(env.getId())) {
                return env;
            }
        }
        return null;
    }

    /**
     * 保存环境到 JSON 文件。
     * <p>
     * 文件名由环境名称安全化生成 (如 "dev.json"), 若名称为空则使用 id。
     * 名称安全化可能使不同环境映射到同一文件名, 发生碰撞时在文件名后追加 id 短前缀以保证唯一。
     * <p>
     * 写入流程: 先写同目录临时文件, 成功后原子移动到目标路径;
     * 新文件落盘后才删除同一 id 的旧文件 (名称变更场景),
     * 避免"先删后写"在写入失败时把旧数据一并丢失。
     *
     * @param env 环境对象
     */
    public void save(EnvironmentFile env) {
        if (env == null) {
            return;
        }
        try {
            Files.createDirectories(environmentsDir);
            String baseName = (env.getName() != null && !env.getName().trim().isEmpty())
                    ? sanitizeFileName(env.getName())
                    : env.getId();
            Path file = resolveUniqueFile(baseName, env.getId());
            Path temp = Files.createTempFile(environmentsDir, baseName + ".", ".json.tmp");
            try {
                objectMapper.writeValue(temp.toFile(), env);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
            // 新文件写入成功后再清理同一 id 的旧文件 (仅名称变更时存在)
            deleteByIdQuietly(env.getId(), file);
        } catch (IOException e) {
            log.warn("保存环境失败: {}", e.getMessage());
        }
    }

    /**
     * 按目标文件名解析唯一存储路径: 同名碰撞 (不同名称安全化后相同) 时追加 id 短前缀消歧。
     */
    private Path resolveUniqueFile(String baseName, String id) {
        Path file = environmentsDir.resolve(baseName + ".json");
        if (!Files.exists(file) || baseName.equals(id)) {
            return file;
        }
        // 文件名被占用但属于另一环境: 以 id 前 8 位消歧, 仍冲突则追加纳秒后缀
        String unique = baseName + "_" + (id.length() > 8 ? id.substring(0, 8) : id);
        file = environmentsDir.resolve(unique + ".json");
        if (!Files.exists(file)) {
            return file;
        }
        return environmentsDir.resolve(unique + "_" + Long.toHexString(System.nanoTime()) + ".json");
    }

    /**
     * 按 ID 删除环境文件。
     * <p>
     * 扫描所有环境文件, 删除 id 匹配的文件。找不到时不报错。
     *
     * @param id 环境 ID
     */
    public void delete(String id) {
        deleteByIdQuietly(id, null);
    }

    /**
     * 静默删除指定 id 对应的环境文件 (不抛异常)。
     *
     * @param id           环境 ID
     * @param keepExcluded 删除时跳过的路径 (本次刚写入的新文件), 可为 null
     */
    private void deleteByIdQuietly(String id, Path keepExcluded) {
        if (id == null || !Files.isDirectory(environmentsDir)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(environmentsDir, "*.json")) {
            for (Path file : stream) {
                if (keepExcluded != null && file.equals(keepExcluded)) {
                    continue;
                }
                EnvironmentFile env = readFile(file);
                if (env != null && id.equals(env.getId())) {
                    Files.deleteIfExists(file);
                    return;
                }
            }
        } catch (IOException e) {
            log.warn("删除环境文件失败: {}", e.getMessage());
        }
    }

    /**
     * 读取并反序列化单个环境文件。
     * 文件不存在或解析失败返回 null 并记录警告。
     */
    private EnvironmentFile readFile(Path file) {
        try {
            return objectMapper.readValue(file.toFile(), EnvironmentFile.class);
        } catch (IOException e) {
            log.warn("解析环境文件失败 {}: {}", file, e.getMessage());
            return null;
        }
    }

    /**
     * 文件名安全化: 将非字母数字汉字字符替换为下划线。
     */
    private String sanitizeFileName(String name) {
        return name.replaceAll("[^a-zA-Z0-9\\u4e00-\\u9fa5]", "_");
    }
}
