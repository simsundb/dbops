package com.sunzh.sync;

import net.sourceforge.pinyin4j.PinyinHelper;
import net.sourceforge.pinyin4j.format.HanyuPinyinOutputFormat;
import net.sourceforge.pinyin4j.format.HanyuPinyinToneType;
import net.sourceforge.pinyin4j.format.exception.BadHanyuPinyinOutputFormatCombination;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Excel / CSV -> 数据库 通用导入引擎（Oracle / GaussDB 共用）。
 *
 * 特性：
 *  0. 支持 .xlsx（多 Sheet，每 Sheet 一张表）与 .csv/.txt/.tsv（整个文件一张表）；
 *     CSV 的编码（UTF-8 / GB18030）与分隔符（逗号/制表符/分号/竖线）自动识别，
 *     编码也可用 -Dcsv.encoding=GBK 强制指定
 *  1. 多 Sheet：每个 Sheet 单独创建一张表
 *  2. 表名 = 文件名解析_<Sheet名解析>；Sheet名无法解析时退化为 _<序号>（_1 表示第一个 Sheet）
 *  3. 行级异常处理：某一行插入失败时记录该行并继续，不影响其余行
 *  4. 有异常行时，生成 <文件名>_异常记录.xlsx（含 汇总 + 各 Sheet 的明细：失败行 / 截断行）
 *  5. 建表时所有列统一为 4000 长度的字符型，不采样探测、不猜类型和长度
 *  6. 值超过 4000 时截断到上限后照常入库（该行仍算成功），并记一条"超长截断"明细，
 *     提示回源修正。Oracle 按字节算（VARCHAR2 的语义），GaussDB 按字符算
 *
 * 用法: java -cp ".:lib/*" ExcelImportEngine <jdbc-url> <user> <password> <excel-file|csv-file>
 */
public class ExcelImportEngine {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final int BATCH_SIZE = 500;
    /** 所有列统一使用 4000 长度的字符型（Oracle VARCHAR2(4000) / GaussDB VARCHAR(4000)） */
    static final int COLUMN_LEN = 4000;

    // ===================== 数据库方言差异 =====================
    public interface Dialect {
        String name();
        String driverClass();
        /** 删除旧表的 SQL（不存在时不能报错） */
        String dropTableDdl(String tableName);
        /** 列类型，如 VARCHAR2(255) / VARCHAR(255) */
        String columnType(int maxLen);
        /** 表名规范化（去特殊字符/中文转拼音，Oracle 大写 / GaussDB 小写） */
        String toTableName(String base);
        /** 列名规范化 */
        String toColumnName(String name);
        /** 标识符最大长度 */
        int maxTableNameLen();
        /**
         * 列长度（{@link #COLUMN_LEN}）的计量单位是否为字节。
         * Oracle 的 VARCHAR2(4000) 默认按字节（AL32UTF8 下一个汉字 3 字节），
         * GaussDB 的 VARCHAR(4000) 按字符。截断超长值时必须按各自单位算。
         */
        boolean lengthInBytes();
    }

    public static final Dialect ORACLE = new Dialect() {
        @Override public String name() { return "Oracle"; }
        @Override public String driverClass() { return "oracle.jdbc.driver.OracleDriver"; }
        @Override public String dropTableDdl(String t) {
            return "BEGIN EXECUTE IMMEDIATE 'DROP TABLE \"" + t + "\"'; EXCEPTION WHEN OTHERS THEN NULL; END;";
        }
        @Override public String columnType(int len) { return "VARCHAR2(" + len + ")"; }
        @Override public String toTableName(String base) { return normalizeName(base, true, "T", maxTableNameLen()); }
        @Override public String toColumnName(String name) { return normalizeName(name, true, "C", 30); }
        @Override public int maxTableNameLen() { return 30; }
        @Override public boolean lengthInBytes() { return true; }
    };

    public static final Dialect GAUSSDB = new Dialect() {
        @Override public String name() { return "GaussDB"; }
        @Override public String driverClass() { return "com.huawei.gaussdb.jdbc.Driver"; }
        @Override public String dropTableDdl(String t) { return "DROP TABLE IF EXISTS \"" + t + "\""; }
        @Override public String columnType(int len) { return "VARCHAR(" + len + ")"; }
        @Override public String toTableName(String base) { return normalizeName(base, false, "T", maxTableNameLen()); }
        @Override public String toColumnName(String name) { return normalizeName(name, false, "C", 30); }
        @Override public int maxTableNameLen() { return 63; }
        @Override public boolean lengthInBytes() { return false; }
    };

    // ===================== 数据结构 =====================
    /** 一条错误行记录 */
    public static class ErrorRecord {
        final String sheetName;
        final int excelRow;        // Excel 行号（1 起，含表头）
        final List<String> values; // 该行各列原文
        final String message;      // 数据库错误信息

        ErrorRecord(String sheetName, int excelRow, List<String> values, String message) {
            this.sheetName = sheetName;
            this.excelRow = excelRow;
            this.values = values;
            this.message = message;
        }
    }

    /** 单个 Sheet 的导入结果 */
    public static class SheetResult {
        String sheetName;
        String tableName;
        List<String> rawHeaders = new ArrayList<>();
        List<String> colNames = new ArrayList<>();
        int success;
        int fail;
        /** 含超长值、已被截断到 4000 后成功入库的行数（这些行计入 success，不算 fail） */
        int truncated;
        boolean tableCreated;
        String createError;
        final List<ErrorRecord> errors = new ArrayList<>();
        /** 截断行的明细，与 errors 结构相同，仅 message 不同 */
        final List<ErrorRecord> truncations = new ArrayList<>();

        int dataRows() { return success + fail; }
    }

    // ===================== 数据源（xlsx Sheet / CSV 文件） =====================
    /**
     * 统一的"表"视图：xlsx 的一个 Sheet，或一个 CSV 文件（整个文件一张表）。
     * 行号语义与 POI 一致：rowAt(0) 是表头，异常记录里的行号 = 行下标 + 1。
     */
    interface SourceTable {
        /** 源名称：Sheet 名 / CSV 文件名（不含扩展名） */
        String name();
        /** 表名后缀；CSV 整个文件就是一张表，不拼后缀，返回 null */
        String tableSuffix(int idx);
        /** 列数（以表头为准） */
        int columnCount();
        /** 总行数（含表头） */
        int rowCount();
        /** 第 i 行（0 起，0 为表头）；整行为空时返回 null */
        String[] rowAt(int i);

        /** 第 i 行在源文件里的行号（1 起，表头为 1），异常记录用它定位回源文件 */
        default int sourceRowNumber(int i) { return i + 1; }
    }

    /** xlsx 的一个 Sheet */
    static final class SheetTable implements SourceTable {
        private final Sheet sheet;

        SheetTable(Sheet sheet) { this.sheet = sheet; }

        @Override public String name() { return sheet.getSheetName(); }

        @Override public String tableSuffix(int idx) { return sheetSuffix(sheet, idx); }

        @Override public int columnCount() {
            Row header = sheet.getRow(0);
            return header == null ? 0 : Math.max(header.getLastCellNum(), 0);
        }

        @Override public int rowCount() { return Math.max(sheet.getLastRowNum() + 1, 0); }

        @Override public String[] rowAt(int i) {
            Row row = sheet.getRow(i);
            return row == null ? null : readRowValues(row, columnCount());
        }
    }

    /**
     * CSV 文件（整个文件 = 一张表）。文件一次性读入内存：与 POI 把整个工作簿读进内存的
     * 做法一致，这个工具面向的是几十万行以内的清单类文件。
     */
    static final class CsvTable implements SourceTable {
        private final String name;
        private final Charset charset;
        private final char delimiter;
        private final List<String[]> rows;
        /** 首条有效记录（表头）在 rows 里的下标：跳过文件开头的空行，避免 remove(0) 的 O(n²) */
        private final int firstRecord;
        private final int cols;

        CsvTable(String name, Charset charset, char delimiter, List<String[]> rows) {
            this.name = name;
            this.charset = charset;
            this.delimiter = delimiter;
            this.rows = rows;
            int first = 0;
            while (first < rows.size() && isBlankRecord(rows.get(first))) first++;
            this.firstRecord = first;
            this.cols = first < rows.size() ? rows.get(first).length : 0;
        }

        String charsetName() { return charset.name(); }

        char delimiter() { return delimiter; }

        @Override public String name() { return name; }

        @Override public String tableSuffix(int idx) { return null; }

        @Override public int columnCount() { return cols; }

        @Override public int rowCount() { return rows.size() - firstRecord; }

        /** 开头若有空行，行号要把它们算进去，否则异常记录的行号会整体前移 */
        @Override public int sourceRowNumber(int i) { return firstRecord + i + 1; }

        @Override public String[] rowAt(int i) {
            int index = firstRecord + i;
            if (i < 0 || index >= rows.size()) return null;
            String[] raw = rows.get(index);
            if (raw.length == cols) return raw.clone(); // 调用方会就地截断，不能让它改到缓存
            String[] out = new String[cols];
            for (int c = 0; c < cols; c++) out[c] = c < raw.length ? raw[c] : "";
            return out;
        }

        /** 各行里出现过的最大列数；大于表头列数说明有多余字段被忽略 */
        int widestRow() {
            int max = cols;
            for (int i = firstRecord; i < rows.size(); i++) max = Math.max(max, rows.get(i).length);
            return max;
        }
    }

    /** 文件解析出的表名前缀：去扩展名后转拼音/ASCII；无法解析时退化为 T_EXCEL */
    static String sourcePrefix(File f) {
        String n = f.getName();
        String base = n.substring(0, Math.max(n.lastIndexOf('.'), 0));
        String prefix = parseToken(base);
        return prefix == null ? "T_EXCEL" : prefix;
    }

    /** 按扩展名判断是否按 CSV 解析 */
    static boolean isCsvFile(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return n.endsWith(".csv") || n.endsWith(".txt") || n.endsWith(".tsv");
    }

    /** 旧版 .xls 是 OLE 格式，POI 的 XSSF 读不了，提示另存而不是抛 OOXML 报错 */
    static boolean isLegacyXls(File f) {
        return f.getName().toLowerCase(Locale.ROOT).endsWith(".xls");
    }

    /** CSV 一次性读入内存的上限：超过就给出可操作的错误，而不是半路 OOM */
    private static final long CSV_MAX_BYTES = 1024L * 1024 * 1024;

    /** 读 CSV：识别编码与分隔符，解析成统一表视图 */
    static CsvTable readCsv(File f) throws IOException {
        long size = f.length();
        if (size > CSV_MAX_BYTES) {
            throw new IOException("CSV 文件过大（" + humanSize(size) + "，上限 "
                    + humanSize(CSV_MAX_BYTES) + "），请拆分后分批导入");
        }
        byte[] bytes = Files.readAllBytes(f.toPath());
        Charset cs = detectCharset(bytes);
        String text = new String(bytes, cs);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') text = text.substring(1);

        char delim = detectDelimiter(text);
        // 文件开头若有多余空行，由 CsvTable 用 firstRecord 下标跳过（不搬数组）
        List<String[]> rows = parseCsv(text, delim);

        String fileName = f.getName();
        int dot = fileName.lastIndexOf('.');
        String name = dot > 0 ? fileName.substring(0, dot) : fileName;
        CsvTable table = new CsvTable(name, cs, delim, rows);

        log("CSV:     " + humanSize(bytes.length) + "，" + table.rowCount() + " 行（含表头），"
                + table.columnCount() + " 列，编码 " + cs.name() + "，分隔符 " + describeDelimiter(delim));
        int widest = table.widestRow(); // 只扫一遍
        if (widest > table.columnCount()) {
            log("WARN: CSV 中有行的列数多于表头（表头 " + table.columnCount() + " 列，最多 "
                    + widest + " 列），超出部分被忽略，请检查文件里是否有多余的分隔符");
        }
        if (table.rowCount() <= 0) {
            log("WARN: CSV 内容为空（或只有空行）");
        }
        return table;
    }

    /**
     * 编码识别：BOM → -Dcsv.encoding 强制 → 合法 UTF-8 → GB18030（兼容 GBK/GB2312）。
     * Windows 中文环境导出的 CSV 大多是 GBK，把它当 UTF-8 读会整片乱码。
     */
    static Charset detectCharset(byte[] b) {
        String forced = System.getProperty("csv.encoding");
        if (forced != null && !forced.trim().isEmpty()) return Charset.forName(forced.trim());
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF) {
            return StandardCharsets.UTF_8;
        }
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xFE) return StandardCharsets.UTF_16LE;
        if (b.length >= 2 && (b[0] & 0xFF) == 0xFE && (b[1] & 0xFF) == 0xFF) return StandardCharsets.UTF_16BE;
        return isValidUtf8(b) ? StandardCharsets.UTF_8 : Charset.forName("GB18030");
    }

    private static boolean isValidUtf8(byte[] b) {
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(b));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    /** 分隔符识别：取表头行里引号外的 , / 制表符 / ; / | 中出现次数最多的 */
    static char detectDelimiter(String text) {
        int lineEnd = text.length();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                quoted = !quoted;
            } else if (!quoted && (c == '\n' || c == '\r')) {
                lineEnd = i;
                break;
            }
        }
        String line = text.substring(0, lineEnd);
        char[] candidates = {',', '\t', ';', '|'};
        char best = ',';
        int bestCount = 0;
        for (char cand : candidates) {
            int count = 0;
            boolean q = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '"') q = !q;
                else if (!q && c == cand) count++;
            }
            if (count > bestCount) {
                bestCount = count;
                best = cand;
            }
        }
        return best;
    }

    /**
     * RFC4180 风格解析：支持引号包裹、字段内的分隔符/换行、"" 转义。
     * 只有字段第一个字符是引号时才进入引号模式，避免把没转义的引号当成包裹符吞掉后面的内容。
     */
    static List<String[]> parseCsv(String text, char delim) {
        List<String[]> rows = new ArrayList<>();
        List<String> record = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (inQuotes) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else if (c == '\r') {
                    // 引号内的换行统一成 \n，避免把 \r 一起存进库
                    if (i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                    field.append('\n');
                } else {
                    field.append(c);
                }
                continue;
            }
            if (c == '"' && field.length() == 0) {
                inQuotes = true;
            } else if (c == delim) {
                record.add(field.toString());
                field.setLength(0);
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                record.add(field.toString());
                field.setLength(0);
                rows.add(record.toArray(new String[0]));
                record = new ArrayList<>();
            } else {
                field.append(c);
            }
        }
        // 文件末尾没有换行时，最后一行还没落盘
        if (field.length() > 0 || !record.isEmpty()) {
            record.add(field.toString());
            rows.add(record.toArray(new String[0]));
        }
        return rows;
    }

    private static boolean isBlankRecord(String[] row) {
        if (row == null) return true;
        for (String v : row) {
            if (!isBlank(v)) return false;
        }
        return true;
    }

    /**
     * 空白判断：与 {@code String.trim().isEmpty()} 等价（只把 {@code <= ' '} 当作空白），
     * 但不为每种单元格生成临时字符串。逐行调用，避免百万行时的大量短命对象。
     */
    private static boolean isBlank(String v) {
        if (v == null) return true;
        for (int i = 0; i < v.length(); i++) {
            if (v.charAt(i) > ' ') return false;
        }
        return true;
    }

    /** 日志用的文件大小（B / KB / MB） */
    private static String humanSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format("%.1f KB", bytes / 1024.0);
        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static String describeDelimiter(char d) {
        if (d == '\t') return "制表符(\\t)";
        if (d == ',') return "逗号(,)";
        if (d == ';') return "分号(;)";
        if (d == '|') return "竖线(|)";
        return String.valueOf(d);
    }

    // ===================== 入口 =====================
    /**
     * 执行导入。支持 .xlsx（每个 Sheet 一张表）与 .csv/.txt/.tsv（整个文件一张表）。
     * @return 进程退出码：0 成功（含部分行异常，已写入异常记录文件），1 致命错误
     */
    public static int run(Dialect d, String dbUrl, String dbUser, String dbPassword, String excelFilePath) {
        log("========================================");
        log("  Excel/CSV -> " + d.name() + " 导入工具");
        log("========================================");
        log("数据库: " + dbUrl);
        log("用户:   " + dbUser);
        log("文件:   " + excelFilePath);

        File srcFile = new File(excelFilePath);
        if (!srcFile.exists()) {
            log("ERROR: 文件不存在 - " + excelFilePath);
            return 1;
        }
        if (isLegacyXls(srcFile)) {
            log("ERROR: 不支持旧版 .xls，请在 Excel 中另存为 .xlsx 或 .csv 后再导入");
            return 1;
        }

        String rawName = srcFile.getName();
        String baseName = rawName.substring(0, Math.max(rawName.lastIndexOf('.'), 0));
        String baseAscii = sourcePrefix(srcFile);

        log("源文件:   " + rawName);
        log("表名前缀: " + baseAscii);

        try {
            Class.forName(d.driverClass());
        } catch (ClassNotFoundException e) {
            log("ERROR: 驱动加载失败 - " + d.driverClass() + " (" + e.getMessage() + ")");
            return 1;
        }

        try (Connection conn = DriverManager.getConnection(dbUrl, dbUser, dbPassword)) {
            List<SheetResult> results = new ArrayList<>();
            Set<String> usedSuffixes = new HashSet<>();

            if (isCsvFile(srcFile)) {
                log("源格式:   CSV（整个文件导入为一张表）\n");
                results.add(importTable(d, conn, readCsv(srcFile), 0, baseAscii, usedSuffixes));
            } else {
                try (FileInputStream fis = new FileInputStream(srcFile);
                     Workbook workbook = new XSSFWorkbook(fis)) {

                    int sheetCount = workbook.getNumberOfSheets();
                    if (sheetCount == 0) {
                        log("ERROR: 工作簿中没有工作表");
                        return 1;
                    }
                    log("共 " + sheetCount + " 个 Sheet\n");

                    for (int i = 0; i < sheetCount; i++) {
                        results.add(importTable(d, conn, new SheetTable(workbook.getSheetAt(i)),
                                i, baseAscii, usedSuffixes));
                    }
                }
            }

            File errFile = null;
            if (hasAnyError(results)) {
                errFile = writeErrorWorkbook(srcFile, baseName, results);
            }
            printSummary(excelFilePath, results, errFile);
            return 0;
        } catch (Exception e) {
            log("ERROR: " + e.getMessage());
            e.printStackTrace(System.out);
            return 1;
        }
    }

    // ===================== 批量入口 =====================
    /**
     * 批量导入多个文件：逐个文件独立处理（各自建表、各自生成异常记录），
     * 某个文件出错不影响其余文件继续导入。
     * @return 进程退出码：全部文件成功为 0，任一文件致命失败为 1
     */
    public static int runMany(Dialect d, String dbUrl, String dbUser, String dbPassword, String... excelFilePaths) {
        if (excelFilePaths.length == 0) {
            log("ERROR: 没有要导入的文件");
            return 1;
        }
        if (excelFilePaths.length == 1) {
            return run(d, dbUrl, dbUser, dbPassword, excelFilePaths[0]);
        }

        log("########################################");
        log("  批量导入 " + excelFilePaths.length + " 个文件（逐个独立处理）");
        log("########################################");

        // 表名前缀撞车时，后一个文件的表会覆盖前一个文件的表，先提醒
        Map<String, String> prefixOwner = new LinkedHashMap<>();
        for (String path : excelFilePaths) {
            String prefix = sourcePrefix(new File(path));
            String owner = prefixOwner.get(prefix);
            if (owner == null) {
                prefixOwner.put(prefix, path);
            } else {
                log("WARN: 表名前缀 " + prefix + " 重复（" + owner + " / " + path
                        + "），后导入的表会覆盖先导入的表");
            }
        }

        List<String> failed = new ArrayList<>();
        for (int i = 0; i < excelFilePaths.length; i++) {
            log("");
            log("################ 文件 " + (i + 1) + "/" + excelFilePaths.length + " ################");
            if (run(d, dbUrl, dbUser, dbPassword, excelFilePaths[i]) != 0) {
                failed.add(excelFilePaths[i]);
            }
        }

        log("");
        log("========================================");
        log("  批量导入完成: 共 " + excelFilePaths.length + " 个文件, 成功 "
                + (excelFilePaths.length - failed.size()) + ", 失败 " + failed.size());
        for (String path : failed) {
            log("  失败文件: " + path);
        }
        log("========================================");
        return failed.isEmpty() ? 0 : 1;
    }

    // ===================== 单张表 =====================
    private static SheetResult importTable(Dialect d, Connection conn, SourceTable table, int idx,
                                           String baseAscii, Set<String> usedSuffixes) throws SQLException {
        SheetResult r = new SheetResult();
        r.sheetName = table.name();
        log("=========== 表[" + (idx + 1) + "] " + r.sheetName + " ===========");

        if (table.rowCount() <= 0 || table.rowAt(0) == null) {
            log("WARN: 该表第 1 行为空，无表头，跳过建表");
            r.createError = "无表头";
            return r;
        }

        // 列映射
        r.rawHeaders = readHeaders(table);
        r.colNames = normalizeHeaders(d, r.rawHeaders);
        log("--- 列映射 ---");
        for (int i = 0; i < r.rawHeaders.size(); i++) {
            log(String.format("  %-40s -> %s", r.rawHeaders.get(i), r.colNames.get(i)));
        }
        log("共 " + r.colNames.size() + " 列");

        // 列类型：全部按 4000 字符型建表，不采样、不猜类型和长度；超长值截断入库
        log("--- 列类型 (统一 " + d.columnType(COLUMN_LEN) + "，超长值截断到 " + COLUMN_LEN + " 后入库) ---");
        int[] maxLen = fixedColumnLengths(r.colNames.size());
        for (int i = 0; i < r.colNames.size(); i++) {
            log(String.format("  %-30s %s", r.colNames.get(i), d.columnType(maxLen[i])));
        }

        // 表名：<前缀>_<Sheet名解析>，无法解析则 <前缀>_<序号>；CSV 整文件一张表，不拼后缀
        r.tableName = buildTableName(d, baseAscii, table.tableSuffix(idx), usedSuffixes);
        log("目标表: " + r.tableName);

        // 建表
        String createDdl = buildCreateDdl(d, r.tableName, r.colNames, maxLen);
        log("--- 建表 DDL ---");
        log(createDdl);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(d.dropTableDdl(r.tableName));
            stmt.execute(createDdl);
            r.tableCreated = true;
            log(">>> 表 " + r.tableName + " 创建成功 <<<");
        } catch (SQLException e) {
            r.createError = e.getMessage();
            log("ERROR: 表 " + r.tableName + " 创建失败 - " + e.getMessage() + "（该 Sheet 数据未导入）");
            return r;
        }

        // 导入数据
        importData(d, conn, table, r);
        return r;
    }

    private static void importData(Dialect d, Connection conn, SourceTable table, SheetResult r) throws SQLException {
        int totalRows = table.rowCount() - 1; // 不含表头
        String insertSql = buildInsertSql(r.tableName, r.colNames);
        log("");
        log("--- 开始导入数据 (共 " + totalRows + " 行) ---");

        int skipped = 0;
        List<Integer> batchRows = new ArrayList<>(); // 当前批次对应的 Excel 行号
        List<String[]> batchVals = new ArrayList<>(); // 当前批次对应的行值

        try (PreparedStatement pstmt = conn.prepareStatement(insertSql)) {
            for (int rr = 1; rr < table.rowCount(); rr++) {
                String[] raw = table.rowAt(rr);
                if (raw == null || isEmptyRow(raw)) { skipped++; continue; }

                int rowNo = table.sourceRowNumber(rr); // 源文件行号（CSV 开头空行已计入）
                // 超长值截到列上限，保证该行能入库（截断明细单独记录，该行仍算成功）
                String[] vals = raw.clone();
                List<String> cut = fitColumnsToLimit(d, r.colNames, vals);
                if (!cut.isEmpty()) {
                    recordTruncation(r, rowNo, raw, cut);
                }
                try {
                    setParams(pstmt, vals);
                    pstmt.addBatch();
                    batchRows.add(rowNo);
                    batchVals.add(vals);
                } catch (SQLException e) {
                    // 极少数：设置参数即失败，视为该行异常
                    recordError(r, rowNo, vals, e.getMessage());
                }

                if (batchRows.size() >= BATCH_SIZE) {
                    flushBatch(conn, pstmt, r, batchRows, batchVals, rr, totalRows, skipped);
                }
            }
            flushBatch(conn, pstmt, r, batchRows, batchVals, table.rowCount() - 1, totalRows, skipped);
        }

        log("");
        log(String.format("  Sheet[%s] 完成: 成功 %d 行（其中 %d 行有值被截断）, 失败 %d 行, 空行跳过 %d 行, 目标表 %s",
                r.sheetName, r.success, r.truncated, r.fail, skipped, r.tableName));
    }

    /**
     * 批量提交。整批失败时逐行重试，精确隔离出错的那一行。
     * 关键：批处理放在手动事务里——批次失败整体 rollback，避免 Oracle 等驱动
     * 把已执行的部分行先提交后，逐行重插造成重复数据。
     */
    private static void flushBatch(Connection conn, PreparedStatement pstmt, SheetResult r,
                                   List<Integer> batchRows, List<String[]> batchVals,
                                   int curRow, int totalRows, int skipped) throws SQLException {
        if (batchRows.isEmpty()) return;
        boolean oldAuto = conn.getAutoCommit();
        try {
            conn.setAutoCommit(false);
            try {
                pstmt.executeBatch();
                conn.commit();
                r.success += batchRows.size();
            } catch (BatchUpdateException e) {
                conn.rollback(); // 整批回滚：丢弃可能已部分提交的行
                pstmt.clearBatch();
                // 逐行重插：每条好行独立提交，失败行单独回滚，互不影响
                for (int i = 0; i < batchRows.size(); i++) {
                    String[] vals = batchVals.get(i);
                    try {
                        setParams(pstmt, vals);
                        pstmt.executeUpdate();
                        conn.commit(); // 单独提交成功行
                        r.success++;
                    } catch (SQLException se) {
                        conn.rollback(); // 仅回滚当前失败行
                        recordError(r, batchRows.get(i), vals, se.getMessage());
                    }
                }
            }
        } finally {
            conn.setAutoCommit(oldAuto);
            batchRows.clear();
            batchVals.clear();
        }

        if (totalRows > 0) {
            double pct = 100.0 * Math.min(curRow, totalRows) / totalRows;
            log(String.format("  [%s] 已处理 %d/%d 行 (%.1f%%), 成功 %d, 失败 %d, 空行 %d, 截断 %d",
                    now(), curRow, totalRows, pct, r.success, r.fail, skipped, r.truncated));
        }
    }

    private static void recordError(SheetResult r, int excelRow, String[] vals, String message) {
        r.fail++;
        r.errors.add(new ErrorRecord(r.sheetName, excelRow, Arrays.asList(vals.clone()), message));
        log("  [第 " + excelRow + " 行] 导入失败: " + message);
    }

    /**
     * 记录一条截断告警。该行已按截断后的值成功入库，所以不计入 fail——
     * 但要让用户知道哪些单元格被削掉了，回源修正后重导。
     * 存的是截断前的原值，便于定位问题单元格。
     */
    private static void recordTruncation(SheetResult r, int excelRow, String[] rawVals, List<String> cut) {
        r.truncated++;
        r.truncations.add(new ErrorRecord(r.sheetName, excelRow, Arrays.asList(rawVals.clone()),
                "值超长已截断到 " + COLUMN_LEN + ": " + String.join(", ", cut)));
        log("  [第 " + excelRow + " 行] 值超长已截断到 " + COLUMN_LEN + ": " + String.join(", ", cut));
    }

    // ===================== 列长上限 =====================
    /**
     * 把各列值就地截断到 {@link #COLUMN_LEN}。
     * @param colNames 列名，仅用于生成可读的描述；可为 null
     * @return 被截断的列描述，如 {@code ["备注(5200->4000)"]}；全部未超长时返回空表
     */
    static List<String> fitColumnsToLimit(Dialect d, List<String> colNames, String[] vals) {
        List<String> cut = new ArrayList<>();
        for (int i = 0; i < vals.length; i++) {
            String v = vals[i];
            if (v == null || v.isEmpty()) continue;
            int before = valueLength(d, v);
            if (before <= COLUMN_LEN) continue;
            vals[i] = truncate(d, v);
            String label = (colNames != null && i < colNames.size()) ? colNames.get(i) : "第" + (i + 1) + "列";
            cut.add(label + "(" + before + "->" + valueLength(d, vals[i]) + ")");
        }
        return cut;
    }

    /** 值在该方言下的长度：Oracle 数字节，GaussDB 数字符 */
    static int valueLength(Dialect d, String v) {
        return d.lengthInBytes() ? utf8Length(v) : v.length();
    }

    /** 截断到 {@link #COLUMN_LEN} 以内，不会切断多字节字符或代理对 */
    static String truncate(Dialect d, String v) {
        if (!d.lengthInBytes()) return v.substring(0, COLUMN_LEN);
        int bytes = 0;
        int end = 0;
        while (end < v.length()) {
            int cp = v.codePointAt(end);
            int n = utf8Len(cp);
            if (bytes + n > COLUMN_LEN) break;
            bytes += n;
            end += Character.charCount(cp);
        }
        return v.substring(0, end);
    }

    private static int utf8Length(String s) {
        int bytes = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            bytes += utf8Len(cp);
            i += Character.charCount(cp);
        }
        return bytes;
    }

    private static int utf8Len(int codePoint) {
        if (codePoint < 0x80) return 1;
        if (codePoint < 0x800) return 2;
        if (codePoint < 0x10000) return 3;
        return 4;
    }

    // ===================== 异常记录 Excel =====================
    private static boolean hasAnyError(List<SheetResult> results) {
        for (SheetResult r : results) {
            if (r.fail > 0 || r.truncated > 0) return true;
        }
        return false;
    }

    /** Excel 单元格文本上限，超出会被 POI 拒绝写入 */
    private static final int EXCEL_CELL_MAX = 32767;

    private static String clip(String s) {
        if (s == null) return "";
        return s.length() <= EXCEL_CELL_MAX ? s : s.substring(0, EXCEL_CELL_MAX);
    }

    static File writeErrorWorkbook(File src, String baseName, List<SheetResult> results) throws IOException {
        File dir = src.getParentFile();
        if (dir == null) dir = new File(".");
        File out = new File(dir, baseName + "_异常记录.xlsx");

        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            // ---- 汇总 Sheet ----
            Sheet sum = wb.createSheet("汇总");
            String[] sumCols = {"源Sheet", "目标表", "数据行数", "成功", "失败", "截断", "状态"};
            Row sh = sum.createRow(0);
            for (int c = 0; c < sumCols.length; c++) sh.createCell(c).setCellValue(sumCols[c]);
            int sr = 1;
            for (SheetResult r : results) {
                Row row = sum.createRow(sr++);
                row.createCell(0).setCellValue(r.sheetName);
                row.createCell(1).setCellValue(r.tableName == null ? "-" : r.tableName);
                row.createCell(2).setCellValue(r.dataRows());
                row.createCell(3).setCellValue(r.success);
                row.createCell(4).setCellValue(r.fail);
                row.createCell(5).setCellValue(r.truncated);
                row.createCell(6).setCellValue(statusText(r));
            }

            // ---- 每个有异常的源 Sheet 一个明细 Sheet（失败行 + 截断行）----
            Set<String> usedNames = new HashSet<>();
            usedNames.add("汇总");
            for (SheetResult r : results) {
                if (r.errors.isEmpty() && r.truncations.isEmpty()) continue;
                String name = safeSheetName(r.sheetName, usedNames);
                Sheet es = wb.createSheet(name);
                Row h = es.createRow(0);
                h.createCell(0).setCellValue("Excel行号");
                h.createCell(1).setCellValue("类型");
                for (int c = 0; c < r.rawHeaders.size(); c++) {
                    h.createCell(c + 2).setCellValue(r.rawHeaders.get(c));
                }
                h.createCell(r.rawHeaders.size() + 2).setCellValue("说明");

                int er = 1;
                // 失败行在前，截断行在后；截断行存的是截断前的原值
                for (ErrorRecord rec : r.errors) {
                    er = writeDetailRow(es, er, rec, "导入失败", r.rawHeaders.size());
                }
                for (ErrorRecord rec : r.truncations) {
                    er = writeDetailRow(es, er, rec, "超长截断", r.rawHeaders.size());
                }
            }

            try (FileOutputStream fos = new FileOutputStream(out)) {
                wb.write(fos);
            }
        }
        return out;
    }

    private static int writeDetailRow(Sheet es, int rowIdx, ErrorRecord rec, String type, int headerCount) {
        Row row = es.createRow(rowIdx);
        row.createCell(0).setCellValue(rec.excelRow);
        row.createCell(1).setCellValue(type);
        for (int c = 0; c < rec.values.size(); c++) {
            row.createCell(c + 2).setCellValue(clip(rec.values.get(c)));
        }
        row.createCell(headerCount + 2).setCellValue(clip(rec.message));
        return rowIdx + 1;
    }

    private static String statusText(SheetResult r) {
        if (!r.tableCreated) return "建表失败";
        if (r.fail == 0 && r.truncated == 0) return "正常";
        StringBuilder sb = new StringBuilder("有异常(");
        if (r.fail > 0) sb.append(r.fail).append("行失败");
        if (r.fail > 0 && r.truncated > 0) sb.append(", ");
        if (r.truncated > 0) sb.append(r.truncated).append("行截断");
        return sb.append(")").toString();
    }

    private static String safeSheetName(String name, Set<String> used) {
        String s = (name == null ? "" : name).replaceAll("[\\[\\]:*?/\\\\]", "_").trim();
        if (s.isEmpty()) s = "异常";
        if (s.length() > 31) s = s.substring(0, 31);
        String base = s;
        int k = 2;
        while (!used.add(s)) {
            s = base + "_" + (k++);
        }
        return s;
    }

    // ===================== 汇总输出 =====================
    private static void printSummary(String excelFilePath, List<SheetResult> results, File errFile) {
        log("");
        log("========================================");
        log("  导入完成");
        log("========================================");
        log("  文件:        " + excelFilePath);
        for (SheetResult r : results) {
            if (r.tableName == null) {
                log("  [" + r.sheetName + "] 未建表: " + r.createError);
            } else {
                log(String.format("  [%s] -> %s : 成功 %d 行, 失败 %d 行, 截断 %d 行%s",
                        r.sheetName, r.tableName, r.success, r.fail, r.truncated,
                        r.createError != null ? "（建表失败）" : ""));
            }
        }
        if (errFile != null) {
            log("  异常记录:    " + errFile.getAbsolutePath() + "（请检查并修正后重导）");
        } else {
            log("  异常记录:    无，全部数据导入正常");
        }
        log("========================================");
    }

    // ===================== 表名 / 列名 =====================
    /** Sheet 序号后缀：优先用解析出的 Sheet 名，解析失败用序号 */
    static String sheetSuffix(Sheet sheet, int idx) {
        String token = parseToken(sheet.getSheetName());
        return token != null ? token : String.valueOf(idx + 1);
    }

    /** 表名 = <前缀>_<后缀>，保证唯一且不超长；后缀为空表示一张表来源（CSV），直接用 <前缀> */
    static String buildTableName(Dialect d, String baseAscii, String suffix, Set<String> usedSuffixes) {
        String wanted = (suffix == null || suffix.isEmpty()) ? "" : suffix;
        String candidate = wanted;
        int k = 2;
        while (!usedSuffixes.add(candidate.toLowerCase(Locale.ROOT))) {
            candidate = wanted.isEmpty() ? String.valueOf(k++) : wanted + "_" + (k++);
        }
        int sep = candidate.isEmpty() ? 0 : 1; // 后缀前那个 "_"
        int baseMax = d.maxTableNameLen() - candidate.length() - sep;
        if (baseMax < 1) baseMax = 1;
        String basePart = baseAscii.length() <= baseMax ? baseAscii : baseAscii.substring(0, baseMax);
        return d.toTableName(candidate.isEmpty() ? basePart : basePart + "_" + candidate);
    }

    /** 抽取为可用标识符的 ASCII token；无法解析返回 null */
    static String parseToken(String raw) {
        if (raw == null) return null;
        StringBuilder sb = new StringBuilder();
        HanyuPinyinOutputFormat format = new HanyuPinyinOutputFormat();
        format.setToneType(HanyuPinyinToneType.WITHOUT_TONE);
        for (char ch : raw.toCharArray()) {
            if (isChinese(ch)) {
                try {
                    String[] arr = PinyinHelper.toHanyuPinyinStringArray(ch, format);
                    if (arr != null && arr.length > 0) sb.append(arr[0]);
                } catch (BadHanyuPinyinOutputFormatCombination ignored) {
                }
            } else if (Character.isLetterOrDigit(ch) || ch == '_') {
                sb.append(ch);
            }
            // else: 特殊符号（括号/@/-/emoji 等）视为噪音直接删除，不替换为下划线
        }
        String s = sb.toString().replaceAll("_+", "_").replaceAll("^_|_$", "");
        return s.isEmpty() ? null : s;
    }

    private static String normalizeName(String raw, boolean upper, String prefix, int maxLen) {
        String token = parseToken(raw);
        if (token == null) token = "X";
        String name = token;
        if (!Character.isLetter(name.charAt(0))) name = prefix + name;
        if (name.length() > maxLen) name = name.substring(0, maxLen);
        return upper ? name.toUpperCase(Locale.ROOT) : name.toLowerCase(Locale.ROOT);
    }

    private static boolean isChinese(char ch) {
        return Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN;
    }

    /** 列名规范化 + 去重 */
    private static List<String> normalizeHeaders(Dialect d, List<String> raw) {
        Set<String> used = new HashSet<>();
        List<String> result = new ArrayList<>();
        for (String name : raw) {
            String normalized = d.toColumnName(name);
            String unique = normalized;
            int suffix = 1;
            while (used.contains(unique.toUpperCase(Locale.ROOT))) {
                unique = normalized + "_" + (suffix++);
            }
            used.add(unique.toUpperCase(Locale.ROOT));
            result.add(unique);
        }
        return result;
    }

    // ===================== 行读取 =====================
    private static List<String> readHeaders(SourceTable table) {
        List<String> headers = new ArrayList<>();
        String[] header = table.rowAt(0);
        for (int c = 0; c < table.columnCount(); c++) {
            String val = (header == null || c >= header.length || header[c] == null) ? "" : header[c].trim();
            if (val.isEmpty()) val = "COL" + (c + 1);
            headers.add(val);
        }
        return headers;
    }

    private static String[] readRowValues(Row row, int colCount) {
        String[] vals = new String[colCount];
        for (int c = 0; c < colCount; c++) {
            vals[c] = cellToString(row.getCell(c));
        }
        return vals;
    }

    private static boolean isEmptyRow(String[] vals) {
        return isBlankRecord(vals);
    }

    /** 所有列统一建为 4000 长度的字符型，不做采样探测 */
    static int[] fixedColumnLengths(int colCount) {
        int[] maxLen = new int[colCount];
        Arrays.fill(maxLen, COLUMN_LEN);
        return maxLen;
    }

    // ===================== SQL 构建 =====================
    private static String buildCreateDdl(Dialect d, String tableName, List<String> colNames, int[] maxLen) {
        StringBuilder sb = new StringBuilder("CREATE TABLE \"").append(tableName).append("\" (\n");
        for (int i = 0; i < colNames.size(); i++) {
            sb.append("  \"").append(colNames.get(i)).append("\" ").append(d.columnType(maxLen[i]));
            if (i < colNames.size() - 1) sb.append(",");
            sb.append("\n");
        }
        sb.append(")");
        return sb.toString();
    }

    private static String buildInsertSql(String tableName, List<String> colNames) {
        StringBuilder sb = new StringBuilder("INSERT INTO \"").append(tableName).append("\" (");
        for (int i = 0; i < colNames.size(); i++) {
            sb.append("\"").append(colNames.get(i)).append("\"");
            if (i < colNames.size() - 1) sb.append(", ");
        }
        sb.append(") VALUES (");
        for (int i = 0; i < colNames.size(); i++) {
            sb.append("?");
            if (i < colNames.size() - 1) sb.append(", ");
        }
        sb.append(")");
        return sb.toString();
    }

    private static void setParams(PreparedStatement pstmt, String[] vals) throws SQLException {
        for (int i = 0; i < vals.length; i++) {
            pstmt.setString(i + 1, vals[i]);
        }
    }

    static String cellToString(Cell cell) {
        if (cell == null) return "";
        switch (cell.getCellType()) {
            case STRING:  return cell.getStringCellValue();
            case NUMERIC:
                if (DateUtil.isCellDateFormatted(cell)) {
                    return cell.getLocalDateTimeCellValue().toString().replace('T', ' ');
                }
                double d = cell.getNumericCellValue();
                if (d == Math.floor(d) && !Double.isInfinite(d)) {
                    return String.valueOf((long) d);
                }
                return String.valueOf(d);
            case BOOLEAN: return String.valueOf(cell.getBooleanCellValue());
            case FORMULA:
                // 公式单元格按缓存结果类型取值，避免对 ERROR 单元格调 getNumericCellValue() 抛异常
                try {
                    switch (cell.getCachedFormulaResultType()) {
                        case STRING:  return cell.getStringCellValue();
                        case NUMERIC:
                            double fv = cell.getNumericCellValue();
                            if (fv == Math.floor(fv) && !Double.isInfinite(fv)) return String.valueOf((long) fv);
                            return String.valueOf(fv);
                        case BOOLEAN: return String.valueOf(cell.getBooleanCellValue());
                        case ERROR:   return FormulaError.forInt(cell.getErrorCellValue()).getString();
                        default:      return "";
                    }
                } catch (Exception e) { return ""; }
            default: return "";
        }
    }

    // ===================== 日志 =====================
    private static String now() {
        return LocalDateTime.now().format(TS);
    }

    private static void log(String msg) {
        System.out.println("[" + now() + "] " + msg);
    }
}
