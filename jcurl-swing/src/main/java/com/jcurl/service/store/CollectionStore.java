package com.jcurl.service.store;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jcurl.model.CollectionFile;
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
 * 集合文件存储 — 负责 {@link CollectionFile} 的 JSON 文件持久化。
 * <p>
 * 每个 CollectionFile 对应 collections/ 目录下的一个 .json 文件,
 * 文件名由集合名称安全化后生成 (非字母数字汉字字符替换为下划线)。
 * 文件不存在或解析失败时返回 null/空列表, 不抛异常, 记录 warn 日志。
 */
public class CollectionStore {

    private static final Logger log = LoggerFactory.getLogger(CollectionStore.class);

    private final ObjectMapper objectMapper;
    private final Path collectionsDir;

    public CollectionStore(ObjectMapper objectMapper,
                           Path dataDir) {
        this.objectMapper = objectMapper;
        this.collectionsDir = dataDir.resolve("collections");
    }

    /**
     * 加载所有集合文件。
     * <p>
     * 扫描 collections/ 目录下所有 .json 文件并反序列化。
     * 目录不存在或文件解析失败时跳过并记录警告, 返回已成功加载的列表。
     *
     * @return 集合列表, 不会返回 null
     */
    public List<CollectionFile> loadAll() {
        List<CollectionFile> result = new ArrayList<>();
        if (!Files.isDirectory(collectionsDir)) {
            return result;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(collectionsDir, "*.json")) {
            for (Path file : stream) {
                CollectionFile collection = readFile(file);
                if (collection != null) {
                    result.add(collection);
                }
            }
        } catch (IOException e) {
            log.warn("扫描集合目录失败: {}", e.getMessage());
        }
        return result;
    }

    /**
     * 按 ID 加载集合。
     * <p>
     * 扫描所有集合文件, 返回 id 匹配的集合, 找不到返回 null。
     *
     * @param id 集合 ID
     * @return 集合对象, 或 null
     */
    public CollectionFile load(String id) {
        if (id == null) {
            return null;
        }
        for (CollectionFile collection : loadAll()) {
            if (id.equals(collection.getId())) {
                return collection;
            }
        }
        return null;
    }

    /**
     * 按名称加载集合。
     * <p>
     * 扫描所有集合文件, 返回 name 匹配的集合, 找不到返回 null。
     *
     * @param name 集合名称
     * @return 集合对象, 或 null
     */
    public CollectionFile loadByName(String name) {
        if (name == null) {
            return null;
        }
        for (CollectionFile collection : loadAll()) {
            if (name.equals(collection.getName())) {
                return collection;
            }
        }
        return null;
    }

    /**
     * 保存集合到 JSON 文件。
     * <p>
     * 文件名由集合名称安全化生成 (如 "订单服务.json"), 若名称为空则使用 id。
     * 名称安全化可能使不同集合映射到同一文件名 (如 "API v1.0" 与 "API v1_0"),
     * 发生碰撞时在文件名后追加 id 前几位以保证唯一。
     * <p>
     * 写入流程: 先写同目录临时文件, 成功后原子移动到目标路径;
     * 新文件落盘后才删除同一 id 的旧文件 (名称变更场景),
     * 避免"先删后写"在写入失败时把旧数据一并丢失。
     *
     * @param collection 集合对象
     */
    public void save(CollectionFile collection) {
        if (collection == null) {
            return;
        }
        try {
            Files.createDirectories(collectionsDir);
            String baseName = (collection.getName() != null && !collection.getName().trim().isEmpty())
                    ? sanitizeFileName(collection.getName())
                    : collection.getId();
            Path file = resolveUniqueFile(baseName, collection.getId());
            Path temp = Files.createTempFile(collectionsDir, baseName + ".", ".json.tmp");
            try {
                objectMapper.writeValue(temp.toFile(), collection);
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temp);
            }
            // 新文件写入成功后再清理同一 id 的旧文件 (仅名称变更时存在)
            deleteByIdQuietly(collection.getId(), file);
        } catch (IOException e) {
            log.warn("保存集合失败: {}", e.getMessage());
        }
    }

    /**
     * 按目标文件名解析唯一存储路径: 同名碰撞 (不同名称安全化后相同) 时追加 id 短前缀消歧。
     */
    private Path resolveUniqueFile(String baseName, String id) {
        Path file = collectionsDir.resolve(baseName + ".json");
        if (!Files.exists(file) || baseName.equals(id)) {
            return file;
        }
        // 文件名被占用但属于另一集合: 以 id 前 8 位消歧, 仍冲突则追加纳秒后缀
        String unique = baseName + "_" + (id.length() > 8 ? id.substring(0, 8) : id);
        file = collectionsDir.resolve(unique + ".json");
        if (!Files.exists(file)) {
            return file;
        }
        return collectionsDir.resolve(unique + "_" + Long.toHexString(System.nanoTime()) + ".json");
    }

    /**
     * 按 ID 删除集合文件。
     * <p>
     * 扫描所有集合文件, 删除 id 匹配的文件。找不到时不报错。
     *
     * @param id 集合 ID
     */
    public void delete(String id) {
        deleteByIdQuietly(id, null);
    }

    /**
     * 静默删除指定 id 对应的集合文件 (不抛异常)。
     *
     * @param id           集合 ID
     * @param keepExcluded 删除时跳过的路径 (本次刚写入的新文件), 可为 null
     */
    private void deleteByIdQuietly(String id, Path keepExcluded) {
        if (id == null || !Files.isDirectory(collectionsDir)) {
            return;
        }
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(collectionsDir, "*.json")) {
            for (Path file : stream) {
                if (keepExcluded != null && file.equals(keepExcluded)) {
                    continue;
                }
                CollectionFile collection = readFile(file);
                if (collection != null && id.equals(collection.getId())) {
                    Files.deleteIfExists(file);
                    return;
                }
            }
        } catch (IOException e) {
            log.warn("删除集合文件失败: {}", e.getMessage());
        }
    }

    /**
     * 读取并反序列化单个集合文件。
     * 文件不存在或解析失败返回 null 并记录警告。
     */
    private CollectionFile readFile(Path file) {
        try {
            return objectMapper.readValue(file.toFile(), CollectionFile.class);
        } catch (IOException e) {
            log.warn("解析集合文件失败 {}: {}", file, e.getMessage());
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
