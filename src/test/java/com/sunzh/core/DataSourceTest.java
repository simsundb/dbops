package com.sunzh.core;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

/**
 * 数据源单元测试
 */
public class DataSourceTest {

    /**
     * 测试 Oracle Service Name 格式（斜杠）
     */
    @Test
    public void testDataSourceOracleServiceName() {
        DataSource ds = new DataSource(
                "oracle",
                "ORACLE",
                "localhost",
                1521,
                "ORCL",
                "scott",
                "tiger",
                true   // useServiceName = true
        );
        String expected = "jdbc:oracle:thin:@localhost:1521/ORCL";
        assertEquals(expected, ds.buildUrl());
    }

    /**
     * 测试 Oracle SID 格式（冒号）
     */
    @Test
    public void testDataSourceOracleSid() {
        DataSource ds = new DataSource(
                "oracle",
                "ORACLE",
                "localhost",
                1521,
                "ORCL",
                "scott",
                "tiger",
                false  // useServiceName = false
        );
        String expected = "jdbc:oracle:thin:@localhost:1521:ORCL";
        assertEquals(expected, ds.buildUrl());
    }

    /**
     * 测试 GaussDB（带 schema）
     */
    @Test
    public void testDataSourceGaussDB() {
        DataSource ds = new DataSource(
                "gauss",
                "GAUSSDB",
                "localhost",
                8000,
                "muts",
                "gk_sjdb",
                "testuser",
                "testpwd"
        );
        String expected = "jdbc:gaussdb://localhost:8000/muts?characterEncoding=UTF-8&currentSchema=gk_sjdb";
        assertEquals(expected, ds.buildUrl());
    }

    /**
     * 测试 MySQL
     */
    @Test
    public void testDataSourceMySQL() {
        DataSource ds = new DataSource(
                "mysql",
                "MYSQL",
                "localhost",
                3306,
                "testdb",
                null,
                "root",
                "rootpwd"
        );
        String expected = "jdbc:mysql://localhost:3306/testdb"
                + "?useUnicode=true&characterEncoding=UTF-8&useSSL=false"
                + "&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai"
                + "&zeroDateTimeBehavior=convertToNull&connectTimeout=10000";
        assertEquals(expected, ds.buildUrl());
    }

    /**
     * 测试 MySQL 未填库名时返回空 URL
     */
    @Test
    public void testDataSourceMySQLWithoutDatabase() {
        DataSource ds = new DataSource("mysql", "MYSQL", "localhost", 3306, "", null, "root", "x");
        assertEquals("", ds.buildUrl());
    }

    /**
     * 测试 GaussDB（无 schema）
     */
    @Test
    public void testDataSourceGaussDBNoSchema() {
        DataSource ds = new DataSource(
                "gauss",
                "GAUSSDB",
                "localhost",
                8000,
                "muts",
                null,
                "testuser",
                "testpwd"
        );
        String expected = "jdbc:gaussdb://localhost:8000/muts?characterEncoding=UTF-8";
        assertEquals(expected, ds.buildUrl());
    }
}