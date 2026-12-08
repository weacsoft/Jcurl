package com.jcurl.testcompat;
import static com.jcurl.testcompat.TestCompat.mapOf;
import static com.jcurl.testcompat.TestCompat.listOf;
import static com.jcurl.testcompat.TestCompat.setOf;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 测试辅助方法 — 将 Java 9+ 的 {@code List.of}/{@code Set.of}/{@code Map.of} 降级为 Java 8 可用形式。
 * <p>
 * 主代码与测试代码统一以 {@code maven.compiler.release=8} 编译, 保证 JDK 8 下可完整构建。
 * 测试中不再直接使用 {@code List.of} 等工厂方法, 改调用本类的等价实现。
 */
public final class TestCompat {

    private TestCompat() {}

    /** {@code listOf(...)} 的 Java 8 等价实现。 */
    @SafeVarargs
    public static <E> List<E> listOf(E... items) {
        if (items == null || items.length == 0) {
            return Collections.emptyList();
        }
        List<E> out = new ArrayList<>(items.length);
        for (E item : items) {
            out.add(item);
        }
        return Collections.unmodifiableList(out);
    }

    /** {@code listOf(...)} 的 Java 8 等价实现, 接受既有集合。 */
    public static <E> List<E> listOfAll(Iterable<? extends E> items) {
        List<E> out = new ArrayList<>();
        for (E item : items) {
            out.add(item);
        }
        return Collections.unmodifiableList(out);
    }

    /** {@code setOf(...)} 的 Java 8 等价实现。 */
    @SafeVarargs
    public static <E> Set<E> setOf(E... items) {
        if (items == null || items.length == 0) {
            return Collections.emptySet();
        }
        Set<E> out = new LinkedHashSet<>(Arrays.asList(items));
        return Collections.unmodifiableSet(out);
    }

    /**
     * {@code mapOf(k1, v1, ...)} 的 Java 8 等价实现, 保留插入顺序。
     * 参数个数为偶数个 (键值交替)。
     */
    public static <K, V> Map<K, V> mapOf(Object... kvPairs) {
        Map<K, V> out = new LinkedHashMap<>();
        if (kvPairs == null || kvPairs.length == 0) {
            return Collections.unmodifiableMap(out);
        }
        for (int i = 0; i + 1 < kvPairs.length; i += 2) {
            out.put(castKey(kvPairs[i]), castValue(kvPairs[i + 1]));
        }
        return Collections.unmodifiableMap(out);
    }

    @SuppressWarnings("unchecked")
    private static <K> K castKey(Object o) {
        return (K) o;
    }

    @SuppressWarnings("unchecked")
    private static <V> V castValue(Object o) {
        return (V) o;
    }
}