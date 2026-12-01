package com.sunzh.sync;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sunzh.utils.ExternalConfigUtils;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * MySQL -> GaussDB 日常同步表清单的持久化。
 *
 * <p>文件位置：{@code conf/sync/mysql_to_gaussdb_tables.json}，格式：
 * <pre>{@code
 * {
 *   "tables": [
 *     "cloud_dev_cr_db_center_env",
 *     "cloud_dev_cr_db_center",
 *     "cloud_dev_cr_table_meta"
 *   ]
 * }
 * }</pre>
 *
 * <p>首次运行（文件不存在）时使用内置的 3 张默认表，并立即落盘，
 * 运维后续直接编辑文件或在界面上增删即可。</p>
 */
public final class SyncTableStore {

    /** 默认日常同步表：首次运行或配置文件损坏时使用。 */
    public static final List<String> DEFAULT_TABLES = Collections.unmodifiableList(Arrays.asList(
            "cloud_dev_cr_db_center_env",
            "cloud_dev_cr_db_center",
            "cloud_dev_cr_table_meta"));

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String RELATIVE_PATH = "sync/mysql_to_gaussdb_tables.json";

    private SyncTableStore() {
    }

    /** 清单文件（conf/sync/mysql_to_gaussdb_tables.json）。 */
    public static File getFile() {
        return new File(ExternalConfigUtils.CONF_DIR + RELATIVE_PATH);
    }

    /**
     * 读取清单。文件不存在时写入默认 3 张表并返回；文件损坏时返回默认值。
     */
    public static List<String> load() {
        File file = getFile();
        if (!file.isFile()) {
            List<String> defaults = new ArrayList<>(DEFAULT_TABLES);
            save(defaults);
            return defaults;
        }
        return load(file);
    }

    /** 保存清单。返回 false 表示写盘失败（已打印日志）。 */
    public static boolean save(List<String> tables) {
        return save(getFile(), tables);
    }

    /** 包级可见，便于单测。 */
    static List<String> load(File file) {
        if (!file.isFile()) return new ArrayList<>(DEFAULT_TABLES);
        try (Reader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            Root root = GSON.fromJson(reader, Root.class);
            if (root == null || root.tables == null) {
                System.err.println("同步表清单格式异常，使用默认清单: " + file.getAbsolutePath());
                return new ArrayList<>(DEFAULT_TABLES);
            }
            return sanitize(root.tables);
        } catch (Exception e) {
            System.err.println("读取同步表清单失败，使用默认清单: " + file.getAbsolutePath() + " - " + e.getMessage());
            return new ArrayList<>(DEFAULT_TABLES);
        }
    }

    /** 包级可见，便于单测。 */
    static boolean save(File file, List<String> tables) {
        Root root = new Root();
        root.tables = sanitize(tables);
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
            GSON.toJson(root, writer);
            return true;
        } catch (Exception e) {
            System.err.println("保存同步表清单失败: " + file.getAbsolutePath() + " - " + e.getMessage());
            return false;
        }
    }

    /** 去空白、去空项、按忽略大小写去重，保留原顺序。 */
    static List<String> sanitize(Collection<String> raw) {
        List<String> result = new ArrayList<>();
        if (raw == null) return result;
        Set<String> seen = new HashSet<>();
        for (String t : raw) {
            if (t == null) continue;
            String v = t.trim();
            if (v.isEmpty()) continue;
            if (seen.add(v.toLowerCase(Locale.ROOT))) result.add(v);
        }
        return result;
    }

    private static class Root {
        List<String> tables;
    }
}
