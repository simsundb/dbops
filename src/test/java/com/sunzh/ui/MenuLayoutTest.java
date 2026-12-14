package com.sunzh.ui;

import org.junit.Assert;
import org.junit.Test;

import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JSeparator;
import javax.swing.SwingUtilities;

/**
 * 菜单条在「隐藏部分功能」后的收尾逻辑：
 * 隐藏项会让原本用于分组的 JSeparator 落到开头/结尾或连续出现，必须清理干净。
 */
public class MenuLayoutTest {

    @Test
    public void removesLeadingTrailingAndDuplicateSeparators() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JMenu menu = new JMenu("功能");
            JMenuItem a = new JMenuItem("a");
            JMenuItem b = new JMenuItem("b");
            menu.addSeparator();      // 开头（如 数据源 被隐藏后遗留）
            menu.add(a);
            menu.addSeparator();
            menu.addSeparator();      // 连续
            menu.add(b);
            menu.addSeparator();      // 结尾（如 数据质量 被隐藏后遗留）
            menu.addSeparator();

            MainFrame.tidySeparators(menu);

            Assert.assertEquals("只应剩 a、分隔符、b", 3, menu.getItemCount());
            Assert.assertSame(a, menu.getItem(0));
            Assert.assertTrue(menu.getMenuComponent(1) instanceof JSeparator);
            Assert.assertSame(b, menu.getItem(2));
        });
    }

    @Test
    public void leavesCleanMenuUntouchedAndHandlesEmptyMenu() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            JMenu m = new JMenu("功能");
            JMenuItem a = new JMenuItem("a");
            m.add(a);
            MainFrame.tidySeparators(m);
            Assert.assertEquals(1, m.getItemCount());
            Assert.assertSame(a, m.getItem(0));

            JMenu empty = new JMenu("空");
            empty.addSeparator();
            MainFrame.tidySeparators(empty);
            Assert.assertEquals("全是分隔符的菜单要被清空，外层据此隐藏整个菜单", 0, empty.getItemCount());
        });
    }
}
