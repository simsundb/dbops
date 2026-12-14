package com.sunzh.ui.dialogs;

import com.sunzh.ui.BaseDialog;
import com.sunzh.ui.HomeFeatures;
import com.sunzh.ui.HomeMenuSettings;
import com.sunzh.ui.components.CustomButton;
import com.sunzh.ui.components.FeatureRingPanel;
import com.sunzh.utils.ThemeUtils;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 系统设置对话框。
 *
 * <p>目前提供「功能菜单显示」：勾选的功能显示在首页圆环与「功能」菜单里，
 * 取消勾选的从这两处同时隐藏（功能实现保留，随时可重新勾选）。配置存
 * {@code conf/home_menus.json}。</p>
 */
public class SettingsDialog extends BaseDialog {

    /** 保存成功后通知主窗口重建首页；可为 null。 */
    private final Runnable onSaved;

    // BaseDialog 的构造器会先回调 initUI()，子类字段初始化器还没执行，
    // 所以这两个字段必须在 initUI() 里赋值，不能靠声明处初始化。
    private Map<String, JCheckBox> checks;
    private HomeMenuSettings settings;

    public SettingsDialog(JFrame owner, Runnable onSaved) {
        super(owner, "系统设置", "settings");
        this.onSaved = onSaved;
    }

    @Override
    protected void initUI() {
        settings = HomeMenuSettings.loadDefault();
        checks = new LinkedHashMap<>();

        mainContentPanel.setLayout(new BorderLayout(0, 14));
        mainContentPanel.setOpaque(true);
        mainContentPanel.setBackground(ThemeUtils.COLOR_BG);
        mainContentPanel.setBorder(new EmptyBorder(18, 24, 18, 24));

        mainContentPanel.add(buildHeader(), BorderLayout.NORTH);
        mainContentPanel.add(buildMenuList(), BorderLayout.CENTER);
        mainContentPanel.add(buildButtons(), BorderLayout.SOUTH);
    }

    private JPanel buildHeader() {
        JPanel header = new JPanel(new BorderLayout(0, 6));
        header.setOpaque(false);

        JLabel title = new JLabel("功能菜单显示");
        title.setFont(ThemeUtils.FONT_SUBTITLE);
        title.setForeground(ThemeUtils.COLOR_TEXT);

        JLabel hint = new JLabel("<html>勾选的功能显示在首页圆环和「功能」菜单里；取消勾选的从这两处隐藏"
                + "（功能本身保留，随时可以再勾选回来）。修改后点「保存」生效。</html>");
        hint.setFont(ThemeUtils.FONT_SMALL);
        hint.setForeground(ThemeUtils.COLOR_TEXT_HINT);

        header.add(title, BorderLayout.NORTH);
        header.add(hint, BorderLayout.CENTER);
        return header;
    }

    private JScrollPane buildMenuList() {
        JPanel list = new JPanel(new GridBagLayout());
        list.setBackground(ThemeUtils.COLOR_BG_CARD);
        list.setBorder(new EmptyBorder(12, 18, 12, 18));

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = 0;
        gbc.weightx = 1.0;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.anchor = GridBagConstraints.WEST;
        gbc.insets = new Insets(0, 0, 2, 0);

        int row = 0;
        for (FeatureRingPanel.Item item : HomeFeatures.ALL) {
            JCheckBox cb = new JCheckBox(item.title);
            cb.setFont(ThemeUtils.FONT_NORMAL);
            cb.setForeground(ThemeUtils.COLOR_TEXT);
            cb.setOpaque(false);
            cb.setSelected(!settings.isHidden(item.title));
            checks.put(item.title, cb);

            JLabel desc = new JLabel(item.desc);
            desc.setFont(ThemeUtils.FONT_SMALL);
            desc.setForeground(ThemeUtils.COLOR_TEXT_HINT);
            desc.setBorder(new EmptyBorder(0, 10, 0, 0));

            JPanel line = new JPanel(new BorderLayout());
            line.setOpaque(false);
            line.add(cb, BorderLayout.WEST);
            line.add(desc, BorderLayout.CENTER);

            gbc.gridy = row++;
            list.add(line, gbc);
        }

        JScrollPane sp = new JScrollPane(list);
        sp.setBorder(BorderFactory.createLineBorder(ThemeUtils.COLOR_BORDER));
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.getVerticalScrollBar().setUnitIncrement(16);
        return sp;
    }

    private JPanel buildButtons() {
        JPanel bar = new JPanel(new BorderLayout());
        bar.setOpaque(false);

        CustomButton reset = new CustomButton("恢复默认", ThemeUtils.COLOR_SECONDARY);
        reset.addActionListener(e -> applyHidden(HomeFeatures.DEFAULT_HIDDEN));
        bar.add(reset, BorderLayout.WEST);

        JPanel right = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        right.setOpaque(false);

        JButton cancel = new JButton("取消");
        cancel.setFont(ThemeUtils.FONT_NORMAL);
        cancel.setFocusPainted(false);
        cancel.addActionListener(e -> dispose());

        CustomButton save = new CustomButton("保存", ThemeUtils.COLOR_PRIMARY);
        save.addActionListener(e -> save());

        right.add(cancel);
        right.add(save);
        bar.add(right, BorderLayout.EAST);
        return bar;
    }

    /** 按隐藏集合刷新复选框（「恢复默认」用，不立即落盘）。 */
    private void applyHidden(Set<String> hidden) {
        for (Map.Entry<String, JCheckBox> entry : checks.entrySet()) {
            entry.getValue().setSelected(!hidden.contains(entry.getKey()));
        }
    }

    private void save() {
        List<String> visibleTitles = new ArrayList<>();
        for (Map.Entry<String, JCheckBox> entry : checks.entrySet()) {
            if (entry.getValue().isSelected()) {
                visibleTitles.add(entry.getKey());
            }
        }
        settings.setVisible(visibleTitles);
        if (!settings.save()) {
            // 保存失败就别关窗口，否则用户会以为已经生效
            JOptionPane.showMessageDialog(this,
                    "配置保存失败，请检查 conf 目录是否可写。",
                    "保存失败", JOptionPane.WARNING_MESSAGE);
            return;
        }
        if (onSaved != null) {
            onSaved.run();
        }
        dispose();
    }
}
