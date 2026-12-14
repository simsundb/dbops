package com.sunzh.ui;

import org.junit.Assert;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.HashSet;

/**
 * 首页 / 功能菜单显示配置的纯逻辑单测：
 * 默认隐藏项、读写往返、未知名字、坏文件回退、不可写目录不抛异常。
 */
public class HomeMenuSettingsTest {

    @Test
    public void defaultsHideOnlyTheThreeMenus() throws Exception {
        File missing = new File(Files.createTempDirectory("home_menus_missing_").toFile(), "home_menus.json");
        HomeMenuSettings s = HomeMenuSettings.load(missing);

        Assert.assertTrue(s.isHidden("对象查询"));
        Assert.assertTrue(s.isHidden("自定义查询"));
        Assert.assertTrue(s.isHidden("数据质量"));
        Assert.assertEquals(3, s.getHidden().size());
        Assert.assertFalse(s.isHidden("数据源"));
        Assert.assertFalse("空标题不应命中", s.isHidden(null));
        Assert.assertFalse("读配置不应写文件，只有保存才落盘", missing.exists());
    }

    @Test
    public void saveAndReloadRoundTrip() throws Exception {
        File file = new File(Files.createTempDirectory("home_menus_save_").toFile(), "home_menus.json");
        HomeMenuSettings s = HomeMenuSettings.load(file);
        s.setVisible(Arrays.asList("数据源", "数据同步"));
        Assert.assertTrue(s.save());
        Assert.assertTrue(file.isFile());

        HomeMenuSettings reloaded = HomeMenuSettings.load(file);
        Assert.assertFalse(reloaded.isHidden("数据源"));
        Assert.assertFalse(reloaded.isHidden("数据同步"));
        Assert.assertTrue(reloaded.isHidden("结构对比"));
        Assert.assertEquals(HomeFeatures.ALL.size() - 2, reloaded.getHidden().size());
    }

    @Test
    public void setVisibleIgnoresUnknownNames() throws Exception {
        File file = new File(Files.createTempDirectory("home_menus_unknown_").toFile(), "home_menus.json");
        HomeMenuSettings s = HomeMenuSettings.load(file);

        s.setVisible(Arrays.asList("数据源", "已删除的功能"));
        Assert.assertFalse(s.isHidden("数据源"));
        Assert.assertTrue("未列入显示的全部隐藏", s.isHidden("结构对比"));
        Assert.assertEquals("未知名字不进入配置", HomeFeatures.ALL.size() - 1, s.getHidden().size());

        s.resetToDefaults();
        Assert.assertEquals(new HashSet<>(HomeFeatures.DEFAULT_HIDDEN), s.getHidden());
    }

    @Test
    public void corruptFileFallsBackToDefaults() throws Exception {
        File file = new File(Files.createTempDirectory("home_menus_bad_").toFile(), "home_menus.json");
        Files.write(file.toPath(), "{ 这不是 JSON".getBytes(StandardCharsets.UTF_8));
        HomeMenuSettings s = HomeMenuSettings.load(file);
        Assert.assertEquals(new HashSet<>(HomeFeatures.DEFAULT_HIDDEN), s.getHidden());
    }

    @Test
    public void saveFailureIsReportedNotThrown() throws Exception {
        // 父路径是普通文件，mkdirs 必然失败：必须返回 false，不能把异常抛到界面上
        File dir = Files.createTempDirectory("home_menus_ro_").toFile();
        File blocker = new File(dir, "blocker");
        Assert.assertTrue(blocker.createNewFile());

        HomeMenuSettings s = HomeMenuSettings.load(new File(blocker, "home_menus.json"));
        Assert.assertFalse(s.save());
    }
}
