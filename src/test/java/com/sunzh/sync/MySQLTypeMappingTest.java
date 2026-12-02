package com.sunzh.sync;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * MySQL -> GaussDB 类型映射单元测试。
 */
public class MySQLTypeMappingTest {

    private final MySQLToGaussDB tool = new MySQLToGaussDB();

    private static MySQLToGaussDB.ColInfo col(String mysqlType, long length,
                                              int precision, int scale, boolean unsigned) {
        MySQLToGaussDB.ColInfo c = new MySQLToGaussDB.ColInfo();
        c.mysqlType = mysqlType;
        c.length = length;
        c.precision = precision;
        c.scale = scale;
        c.unsigned = unsigned;
        return c;
    }

    @Test
    public void testIntegerTypes() {
        assertEquals("smallint", tool.mapType(col("tinyint", 0, 0, 0, false)));
        assertEquals("smallint", tool.mapType(col("smallint", 0, 0, 0, false)));
        assertEquals("integer", tool.mapType(col("smallint", 0, 0, 0, true)));
        assertEquals("integer", tool.mapType(col("int", 0, 0, 0, false)));
        assertEquals("bigint", tool.mapType(col("int", 0, 0, 0, true)));
        assertEquals("bigint", tool.mapType(col("bigint", 0, 0, 0, false)));
        assertEquals("numeric(20)", tool.mapType(col("bigint", 0, 0, 0, true)));
    }

    @Test
    public void testNumericAndBoolean() {
        assertEquals("numeric(10,2)", tool.mapType(col("decimal", 0, 10, 2, false)));
        assertEquals("real", tool.mapType(col("float", 0, 12, 0, false)));
        assertEquals("double precision", tool.mapType(col("double", 0, 22, 0, false)));
    }

    private static MySQLToGaussDB.ColInfo col(String mysqlType, long length, String charset) {
        MySQLToGaussDB.ColInfo c = col(mysqlType, length, 0, 0, false);
        c.charset = charset;
        return c;
    }

    @Test
    public void testStringAndTime() {
        // MySQL 的 n 是字符数，GaussDB 的 varchar(n) 按字节计：默认按 utf8mb4 放大 4 倍
        assertEquals("varchar(800)", tool.mapType(col("varchar", 200, 0, 0, false)));
        assertEquals("varchar(16000)", tool.mapType(col("varchar", 0, 0, 0, false)));
        assertEquals("varchar(32)", tool.mapType(col("char", 8, 0, 0, false)));
        assertEquals("text", tool.mapType(col("text", 65535, 0, 0, false)));
        assertEquals("text", tool.mapType(col("longtext", 4294967295L, 0, 0, false)));
        assertEquals("date", tool.mapType(col("date", 0, 0, 0, false)));
        assertEquals("timestamp", tool.mapType(col("datetime", 0, 0, 0, false)));
        assertEquals("time", tool.mapType(col("time", 0, 0, 0, false)));
        assertEquals("integer", tool.mapType(col("year", 0, 0, 0, false)));
        assertEquals("json", tool.mapType(col("json", 0, 0, 0, false)));
    }

    @Test
    public void testVarcharWidenedByCharset() {
        assertEquals("varchar(16000)", tool.mapType(col("varchar", 4000, "utf8mb4")));
        assertEquals("varchar(12000)", tool.mapType(col("varchar", 4000, "utf8mb3")));
        assertEquals("varchar(8000)", tool.mapType(col("varchar", 4000, "gbk")));
        assertEquals("varchar(4000)", tool.mapType(col("varchar", 4000, "latin1")));
        // 超过 GaussDB varchar 上限（10MB）时退化为 text
        assertEquals("text", tool.mapType(col("varchar", 3000000, "utf8mb4")));
    }

    @Test
    public void testCreateDdlWithPrimaryKey() {
        MySQLToGaussDB.ColInfo id = col("int", 0, 10, 0, false);
        id.name = "id";
        id.gaussName = "id";
        id.primaryKey = true;
        id.gaussdbType = tool.mapType(id);

        MySQLToGaussDB.ColInfo name = col("varchar", 50, 0, 0, false);
        name.name = "name";
        name.gaussName = "name";
        name.gaussdbType = tool.mapType(name);

        String ddl = tool.buildCreateGaussDdl("demo", java.util.Arrays.asList(id, name));
        assertEquals("CREATE TABLE \"demo\" (\n"
                + "  \"id\" integer,\n"
                + "  \"name\" varchar(200),\n"
                + "  PRIMARY KEY (\"id\")\n"
                + ")", ddl);
    }

    @Test
    public void testBinaryTypes() {
        assertEquals("bytea", tool.mapType(col("bit", 0, 0, 0, false)));
        assertEquals("bytea", tool.mapType(col("varbinary", 255, 0, 0, false)));
        assertEquals("bytea", tool.mapType(col("longblob", 4294967295L, 0, 0, false)));
        assertEquals("bytea", tool.mapType(col("geometry", 0, 0, 0, false)));
    }
}
