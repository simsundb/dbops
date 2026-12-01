package com.sunzh.sync;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 日常同步表清单持久化测试。
 */
public class SyncTableStoreTest {

    @Test
    public void testSaveAndLoad() throws Exception {
        File file = File.createTempFile("sync_tables", ".json");
        assertTrue(file.delete());
        assertTrue(SyncTableStore.save(file, Arrays.asList("a", "b", "c")));

        List<String> loaded = SyncTableStore.load(file);
        assertEquals(Arrays.asList("a", "b", "c"), loaded);
    }

    @Test
    public void testMissingFileReturnsDefaults() {
        File file = new File(System.getProperty("java.io.tmpdir"), "not_exists_" + System.nanoTime() + ".json");
        assertEquals(SyncTableStore.DEFAULT_TABLES, SyncTableStore.load(file));
    }

    @Test
    public void testCorruptedFileReturnsDefaults() throws Exception {
        File file = File.createTempFile("sync_tables_bad", ".json");
        file.deleteOnExit();
        Files.write(file.toPath(), "{not-json".getBytes(StandardCharsets.UTF_8));
        assertEquals(SyncTableStore.DEFAULT_TABLES, SyncTableStore.load(file));
    }

    @Test
    public void testExplicitEmptyStaysEmpty() throws Exception {
        File file = File.createTempFile("sync_tables_empty", ".json");
        assertTrue(SyncTableStore.save(file, Arrays.asList()));
        assertTrue(SyncTableStore.load(file).isEmpty());
    }

    @Test
    public void testSanitizeTrimsAndDedupes() {
        assertEquals(Arrays.asList("a", "b"),
                SyncTableStore.sanitize(Arrays.asList(" a ", "", "A", null, "b", "  ")));
    }
}
