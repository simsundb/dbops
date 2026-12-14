package com.sunzh.ui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.sunzh.ui.components.FeatureRingPanel;
import com.sunzh.utils.ExternalConfigUtils;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 首页功能菜单的显示/隐藏配置，存 {@code conf/home_menus.json}：
 * <pre>{@code
 * {
 *   "hidden": ["对象查询", "自定义查询", "数据质量"]
 * }
 * }</pre>
 *
 * <p>只影响首页圆环，不影响「功能」菜单——被隐藏的功能仍可从菜单打开。
 * 文件不存在或读取失败时使用 {@link HomeFeatures#DEFAULT_HIDDEN}，绝不因配置问题影响启动；
 * 保存失败返回 false，由调用方提示，不抛出异常。</p>
 */
public final class HomeMenuSettings {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** 默认配置文件（conf/home_menus.json）。 */
    public static File defaultFile() {
        return new File(ExternalConfigUtils.CONF_DIR, "home_menus.json");
    }

    /** 读取默认位置的配置。 */
    public static HomeMenuSettings loadDefault() {
        return load(defaultFile());
    }

    /** 从指定文件读取；文件不存在 / 内容非法时退回默认隐藏项。 */
    public static HomeMenuSettings load(File file) {
        HomeMenuSettings settings = new HomeMenuSettings(file);
        if (file != null && file.isFile()) {
            try (Reader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
                Data data = GSON.fromJson(reader, Data.class);
                if (data != null && data.hidden != null) {
                    settings.hidden = new LinkedHashSet<>(data.hidden);
                    return settings;
                }
            } catch (Exception e) {
                System.err.println("读取首页菜单配置失败，使用默认值: " + e.getMessage());
            }
        }
        settings.hidden = new LinkedHashSet<>(HomeFeatures.DEFAULT_HIDDEN);
        return settings;
    }

    private final File file;
    private Set<String> hidden = new LinkedHashSet<>();

    private HomeMenuSettings(File file) {
        this.file = file;
    }

    public boolean isHidden(String title) {
        return title != null && hidden.contains(title);
    }

    /** 当前隐藏的功能标题（只读副本）。 */
    public Set<String> getHidden() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(hidden));
    }

    public void setHidden(Collection<String> titles) {
        hidden = titles == null ? new LinkedHashSet<String>() : new LinkedHashSet<>(titles);
    }

    /**
     * 按「需要显示的功能」反算隐藏集合；不在 {@link HomeFeatures#ALL} 里的名字直接忽略，
     * 保证删掉某个功能后旧配置不会残留。
     */
    public void setVisible(Collection<String> visibleTitles) {
        Set<String> visible = visibleTitles == null
                ? Collections.<String>emptySet() : new HashSet<>(visibleTitles);
        Set<String> next = new LinkedHashSet<>();
        for (FeatureRingPanel.Item item : HomeFeatures.ALL) {
            if (!visible.contains(item.title)) {
                next.add(item.title);
            }
        }
        hidden = next;
    }

    /** 恢复默认：对象查询 / 自定义查询 / 数据质量 隐藏。 */
    public void resetToDefaults() {
        hidden = new LinkedHashSet<>(HomeFeatures.DEFAULT_HIDDEN);
    }

    /** 写回文件。失败只记日志并返回 false（conf 目录只读等），不抛异常。 */
    public boolean save() {
        if (file == null) {
            return false;
        }
        try {
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                System.err.println("保存首页菜单配置失败: 无法创建目录 " + dir);
                return false;
            }
            Data data = new Data();
            data.hidden = new ArrayList<>(hidden);
            try (Writer writer = new OutputStreamWriter(new FileOutputStream(file), StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
            return true;
        } catch (Exception e) {
            System.err.println("保存首页菜单配置失败: " + e.getMessage());
            return false;
        }
    }

    /** JSON 文件结构。 */
    private static final class Data {
        List<String> hidden;
    }
}
