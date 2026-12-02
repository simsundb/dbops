package com.sunzh.sync;

import java.sql.*;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * MySQL 表 -> GaussDB 表 同步工具。
 *
 * <h3>核心功能</h3>
 * <ul>
 *   <li><b>表重命名</b> —— MySQL 表名可以映射为不同的 GaussDB 表名（格式：MYSQL_NAME:GAUSS_NAME）</li>
 *   <li><b>追加模式</b> —— {@code --append} 标志：跳过建表，直接将数据追加到已有的 GaussDB 表中</li>
 *   <li><b>覆盖模式（默认）</b> —— 在 GaussDB 中按 MySQL 列结构建表（已存在则先删除），全量导入数据</li>
 *   <li><b>主键</b> —— 覆盖模式会把 MySQL 的主键列带进 GaussDB 建表 DDL</li>
 * </ul>
 *
 * <h3>用法</h3>
 * <pre>{@code
 * java -cp ".:lib/*" MySQLToGaussDB \
 *   <源URL> <源用户> <源密码> \
 *   <目标URL> <目标用户> <目标密码> \
 *   <表映射...> [--append]
 * }</pre>
 *
 * <h3>表映射格式</h3>
 * <ul>
 *   <li>{@code TABLE1} — MySQL 和 GaussDB 同名（GaussDB 侧转小写）</li>
 *   <li>{@code MYSQL_NAME:GAUSS_NAME} — MySQL 表映射到不同名的 GaussDB 表（目标名自动转小写）</li>
 *   <li>多张表用逗号分隔：{@code A,B:NEW_B,C:ANOTHER_C}</li>
 *   <li>MySQL 端可写成 {@code schema.table} 跨库同步；目标端表名不接受 schema 前缀</li>
 * </ul>
 *
 * <p>与 {@link OracleToGaussDB} 保持相同的参数约定和日志风格，区别只在源端元数据读取
 * （information_schema）和 MySQL 类型到 GaussDB 类型的映射。</p>
 */
public class MySQLToGaussDB {

    /** GaussDB varchar(n)/char(n) 的上限（字节）。 */
    private static final long MAX_VARCHAR_BYTES = 10485760L;

    private static final int FETCH_SIZE = 5000;
    private static final int BATCH_SIZE = 5000;

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    // ── 运行模式 ──────────────────────────────────────────────
    private enum Mode {
        /** 表重建：删除目标表后按源端结构重建，再全量导入。 */
        REBUILD,
        /** 数据覆盖：不建表，先 TRUNCATE 目标表，再全量导入。 */
        OVERWRITE_DATA,
        /** 数据追加：不建表、不清空，仅插入目标表中不存在的主键（并跳过源端重复主键）。 */
        APPEND
    }

    private Mode mode = Mode.REBUILD;

    public static void main(String[] args) throws Exception {
        ConsoleEncoding.configureUtf8();
        new MySQLToGaussDB().run(args);
    }

    // ═══════════════════════════════════════════════════════════
    //  主流程
    // ═══════════════════════════════════════════════════════════

    private void run(String[] args) throws Exception {
        // ── 1. 解析命令行参数 ────────────────────────────────
        ParsedArgs pa = parseArgs(args);
        if (pa == null) {
            printUsageAndExit();
        }

        log("========================================");
        log("  MySQL -> GaussDB 表同步工具");
        log("  模式: " + modeLabel());
        log("========================================");
        log("源端: " + pa.srcUrl);
        log("目标: " + pa.tgtUrl);
        log("待同步表 (" + pa.mappings.size() + " 张):");
        for (TableMapping m : pa.mappings) {
            log(String.format("  %s  ->  %s", m.mysqlName, m.gaussName));
        }
        log("FetchSize: " + FETCH_SIZE + " / BatchSize: " + BATCH_SIZE);

        Class.forName("com.mysql.cj.jdbc.Driver");

        int succCount = 0;
        int failCount = 0;
        long totalRows = 0;
        long totalFailedRows = 0;
        LocalDateTime overallStart = LocalDateTime.now();

        try (Connection srcConn = DriverManager.getConnection(pa.srcUrl, pa.srcUser, pa.srcPassword);
             Connection tgtConn = DriverManager.getConnection(pa.tgtUrl, pa.tgtUser, pa.tgtPassword)) {

            srcConn.setReadOnly(true);
            tgtConn.setAutoCommit(false);

            for (int ti = 0; ti < pa.mappings.size(); ti++) {
                TableMapping m = pa.mappings.get(ti);
                String mysqlTable = m.mysqlName;
                String gaussTable = m.gaussName;
                LocalDateTime tableStart = LocalDateTime.now();

                log("");
                log("========================================");
                log("  [" + (ti + 1) + "/" + pa.mappings.size() + "] 开始同步: " + mysqlTable + " -> " + gaussTable);
                log("========================================");

                try {
                    // ── 2. 读取 MySQL 表结构 ──────────────────
                    log("--- 读取 MySQL 表结构 (" + mysqlTable + ") ---");
                    SourceTable srcTable = readMySqlTable(srcConn, mysqlTable);
                    if (srcTable == null || srcTable.columns.isEmpty()) {
                        log("ERROR: 表 " + mysqlTable + " 不存在或无列信息, 跳过");
                        failCount++;
                        continue;
                    }
                    // 用 information_schema 里的真实大小写取数：Linux 上 MySQL 表名区分大小写，
                    // 用户输入全大写而实际建表是小写时，直接拼 SELECT 会报表不存在。
                    if (!srcTable.qualifiedName.equalsIgnoreCase(mysqlTable)) {
                        log("MySQL 实际表名: " + srcTable.qualifiedName);
                    }
                    List<ColInfo> columns = new ArrayList<>(srcTable.columns);
                    // 增量补充模式：目标主键在 columns 中的下标 + 目标已有主键集合
                    List<Integer> pkIndexes = Collections.emptyList();
                    Set<String> existingKeys = null;
                    for (ColInfo col : columns) {
                        String extra = "";
                        if (col.autoIncrement) extra += "  [auto_increment]";
                        if (col.primaryKey)    extra += "  [PK]";
                        log(String.format("  %-30s %-24s -> %-16s%s",
                                col.name, col.mysqlType + (col.unsigned ? " unsigned" : ""),
                                col.gaussdbType, extra));
                    }
                    log("共 " + columns.size() + " 列");

                    // ── 3. 覆盖模式：建表逻辑（自动覆盖） ──────────
                    if (mode == Mode.REBUILD) {
                        String createDdl = buildCreateGaussDdl(gaussTable, columns);
                        log("");
                        log("--- GaussDB 建表 DDL ---");
                        log(createDdl);
                        log(">>> 仅迁移列定义与主键；索引、外键、默认值不迁移 <<<");

                        // 如果表已存在，先删除
                        if (tableExistsInGaussdb(tgtConn, gaussTable)) {
                            try (Statement stmt = tgtConn.createStatement()) {
                                stmt.execute("DROP TABLE IF EXISTS " + quoteIdent(gaussTable));
                                log(">>> 已删除旧表 " + gaussTable + " (自动覆盖) <<<");
                            }
                        }

                        // 执行建表
                        try (Statement stmt = tgtConn.createStatement()) {
                            stmt.execute(createDdl);
                            log("");
                            log(">>> 表 " + gaussTable + " 在 GaussDB 中创建成功 <<<");
                        } catch (SQLException e) {
                            if (e.getMessage() != null && e.getMessage().contains("already exists")) {
                                try (Statement stmt = tgtConn.createStatement()) {
                                    stmt.execute("DROP TABLE IF EXISTS " + quoteIdent(gaussTable));
                                    stmt.execute(createDdl);
                                }
                                log("");
                                log(">>> 表 " + gaussTable + " (覆盖) 创建成功 <<<");
                            } else {
                                throw e;
                            }
                        }
                    } else {
                        // ── 清空重灌 / 增量补充：都不建表，目标表必须已存在 ──────
                        log("");
                        log("--- " + modeLabel() + "：跳过建表，检查目标表是否存在 ---");
                        if (!tableExistsInGaussdb(tgtConn, gaussTable)) {
                            log("ERROR: " + modeLabel() + " 模式下目标表 " + gaussTable + " 不存在, 跳过");
                            failCount++;
                            continue;
                        }
                        log(">>> 目标表 " + gaussTable + " 已存在 <<<");

                        // 按 GaussDB 目标表的实际列顺序对齐
                        List<ColInfo> gaussCols = readGaussTableColumns(tgtConn, gaussTable);
                        if (gaussCols.isEmpty()) {
                            log("WARNING: 无法读取 GaussDB 表 " + gaussTable + " 的列信息，将按 MySQL 列结构插入");
                        } else {
                            log("GaussDB 目标表共 " + gaussCols.size() + " 列");
                            columns = alignColumnsForAppend(columns, gaussCols);
                        }

                        if (mode == Mode.OVERWRITE_DATA) {
                            try (Statement stmt = tgtConn.createStatement()) {
                                stmt.execute("TRUNCATE TABLE " + quoteIdent(gaussTable));
                            }
                            log(">>> 已清空目标表 " + gaussTable + "，准备全量导入 <<<");
                        } else {
                            // 增量补充：预加载目标表已有主键，等价于逐行 NOT EXISTS，但只查一次库
                            pkIndexes = primaryKeyIndexes(tgtConn, gaussTable, columns);
                            if (pkIndexes.isEmpty()) {
                                log("WARNING: 目标表 " + gaussTable + " 未识别到主键，增量模式将退化为全量插入");
                            } else {
                                existingKeys = loadTargetKeys(tgtConn, gaussTable, columns, pkIndexes);
                                log(">>> 目标表已有主键 " + existingKeys.size() + " 条，仅插入不存在的行 <<<");
                            }
                        }
                    }

                    // ── 4. 流式读取 MySQL 并批量写入 GaussDB ────
                    log("");
                    log("--- 开始导入 (流式读取, 每 " + BATCH_SIZE + " 行提交) ---");

                    String selectSql = buildSelectSql(srcTable.qualifiedName, columns);
                    String insertSql = buildInsertSql(gaussTable, columns);
                    long okRows = 0;
                    long badRows = 0;
                    long skippedRows = 0;
                    long rowNo = 0;

                    // MySQL 流式读取：forward-only + fetchSize=Integer.MIN_VALUE，
                    // 否则驱动会把整个结果集读进内存，大表直接 OOM。
                    try (Statement srcStmt = srcConn.createStatement(
                            ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
                        srcStmt.setFetchSize(Integer.MIN_VALUE);

                        try (ResultSet rs = srcStmt.executeQuery(selectSql);
                             PreparedStatement pstmt = tgtConn.prepareStatement(insertSql)) {

                            List<Object[]> batch = new ArrayList<>(BATCH_SIZE);
                            long committed = 0;

                            while (rs.next()) {
                                rowNo++;
                                Object[] row = readRow(rs, columns);
                                if (existingKeys != null && !pkIndexes.isEmpty()) {
                                    String key = rowKey(row, pkIndexes);
                                    if (!existingKeys.add(key)) {   // 目标已存在或源端重复
                                        skippedRows++;
                                        continue;
                                    }
                                }
                                batch.add(row);
                                if (batch.size() >= BATCH_SIZE) {
                                    long[] r = flushBatch(tgtConn, pstmt, batch, columns, mysqlTable,
                                            rowNo - batch.size() + 1, committed, tableStart);
                                    okRows += r[0];
                                    badRows += r[1];
                                    committed += r[0];
                                    batch.clear();
                                }
                            }
                            if (!batch.isEmpty()) {
                                long[] r = flushBatch(tgtConn, pstmt, batch, columns, mysqlTable,
                                        rowNo - batch.size() + 1, committed, tableStart);
                                okRows += r[0];
                                badRows += r[1];
                                batch.clear();
                            }
                        }
                    }

                    totalRows += okRows;
                    totalFailedRows += badRows;
                    log("");
                    log("  [" + (ti + 1) + "/" + pa.mappings.size() + "] " + mysqlTable + " 完成: "
                            + okRows + " 行成功" + (badRows > 0 ? ", " + badRows + " 行失败(明细见上方日志)" : "")
                            + (skippedRows > 0 ? ", 跳过已存在 " + skippedRows + " 行" : "")
                            + ", 耗时 " + Duration.between(tableStart, LocalDateTime.now()).toString().substring(2));
                    succCount++;

                } catch (Exception e) {
                    failCount++;
                    log("ERROR: 表 " + mysqlTable + " 同步失败: " + e.getMessage());
                    e.printStackTrace();
                    // 批量失败后连接会停在 aborted 事务里；不回滚的话，后续每张表都会报
                    // "current transaction is aborted"，把一次数据问题放大成整轮失败。
                    try {
                        tgtConn.rollback();
                    } catch (SQLException re) {
                        log("WARNING: 回滚事务失败: " + re.getMessage());
                    }
                }
            }

            // ── 汇总 ────────────────────────────────────────
            log("");
            log("========================================");
            log("  全部同步完成");
            log("========================================");
            log("  模式:      " + modeLabel());
            log("  总表数:    " + pa.mappings.size());
            log("  成功:      " + succCount);
            log("  失败:      " + failCount);
            log("  总行数:    " + totalRows);
            if (totalFailedRows > 0) {
                log("  失败行数:  " + totalFailedRows);
            }
            log("  总耗时:    " + Duration.between(overallStart, LocalDateTime.now()).toString().substring(2));
            log("========================================");
        } catch (SQLException e) {
            log("ERROR: 数据库连接或会话初始化失败: " + e.getMessage());
            throw e;
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  命令行解析
    // ═══════════════════════════════════════════════════════════

    static class TableMapping {
        final String mysqlName;
        final String gaussName;
        TableMapping(String mysqlName, String gaussName) {
            this.mysqlName = mysqlName;
            this.gaussName = gaussName;
        }
    }

    static class ParsedArgs {
        final String srcUrl;
        final String srcUser;
        final String srcPassword;
        final String tgtUrl;
        final String tgtUser;
        final String tgtPassword;
        final List<TableMapping> mappings;
        ParsedArgs(String srcUrl, String srcUser, String srcPassword,
                   String tgtUrl, String tgtUser, String tgtPassword,
                   List<TableMapping> mappings) {
            this.srcUrl      = srcUrl;
            this.srcUser     = srcUser;
            this.srcPassword = srcPassword;
            this.tgtUrl      = tgtUrl;
            this.tgtUser     = tgtUser;
            this.tgtPassword = tgtPassword;
            this.mappings    = mappings;
        }
    }

    /**
     * 解析命令行参数。
     * 必需参数（位置）: srcUrl srcUser srcPwd tgtUrl tgtUser tgtPwd tableMappings
     * 可选标志（可出现在任意位置）: --append
     */
    private ParsedArgs parseArgs(String[] args) {
        List<String> positional = new ArrayList<>();
        List<String> flags      = new ArrayList<>();

        for (String arg : args) {
            // 只把已知标志当开关：密码等位置参数可能恰好以 "--" 开头
            String lower = arg.toLowerCase(Locale.ROOT);
            if ("--rebuild".equals(lower) || "--overwrite".equals(lower) || "--append".equals(lower)
                    || "--truncate".equals(lower) || "--incremental".equals(lower)) {
                flags.add(lower);
            } else {
                positional.add(arg);
            }
        }

        if (flags.contains("--append") || flags.contains("--incremental")) {
            mode = Mode.APPEND;
        } else if (flags.contains("--overwrite") || flags.contains("--truncate")) {
            mode = Mode.OVERWRITE_DATA;
        } else {
            mode = Mode.REBUILD;
        }

        if (positional.size() < 7) return null;

        String srcUrl      = positional.get(0);
        String srcUser     = positional.get(1);
        String srcPassword = positional.get(2);
        String tgtUrl      = positional.get(3);
        String tgtUser     = positional.get(4);
        String tgtPassword = positional.get(5);
        String tableSpec   = positional.get(6).trim();

        // 解析表映射
        List<TableMapping> mappings = new ArrayList<>();
        String[] parts = tableSpec.split("\\s*,\\s*");
        for (String part : parts) {
            part = part.trim();
            if (part.isEmpty()) continue;

            String[] kv = part.split("\\s*:\\s*", 2);
            // MySQL 表名保持用户输入的原始大小写（Linux 下库表名区分大小写）
            String mysqlName = kv[0].trim();
            String gaussName;
            if (kv.length == 2 && !kv[1].trim().isEmpty()) {
                // 显式指定 GaussDB 表名：转小写，避免建表时被引号/折叠规则影响
                gaussName = kv[1].trim().toLowerCase(Locale.ROOT);
            } else {
                // 默认：MySQL 表名转小写作为 GaussDB 表名
                gaussName = mysqlName.substring(mysqlName.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
            }
            mappings.add(new TableMapping(mysqlName, gaussName));
        }

        if (mappings.isEmpty()) return null;

        return new ParsedArgs(srcUrl, srcUser, srcPassword, tgtUrl, tgtUser, tgtPassword, mappings);
    }

    private void printUsageAndExit() {
        log("用法: java -cp \".:lib/*\" MySQLToGaussDB \\");
        log("        <源URL> <源用户> <源密码> \\");
        log("        <目标URL> <目标用户> <目标密码> \\");
        log("        <表映射...> [--overwrite | --append]");
        log("");
        log("参数说明:");
        log("  源URL             MySQL JDBC 连接地址");
        log("  源用户             MySQL 登录用户名");
        log("  源密码             MySQL 登录密码");
        log("  目标URL           GaussDB JDBC 连接地址");
        log("  目标用户           GaussDB 登录用户名");
        log("  目标密码           GaussDB 登录密码");
        log("  表映射            表名列表，支持重命名（见下方格式）");
        log("");
        log("表映射格式:");
        log("  TABLE1                     MySQL/GaussDB 同名（GaussDB 自动转小写）");
        log("  MYSQL_NAME:GAUSS_NAME      MySQL 表映射到不同名的 GaussDB 表");
        log("  schema.TABLE               指定 MySQL 库（默认使用连接 URL 中的库）");
        log("  多表逗号分隔:  A,B:NEW_B,C:ANOTHER_C");
        log("");
        log("可选标志:");
        log("  --overwrite   数据覆盖：不建表，先清空目标表，再插入全量数据");
        log("  --append      数据追加：不建表、不清空，只插入目标表中不存在的主键");
        log("  （默认）      表重建：删除表后按源端结构重建并全量插入");
        log("  --truncate / --incremental 为上述两种模式的旧别名");
        log("");
        log("完整示例:");
        log("  java -cp \".:lib/*\" MySQLToGaussDB \\");
        log("    \"jdbc:mysql://<mysql-host>:3306/<db>\" <mysql-user> <mysql-pwd> \\");
        log("    \"jdbc:gaussdb://<gauss-host>:8000/<database>\" <gauss-user> <gauss-pwd> \\");
        log("    EMPLOYEES,DEPARTMENTS,JOBS");
        System.exit(1);
    }

    // ═══════════════════════════════════════════════════════════
    //  表/列 元数据读取
    // ═══════════════════════════════════════════════════════════

    private boolean tableExistsInGaussdb(Connection conn, String tableName) {
        try (PreparedStatement pstmt = conn.prepareStatement(
                "SELECT 1 FROM pg_tables WHERE schemaname = current_schema() AND tablename = ?")) {
            pstmt.setString(1, tableName);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            return tableExistsBySelect(conn, tableName);
        }
    }

    private boolean tableExistsBySelect(Connection conn, String tableName) {
        try (Statement stmt = conn.createStatement()) {
            stmt.executeQuery("SELECT 1 FROM " + quoteIdent(tableName) + " WHERE 1=0");
            return true;
        } catch (SQLException e) {
            return false;
        }
    }

    /** MySQL 源表：真实库表名（含大小写）+ 列定义。 */
    static class SourceTable {
        final String qualifiedName;   // 如 cloud_devops.cloud_dev_cr_table_meta
        final List<ColInfo> columns;
        SourceTable(String qualifiedName, List<ColInfo> columns) {
            this.qualifiedName = qualifiedName;
            this.columns = columns;
        }
    }

    /** 读取 MySQL 表的列定义（支持 schema.table，默认使用连接 URL 中的库）。 */
    private SourceTable readMySqlTable(Connection conn, String tableSpec) throws SQLException {
        String schema = null;
        String table = tableSpec;
        int dot = tableSpec.lastIndexOf('.');
        if (dot > 0) {
            schema = tableSpec.substring(0, dot).replace("`", "").trim();
            table = tableSpec.substring(dot + 1).replace("`", "").trim();
        }

        SourceTable t = queryMySqlTable(conn, schema, table, false);
        if (t == null) {
            // 大小写不敏感兜底：information_schema 里存的是建表时的大小写
            t = queryMySqlTable(conn, schema, table, true);
        }
        return t;
    }

    private SourceTable queryMySqlTable(Connection conn, String schema, String table,
                                        boolean caseInsensitive) throws SQLException {
        String sql =
            "SELECT table_schema, table_name, column_name, data_type, column_type, " +
            "       character_maximum_length, character_set_name, numeric_precision, numeric_scale, column_key, extra " +
            "FROM information_schema.columns " +
            "WHERE table_schema = COALESCE(?, DATABASE()) " +
            "  AND " + (caseInsensitive ? "LOWER(table_name) = LOWER(?)" : "table_name = ?") + " " +
            "ORDER BY ordinal_position";

        String actualSchema = null;
        String actualTable = null;
        List<ColInfo> columns = new ArrayList<>();
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, schema);
            pstmt.setString(2, table);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    String rsSchema = rs.getString("table_schema");
                    String rsTable  = rs.getString("table_name");
                    if (actualTable == null) {
                        actualSchema = rsSchema;
                        actualTable  = rsTable;
                    } else if (!actualTable.equals(rsTable) || !Objects.equals(actualSchema, rsSchema)) {
                        // 大小写不敏感匹配到多张表时只取第一张，避免不同表的列混在一起
                        break;
                    }

                    ColInfo col = new ColInfo();
                    col.name         = rs.getString("column_name");
                    col.gaussName    = col.name.toLowerCase(Locale.ROOT);
                    col.mysqlType    = rs.getString("data_type").toLowerCase(Locale.ROOT);
                    String columnType = rs.getString("column_type");
                    col.columnType   = columnType;
                    col.unsigned     = columnType != null && columnType.toLowerCase(Locale.ROOT).contains("unsigned");
                    long len         = rs.getLong("character_maximum_length");
                    col.length       = rs.wasNull() ? 0 : len;
                    col.charset      = rs.getString("character_set_name");
                    col.precision    = rs.getInt("numeric_precision");
                    col.scale        = rs.getInt("numeric_scale");
                    col.primaryKey   = "PRI".equalsIgnoreCase(rs.getString("column_key"));
                    String extra     = rs.getString("extra");
                    col.autoIncrement = extra != null && extra.toLowerCase(Locale.ROOT).contains("auto_increment");
                    col.gaussdbType  = mapType(col);
                    columns.add(col);
                }
            }
        }
        if (actualTable == null) return null;
        return new SourceTable(actualSchema + "." + actualTable, columns);
    }

    /** 读取 GaussDB 表的列定义（用于追加模式下列对齐）。 */
    private List<ColInfo> readGaussTableColumns(Connection conn, String tableName) throws SQLException {
        List<ColInfo> columns = new ArrayList<>();
        String sql =
            "SELECT column_name, data_type, character_maximum_length, " +
            "       numeric_precision, numeric_scale, ordinal_position " +
            "FROM information_schema.columns " +
            "WHERE table_schema = current_schema() AND table_name = ? ORDER BY ordinal_position";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, tableName);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    ColInfo col = new ColInfo();
                    col.gaussName = rs.getString("column_name").toLowerCase(Locale.ROOT);
                    col.mysqlType = rs.getString("data_type");   // 复用字段存 GaussDB 类型
                    col.precision = rs.getInt("numeric_precision");
                    col.scale     = rs.getInt("numeric_scale");
                    columns.add(col);
                }
            }
        }
        return columns;
    }

    /**
     * 追加模式下，按 GaussDB 目标表的实际列顺序重新排列 MySQL 列。
     * GaussDB 有而 MySQL 没有的列补 NULL 占位；MySQL 独有的列跳过。
     */
    private List<ColInfo> alignColumnsForAppend(List<ColInfo> mysqlCols, List<ColInfo> gaussCols) {
        Map<String, ColInfo> srcMap = new LinkedHashMap<>();
        for (ColInfo c : mysqlCols) {
            srcMap.put(c.gaussName.toLowerCase(Locale.ROOT), c);
        }

        List<ColInfo> aligned = new ArrayList<>();
        Set<String> matched = new HashSet<>();

        for (ColInfo gc : gaussCols) {
            ColInfo oc = srcMap.get(gc.gaussName.toLowerCase(Locale.ROOT));
            if (oc != null) {
                aligned.add(oc);
                matched.add(oc.gaussName.toLowerCase(Locale.ROOT));
            } else {
                log("WARNING: GaussDB 列 " + gc.gaussName + " 在 MySQL 中不存在，将设 NULL");
                ColInfo dummy = new ColInfo();
                dummy.name       = gc.gaussName.toUpperCase(Locale.ROOT);
                dummy.gaussName  = gc.gaussName.toLowerCase(Locale.ROOT);
                dummy.mysqlType  = "DUMMY";
                dummy.gaussdbType = gc.mysqlType;
                aligned.add(dummy);
            }
        }

        for (ColInfo oc : mysqlCols) {
            if (!matched.contains(oc.gaussName.toLowerCase(Locale.ROOT))) {
                log("WARNING: MySQL 列 " + oc.name + " 在 GaussDB 目标表中不存在，将跳过该列数据");
            }
        }

        return aligned;
    }

    /** 读取目标 GaussDB 表的主键列名（小写）。 */
    private List<String> readGaussPrimaryKeyColumns(Connection conn, String tableName) throws SQLException {
        List<String> pk = new ArrayList<>();
        String sql =
            "SELECT kcu.column_name " +
            "FROM information_schema.table_constraints tc " +
            "JOIN information_schema.key_column_usage kcu " +
            "  ON tc.constraint_name = kcu.constraint_name AND tc.table_schema = kcu.table_schema " +
            "WHERE tc.constraint_type = 'PRIMARY KEY' " +
            "  AND tc.table_schema = current_schema() AND tc.table_name = ? " +
            "ORDER BY kcu.ordinal_position";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, tableName);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    pk.add(rs.getString(1).toLowerCase(Locale.ROOT));
                }
            }
        }
        return pk;
    }

    /** 主键列在（已对齐的）插入列列表中的下标。 */
    private List<Integer> primaryKeyIndexes(Connection conn, String tableName, List<ColInfo> columns)
            throws SQLException {
        List<String> pkNames = readGaussPrimaryKeyColumns(conn, tableName);
        List<Integer> indexes = new ArrayList<>();
        for (String pk : pkNames) {
            for (int i = 0; i < columns.size(); i++) {
                if (columns.get(i).gaussName.equalsIgnoreCase(pk)) {
                    indexes.add(i);
                    break;
                }
            }
        }
        return indexes;
    }

    /** 预加载目标表已有主键，客户端做 NOT EXISTS 判断（只查一次库，避免逐行 round trip）。 */
    private Set<String> loadTargetKeys(Connection conn, String tableName, List<ColInfo> columns,
                                       List<Integer> pkIndexes) throws SQLException {
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < pkIndexes.size(); i++) {
            if (i > 0) sql.append(", ");
            sql.append(quoteIdent(columns.get(pkIndexes.get(i)).gaussName));
        }
        sql.append(" FROM ").append(quoteIdent(tableName));

        Set<String> keys = new HashSet<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql.toString())) {
            while (rs.next()) {
                String[] values = new String[pkIndexes.size()];
                for (int i = 0; i < values.length; i++) {
                    values[i] = rs.getString(i + 1);
                }
                keys.add(joinKey(values));
            }
        }
        return keys;
    }

    private static String rowKey(Object[] row, List<Integer> pkIndexes) {
        String[] values = new String[pkIndexes.size()];
        for (int i = 0; i < values.length; i++) {
            Object v = row[pkIndexes.get(i)];
            values[i] = v instanceof byte[] ? new String((byte[]) v) : (v == null ? null : String.valueOf(v));
        }
        return joinKey(values);
    }

    private static String joinKey(String[] values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) sb.append('\u0001');
            sb.append(values[i] == null ? "\u0000NULL" : values[i]);
        }
        return sb.toString();
    }

    private String modeLabel() {
        switch (mode) {
            case OVERWRITE_DATA: return "数据覆盖 (TRUNCATE)";
            case APPEND:         return "数据追加 (NOT EXISTS)";
            default:             return "表重建 (REBUILD)";
        }
    }

    // ═══════════════════════════════════════════════════════════
    //  类型映射与 SQL 构建
    // ═══════════════════════════════════════════════════════════

    // 包级可见：便于 MySQLTypeMappingTest 直接验证类型映射
    String mapType(ColInfo col) {
        String t = col.mysqlType;
        boolean u = col.unsigned;
        switch (t) {
            case "tinyint":
                return "smallint";
            case "smallint":
                return u ? "integer" : "smallint";
            case "mediumint":
                return "integer";
            case "int":
            case "integer":
                return u ? "bigint" : "integer";
            case "bigint":
                return u ? "numeric(20)" : "bigint";
            case "decimal":
            case "numeric": {
                int p = col.precision > 0 ? Math.min(col.precision, 1000) : 38;
                int s = Math.max(col.scale, 0);
                return "numeric(" + p + "," + s + ")";
            }
            case "float":
                return "real";
            case "double":
            case "double precision":
            case "real":
                return "double precision";
            case "bit":
                // MySQL BIT 通过 JDBC 取到的是原始字节，映射为 bytea 按字节写入
                return "bytea";
            case "date":
                return "date";
            case "datetime":
            case "timestamp":
                return "timestamp";
            case "time":
                return "time";
            case "year":
                return "integer";
            case "char":
                // 用 varchar 而不是 char：GaussDB 的 char(n) 按字节补空格，MySQL 的 char(n) 按字符，
                // 放大后会带回多余尾部空格；varchar 能原样保留取到的值。
                return "varchar(" + byteLength(col.length > 0 ? col.length : 1, col) + ")";
            case "varchar": {
                // MySQL 的 n 是字符数，GaussDB 的 varchar(n) 按字节计，必须乘以单字符最大字节数，
                // 否则中文列（如 varchar(4000) 注释）会因 4000 字节上限而插入失败。
                long chars = col.length > 0 ? col.length : 4000;
                if (chars > MAX_VARCHAR_BYTES / 4) return "text";
                return "varchar(" + byteLength(chars, col) + ")";
            }
            case "json":
                return "json";
            case "enum":
            case "set":
            case "tinytext":
            case "text":
            case "mediumtext":
            case "longtext":
                return "text";
            case "binary":
            case "varbinary":
            case "tinyblob":
            case "blob":
            case "mediumblob":
            case "longblob":
            case "geometry":
            case "point":
            case "linestring":
            case "polygon":
            case "multipoint":
            case "multilinestring":
            case "multipolygon":
            case "geometrycollection":
                return "bytea";
            default:
                return "text";
        }
    }

    /** MySQL 字符数 -> GaussDB 字节数（未知字符集按 utf8mb4 的 4 字节计）。 */
    private static long byteLength(long chars, ColInfo col) {
        long v = chars * maxBytesPerChar(col.charset);
        return Math.min(v, MAX_VARCHAR_BYTES);
    }

    private static int maxBytesPerChar(String charset) {
        if (charset == null) return 4;
        switch (charset.toLowerCase(Locale.ROOT)) {
            case "ascii":
            case "latin1":
            case "binary":
                return 1;
            case "gbk":
            case "gb2312":
            case "big5":
                return 2;
            case "utf8":
            case "utf8mb3":
                return 3;
            default:
                return 4;   // utf8mb4 / gb18030 等
        }
    }

    private static boolean isBinaryType(String t) {
        switch (t) {
            case "bit":
            case "binary":
            case "varbinary":
            case "tinyblob":
            case "blob":
            case "mediumblob":
            case "longblob":
            case "geometry":
            case "point":
            case "linestring":
            case "polygon":
            case "multipoint":
            case "multilinestring":
            case "multipolygon":
            case "geometrycollection":
                return true;
            default:
                return false;
        }
    }

    private static String quoteIdent(String ident) {
        return "\"" + ident.replace("\"", "\"\"") + "\"";
    }

    private String buildSelectSql(String tableSpec, List<ColInfo> columns) {
        // MySQL 端用反引号；支持 schema.table
        StringBuilder table = new StringBuilder();
        for (String part : tableSpec.split("\\.", -1)) {
            if (table.length() > 0) table.append('.');
            table.append('`').append(part.replace("`", "``")).append('`');
        }

        StringBuilder sb = new StringBuilder("SELECT ");
        for (int i = 0; i < columns.size(); i++) {
            ColInfo col = columns.get(i);
            if ("DUMMY".equals(col.mysqlType)) {
                // GaussDB 有但 MySQL 没有的列输出 NULL
                sb.append("NULL AS `").append(col.gaussName.replace("`", "``")).append("`");
            } else {
                sb.append('`').append(col.name.replace("`", "``")).append('`');
            }
            if (i < columns.size() - 1) sb.append(", ");
        }
        sb.append(" FROM ").append(table);
        return sb.toString();
    }

    // 包级可见：便于 MySQLTypeMappingTest 验证 DDL 拼装
    String buildCreateGaussDdl(String tableName, List<ColInfo> columns) {
        List<String> defs = new ArrayList<>();
        for (ColInfo col : columns) {
            defs.add("  " + quoteIdent(col.gaussName) + " " + col.gaussdbType);
        }

        // 沿用 MySQL 主键定义（列顺序按 information_schema 中的 ordinal_position）
        List<String> pks = new ArrayList<>();
        for (ColInfo col : columns) {
            if (col.primaryKey) pks.add(quoteIdent(col.gaussName));
        }
        if (!pks.isEmpty()) {
            defs.add("  PRIMARY KEY (" + String.join(", ", pks) + ")");
        }

        return "CREATE TABLE " + quoteIdent(tableName) + " (\n"
                + String.join(",\n", defs)
                + "\n)";
    }

    private String buildInsertSql(String tableName, List<ColInfo> columns) {
        StringBuilder sb = new StringBuilder("INSERT INTO ");
        sb.append(quoteIdent(tableName)).append(" (");
        for (int i = 0; i < columns.size(); i++) {
            sb.append(quoteIdent(columns.get(i).gaussName));
            if (i < columns.size() - 1) sb.append(", ");
        }
        sb.append(") VALUES (");
        for (int i = 0; i < columns.size(); i++) {
            sb.append("?");
            if (i < columns.size() - 1) sb.append(", ");
        }
        sb.append(")");
        return sb.toString();
    }

    // ═══════════════════════════════════════════════════════════
    //  数据写入
    // ═══════════════════════════════════════════════════════════

    private String now() {
        return LocalDateTime.now().format(TS);
    }

    private String elapsedSince(LocalDateTime start) {
        Duration d = Duration.between(start, LocalDateTime.now());
        long h = d.toHours();
        long m = d.toMinutes() % 60;
        long s = d.getSeconds() % 60;
        if (h > 0) return String.format("%dh %dm %ds", h, m, s);
        if (m > 0) return String.format("%dm %ds", m, s);
        return s + "s";
    }

    /** 把一行读成参数快照：整批失败时可逐行重试，不必回到源端重新取数。 */
    private Object[] readRow(ResultSet rs, List<ColInfo> columns) throws SQLException {
        Object[] row = new Object[columns.size()];
        for (int i = 0; i < columns.size(); i++) {
            ColInfo col = columns.get(i);
            if ("DUMMY".equals(col.mysqlType)) {
                row[i] = null;
            } else if (isBinaryType(col.mysqlType)) {
                row[i] = rs.getBytes(i + 1);
            } else {
                row[i] = rs.getString(i + 1);
            }
        }
        return row;
    }

    private void bindRow(PreparedStatement pstmt, Object[] row, List<ColInfo> columns) throws SQLException {
        for (int i = 0; i < columns.size(); i++) {
            ColInfo col = columns.get(i);
            Object value = row[i];
            if (col.mysqlType != null && isBinaryType(col.mysqlType)) {
                if (value == null) {
                    pstmt.setNull(i + 1, Types.BINARY);
                } else {
                    pstmt.setBytes(i + 1, (byte[]) value);
                }
            } else {
                // 数值/日期统一按字符串绑定：GaussDB 的 assignment cast 会按目标列类型解析，
                // 与 OracleToGaussDB 的处理方式保持一致。
                pstmt.setString(i + 1, (String) value);
            }
        }
    }

    /**
     * 提交一批数据。整批失败时回滚并逐行重试：能插入的继续插入，出错的行记录到日志，
     * 不因为个别脏数据让整张表（以及后续表）全部失败。
     *
     * @return 长度为 2 的数组：[成功行数, 失败行数]
     */
    private long[] flushBatch(Connection conn, PreparedStatement pstmt, List<Object[]> rows,
                              List<ColInfo> columns, String table, long firstRowNo,
                              long committedBefore, LocalDateTime tableStart) {
        try {
            for (Object[] row : rows) {
                bindRow(pstmt, row, columns);
                pstmt.addBatch();
            }
            pstmt.executeBatch();
            pstmt.clearBatch();
            conn.commit();
            log(String.format("  已提交 %d 行, 耗时 %s",
                    committedBefore + rows.size(), elapsedSince(tableStart)));
            return new long[]{rows.size(), 0};
        } catch (SQLException batchError) {
            try {
                pstmt.clearBatch();
                conn.rollback();
            } catch (SQLException ignored) {
            }
            log("WARNING: 批量提交失败，改为逐行插入以定位异常行: " + clip(firstLine(batchError.getMessage()), 600));

            long ok = 0;
            long bad = 0;
            long rowNo = firstRowNo;
            for (Object[] row : rows) {
                try {
                    bindRow(pstmt, row, columns);
                    pstmt.executeUpdate();
                    conn.commit();
                    ok++;
                } catch (SQLException rowError) {
                    bad++;
                    try {
                        conn.rollback();
                    } catch (SQLException ignored) {
                    }
                    logRowError(table, rowNo, row, columns, rowError);
                }
                rowNo++;
            }
            log(String.format("  本批逐行重试完成: 成功 %d 行, 失败 %d 行", ok, bad));
            return new long[]{ok, bad};
        }
    }

    /** 记录单行失败：行号、主键、出错列的长度与预览，便于导出日志后定位源数据。 */
    private void logRowError(String table, long rowNo, Object[] row, List<ColInfo> columns, SQLException e) {
        String fullMessage = e.getMessage();
        String message = firstLine(fullMessage);
        StringBuilder sb = new StringBuilder();
        sb.append("ERROR: 表 ").append(table).append(" 第 ").append(rowNo).append(" 行插入失败: ")
                .append(clip(message, 600));

        // GaussDB 把 "referenced column: xxx" 放在第二行，必须从完整消息里找
        String badColumn = referencedColumn(fullMessage);
        if (badColumn != null) {
            for (int i = 0; i < columns.size(); i++) {
                if (columns.get(i).gaussName.equalsIgnoreCase(badColumn)) {
                    Object v = row[i];
                    String text = v == null ? "null" : String.valueOf(v);
                    sb.append(" | 列 ").append(columns.get(i).gaussName)
                            .append(" 长度=").append(text.length())
                            .append(" 预览=").append(clip(preview(text), 120));
                    break;
                }
            }
        }

        List<String> pk = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            if (columns.get(i).primaryKey) {
                pk.add(columns.get(i).gaussName + "=" + preview(String.valueOf(row[i])));
            }
        }
        if (!pk.isEmpty()) sb.append(" | 主键: ").append(String.join(", ", pk));
        log(sb.toString());
    }

    private static String referencedColumn(String message) {
        if (message == null) return null;
        String key = "referenced column:";
        int i = message.indexOf(key);
        if (i < 0) return null;
        String rest = message.substring(i + key.length()).trim();
        int end = rest.indexOf('\n');
        if (end < 0) end = rest.indexOf('\r');
        if (end < 0) end = rest.length();
        String name = rest.substring(0, end).trim();
        return name.isEmpty() ? null : name;
    }

    private static String firstLine(String message) {
        if (message == null) return "";
        int end = message.indexOf('\n');
        if (end < 0) end = message.indexOf('\r');
        if (end < 0) end = message.length();
        return message.substring(0, end).trim();
    }

    /** 单行预览：压掉换行并截断，避免日志被超长值撑爆。 */
    private static String preview(String value) {
        if (value == null) return "null";
        String v = value.replaceAll("[\\r\\n]+", " ").trim();
        return clip(v, 80);
    }

    private static String clip(String value, int max) {
        if (value == null) return "";
        return value.length() <= max ? value : value.substring(0, max) + "...";
    }

    private static void log(String msg) {
        System.out.println("[" + LocalDateTime.now().format(TS) + "] " + msg);
    }

    // ═══════════════════════════════════════════════════════════
    //  列信息
    // ═══════════════════════════════════════════════════════════

    static class ColInfo {
        String name;          // MySQL 原始列名
        String gaussName;     // GaussDB 列名（小写）
        String mysqlType;     // MySQL 数据类型（小写）；"DUMMY" 表示占位列
        String columnType;    // 完整类型，如 int unsigned / decimal(10,2)
        String charset;       // MySQL 字符集（utf8mb4 / gbk / latin1 ...），决定字节换算倍数
        boolean unsigned;
        boolean primaryKey;
        boolean autoIncrement;
        long    length;
        int     precision;
        int     scale;
        String  gaussdbType;  // 映射后的 GaussDB 数据类型
    }
}
