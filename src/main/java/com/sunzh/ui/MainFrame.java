package com.sunzh.ui;

import com.sunzh.comparison.ComparisonDialog;
import com.sunzh.core.DataSourceStore;
import com.sunzh.datasource.DataSourceDialog;
import com.sunzh.inspection.InspectionDialog;
import com.sunzh.scriptrunner.ScriptRunnerDialog;
import com.sunzh.ssh.SshBackupDialog;
import com.sunzh.stats.StatsQueryDialog;
import com.sunzh.sync.DataSyncDialog;
import com.sunzh.ui.components.StatusBar;
import com.sunzh.ui.dialogs.ObjectQueryDialog;
import com.sunzh.ui.dialogs.SchemaCompareDialog;
import com.sunzh.ui.dialogs.SettingsDialog;
import com.sunzh.ui.components.CustomButton;
import com.sunzh.ui.components.FeatureRingPanel;
import com.sunzh.utils.SvgIconUtils;
import com.sunzh.utils.ThemeUtils;

// ========== 新增：数据质量规则引擎对话框 ==========
import com.sunzh.datacheck.RuleConfigDialog;
import com.sunzh.datacheck.GenerateScriptDialog;
import com.sunzh.datacheck.ExecuteBatchDialog;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;

/**
 * 主窗口
 * 包含标题栏、菜单栏、状态栏
 * 所有功能通过菜单打开独立对话框
 */
public class MainFrame extends JFrame {
    private StatusBar statusBar;
    private DataSourceStore store;
    /** 首页功能显示/隐藏配置（conf/home_menus.json）。 */
    private HomeMenuSettings homeMenuSettings;
    /** 首页内容面板；改设置后整块重建，圆环按可见功能数重新均分扇区。 */
    private JPanel contentPanel;
    /** 顶栏与菜单条；改设置后菜单条整块重建（与首页共用同一份显示配置）。 */
    private JPanel topBar;
    private JMenuBar menuBar;

    public MainFrame() {
        // 原生标题栏文字不含 emoji（Windows 标题栏字体无彩色 emoji 字形，会显示为方框），
        // 图标统一由 applyWindowIcon 渲染的窗口图标提供（标题栏左上角 + 任务栏）。
        // setTitle 被注释以去掉原生标题栏文字与顶栏品牌区的重复（见 createHeaderContent）；
        // 居中由 applyAdaptiveSize() 末尾的 setLocationRelativeTo(null) 完成。
//        setTitle("资源管控中心 · 数据库运维管理平台v1.0");
        // 关键：关闭主窗口必须退出程序，否则进程会残留（只能在任务管理器结束）
        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
//        setLocationRelativeTo(null);

        SvgIconUtils.applyWindowIcon(this);
        store = new DataSourceStore();
        // 配置读取失败会退回默认值（对象查询 / 自定义查询 / 数据质量 隐藏），不影响启动
        homeMenuSettings = HomeMenuSettings.loadDefault();
        initUI();
    }

    private void initUI() {
        setLayout(new BorderLayout(0, 0));
        ((JPanel) getContentPane()).setBackground(ThemeUtils.COLOR_BG);

        // 顶栏一体化：深海军蓝渐变下"品牌区 + 菜单条"融为一体，避免白色菜单条与深色表头脱节
        topBar = createTopBar();
        add(topBar, BorderLayout.NORTH);
        contentPanel = createContentPanel();
        add(contentPanel, BorderLayout.CENTER);
        add(createStatusBar(), BorderLayout.SOUTH);

        applyAdaptiveSize();
    }

    /** 自适应屏幕尺寸 */
    private void applyAdaptiveSize() {
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        int width = (int) (screen.width * 0.8);
        int height = (int) (screen.height * 0.8);
        setSize(width, height);
        setMinimumSize(new Dimension(900, 650));
        setLocationRelativeTo(null);
        setResizable(true);
    }

    // ---- 顶部整体：深海军蓝渐变（品牌区 + 菜单条一体） ----
    private JPanel createTopBar() {
        JPanel topBar = new JPanel(new BorderLayout(0, 0)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2d = (Graphics2D) g;
                g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth(), h = getHeight();
                // 表头渐变统一走主题色板（暗色磨砂海军蓝）
                GradientPaint gp = new GradientPaint(0, 0, ThemeUtils.COLOR_HEADER_BG_START,
                        w, 0, ThemeUtils.COLOR_HEADER_BG_END);
                g2d.setPaint(gp);
                g2d.fillRect(0, 0, w, h);
                // 底部分隔线
                g2d.setColor(new Color(130, 170, 210, 60));
                g2d.drawLine(0, h - 1, w, h - 1);
            }
        };
        topBar.add(createHeaderContent(), BorderLayout.NORTH);
        topBar.add(createMenuBar(), BorderLayout.SOUTH);
        return topBar;
    }

    // ---- 顶部品牌区（透明，渐变由 createTopBar 绘制） ----
    private JPanel createHeaderContent() {
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.setPreferredSize(new Dimension(0, 52));
        header.setBorder(BorderFactory.createEmptyBorder(6, 22, 2, 22));

        JPanel leftPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 0));
        leftPanel.setOpaque(false);

        JLabel iconLabel = new JLabel(SvgIconUtils.getWhite("monitor", 24));
        leftPanel.add(iconLabel);

        JLabel titleLabel = new JLabel("资源管控中心");
        titleLabel.setFont(new Font("Microsoft YaHei", Font.BOLD, 20));
        titleLabel.setForeground(new Color(235, 242, 250));
        leftPanel.add(titleLabel);

        JSeparator vSep = new JSeparator(JSeparator.VERTICAL);
        vSep.setForeground(new Color(255, 255, 255, 50));
        vSep.setPreferredSize(new Dimension(1, 22));
        leftPanel.add(vSep);

        JLabel subtitleLabel = new JLabel("数据库运维管理平台");
        subtitleLabel.setFont(new Font("Microsoft YaHei", Font.PLAIN, 14));
        subtitleLabel.setForeground(new Color(180, 200, 220));
        leftPanel.add(subtitleLabel);

        JLabel versionLabel = new JLabel("v1.0");
        versionLabel.setFont(new Font("Microsoft YaHei", Font.PLAIN, 11));
        versionLabel.setForeground(new Color(160, 185, 210));
        versionLabel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(255, 255, 255, 40), 1),
                BorderFactory.createEmptyBorder(1, 8, 1, 8)));
        leftPanel.add(versionLabel);

        header.add(leftPanel, BorderLayout.WEST);
        // 右上角原"SunZH / 用户名"状态区已按需移除，保持素雅
        return header;
    }

    // ---- 菜单条（融入顶栏渐变：浅色文字 + 顶层图标 + 主题化下拉菜单） ----
    private JMenuBar createMenuBar() {
        JMenuBar menuBar = new JMenuBar();
        // 透出顶栏海军蓝渐变
        menuBar.setOpaque(false);
        menuBar.setBorder(BorderFactory.createEmptyBorder(0, 16, 6, 16));

        // 字体与全局一致：顶层菜单用粗体14，下拉项用常规14
        Font menuFont = ThemeUtils.FONT_BOLD;
        Font itemFont = ThemeUtils.FONT_NORMAL;

        // —— 文件 ——
        JMenu fileMenu = buildTopMenu("文件", "folder-open", menuFont);
        JMenuItem settingsItem = new JMenuItem("设置");
        settingsItem.setFont(itemFont);
        settingsItem.setIcon(SvgIconUtils.get("settings", 16, ThemeUtils.COLOR_PRIMARY));
        settingsItem.addActionListener(e -> openSettingsDialog());
        fileMenu.add(settingsItem);
        fileMenu.addSeparator();

        JMenuItem exitItem = new JMenuItem("退出");
        exitItem.setFont(itemFont);
        exitItem.setIcon(SvgIconUtils.get("power", 16, ThemeUtils.COLOR_PRIMARY));
        exitItem.addActionListener(e -> System.exit(0));
        fileMenu.add(exitItem);
        menuBar.add(fileMenu);

        // —— 功能 ——
        JMenu funcMenu = buildTopMenu("功能", "apps", menuFont);

        // 下拉菜单项：图标统一用主题主色，素雅一致
        // 功能项是否显示由「文件 → 设置」决定，隐藏的功能首页圆环与这里同时不显示
        JMenuItem dsItem = new JMenuItem("1.数据源配置");
        dsItem.setFont(itemFont);
        dsItem.setIcon(SvgIconUtils.get("shujuyuanpeizhi", 16, ThemeUtils.COLOR_PRIMARY));
        dsItem.addActionListener(e -> openDataSourceDialog());
        addFeatureItem(funcMenu, "数据源", dsItem);
        funcMenu.addSeparator();

        JMenuItem compareItem = new JMenuItem("2.Gausdb数据库结构对比平台");
        compareItem.setFont(itemFont);
        compareItem.setIcon(SvgIconUtils.get("bijiao", 16, ThemeUtils.COLOR_PRIMARY));
        compareItem.addActionListener(e -> openComparisonDialog());
        addFeatureItem(funcMenu, "结构对比", compareItem);

        JMenuItem syncItem = new JMenuItem("3.跨平台数据库数据同步平台");
        syncItem.setFont(itemFont);
        syncItem.setIcon(SvgIconUtils.get("tongbu-4", 16, ThemeUtils.COLOR_PRIMARY));
        syncItem.addActionListener(e -> openDataSyncDialog());
        addFeatureItem(funcMenu, "数据同步", syncItem);

        JMenuItem sqlItem = new JMenuItem("4.SQL脚本执行引擎");
        sqlItem.setFont(itemFont);
        sqlItem.setIcon(SvgIconUtils.get("SQLjiaoben", 16, ThemeUtils.COLOR_PRIMARY));
        sqlItem.addActionListener(e -> openScriptRunnerDialog());
        addFeatureItem(funcMenu, "SQL执行", sqlItem);

        funcMenu.addSeparator();

        JMenuItem checkItem = new JMenuItem("5.Gausdb数据库巡检平台");
        checkItem.setFont(itemFont);
        checkItem.setIcon(SvgIconUtils.get("xunjian", 16, ThemeUtils.COLOR_PRIMARY));
        checkItem.addActionListener(e -> openCheckModelDialog());
        addFeatureItem(funcMenu, "数据库巡检", checkItem);

        JMenuItem objectQueryItem = new JMenuItem("6.Gausdb数据库对象查询");
        objectQueryItem.setFont(itemFont);
        objectQueryItem.setIcon(SvgIconUtils.get("shujuchaxun", 16, ThemeUtils.COLOR_PRIMARY));
        objectQueryItem.addActionListener(e -> openObjectQueryDialog());
        addFeatureItem(funcMenu, "对象查询", objectQueryItem);

        JMenuItem statsItem = new JMenuItem("7.Gausdb自定义查询");
        statsItem.setFont(itemFont);
        statsItem.setIcon(SvgIconUtils.get("shujuchaxun-6", 16, ThemeUtils.COLOR_PRIMARY));
        statsItem.addActionListener(e -> openStatsQueryDialog());
        addFeatureItem(funcMenu, "自定义查询", statsItem);

        funcMenu.addSeparator();

        // 第8项：GaussDB数据库备份
        JMenuItem sshBackupItem = new JMenuItem("8.GaussDB数据库备份");
        sshBackupItem.setFont(itemFont);
        sshBackupItem.setIcon(SvgIconUtils.get("backup", 16, ThemeUtils.COLOR_PRIMARY));
        sshBackupItem.addActionListener(e -> openSshBackupDialog());
        addFeatureItem(funcMenu, "数据库备份", sshBackupItem);

        // ========== 数据质量规则引擎（子菜单） ==========
        funcMenu.addSeparator();
        // 子菜单出现在白色下拉面板里，须与普通菜单项一致（深色文字 + 主色图标），
        // 不能用 buildTopMenu —— 那是给深蓝顶栏用的浅色文字，白底上会看不清。
        JMenu qualityMenu = new JMenu("9.数据质量");
        qualityMenu.setFont(itemFont);
        qualityMenu.setForeground(ThemeUtils.COLOR_TEXT);
        qualityMenu.setIcon(SvgIconUtils.get("check", 16, ThemeUtils.COLOR_PRIMARY));
        qualityMenu.setIconTextGap(8);
        // FlatLaf 子菜单箭头默认取 UIManager 的 Menu.icon.arrowColor（暗色主题下为浅色），
        // 白底上不可见，这里显式置为深色。注意：键名必须用箭头图标的前缀键 icon.arrowColor，
        // 悬停色用 selectionForeground（会同时作用于箭头图标与菜单项选中前景），
        // 直接写 arrowColor / arrowSelectionColor 会被 FlatLaf 判为未知样式并抛异常。
        String menuColor = String.format("#%06x", ThemeUtils.COLOR_TEXT.getRGB() & 0xFFFFFF);
        qualityMenu.putClientProperty("FlatLaf.style",
                "icon.arrowColor: " + menuColor + "; selectionForeground: " + menuColor);

        JMenuItem configItem = new JMenuItem("1.检查和清洗规则配置");
        configItem.setFont(itemFont);
        configItem.setIcon(SvgIconUtils.get("settings", 16, ThemeUtils.COLOR_PRIMARY));
        configItem.addActionListener(e -> openRuleConfigDialog());
        qualityMenu.add(configItem);

        JMenuItem genItem = new JMenuItem("2.针对表生成检查和数据清洗脚本");
        genItem.setFont(itemFont);
        genItem.setIcon(SvgIconUtils.get("file-code", 16, ThemeUtils.COLOR_PRIMARY));
        genItem.addActionListener(e -> openGenerateScriptDialog());
        qualityMenu.add(genItem);

        JMenuItem execItem = new JMenuItem("3.执行检查和数据清洗");
        execItem.setFont(itemFont);
        execItem.setIcon(SvgIconUtils.get("play", 16, ThemeUtils.COLOR_PRIMARY));
        execItem.addActionListener(e -> openExecuteBatchDialog());
        qualityMenu.add(execItem);

        addFeatureItem(funcMenu, "数据质量", qualityMenu);
        // =========================================

        // 隐藏项会让分隔符出现在开头/结尾或连续出现，统一收尾清理
        tidySeparators(funcMenu);
        if (funcMenu.getItemCount() > 0) {
            menuBar.add(funcMenu);
        }

        // —— 帮助 ——
        JMenu helpMenu = buildTopMenu("帮助", "zoom-question", menuFont);
        JMenuItem aboutItem = new JMenuItem("关于");
        aboutItem.setFont(itemFont);
        aboutItem.setIcon(SvgIconUtils.get("info-circle", 16, ThemeUtils.COLOR_PRIMARY));
        aboutItem.addActionListener(e -> showAboutDialog());
        helpMenu.add(aboutItem);
        menuBar.add(helpMenu);

        this.menuBar = menuBar;
        return menuBar;
    }

    /** 功能菜单项按显示配置决定是否加入；隐藏的功能其菜单项也不出现 */
    private void addFeatureItem(JMenu menu, String featureTitle, JMenuItem item) {
        if (!homeMenuSettings.isHidden(featureTitle)) {
            menu.add(item);
        }
    }

    /**
     * 去掉因隐藏功能而变得多余的分隔符：开头的、连续的、结尾的。
     * 分两轮做：删掉中间元素后下标会前移，边删边判「是否结尾」会漏掉最后一个分隔符。
     */
    static void tidySeparators(JMenu menu) {
        int i = 0;
        while (i < menu.getMenuComponentCount()) {
            boolean separator = menu.getMenuComponent(i) instanceof JSeparator;
            boolean prevSeparator = i > 0 && menu.getMenuComponent(i - 1) instanceof JSeparator;
            if (separator && (i == 0 || prevSeparator)) {
                menu.remove(i);
            } else {
                i++;
            }
        }
        while (menu.getMenuComponentCount() > 0
                && menu.getMenuComponent(menu.getMenuComponentCount() - 1) instanceof JSeparator) {
            menu.remove(menu.getMenuComponentCount() - 1);
        }
    }

    /** 顶层菜单：浅色文字 + 浅色小图标（hover 时由主题呈现磨砂高亮） */
    private JMenu buildTopMenu(String text, String iconName, Font font) {
        JMenu menu = new JMenu(text);
        menu.setFont(font);
        menu.setForeground(ThemeUtils.COLOR_HEADER_TEXT);
        menu.setIcon(SvgIconUtils.get(iconName, 16, new Color(198, 216, 238)));
        menu.setIconTextGap(8);
        menu.setBorder(BorderFactory.createEmptyBorder(6, 12, 6, 12));
        return menu;
    }

    // ---- 首页内容面板：饼图式功能圆环 ----
    private JPanel createContentPanel() {
        JPanel panel = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2d = (Graphics2D) g;
                g2d.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int w = getWidth(), h = getHeight();
                // 首页背景渐变走主题色板（素雅冷灰蓝）
                GradientPaint bgGp = new GradientPaint(0, 0, ThemeUtils.COLOR_BG,
                        w, h, ThemeUtils.COLOR_BG_ALTERNATE);
                g2d.setPaint(bgGp);
                g2d.fillRect(0, 0, w, h);
            }
        };
        panel.setBorder(new EmptyBorder(16, 30, 16, 30));

        // 功能清单统一在 HomeFeatures；这里只按「文件 → 设置」的配置过滤
        List<FeatureRingPanel.Item> features = new ArrayList<>();
        for (FeatureRingPanel.Item item : HomeFeatures.ALL) {
            if (!homeMenuSettings.isHidden(item.title)) {
                features.add(item);
            }
        }
        // 圆环会自动按数量均分扇区并缩小图标/字号；0 个扇区会除零，给一个回设置的兜底页
        if (features.isEmpty()) {
            panel.add(buildEmptyHomePanel(), BorderLayout.CENTER);
        } else {
            panel.add(new FeatureRingPanel(features, item -> openFeature(item.title)), BorderLayout.CENTER);
        }
        return panel;
    }

    /** 首页功能被全部隐藏时的兜底页：给一个回到设置的入口，而不是一片空白 */
    private JPanel buildEmptyHomePanel() {
        JPanel center = new JPanel(new GridBagLayout());
        center.setOpaque(false);

        JPanel box = new JPanel();
        box.setOpaque(false);
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));

        JLabel tip = new JLabel("首页功能已全部隐藏");
        tip.setFont(ThemeUtils.FONT_SUBTITLE);
        tip.setForeground(ThemeUtils.COLOR_TEXT_SECONDARY);
        tip.setAlignmentX(Component.CENTER_ALIGNMENT);

        CustomButton openSettings = new CustomButton("打开设置", ThemeUtils.COLOR_PRIMARY);
        openSettings.setAlignmentX(Component.CENTER_ALIGNMENT);
        openSettings.addActionListener(e -> openSettingsDialog());

        box.add(tip);
        box.add(Box.createVerticalStrut(16));
        box.add(openSettings);
        center.add(box);
        return center;
    }

    /** 设置保存后重建菜单条与首页：隐藏的功能从两处同时消失（恢复时同样同时出现） */
    private void applyMenuSettings() {
        homeMenuSettings = HomeMenuSettings.loadDefault();
        if (topBar != null) {
            if (menuBar != null) topBar.remove(menuBar);
            menuBar = createMenuBar();
            topBar.add(menuBar, BorderLayout.SOUTH);
            topBar.revalidate();
            topBar.repaint();
        }
        if (contentPanel != null) {
            remove(contentPanel);
        }
        contentPanel = createContentPanel();
        add(contentPanel, BorderLayout.CENTER);
        revalidate();
        repaint();
    }

    private void openFeature(String title) {
        switch (title) {
            case "数据源": openDataSourceDialog(); break;
            case "结构对比": openComparisonDialog(); break;
            case "数据同步": openDataSyncDialog(); break;
            case "SQL执行": openScriptRunnerDialog(); break;
            case "数据库巡检": openCheckModelDialog(); break;
            case "对象查询": openObjectQueryDialog(); break;
            case "自定义查询": openStatsQueryDialog(); break;
            case "数据库备份": openSshBackupDialog(); break;
            case "数据质量": openQualitySummaryDialog(); break;
            default: break;
        }
    }

    // ---- 底部状态栏 ----
    private JPanel createStatusBar() {
        statusBar = new StatusBar();
        // 平台名已显示在顶部品牌区，状态栏保持简洁的"就绪"，避免重复
        statusBar.setLeftText("就绪");
        return statusBar;
    }

    // ============================================================
    // 打开对话框方法
    // ============================================================

    private void openDataSourceDialog() { DataSourceDialog d = new DataSourceDialog(this); d.setVisible(true); }
    private void openSchemaCompareDialog() { SchemaCompareDialog d = new SchemaCompareDialog(this); d.setVisible(true); }
    private void openDataSyncDialog() { DataSyncDialog d = new DataSyncDialog(this); d.setVisible(true); }
    private void openScriptRunnerDialog() { ScriptRunnerDialog d = new ScriptRunnerDialog(this); d.setVisible(true); }
    private void openCheckModelDialog() { InspectionDialog d = new InspectionDialog(this); d.setVisible(true); }
    private void openComparisonDialog() { ComparisonDialog d = new ComparisonDialog(this); d.setVisible(true); }
    private void openSettingsDialog() {
        SettingsDialog d = new SettingsDialog(this, this::applyMenuSettings);
        d.setVisible(true);
    }

    private void openObjectQueryDialog() {
        ObjectQueryDialog dialog = new ObjectQueryDialog(this);
        dialog.setVisible(true);
    }
    private void openStatsQueryDialog() {
        StatsQueryDialog dialog = new StatsQueryDialog(this);
        dialog.setVisible(true);
    }

    // 新增：打开 SSH 备份对话框
    private void openSshBackupDialog() {
        SshBackupDialog dialog = new SshBackupDialog(this);
        dialog.setVisible(true);
    }

    // ========== 新增：数据质量规则引擎对话框 ==========
    private void openRuleConfigDialog() {
        new RuleConfigDialog(this).setVisible(true);
    }
    private void openGenerateScriptDialog() {
        new GenerateScriptDialog(this).setVisible(true);
    }
    private void openExecuteBatchDialog() {
        new ExecuteBatchDialog(this).setVisible(true);
    }
    // 快捷入口汇总对话框（含三个标签页）
    private void openQualitySummaryDialog() {
        // JFrame 原生标题栏才有 最小化/最大化/关闭 三按钮（JDialog 在 Windows 上不显示）
        // + 手动模态：打开禁用主窗口，关闭恢复
        JFrame dialog = new JFrame("数据质量规则引擎");
        dialog.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);
        dialog.setResizable(true);
        SvgIconUtils.applyWindowIcon(dialog);
        dialog.addWindowListener(new java.awt.event.WindowAdapter() {
            public void windowOpened(java.awt.event.WindowEvent e) { setEnabled(false); }
            public void windowClosed(java.awt.event.WindowEvent e) {
                setEnabled(true);
                if (getExtendedState() == JFrame.ICONIFIED) setExtendedState(JFrame.NORMAL);
                toFront();
                requestFocus();
            }
        });
        // 统一自适应大小 + 居中
        Dimension screen = Toolkit.getDefaultToolkit().getScreenSize();
        int w = Math.min(1200, (int) (screen.width * 0.85));
        int h = Math.min(800, (int) (screen.height * 0.85));
        dialog.setSize(w, h);
        dialog.setMinimumSize(new Dimension(Math.min(900, w), Math.min(600, h)));
        dialog.setLocationRelativeTo(this);
        JTabbedPane tabs = new JTabbedPane();
        tabs.addTab("1.规则配置", new com.sunzh.datacheck.RuleConfigPanel());
        tabs.addTab("2.生成脚本", new com.sunzh.datacheck.GenerateScriptPanel());
        tabs.addTab("3.执行批次", new com.sunzh.datacheck.ExecuteBatchPanel());
        dialog.add(tabs);
        dialog.setVisible(true);
    }
    // ======================================================

    private void showAboutDialog() {
        JOptionPane.showMessageDialog(this,
                "资源管控中心 · 数据库运维管理平台\n" +
                        "版本: v1.0\n" +
                        "功能列表:\n" +
                        "  1.数据源配置\n" +
                        "  2.Gausdb数据库结构对比\n" +
                        "  3.跨平台数据同步\n" +
                        "  4.SQL脚本执行引擎\n" +
                        "  5.Gausdb数据库巡检\n" +
                        "  6.数据库对象查询\n" +
                        "  7.自定义查询统计\n" +
                        "  8.GaussDB数据库备份\n" +
                        "  9.数据质量规则引擎\n" +   // 新增
                        "\n作者: 资源管控中心 · SunZh\n" +
                        "时间: 2026-08",
                "关于", JOptionPane.INFORMATION_MESSAGE);
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            MainFrame frame = new MainFrame();
            frame.setVisible(true);
        });
    }
}