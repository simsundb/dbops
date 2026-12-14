package com.sunzh.ui;

import com.sunzh.ui.components.FeatureRingPanel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 首页功能清单。
 *
 * <p>首页圆环（{@link MainFrame}）与「设置 → 首页功能菜单」（
 * {@code SettingsDialog}）共用这一份定义，增删功能只改这里。</p>
 */
public final class HomeFeatures {

    /** 全部功能；顺序即首页圆环的扇区顺序。 */
    public static final List<FeatureRingPanel.Item> ALL = Collections.unmodifiableList(Arrays.asList(
            new FeatureRingPanel.Item("db-connect", "数据源",     "配置数据库连接"),
            new FeatureRingPanel.Item("compare",    "结构对比",   "表与列结构对比"),
            new FeatureRingPanel.Item("db-migrate", "数据同步",   "跨库同步与Excel入库"),
            new FeatureRingPanel.Item("file-code",  "SQL执行",    "批量执行SQL脚本"),
            new FeatureRingPanel.Item("db-check",   "数据库巡检", "巡检并生成报告"),
            new FeatureRingPanel.Item("database",   "对象查询",   "查询数据库对象"),
            new FeatureRingPanel.Item("db-stats",   "自定义查询", "自定义查询与统计"),
            new FeatureRingPanel.Item("db-backup",  "数据库备份", "SSH远程备份"),
            new FeatureRingPanel.Item("db-star",    "数据质量",   "检查与清洗规则")
    ));

    /**
     * 默认从首页隐藏的功能（暂时不对外展示）。
     * 只是不在首页显示，「功能」菜单里仍可打开，也可在设置里重新勾选。
     */
    public static final Set<String> DEFAULT_HIDDEN = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList("对象查询", "自定义查询", "数据质量")));

    private HomeFeatures() {
    }

    /** 全部功能标题，按圆环顺序。 */
    public static List<String> titles() {
        List<String> titles = new ArrayList<>();
        for (FeatureRingPanel.Item item : ALL) {
            titles.add(item.title);
        }
        return titles;
    }
}
