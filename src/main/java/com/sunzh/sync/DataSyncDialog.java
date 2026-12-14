package com.sunzh.sync;

import com.sunzh.core.DataSource;
import com.sunzh.core.DataSourceStore;
import com.sunzh.ui.BaseDialog;
import com.sunzh.utils.SvgIconUtils;

import javax.swing.*;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.border.*;
import java.awt.*;
import java.awt.event.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;

public class DataSyncDialog extends BaseDialog {

    // -------------------- 颜色和字体 --------------------
    private static final Color BG           = new Color(240, 242, 245);
    private static final Color CARD         = Color.WHITE;
    private static final Color PRIMARY      = new Color(70, 110, 150);
    private static final Color PRIMARY_H    = new Color(55, 90, 130);
    private static final Color DANGER       = new Color(221, 68, 68);
    private static final Color DANGER_H     = new Color(187, 34, 34);
    private static final Color WARN         = new Color(230, 138, 0);
    private static final Color TEXT         = new Color(34, 51, 68);
    private static final Color TEXT_SEC     = new Color(136, 153, 170);
    // private static final Color BORDER       = new Color(221, 224, 230);
        private static final Color BORDER       = new Color(210, 215, 222);
    private static final Color INPUT_BG     = new Color(250, 251, 252);
    private static final Color LOG_BG       = new Color(26, 26, 30);
    private static final Color LOG_FG       = new Color(204, 221, 238);
    private static final Color LOG_INFO     = new Color(102, 187, 255);
    private static final Color LOG_OK       = new Color(85, 204, 119);
    private static final Color LOG_ERR      = new Color(255, 102, 102);

    private static final Font FONT_TITLE = new Font("SansSerif", Font.BOLD, 18);
    private static final Font FONT_BTN   = new Font("SansSerif", Font.BOLD, 14);
    private static final Font FONT_LOG   = new Font("Monospaced", Font.PLAIN, 12);
    private static final Font FONT_FIELD = new Font("SansSerif", Font.PLAIN, 13);
    private static final Font FONT_BOLD  = new Font("SansSerif", Font.BOLD, 13);
    private static final Font FONT_SMALL = new Font("SansSerif", Font.PLAIN, 12);

    // -------------------- UI 组件 --------------------
    private JTextArea logArea;
    /** 完整执行日志（界面只保留最近 5000 行，导出时用全量）。 */
    private final StringBuilder fullLog = new StringBuilder();
    private static final int MAX_LOG_CHARS = 8 * 1024 * 1024;
    private JButton btnStop;
    private SwingWorker<?, ?> currentWorker;
    private Process currentProcess;
    // 执行日志与上方 TAB 内容之间的垂直分隔条（用户可拖动调整日志高度）
    private JSplitPane splitPane;
    private boolean dividerInitialized = false;

    // Tab1: Oracle → GaussDB
    private JComboBox<String> cmbSrcOra, cmbTgtGauss;
    private JTextArea taTableMaps;
    private JRadioButton rbOverwrite, rbDataOverwrite, rbAppend;

    // Tab2: MySQL → GaussDB
    private JComboBox<String> cmbSrcMySQL, cmbTgtGaussM2G;
    private JTextArea taTableMapsM2G;
    private JRadioButton rbOverwriteM2G, rbDataOverwriteM2G, rbAppendM2G;

    // 三个同步方向共用的「日常同步表清单」状态，每个方向一份独立清单文件。
    // 注意：BaseDialog 构造器里就会回调 initUI()，此时本类的字段初始化器尚未执行，
    // 所以 syncLists 必须在 initUI() 开头创建，不能写成字段初始化表达式。
    private Map<SyncTableStore.Kind, SyncListState> syncLists;
    private JTable managerTable;              // 仅「管理清单」弹窗打开期间非空
    private SyncListState managerState;       // 管理弹窗当前操作的清单

    /** 单个同步方向的清单状态：模型 + 摘要标签 + 对应的表映射输入框。 */
    private static final class SyncListState {
        final SyncTableStore.Kind kind;
        final DefaultListModel<String> model = new DefaultListModel<>();
        JTextArea mappingArea;
        JLabel summary;

        SyncListState(SyncTableStore.Kind kind) {
            this.kind = kind;
        }

        List<String> tables() {
            return Collections.list(model.elements());
        }
    }

    // Tab3: GaussDB → Oracle
    private JComboBox<String> cmbSrcGauss, cmbTgtOra;
    private JTextArea taTableMapsG2O;
    private JRadioButton rbOverwriteG2O, rbDataOverwriteG2O, rbAppendG2O;

    // Tab4: Excel → Oracle
    private JComboBox<String> cmbETO_Ora;
    private JTextField tfExcel1;
    private final List<File> excelFiles1 = new ArrayList<>();

    // Tab5: Excel → GaussDB
    private JComboBox<String> cmbETG_Gauss;
    private JTextField tfExcel2;
    private final List<File> excelFiles2 = new ArrayList<>();

    public DataSyncDialog(JFrame owner) {
        super(owner, "数据同步工具", "transfer");
        // 表映射输入框需要更多纵向空间：在 BaseDialog 默认窗口高度基础上进一步加高（屏幕允许范围内）。
        // 本对话框下方有执行日志面板，加高窗口能让上方表映射输入框显示更多行、内容整体下移。
        Dimension scr = Toolkit.getDefaultToolkit().getScreenSize();
        int h = Math.min(920, scr.height - 40);
        setSize(1200, h);
        setLocationRelativeTo(owner);
    }

    @Override
    protected void initUI() {
        // 必须先于 createTabPane()：BaseDialog 构造器回调 initUI 时字段初始化器还没跑
        syncLists = new EnumMap<>(SyncTableStore.Kind.class);
        for (SyncTableStore.Kind kind : SyncTableStore.Kind.values()) {
            syncLists.put(kind, new SyncListState(kind));
        }
        mainContentPanel.setLayout(new BorderLayout(0, 0));
        mainContentPanel.setBackground(BG);

        mainContentPanel.add(createHeader(), BorderLayout.NORTH);

        // 执行日志与上方 TAB 内容用垂直分隔条：日志默认更大（~320px），小屏或想多看表映射时可拖动分隔条调整。
        // resizeWeight=1.0 → 窗口变高时额外空间优先给上方 TAB（表映射输入框），日志保持默认高度可读。
        splitPane = new JSplitPane(JSplitPane.VERTICAL_SPLIT, createTabPane(), createLogPanel());
        splitPane.setOneTouchExpandable(true);
        splitPane.setContinuousLayout(true);
        splitPane.setResizeWeight(1.0);
        splitPane.setBorder(BorderFactory.createEmptyBorder());
        splitPane.addComponentListener(new java.awt.event.ComponentAdapter() {
            @Override
            public void componentResized(java.awt.event.ComponentEvent e) {
                if (!dividerInitialized && splitPane.getHeight() > 200) {
                    dividerInitialized = true;
                    // 默认日志高约 260px；小屏时日志不低于 160px，剩余空间留给表映射与选项。
                    // 想调整可拖动分隔条（表映射行有最小高度兜底，不会塌成一条缝）。
                    splitPane.setDividerLocation(Math.max(splitPane.getHeight() - 260, 160));
                }
            }
        });
        mainContentPanel.add(splitPane, BorderLayout.CENTER);

        refreshAllCombos();
        loadSyncTables();
    }

    private JPanel createHeader() {
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(BG);
        p.setBorder(BorderFactory.createEmptyBorder(10, 18, 10, 18));
        JLabel title = new JLabel("数据同步工具");
        title.setFont(FONT_TITLE);
        title.setForeground(TEXT);
        p.add(title, BorderLayout.WEST);

        JPanel logActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        logActions.setOpaque(false);

        JButton exportBtn = new JButton("导出日志", SvgIconUtils.get("download", 14, PRIMARY));
        styleLogAction(exportBtn);
        exportBtn.setToolTipText("把本次执行日志（含异常明细）导出为独立的 .log 文件");
        exportBtn.addActionListener(e -> exportLog());
        logActions.add(exportBtn);

        JButton clearBtn = new JButton("清空日志", SvgIconUtils.get("clear", 14, PRIMARY));
        styleLogAction(clearBtn);
        clearBtn.addActionListener(e -> {
            logArea.setText("");
            fullLog.setLength(0);
        });
        logActions.add(clearBtn);

        p.add(logActions, BorderLayout.EAST);
        return p;
    }

    private JTabbedPane createTabPane() {
        JTabbedPane tabs = new JTabbedPane();
        tabs.setFont(FONT_BOLD);
        tabs.setBackground(BG);
        tabs.setForeground(TEXT);
        tabs.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));

        tabs.addTab("  Oracle → GaussDB", SvgIconUtils.get("transfer", 16), buildO2GPanel());
        tabs.addTab("  MySQL → GaussDB", SvgIconUtils.get("transfer", 16), buildM2GPanel());
        tabs.addTab("  GaussDB → Oracle", SvgIconUtils.get("transfer", 16), buildG2OPanel());
        tabs.addTab("  Excel/CSV → Oracle", SvgIconUtils.get("file-spreadsheet", 16), buildExcelOraclePanel());
        tabs.addTab("  Excel/CSV → GaussDB", SvgIconUtils.get("file-spreadsheet", 16), buildExcelGaussPanel());

        return tabs;
    }

    /** 表映射卡片（三个同步方向共用，保证布局与清单入口完全一致）。 */
    private JPanel buildMapCard(SyncTableStore.Kind kind) {
        SyncListState st = syncLists.get(kind);

        JPanel mapCard = new JPanel(new BorderLayout(0, 6));
        mapCard.setBackground(CARD);
        mapCard.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(12, 18, 14, 18)
        ));
        // 最低高度兜底：日志被拖大或窗口很矮时，表映射输入框也不会塌成一条缝
        mapCard.setMinimumSize(new Dimension(0, 135));

        // 头部：左侧标题/格式说明，右侧日常同步表清单的载入与管理入口
        JPanel mapHeader = new JPanel(new BorderLayout(12, 0));
        mapHeader.setOpaque(false);

        JPanel titleBox = new JPanel();
        titleBox.setOpaque(false);
        titleBox.setLayout(new BoxLayout(titleBox, BoxLayout.Y_AXIS));
        JLabel mapTitle = SvgIconUtils.labelWithFont("table", "表映射", FONT_BOLD, TEXT);
        mapTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel hint = label("格式: TABLE1,TABLE2  或  OLD:NEW (重命名), 逗号分隔", FONT_SMALL, TEXT_SEC);
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        titleBox.add(mapTitle);
        titleBox.add(Box.createVerticalStrut(4));
        titleBox.add(hint);
        mapHeader.add(titleBox, BorderLayout.WEST);

        JPanel listActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));
        listActions.setOpaque(false);
        st.summary = label("日常清单: " + st.model.size() + " 张", FONT_SMALL, TEXT_SEC);
        listActions.add(st.summary);

        JButton btnLoadList = compactOutline("载入日常清单");
        btnLoadList.setToolTipText("把「" + kind.getLabel() + "」日常同步表清单写入下面的表映射框");
        btnLoadList.addActionListener(e -> loadSyncTablesToMapping(kind));
        listActions.add(btnLoadList);

        JButton btnManageList = compactOutline("管理清单");
        btnManageList.setToolTipText("新增 / 修改 / 删除「" + kind.getLabel() + "」日常同步表，清单持久化在 conf/sync/");
        btnManageList.addActionListener(e -> openSyncTableManager(kind));
        listActions.add(btnManageList);

        mapHeader.add(listActions, BorderLayout.EAST);
        mapCard.add(mapHeader, BorderLayout.NORTH);

        JTextArea ta = new JTextArea(18, 80);
        ta.setFont(FONT_FIELD);
        ta.setLineWrap(true);
        ta.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(10, 12, 10, 12)
        ));
        st.mappingArea = ta;
        JScrollPane sp = new JScrollPane(ta);
        sp.setBorder(BorderFactory.createEmptyBorder());
        sp.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_ALWAYS);
        sp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_AS_NEEDED);
        // 期望高度 220px：真实高度由 GridBagLayout 按可用空间分配，这里只影响理想值，
        // 过大的 preferred 会让压缩缺口变大，导致 mapCard 被挤压得更狠
        sp.setPreferredSize(new Dimension(920, 220));
        mapCard.add(sp, BorderLayout.CENTER);

        return mapCard;
    }

    private JTextArea mappingArea(SyncTableStore.Kind kind) {
        return syncLists.get(kind).mappingArea;
    }

    // ---------- Tab1: Oracle → GaussDB ----------
    private JPanel buildO2GPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(BG);
        panel.setBorder(BorderFactory.createEmptyBorder(16, 20, 20, 20));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.BOTH;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 0, 0);

        // ---- 行1: 数据源选择（两栏） ----
        gbc.gridy = 0;
        gbc.weighty = 0.2;  // 可伸缩：空间紧张时让出一部分，避免表映射行被全部压缩
        gbc.insets = new Insets(0, 0, 8, 0);

        JPanel dsRow = new JPanel(new GridBagLayout());
        dsRow.setOpaque(false);
        // 显式最低高度低于内容自然最小值，GridBagLayout 才能按 weighty 分摊压缩
        dsRow.setMinimumSize(new Dimension(0, 84));
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.BOTH;
        g.weightx = 0.5;
        g.weighty = 0;
        g.gridy = 0;
        g.insets = new Insets(0, 0, 0, 10);

        cmbSrcOra = new JComboBox<>();
        cmbTgtGauss = new JComboBox<>();
        styleCombo(cmbSrcOra);
        styleCombo(cmbTgtGauss);

        g.gridx = 0;
        g.insets = new Insets(0, 0, 0, 12);
        dsRow.add(buildSelectorCard("源端 Oracle 数据源", cmbSrcOra, "ORACLE"), g);
        g.gridx = 1;
        g.insets = new Insets(0, 12, 0, 0);
        dsRow.add(buildSelectorCard("目标端 GaussDB 数据源", cmbTgtGauss, "GAUSSDB"), g);

        panel.add(dsRow, gbc);

        // ---- 行2: 表映射 ----
        gbc.gridy = 1;
        gbc.weighty = 1.0;  // 表映射行吸收全部可伸缩垂直空间，最大化输入框
        gbc.insets = new Insets(0, 0, 8, 0);

        panel.add(buildMapCard(SyncTableStore.Kind.ORACLE_TO_GAUSSDB), gbc);
        taTableMaps = mappingArea(SyncTableStore.Kind.ORACLE_TO_GAUSSDB);

        // ---- 行3: 覆盖/追加选项 ----
        gbc.gridy = 2;
        gbc.weighty = 0.15;  // 可伸缩：空间紧张时让出一部分，避免表映射行被全部压缩
        gbc.insets = new Insets(0, 0, 8, 0);

        JPanel optCard = new JPanel(new BorderLayout(0, 8));
        optCard.setBackground(CARD);
        optCard.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(8, 16, 8, 16)
        ));

        JLabel optTitle = label("同步方式", FONT_BOLD, TEXT);
        optCard.add(optTitle, BorderLayout.NORTH);

        JPanel optRadioPanel = new JPanel();
        optRadioPanel.setOpaque(false);
        optRadioPanel.setLayout(new BoxLayout(optRadioPanel, BoxLayout.Y_AXIS));
        optRadioPanel.setAlignmentX(Component.LEFT_ALIGNMENT);

        rbOverwrite = new JRadioButton("表重建 — 删除表后按源端结构重建并全量插入（默认）", true);
        rbDataOverwrite = new JRadioButton("数据覆盖 — 不建表，先清空目标表，再插入全量数据");
        rbAppend = new JRadioButton("数据追加 — 不建表、不清空，仅插入目标表中不存在的主键");
        ButtonGroup bg = new ButtonGroup();
        bg.add(rbOverwrite);
        bg.add(rbDataOverwrite);
        bg.add(rbAppend);
        for (JRadioButton rb : new JRadioButton[]{rbOverwrite, rbDataOverwrite, rbAppend}) {
            rb.setFont(FONT_FIELD);
            rb.setBackground(CARD);
            rb.setFocusPainted(false);
            rb.setBorder(BorderFactory.createEmptyBorder(6, 0, 6, 0));
            rb.setAlignmentX(Component.LEFT_ALIGNMENT);
            optRadioPanel.add(rb);
        }

        optCard.add(optRadioPanel, BorderLayout.CENTER);
        panel.add(optCard, gbc);

        // ---- 行4: 执行按钮 ----
        gbc.gridy = 3;
        gbc.weighty = 0;
        gbc.insets = new Insets(0, 0, 0, 0);

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        btnPanel.setOpaque(false);
        JButton btn = btnSolid("执行同步", PRIMARY, PRIMARY_H, true);
        btn.setIcon(SvgIconUtils.get("play", 16, Color.WHITE));
        btn.setFont(new Font("SansSerif", Font.BOLD, 16));
        btn.addActionListener(e -> runO2G());
        btnPanel.add(btn);
        panel.add(btnPanel, gbc);

        return panel;
    }

    // ---------- Tab2: MySQL → GaussDB ----------
    private JPanel buildM2GPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(BG);
        panel.setBorder(BorderFactory.createEmptyBorder(16, 20, 20, 20));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.BOTH;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 0, 0);

        // ---- 行1: 数据源选择（两栏） ----
        gbc.gridy = 0;
        gbc.weighty = 0.2;  // 可伸缩：空间紧张时让出一部分，避免表映射行被全部压缩
        gbc.insets = new Insets(0, 0, 8, 0);

        JPanel dsRow = new JPanel(new GridBagLayout());
        dsRow.setOpaque(false);
        // 显式最低高度低于内容自然最小值，GridBagLayout 才能按 weighty 分摊压缩
        dsRow.setMinimumSize(new Dimension(0, 84));
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.BOTH;
        g.weightx = 0.5;
        g.weighty = 0;
        g.gridy = 0;
        g.insets = new Insets(0, 0, 0, 10);

        cmbSrcMySQL = new JComboBox<>();
        cmbTgtGaussM2G = new JComboBox<>();
        styleCombo(cmbSrcMySQL);
        styleCombo(cmbTgtGaussM2G);

        g.gridx = 0;
        g.insets = new Insets(0, 0, 0, 12);
        dsRow.add(buildSelectorCard("源端 MySQL 数据源", cmbSrcMySQL, "MYSQL"), g);
        g.gridx = 1;
        g.insets = new Insets(0, 12, 0, 0);
        dsRow.add(buildSelectorCard("目标端 GaussDB 数据源", cmbTgtGaussM2G, "GAUSSDB"), g);

        panel.add(dsRow, gbc);

        // ---- 行2: 表映射 ----
        gbc.gridy = 1;
        gbc.weighty = 1.0;  // 表映射行吸收全部可伸缩垂直空间，最大化输入框
        gbc.insets = new Insets(0, 0, 8, 0);

        panel.add(buildMapCard(SyncTableStore.Kind.MYSQL_TO_GAUSSDB), gbc);
        taTableMapsM2G = mappingArea(SyncTableStore.Kind.MYSQL_TO_GAUSSDB);

        // ---- 行3: 覆盖/追加选项 ----
        gbc.gridy = 2;
        gbc.weighty = 0.15;  // 可伸缩：空间紧张时让出一部分，避免表映射行被全部压缩
        gbc.insets = new Insets(0, 0, 8, 0);

        JPanel optCard = new JPanel(new BorderLayout(0, 8));
        optCard.setBackground(CARD);
        optCard.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(8, 16, 8, 16)
        ));

        JLabel optTitle = label("同步方式", FONT_BOLD, TEXT);
        optCard.add(optTitle, BorderLayout.NORTH);

        JPanel optRadioPanel = new JPanel();
        optRadioPanel.setOpaque(false);
        optRadioPanel.setLayout(new BoxLayout(optRadioPanel, BoxLayout.Y_AXIS));
        optRadioPanel.setAlignmentX(Component.LEFT_ALIGNMENT);

        rbOverwriteM2G = new JRadioButton("表重建 — 删除表后按 MySQL 源端结构重建并全量插入（默认）", true);
        rbDataOverwriteM2G = new JRadioButton("数据覆盖 — 不建表，先清空目标表，再插入全量数据");
        rbAppendM2G = new JRadioButton("数据追加 — 不建表、不清空，仅插入目标表中不存在的主键");
        ButtonGroup bg = new ButtonGroup();
        bg.add(rbOverwriteM2G);
        bg.add(rbDataOverwriteM2G);
        bg.add(rbAppendM2G);
        for (JRadioButton rb : new JRadioButton[]{rbOverwriteM2G, rbDataOverwriteM2G, rbAppendM2G}) {
            rb.setFont(FONT_FIELD);
            rb.setBackground(CARD);
            rb.setFocusPainted(false);
            rb.setBorder(BorderFactory.createEmptyBorder(6, 0, 6, 0));
            rb.setAlignmentX(Component.LEFT_ALIGNMENT);
            optRadioPanel.add(rb);
        }

        optCard.add(optRadioPanel, BorderLayout.CENTER);
        panel.add(optCard, gbc);

        // ---- 行4: 执行按钮 ----
        gbc.gridy = 3;
        gbc.weighty = 0;
        gbc.insets = new Insets(0, 0, 0, 0);

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        btnPanel.setOpaque(false);
        JButton btn = btnSolid("执行同步", PRIMARY, PRIMARY_H, true);
        btn.setIcon(SvgIconUtils.get("play", 16, Color.WHITE));
        btn.setFont(new Font("SansSerif", Font.BOLD, 16));
        btn.addActionListener(e -> runM2G());
        btnPanel.add(btn);
        panel.add(btnPanel, gbc);

        return panel;
    }

    private JButton compactOutline(String text) {
        JButton b = btnOutline(text);
        b.setFont(FONT_SMALL);
        b.setBorder(new CompoundBorder(
                new LineBorder(PRIMARY, 1, true),
                new EmptyBorder(4, 8, 4, 8)
        ));
        return b;
    }

    /** 读取三个方向的日常清单；表映射为空时默认带上清单内容（MySQL 方向首次即 5 张核心表）。 */
    private void loadSyncTables() {
        for (SyncListState st : syncLists.values()) {
            List<String> tables = SyncTableStore.load(st.kind);
            st.model.clear();
            for (String t : tables) st.model.addElement(t);
            updateSyncTableSummary(st);
            if (st.mappingArea != null && st.mappingArea.getText().trim().isEmpty() && !tables.isEmpty()) {
                st.mappingArea.setText(String.join(", ", tables));
            }
        }
    }

    private void updateSyncTableSummary(SyncListState st) {
        if (st.summary != null) {
            st.summary.setText("日常清单: " + st.model.size() + " 张");
        }
    }

    /** 管理清单弹窗的父组件：弹窗打开时用它，避免模态框挡住提示/输入框。 */
    private Component dialogParent() {
        return managerTable != null ? managerTable : this;
    }

    /** 日常同步表清单管理弹窗：在主页面只保留入口，避免挤占表映射空间。 */
    private void openSyncTableManager(SyncTableStore.Kind kind) {
        SyncListState st = syncLists.get(kind);
        managerState = st;

        JDialog dialog = new JDialog(SwingUtilities.getWindowAncestor(this),
                kind.getLabel() + " · 日常同步表清单", Dialog.ModalityType.APPLICATION_MODAL);
        dialog.setLayout(new BorderLayout(0, 8));
        dialog.getContentPane().setBackground(CARD);
        ((JComponent) dialog.getContentPane()).setBorder(new EmptyBorder(12, 12, 12, 12));

        JPanel head = new JPanel();
        head.setOpaque(false);
        head.setLayout(new BoxLayout(head, BoxLayout.Y_AXIS));
        JLabel title = SvgIconUtils.labelWithFont("table", kind.getLabel() + " · 日常同步表清单", FONT_BOLD, TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel hint = label("保存于 conf/sync/" + kind.getFileName() + "，可直接编辑", FONT_SMALL, TEXT_SEC);
        hint.setAlignmentX(Component.LEFT_ALIGNMENT);
        head.add(title);
        head.add(Box.createVerticalStrut(3));
        head.add(hint);
        dialog.add(head, BorderLayout.NORTH);

        managerTable = new JTable(new AbstractTableModel() {
            @Override public int getRowCount() { return st.model.size(); }
            @Override public int getColumnCount() { return 2; }
            @Override public String getColumnName(int column) {
                return column == 0 ? "序号" : "表名 / 映射";
            }
            @Override public Object getValueAt(int row, int column) {
                return column == 0 ? String.valueOf(row + 1) : st.model.get(row);
            }
            @Override public boolean isCellEditable(int row, int column) { return false; }
        });
        managerTable.setFont(FONT_FIELD);
        managerTable.setRowHeight(28);
        managerTable.setSelectionMode(ListSelectionModel.MULTIPLE_INTERVAL_SELECTION);
        managerTable.setFillsViewportHeight(true);
        managerTable.setBackground(Color.WHITE);
        managerTable.setForeground(TEXT);
        managerTable.setGridColor(new Color(232, 236, 241));
        managerTable.setShowVerticalLines(false);
        managerTable.setIntercellSpacing(new Dimension(0, 1));
        managerTable.getTableHeader().setFont(FONT_BOLD);
        managerTable.getTableHeader().setBackground(new Color(246, 248, 250));
        managerTable.getTableHeader().setForeground(TEXT);
        managerTable.getTableHeader().setPreferredSize(new Dimension(0, 30));
        managerTable.setDefaultRenderer(Object.class, new DefaultTableCellRenderer() {
            @Override
            public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected,
                                                           boolean hasFocus, int row, int column) {
                Component c = super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
                if (!isSelected) {
                    c.setBackground(row % 2 == 0 ? Color.WHITE : new Color(249, 250, 252));
                }
                setBorder(new EmptyBorder(0, 10, 0, 10));
                if (column == 0) {
                    setHorizontalAlignment(SwingConstants.CENTER);
                    if (!isSelected) setForeground(TEXT_SEC);
                } else {
                    setHorizontalAlignment(SwingConstants.LEFT);
                    if (!isSelected) setForeground(TEXT);
                }
                return c;
            }
        });
        managerTable.getColumnModel().getColumn(0).setPreferredWidth(56);
        managerTable.getColumnModel().getColumn(0).setMaxWidth(56);
        managerTable.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                if (e.getClickCount() == 2 && managerTable.rowAtPoint(e.getPoint()) >= 0) {
                    loadSyncTablesToMapping(kind);
                    dialog.dispose();
                }
            }
        });
        JScrollPane listScroll = new JScrollPane(managerTable);
        listScroll.setBorder(new LineBorder(BORDER, 1, true));
        listScroll.getViewport().setBackground(Color.WHITE);
        dialog.add(listScroll, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        buttons.setOpaque(false);
        JButton btnAdd = compactOutline("新增");
        btnAdd.setToolTipText("往清单里加表，支持逗号分隔多条与 OLD:NEW 映射");
        btnAdd.addActionListener(e -> addSyncTable());
        JButton btnEdit = compactOutline("编辑");
        btnEdit.setToolTipText("修改选中表的名字或 OLD:NEW 映射");
        btnEdit.addActionListener(e -> editSyncTable());
        JButton btnDel = compactOutline("删除");
        btnDel.setToolTipText("删除清单中选中的表（可多选）");
        btnDel.addActionListener(e -> removeSyncTables());
        JButton btnSaveMap = compactOutline("用表映射覆盖清单");
        btnSaveMap.setToolTipText("把当前表映射框的内容保存为清单");
        btnSaveMap.addActionListener(e -> saveMappingAsSyncTables());
        JButton btnLoad = compactOutline("载入到表映射");
        btnLoad.setToolTipText("把清单写入表映射框（替换原内容）");
        btnLoad.addActionListener(e -> {
            loadSyncTablesToMapping(kind);
            dialog.dispose();
        });
        JButton btnClose = compactOutline("关闭");
        btnClose.addActionListener(e -> dialog.dispose());
        buttons.add(btnAdd);
        buttons.add(btnEdit);
        buttons.add(btnDel);
        buttons.add(btnSaveMap);
        buttons.add(btnLoad);
        buttons.add(btnClose);
        dialog.add(buttons, BorderLayout.SOUTH);

        dialog.setSize(560, 420);
        dialog.setLocationRelativeTo(this);
        dialog.setVisible(true);

        managerTable = null;
        managerState = null;
    }

    private void addSyncTable() {
        if (managerState == null) return;
        String input = JOptionPane.showInputDialog(dialogParent(),
                "输入要加入日常清单的表名（多个用逗号分隔，支持 OLD:NEW）：",
                "新增同步表", JOptionPane.PLAIN_MESSAGE);
        if (input == null || input.trim().isEmpty()) return;
        int added = addTablesFromText(input);
        if (added == 0) {
            warn("没有新增的表（可能已存在）");
            return;
        }
        fireManagerTableChanged();
        persistSyncTables();
    }

    /** 修改选中的一条同步表：改名，或改成 OLD:NEW 映射。 */
    private void editSyncTable() {
        if (managerState == null || managerTable == null) return;
        int index = managerTable.getSelectedRow();
        if (index < 0) {
            warn("请先在清单中选择要修改的表");
            return;
        }
        DefaultListModel<String> model = managerState.model;
        String current = model.get(index);
        String input = JOptionPane.showInputDialog(dialogParent(),
                "修改同步表（改名，或改成 OLD:NEW 映射）：", current);
        if (input == null) return;
        String value = input.trim();
        if (value.isEmpty()) {
            warn("表名不能为空");
            return;
        }
        for (int i = 0; i < model.size(); i++) {
            if (i != index && model.get(i).equalsIgnoreCase(value)) {
                warn("清单中已存在相同的表");
                return;
            }
        }
        if (value.equals(current)) return;
        model.set(index, value);
        fireManagerTableChanged();
        managerTable.setRowSelectionInterval(index, index);
        persistSyncTables();
    }

    private int addTablesFromText(String text) {
        if (managerState == null) return 0;
        int added = 0;
        for (String part : text.split("[,\\n\\r]+")) {
            String t = part.trim();
            if (t.isEmpty() || containsSyncTable(t)) continue;
            managerState.model.addElement(t);
            added++;
        }
        return added;
    }

    private boolean containsSyncTable(String table) {
        DefaultListModel<String> model = managerState.model;
        for (int i = 0; i < model.size(); i++) {
            if (model.get(i).equalsIgnoreCase(table)) return true;
        }
        return false;
    }

    private void removeSyncTables() {
        if (managerState == null || managerTable == null) return;
        int[] indices = managerTable.getSelectedRows();
        if (indices.length == 0) {
            warn("请先在清单中选择要删除的表");
            return;
        }
        // 从后往前删，避免索引错位
        for (int i = indices.length - 1; i >= 0; i--) {
            managerState.model.remove(indices[i]);
        }
        fireManagerTableChanged();
        persistSyncTables();
    }

    /** 把当前表映射输入框的内容去重后保存为日常清单。 */
    private void saveMappingAsSyncTables() {
        if (managerState == null || managerState.mappingArea == null) return;
        String text = managerState.mappingArea.getText().trim();
        if (text.isEmpty()) {
            warn("表映射为空，无法保存为清单");
            return;
        }
        List<String> tables = new ArrayList<>();
        for (String part : text.split("[,\\n\\r]+")) {
            String t = part.trim();
            if (!t.isEmpty() && tables.stream().noneMatch(x -> x.equalsIgnoreCase(t))) {
                tables.add(t);
            }
        }
        managerState.model.clear();
        for (String t : tables) managerState.model.addElement(t);
        fireManagerTableChanged();
        persistSyncTables();
    }

    private void loadSyncTablesToMapping(SyncTableStore.Kind kind) {
        SyncListState st = syncLists.get(kind);
        if (st.model.isEmpty()) {
            warn("「" + kind.getLabel() + "」日常同步表清单为空，请先新增");
            return;
        }
        st.mappingArea.setText(String.join(",\n", st.tables()));
    }

    /** 清单内容变化后刷新管理弹窗的表格。 */
    private void fireManagerTableChanged() {
        if (managerTable != null) {
            ((AbstractTableModel) managerTable.getModel()).fireTableDataChanged();
        }
    }

    private void persistSyncTables() {
        if (managerState == null) return;
        updateSyncTableSummary(managerState);
        if (!SyncTableStore.save(managerState.kind, managerState.tables())) {
            warn("保存同步表清单失败，请检查 conf/sync 目录写权限");
        }
    }

    // ---------- Tab3: GaussDB → Oracle ----------
    private JPanel buildG2OPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(BG);
        panel.setBorder(BorderFactory.createEmptyBorder(16, 20, 20, 20));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.BOTH;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 0, 0);

        gbc.gridy = 0;
        gbc.weighty = 0.2;  // 可伸缩：空间紧张时让出一部分，避免表映射行被全部压缩
        gbc.insets = new Insets(0, 0, 8, 0);

        JPanel dsRow = new JPanel(new GridBagLayout());
        dsRow.setOpaque(false);
        // 显式最低高度低于内容自然最小值，GridBagLayout 才能按 weighty 分摊压缩
        dsRow.setMinimumSize(new Dimension(0, 84));
        GridBagConstraints g = new GridBagConstraints();
        g.fill = GridBagConstraints.BOTH;
        g.weightx = 0.5;
        g.weighty = 0;
        g.gridy = 0;
        g.insets = new Insets(0, 0, 0, 10);

        cmbSrcGauss = new JComboBox<>();
        cmbTgtOra = new JComboBox<>();
        styleCombo(cmbSrcGauss);
        styleCombo(cmbTgtOra);

        g.gridx = 0;
        g.insets = new Insets(0, 0, 0, 12);
        dsRow.add(buildSelectorCard("源端 GaussDB 数据源", cmbSrcGauss, "GAUSSDB"), g);
        g.gridx = 1;
        g.insets = new Insets(0, 12, 0, 0);
        dsRow.add(buildSelectorCard("目标端 Oracle 数据源", cmbTgtOra, "ORACLE"), g);

        panel.add(dsRow, gbc);

        gbc.gridy = 1;
        gbc.weighty = 1.0;  // 表映射行吸收全部可伸缩垂直空间，最大化输入框
        gbc.insets = new Insets(0, 0, 8, 0);

        panel.add(buildMapCard(SyncTableStore.Kind.GAUSSDB_TO_ORACLE), gbc);
        taTableMapsG2O = mappingArea(SyncTableStore.Kind.GAUSSDB_TO_ORACLE);

        gbc.gridy = 2;
        gbc.weighty = 0.15;  // 可伸缩：空间紧张时让出一部分，避免表映射行被全部压缩
        gbc.insets = new Insets(0, 0, 8, 0);

        JPanel optCard = new JPanel(new BorderLayout(0, 8));
        optCard.setBackground(CARD);
        optCard.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(8, 16, 8, 16)
        ));

        JLabel optTitle = label("同步方式", FONT_BOLD, TEXT);
        optCard.add(optTitle, BorderLayout.NORTH);

        JPanel optRadioPanel = new JPanel();
        optRadioPanel.setOpaque(false);
        optRadioPanel.setLayout(new BoxLayout(optRadioPanel, BoxLayout.Y_AXIS));
        optRadioPanel.setAlignmentX(Component.LEFT_ALIGNMENT);

        rbOverwriteG2O = new JRadioButton("表重建 — 删除表后按源端结构重建并全量插入（默认）", true);
        rbDataOverwriteG2O = new JRadioButton("数据覆盖 — 不建表，先清空目标表，再插入全量数据");
        rbAppendG2O = new JRadioButton("数据追加 — 不建表、不清空，仅插入目标表中不存在的主键");
        ButtonGroup bg = new ButtonGroup();
        bg.add(rbOverwriteG2O);
        bg.add(rbDataOverwriteG2O);
        bg.add(rbAppendG2O);
        for (JRadioButton rb : new JRadioButton[]{rbOverwriteG2O, rbDataOverwriteG2O, rbAppendG2O}) {
            rb.setFont(FONT_FIELD);
            rb.setBackground(CARD);
            rb.setFocusPainted(false);
            rb.setBorder(BorderFactory.createEmptyBorder(6, 0, 6, 0));
            rb.setAlignmentX(Component.LEFT_ALIGNMENT);
            optRadioPanel.add(rb);
        }

        optCard.add(optRadioPanel, BorderLayout.CENTER);
        panel.add(optCard, gbc);

        gbc.gridy = 3;
        gbc.weighty = 0;
        gbc.insets = new Insets(0, 0, 0, 0);

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        btnPanel.setOpaque(false);
        JButton btn = btnSolid("执行同步", PRIMARY, PRIMARY_H, true);
        btn.setIcon(SvgIconUtils.get("play", 16, Color.WHITE));
        btn.setFont(new Font("SansSerif", Font.BOLD, 16));
        btn.addActionListener(e -> runG2O());
        btnPanel.add(btn);
        panel.add(btnPanel, gbc);

        return panel;
    }

    // ---------- Tab4: Excel → Oracle ----------
    private JPanel buildExcelOraclePanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(BG);
        // 边距对齐 Tab1/Tab2（16,20,20,20），保持四页视觉一致
        panel.setBorder(BorderFactory.createEmptyBorder(16, 20, 20, 20));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.BOTH;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 0, 0);

        gbc.gridy = 0;
        gbc.weighty = 0;
        gbc.insets = new Insets(0, 0, 8, 0);

        cmbETO_Ora = new JComboBox<>();
        styleCombo(cmbETO_Ora);
        JPanel dsCard = buildSelectorCard("目标 Oracle 数据源", cmbETO_Ora, "ORACLE");
        panel.add(dsCard, gbc);

        gbc.gridy = 1;
        // Excel 选择卡片行 weighty=0：保持紧凑（不吸收垂直空间），避免选择框被撑得过大
        gbc.weighty = 0;
        gbc.insets = new Insets(0, 0, 8, 0);

        tfExcel1 = new JTextField();
        tfExcel1.setEditable(false);
        tfExcel1.setBackground(INPUT_BG);
        tfExcel1.setFont(FONT_FIELD);
        tfExcel1.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(8, 12, 8, 12)
        ));

        JButton btnBrowse1 = btnOutline("浏览...");
        btnBrowse1.setIcon(SvgIconUtils.get("folder-open", 14, PRIMARY));
        btnBrowse1.addActionListener(e -> browseExcel(tfExcel1, excelFiles1));

        JPanel fileRow = new JPanel(new BorderLayout(10, 0));
        fileRow.setOpaque(false);
        fileRow.add(tfExcel1, BorderLayout.CENTER);
        fileRow.add(btnBrowse1, BorderLayout.EAST);

        JPanel fileCard = new JPanel(new BorderLayout(0, 8));
        fileCard.setBackground(CARD);
        fileCard.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(16, 18, 18, 18)
        ));
        fileCard.add(label("选择 Excel / CSV 文件（可多选）", FONT_BOLD, TEXT), BorderLayout.NORTH);
        fileCard.add(fileRow, BorderLayout.CENTER);

        panel.add(fileCard, gbc);

        gbc.gridy = 2;
        // 按钮行吸收剩余垂直空间但自身不拉伸（fill=NONE + anchor=SOUTH），按钮固定在底部；
        // 上方 Excel 卡片保持紧凑后，多余空间由本行兜底，按钮不会被顶到中间
        gbc.weighty = 1.0;
        gbc.fill = GridBagConstraints.NONE;
        gbc.anchor = GridBagConstraints.SOUTH;
        gbc.insets = new Insets(0, 0, 0, 0);

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        btnPanel.setOpaque(false);
        JButton btn = btnSolid("执行导入", PRIMARY, PRIMARY_H, true);
        btn.setIcon(SvgIconUtils.get("play", 16, Color.WHITE));
        btn.setFont(new Font("SansSerif", Font.BOLD, 16));
        btn.addActionListener(e -> runE2O());
        btnPanel.add(btn);
        panel.add(btnPanel, gbc);

        return panel;
    }

    // ---------- Tab5: Excel → GaussDB ----------
    private JPanel buildExcelGaussPanel() {
        JPanel panel = new JPanel(new GridBagLayout());
        panel.setBackground(BG);
        // 边距对齐 Tab1/Tab2（16,20,20,20），保持四页视觉一致
        panel.setBorder(BorderFactory.createEmptyBorder(16, 20, 20, 20));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.fill = GridBagConstraints.BOTH;
        gbc.weightx = 1.0;
        gbc.insets = new Insets(0, 0, 0, 0);

        gbc.gridy = 0;
        gbc.weighty = 0;
        gbc.insets = new Insets(0, 0, 8, 0);

        cmbETG_Gauss = new JComboBox<>();
        styleCombo(cmbETG_Gauss);
        JPanel dsCard = buildSelectorCard("目标 GaussDB 数据源", cmbETG_Gauss, "GAUSSDB");
        panel.add(dsCard, gbc);

        gbc.gridy = 1;
        // Excel 选择卡片行 weighty=0：保持紧凑（不吸收垂直空间），避免选择框被撑得过大
        gbc.weighty = 0;
        gbc.insets = new Insets(0, 0, 8, 0);

        tfExcel2 = new JTextField();
        tfExcel2.setEditable(false);
        tfExcel2.setBackground(INPUT_BG);
        tfExcel2.setFont(FONT_FIELD);
        tfExcel2.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(8, 12, 8, 12)
        ));

        JButton btnBrowse2 = btnOutline("浏览...");
        btnBrowse2.setIcon(SvgIconUtils.get("folder-open", 14, PRIMARY));
        btnBrowse2.addActionListener(e -> browseExcel(tfExcel2, excelFiles2));

        JPanel fileRow = new JPanel(new BorderLayout(10, 0));
        fileRow.setOpaque(false);
        fileRow.add(tfExcel2, BorderLayout.CENTER);
        fileRow.add(btnBrowse2, BorderLayout.EAST);

        JPanel fileCard = new JPanel(new BorderLayout(0, 8));
        fileCard.setBackground(CARD);
        fileCard.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(16, 18, 18, 18)
        ));
        fileCard.add(label("选择 Excel / CSV 文件（可多选）", FONT_BOLD, TEXT), BorderLayout.NORTH);
        fileCard.add(fileRow, BorderLayout.CENTER);

        panel.add(fileCard, gbc);

        gbc.gridy = 2;
        // 按钮行吸收剩余垂直空间但自身不拉伸（fill=NONE + anchor=SOUTH），按钮固定在底部；
        // 上方 Excel 卡片保持紧凑后，多余空间由本行兜底，按钮不会被顶到中间
        gbc.weighty = 1.0;
        gbc.fill = GridBagConstraints.NONE;
        gbc.anchor = GridBagConstraints.SOUTH;
        gbc.insets = new Insets(0, 0, 0, 0);

        JPanel btnPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 0));
        btnPanel.setOpaque(false);
        JButton btn = btnSolid("执行导入", PRIMARY, PRIMARY_H, true);
        btn.setIcon(SvgIconUtils.get("play", 16, Color.WHITE));
        btn.setFont(new Font("SansSerif", Font.BOLD, 16));
        btn.addActionListener(e -> runE2G());
        btnPanel.add(btn);
        panel.add(btnPanel, gbc);

        return panel;
    }

    // -------------------- 日志面板 --------------------
    private JPanel createLogPanel() {
        JPanel p = new JPanel(new BorderLayout(0, 6));
        p.setBackground(BG);
        p.setBorder(BorderFactory.createEmptyBorder(8, 16, 12, 16));
        // 200：执行日志默认更大（用户可拖动上方分隔条调整）。窗口由 initUI 的 JSplitPane 控制，
        // 小屏时可手动拖小日志让表映射输入框多显示；大屏时两者都够用。
        p.setPreferredSize(new Dimension(0, 200));
        p.setMinimumSize(new Dimension(0, 80));

        JPanel top = new JPanel(new BorderLayout());
        top.setOpaque(false);
        top.add(SvgIconUtils.labelWithFont("log", "执行日志", FONT_BOLD, TEXT), BorderLayout.WEST);

        btnStop = new JButton("终止任务");
        btnStop.setIcon(SvgIconUtils.get("stop", 14, Color.WHITE));
        btnStop.setText("终止任务");
        btnStop.setFont(FONT_BTN);
        btnStop.setBackground(DANGER);
        btnStop.setForeground(Color.WHITE);
        btnStop.setOpaque(true);
        btnStop.setBorderPainted(false);
        btnStop.setFocusPainted(false);
        btnStop.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        btnStop.setEnabled(false);
        btnStop.addActionListener(e -> stopCurrentTask());
        top.add(btnStop, BorderLayout.EAST);
        p.add(top, BorderLayout.NORTH);

        logArea = new JTextArea();
        logArea.setFont(FONT_LOG);
        logArea.setBackground(LOG_BG);
        logArea.setForeground(LOG_FG);
        logArea.setEditable(false);
        logArea.setLineWrap(true);
        logArea.setBorder(BorderFactory.createEmptyBorder(10, 12, 10, 12));
        JScrollPane sp = new JScrollPane(logArea);
        sp.setBorder(new LineBorder(BORDER, 1, true));
        sp.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_ALWAYS);
        p.add(sp, BorderLayout.CENTER);
        return p;
    }

    // -------------------- 辅助组件工厂 --------------------
    private JPanel buildSelectorCard(String title, JComboBox<String> cmb, String type) {
        JPanel card = new JPanel();
        card.setBackground(CARD);
        card.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(6, 16, 6, 16)
        ));
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 160));

        card.add(label(title, FONT_BOLD, TEXT));
        card.add(Box.createVerticalStrut(4));

        cmb.setAlignmentX(Component.LEFT_ALIGNMENT);
        cmb.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
        cmb.setPreferredSize(new Dimension(200, 32));
        card.add(cmb);
        card.add(Box.createVerticalStrut(4));

        JLabel summary = new JLabel(" ");
        summary.setFont(FONT_SMALL);
        summary.setForeground(TEXT_SEC);
        summary.setAlignmentX(Component.LEFT_ALIGNMENT);
        card.add(summary);

        cmb.addActionListener(e -> {
            String sel = (String) cmb.getSelectedItem();
            if (sel == null || sel.isEmpty()) {
                summary.setText(" ");
                return;
            }
            DataSource ds = findDataSource(sel);
            if (ds != null) {
                String url = ds.buildUrl();
                if (url.length() > 60) url = url.substring(0, 60) + "...";
                summary.setText("<html><font color=#8899AA>" + url + "  /  " + ds.getUser() + "</font></html>");
            } else {
                summary.setText(" ");
            }
        });
        return card;
    }

    private JButton btnSolid(String text, Color bg, Color hover, boolean wide) {
        JButton b = new JButton(text);
        b.setFont(FONT_BTN);
        b.setForeground(Color.WHITE);
        b.setBackground(bg);
        b.setOpaque(true);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        int padV = 12, padH = wide ? 36 : 24;
        b.setBorder(BorderFactory.createEmptyBorder(padV, padH, padV, padH));
        b.addMouseListener(new MouseAdapter() {
            public void mouseEntered(MouseEvent e) { b.setBackground(hover); }
            public void mouseExited(MouseEvent e)  { b.setBackground(bg); }
        });
        return b;
    }

    private JButton btnOutline(String text) {
        JButton b = new JButton(text);
        b.setFont(FONT_BTN);
        b.setForeground(PRIMARY);
        b.setBackground(Color.WHITE);
        b.setOpaque(true);
        b.setFocusPainted(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setBorder(new CompoundBorder(
            new LineBorder(PRIMARY, 1, true),
            new EmptyBorder(8, 18, 8, 18)
        ));
        b.addMouseListener(new MouseAdapter() {
            public void mouseEntered(MouseEvent e) { b.setBackground(new Color(238, 242, 255)); }
            public void mouseExited(MouseEvent e)  { b.setBackground(Color.WHITE); }
        });
        return b;
    }

    private JLabel label(String text, Font font, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(font);
        l.setForeground(color);
        return l;
    }

    private void styleCombo(JComboBox<String> cmb) {
        cmb.setFont(FONT_FIELD);
        cmb.setBackground(Color.WHITE);
        cmb.setBorder(new CompoundBorder(
            new LineBorder(BORDER, 1, true),
            new EmptyBorder(4, 8, 4, 8)
        ));
    }

    // -------------------- 数据源加载与查找 --------------------
    private void refreshAllCombos() {
        refreshCombo(cmbSrcOra,   "ORACLE");
        refreshCombo(cmbTgtGauss, "GAUSSDB");
        refreshCombo(cmbSrcMySQL, "MYSQL");
        refreshCombo(cmbTgtGaussM2G, "GAUSSDB");
        refreshCombo(cmbETO_Ora,  "ORACLE");
        refreshCombo(cmbETG_Gauss,"GAUSSDB");
        refreshCombo(cmbSrcGauss, "GAUSSDB");
        refreshCombo(cmbTgtOra,   "ORACLE");
    }

    private void refreshCombo(JComboBox<String> cmb, String type) {
        if (cmb == null) return;
        cmb.removeAllItems();
        cmb.addItem("");
        List<DataSource> sources = DataSourceStore.load();
        for (DataSource ds : sources) {
            if (ds.getType() != null && ds.getType().equalsIgnoreCase(type)) {
                cmb.addItem(ds.getName());
            }
        }
        if (cmb.getItemCount() > 1) {
            cmb.setSelectedIndex(1);
        }
    }

    private DataSource findDataSource(String name) {
        if (name == null || name.isEmpty()) return null;
        for (DataSource ds : DataSourceStore.load()) {
            if (ds.getName().equals(name)) return ds;
        }
        return null;
    }

    // -------------------- Excel / CSV 文件选择（支持多选） --------------------
    private void browseExcel(JTextField target, List<File> store) {
        JFileChooser fc = new JFileChooser();
        fc.setMultiSelectionEnabled(true);
        fc.setFileFilter(new javax.swing.filechooser.FileFilter() {
            public boolean accept(File f) {
                return f.isDirectory() || f.getName().toLowerCase().matches(".*\\.(xlsx|csv|txt|tsv)");
            }
            public String getDescription() { return "Excel / CSV (*.xlsx, *.csv, *.txt, *.tsv)"; }
        });
        fc.setCurrentDirectory(new File(System.getProperty("user.dir")));
        if (fc.showOpenDialog(this) == JFileChooser.APPROVE_OPTION) {
            File[] picks = fc.getSelectedFiles();
            if (picks == null || picks.length == 0) {
                File one = fc.getSelectedFile();
                if (one == null) return;
                picks = new File[]{one};
            }
            store.clear();
            Set<String> seen = new LinkedHashSet<>(); // 去重，保留选择顺序
            for (File f : picks) {
                if (f != null && seen.add(f.getAbsolutePath())) store.add(f);
            }
            showSelectedFiles(target, store);
        }
    }

    /** 多选回显：单文件显示完整路径；多文件显示个数 + 文件名，完整路径放 tooltip */
    private void showSelectedFiles(JTextField target, List<File> files) {
        if (files.isEmpty()) {
            target.setText("");
            target.setToolTipText(null);
            return;
        }
        if (files.size() == 1) {
            target.setText(files.get(0).getAbsolutePath());
            target.setToolTipText(null);
            return;
        }
        StringBuilder names = new StringBuilder();
        StringBuilder paths = new StringBuilder();
        for (int i = 0; i < files.size(); i++) {
            if (i > 0) {
                names.append("、");
                paths.append("<br>");
            }
            names.append(files.get(i).getName());
            paths.append(escapeHtml(files.get(i).getAbsolutePath()));
        }
        target.setText("共 " + files.size() + " 个文件：" + names);
        target.setToolTipText("<html>" + paths + "</html>");
    }

    private String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * 导入前的文件校验：非空、存在、不是 POI 读不了的旧版 .xls。
     * @return 校验通过返回 true，否则弹提示并返回 false
     */
    private boolean checkExcelFiles(List<File> files) {
        if (files.isEmpty()) {
            warn("请选择 Excel / CSV 文件");
            return false;
        }
        for (File f : files) {
            if (!f.exists()) {
                warn("文件不存在: " + f.getAbsolutePath());
                return false;
            }
            if (f.getName().toLowerCase().endsWith(".xls")) {
                warn("不支持旧版 .xls，请另存为 .xlsx 或 .csv 后再导入: " + f.getName());
                return false;
            }
        }
        return true;
    }

    // -------------------- 执行逻辑 --------------------
    private void runO2G() {
        DataSource src = getSelected(cmbSrcOra);
        DataSource tgt = getSelected(cmbTgtGauss);
        if (src == null || tgt == null) {
            warn("请选择有效的源端和目标端数据源");
            return;
        }
        String tableSpec = taTableMaps.getText().trim();
        if (tableSpec.isEmpty()) {
            warn("请输入表映射（如: TABLE1,TABLE2 或 OLD:NEW）");
            return;
        }
        List<String> cmd = buildCommand(
            "com.sunzh.sync.OracleToGaussDB",
            src.buildUrl(), src.getUser(), src.getPassword(),
            tgt.buildUrl(), tgt.getUser(), tgt.getPassword(),
            tableSpec
        );
        if (rbDataOverwrite.isSelected()) cmd.add("--overwrite");
        else if (rbAppend.isSelected()) cmd.add("--append");
        launchProcess(cmd);
    }

    private void runM2G() {
        DataSource src = getSelected(cmbSrcMySQL);
        DataSource tgt = getSelected(cmbTgtGaussM2G);
        if (src == null || tgt == null) {
            warn("请选择有效的源端和目标端数据源");
            return;
        }
        String tableSpec = taTableMapsM2G.getText().trim();
        if (tableSpec.isEmpty()) {
            warn("请输入表映射（如: TABLE1,TABLE2 或 OLD:NEW）");
            return;
        }
        List<String> cmd = buildCommand(
            "com.sunzh.sync.MySQLToGaussDB",
            src.buildUrl(), src.getUser(), src.getPassword(),
            tgt.buildUrl(), tgt.getUser(), tgt.getPassword(),
            tableSpec
        );
        if (rbDataOverwriteM2G.isSelected()) cmd.add("--overwrite");
        else if (rbAppendM2G.isSelected()) cmd.add("--append");
        launchProcess(cmd);
    }

    private void runG2O() {
        DataSource src = getSelected(cmbSrcGauss);
        DataSource tgt = getSelected(cmbTgtOra);
        if (src == null || tgt == null) {
            warn("请选择有效的源端和目标端数据源");
            return;
        }
        String tableSpec = taTableMapsG2O.getText().trim();
        if (tableSpec.isEmpty()) {
            warn("请输入表映射（如: TABLE1,TABLE2 或 OLD:NEW）");
            return;
        }
        List<String> cmd = buildCommand(
            "com.sunzh.sync.GaussDBToOracle",
            src.buildUrl(), src.getUser(), src.getPassword(),
            tgt.buildUrl(), tgt.getUser(), tgt.getPassword(),
            tableSpec
        );
        if (rbDataOverwriteG2O.isSelected()) cmd.add("--overwrite");
        else if (rbAppendG2O.isSelected()) cmd.add("--append");
        launchProcess(cmd);
    }

    private void runE2O() {
        DataSource tgt = getSelected(cmbETO_Ora);
        if (tgt == null) {
            warn("请选择目标 Oracle 数据源");
            return;
        }
        if (!checkExcelFiles(excelFiles1)) return;
        List<String> args = new ArrayList<>();
        args.add(tgt.buildUrl());
        args.add(tgt.getUser());
        args.add(tgt.getPassword());
        for (File f : excelFiles1) args.add(f.getAbsolutePath()); // 多文件：引擎逐个独立处理
        launchProcess(buildCommand("com.sunzh.sync.ExcelToOracle", args.toArray(new String[0])));
    }

    private void runE2G() {
        DataSource tgt = getSelected(cmbETG_Gauss);
        if (tgt == null) {
            warn("请选择目标 GaussDB 数据源");
            return;
        }
        if (!checkExcelFiles(excelFiles2)) return;
        List<String> args = new ArrayList<>();
        args.add(tgt.buildUrl());
        args.add(tgt.getUser());
        args.add(tgt.getPassword());
        for (File f : excelFiles2) args.add(f.getAbsolutePath()); // 多文件：引擎逐个独立处理
        launchProcess(buildCommand("com.sunzh.sync.ExcelToGaussDB", args.toArray(new String[0])));
    }

    private DataSource getSelected(JComboBox<String> cmb) {
        String name = (String) cmb.getSelectedItem();
        return findDataSource(name);
    }

    private List<String> buildCommand(String mainClass, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("java");
        // 关键：强制子进程 JVM 用 UTF-8 输出（Windows 中文系统默认 GBK，否则父进程按 UTF-8
        // 读取其 System.out 时会中文乱码）
        cmd.add("-Dfile.encoding=UTF-8");
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(mainClass);
        cmd.addAll(Arrays.asList(args));
        return cmd;
    }

    // -------------------- 启动子进程 --------------------
    private void launchProcess(List<String> cmd) {
        if (currentWorker != null && !currentWorker.isDone()) {
            appendLog("[WARN] 已有任务在运行，请等待完成或终止后再启动", LOG_INFO);
            return;
        }

        appendLog("══════════════════════════════════════════════════", LOG_INFO);
        appendLog("  >>> " + String.join(" ", cmd), LOG_INFO);
        appendLog("  >>> " + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")), LOG_INFO);
        appendLog("══════════════════════════════════════════════════", LOG_INFO);

        btnStop.setEnabled(true);

        currentWorker = new SwingWorker<Integer, String>() {
            @Override
            protected Integer doInBackground() throws Exception {
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.redirectErrorStream(true);
                currentProcess = pb.start();
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(currentProcess.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        if (isCancelled()) break;
                        publish(line);
                    }
                }
                return currentProcess.waitFor();
            }
            @Override
            protected void process(List<String> chunks) {
                for (String line : chunks) {
                    Color c = LOG_FG;
                    if (line.contains("ERROR") || line.contains("error"))       c = LOG_ERR;
                    else if (line.contains("WARN") || line.contains("WARNING")) c = WARN;
                    else if (line.contains("成功") || line.contains("完成"))     c = LOG_OK;
                    else if (line.contains(">>>"))                              c = LOG_INFO;
                    appendLog(line, c);
                }
            }
            @Override
            protected void done() {
                btnStop.setEnabled(false);
                currentWorker = null;
                currentProcess = null;
                try {
                    int ec = get();
                    Color c = ec == 0 ? LOG_OK : LOG_ERR;
                    appendLog("──────────────────────────────────────────────────", LOG_INFO);
                    appendLog("  " + (ec == 0 ? "[成功] 完成 (exit=0)" : "[失败] 退出 (exit=" + ec + ")"), c);
                    appendLog("──────────────────────────────────────────────────", LOG_INFO);
                } catch (CancellationException | InterruptedException e) {
                    appendLog("[INFO] 任务已终止", LOG_INFO);
                } catch (ExecutionException e) {
                    appendLog("[ERROR] " + e.getCause().getMessage(), LOG_ERR);
                }
            }
        };
        currentWorker.execute();
    }

    private void stopCurrentTask() {
        if (currentProcess != null && currentProcess.isAlive()) {
            currentProcess.destroyForcibly();
        }
        if (currentWorker != null && !currentWorker.isDone()) {
            currentWorker.cancel(true);
        }
        appendLog("[INFO] 任务已终止", LOG_INFO);
    }

    // -------------------- 日志 --------------------
    private void appendLog(String msg, Color c) {
        SwingUtilities.invokeLater(() -> {
            fullLog.append(msg).append('\n');
            if (fullLog.length() > MAX_LOG_CHARS) {
                int cut = fullLog.indexOf("\n", fullLog.length() - MAX_LOG_CHARS);
                if (cut > 0) fullLog.delete(0, cut + 1);
            }
            logArea.append(msg + "\n");
            if (logArea.getLineCount() > 5000) {
                try {
                    int end = logArea.getLineEndOffset(logArea.getLineCount() - 5000);
                    logArea.replaceRange("", 0, end);
                } catch (Exception ignored) {}
            }
        });
    }

    private void styleLogAction(JButton b) {
        b.setFont(FONT_SMALL);
        b.setForeground(PRIMARY);
        b.setBorderPainted(false);
        b.setContentAreaFilled(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
    }

    /** 把本次执行日志导出为独立的 UTF-8 文件；界面只显示最近 5000 行，这里导出的是全量。 */
    private void exportLog() {
        String content = fullLog.length() > 0 ? fullLog.toString() : logArea.getText();
        if (content.trim().isEmpty()) {
            warn("当前没有可导出的日志");
            return;
        }

        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("导出执行日志");
        chooser.setSelectedFile(new File("数据同步日志_"
                + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")) + ".log"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;

        File file = chooser.getSelectedFile();
        String lower = file.getName().toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".log") && !lower.endsWith(".txt")) {
            file = new File(file.getParentFile(), file.getName() + ".log");
        }
        try {
            Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
            JOptionPane.showMessageDialog(this, "日志已导出:\n" + file.getAbsolutePath());
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "导出失败: " + e.getMessage(), "错误", JOptionPane.ERROR_MESSAGE);
        }
    }

    private void warn(String msg) {
        JOptionPane.showMessageDialog(dialogParent(), msg);
    }

    @Override
    public void refresh() {
        refreshAllCombos();
        loadSyncTables();
    }
}