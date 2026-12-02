package com.sunzh.sync;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sunzh.utils.ExternalConfigUtils;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * 数据同步「日常同步表清单」的持久化，按同步方向各存一份。
 *
 * <p>文件位置：{@code conf/sync/<kind>.json}，格式：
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
 * <p>只有 MySQL → GaussDB 预置了 6 张核心表，其余方向默认空清单，
 * 由运维在界面上维护或直接编辑文件。</p>
 */
public final class SyncTableStore {

    /** 同步方向，每个方向一份独立的清单文件与默认值。 */
    public enum Kind {
        ORACLE_TO_GAUSSDB("oracle_to_gaussdb_tables.json", "Oracle → GaussDB",
                Collections.<String>emptyList()),
        MYSQL_TO_GAUSSDB("mysql_to_gaussdb_tables.json", "MySQL → GaussDB",
                Collections.unmodifiableList(Arrays.asList(
                        "cloud_dev_cr_db_center_env",
                        "cloud_dev_cr_db_center",
                        "cloud_dev_cr_table_meta",
                        "cloud_dev_cr_ticket_sync_step",
                        "cloud_dev_cr_table_column_meta",
                        "cloud_dev_cr_column_meta_std"))),
        GAUSSDB_TO_ORACLE("gaussdb_to_oracle_tables.json", "GaussDB → Oracle",
                Collections.<String>emptyList());

        private final String fileName;
        private final String label;
        private final List<String> defaults;

        Kind(String fileName, String label, List<String> defaults) {
            this.fileName = fileName;
            this.label = label;
            this.defaults = defaults;
        }

        public String getFileName() {
            return fileName;
        }

        public String getLabel() {
            return label;
        }

        /** 首次运行（清单文件不存在）时写入的默认表。 */
        public List<String> getDefaults() {
            return defaults;
        }

        /** 清单文件（conf/sync/<fileName>）。 */
        public File getFile() {
            return new File(ExternalConfigUtils.CONF_DIR + "sync/" + fileName);
        }
    }

    /** MySQL → GaussDB 的默认日常同步表（保留给旧调用方与单测）。 */
    public static final List<String> DEFAULT_TABLES = Kind.MYSQL_TO_GAUSSDB.getDefaults();

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private SyncTableStore() {
    }

    /** 清单文件（MySQL → GaussDB）。 */
    public static File getFile() {
        return Kind.MYSQL_TO_GAUSSDB.getFile();
    }

    /**
     * 读取指定方向的清单。文件不存在时按该方向的默认值落盘并返回；文件损坏时返回默认值。
     */
    public static List<String> load(Kind kind) {
        File file = kind.getFile();
        if (!file.isFile()) {
            List<String> defaults = new ArrayList<>(kind.getDefaults());
            save(file, defaults);
            return defaults;
        }
        return load(file, kind.getDefaults());
    }

    /** 保存指定方向的清单。返回 false 表示写盘失败（已打印日志）。 */
    public static boolean save(Kind kind, List<String> tables) {
        return save(kind.getFile(), tables);
    }

    /** 读取 MySQL → GaussDB 清单。 */
    public static List<String> load() {
        return load(Kind.MYSQL_TO_GAUSSDB);
    }

    /** 保存 MySQL → GaussDB 清单。 */
    public static boolean save(List<String> tables) {
        return save(Kind.MYSQL_TO_GAUSSDB, tables);
    }

    /** 包级可见，便于单测。 */
    static List<String> load(File file) {
        return load(file, DEFAULT_TABLES);
    }

    /** 包级可见，便于单测。 */
    static List<String> load(File file, List<String> defaults) {
        if (!file.isFile()) return new ArrayList<>(defaults);
        try (Reader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            Root root = GSON.fromJson(reader, Root.class);
            if (root == null || root.tables == null) {
                System.err.println("同步表清单格式异常，使用默认清单: " + file.getAbsolutePath());
                return new ArrayList<>(defaults);
            }
            return sanitize(root.tables);
        } catch (Exception e) {
            System.err.println("读取同步表清单失败，使用默认清单: " + file.getAbsolutePath() + " - " + e.getMessage());
            return new ArrayList<>(defaults);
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
