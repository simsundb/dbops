package com.sunzh.sync;

import java.util.Arrays;

/**
 * Excel/CSV -> Oracle 导入工具（多Sheet版）。
 * 用法: java -cp ".:lib/*" ExcelToOracle <jdbc-url> <user> <password> <file> [file ...]
 *
 * JDBC URL 示例:
 *   jdbc:oracle:thin:@//host:1521/service_name
 *   jdbc:oracle:thin:@host:1521:SID
 *
 * 支持 .xlsx（每个 Sheet 单独建表）和 .csv/.txt/.tsv（整个文件一张表），
 * 可以一次传多个文件，每个文件独立处理；有异常行时生成 <文件名>_异常记录.xlsx。
 * 实际逻辑见 {@link ExcelImportEngine}。
 */
public class ExcelToOracle {

    public static void main(String[] args) {
        ConsoleEncoding.configureUtf8();
        if (args.length < 4) {
            System.out.println("用法: java -cp \".:lib/*\" ExcelToOracle <jdbc-url> <user> <password> <file> [file ...]");
            System.out.println("示例: java -cp \".:lib/*\" ExcelToOracle jdbc:oracle:thin:@//127.0.0.1:1521/ORCL scott tiger data.xlsx");
            System.out.println("      " + "多个文件: ... data1.xlsx data2.csv（逐个独立导入）");
            System.exit(1);
        }
        int code = ExcelImportEngine.runMany(ExcelImportEngine.ORACLE, args[0], args[1], args[2],
                Arrays.copyOfRange(args, 3, args.length));
        System.exit(code);
    }
}
