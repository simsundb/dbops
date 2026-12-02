package com.sunzh.ui.components;

import com.sunzh.utils.SvgIconUtils;
import com.sunzh.utils.ThemeUtils;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.geom.Arc2D;
import java.util.List;
import java.util.function.Consumer;

/**
 * 首页功能圆环：每个功能占一个饼图扇区，点击扇区直接打开功能。
 *
 * <p>菜单数量增加时扇区角度自动变小，图标尺寸、字号随之缩小；
 * 扇区过窄时只显示图标，悬停后名称和说明显示在圆心。</p>
 */
public class FeatureRingPanel extends JPanel {

    /** 一个功能项。 */
    public static final class Item {
        public final String icon;
        public final String title;
        public final String desc;

        public Item(String icon, String title, String desc) {
            this.icon = icon;
            this.title = title;
            this.desc = desc;
        }
    }

    /** 扇区配色：以主题蓝为主，深浅交替，便于区分相邻扇区。 */
    private static final Color[] SECTOR_COLORS = {
            new Color(52, 84, 152),    // primary
            new Color(84, 114, 184),   // primary light
            new Color(70, 106, 168),
            new Color(38, 62, 116),    // primary dark
            new Color(96, 128, 196),
            new Color(58, 96, 150)
    };

    private final List<Item> items;
    private final Consumer<Item> onSelect;
    private int hoverIndex = -1;

    public FeatureRingPanel(List<Item> items, Consumer<Item> onSelect) {
        this.items = items;
        this.onSelect = onSelect;
        setOpaque(false);
        setToolTipText("");   // 打开自定义 tooltip
        addMouseMotionListener(new MouseMotionAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                updateHover(e.getPoint());
            }
        });
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                int idx = indexAt(e.getPoint());
                if (idx >= 0) onSelect.accept(items.get(idx));
            }
            @Override
            public void mouseExited(MouseEvent e) {
                if (hoverIndex != -1) {
                    hoverIndex = -1;
                    setCursor(Cursor.getDefaultCursor());
                    repaint();
                }
            }
        });
    }

    @Override
    public String getToolTipText(MouseEvent e) {
        int idx = indexAt(e.getPoint());
        return idx >= 0 ? items.get(idx).desc : null;
    }

    private void updateHover(Point p) {
        int idx = indexAt(p);
        if (idx != hoverIndex) {
            hoverIndex = idx;
            setCursor(idx >= 0 ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
            repaint();
        }
    }

    /** 根据点击位置换算扇区序号；圆环内圆或圆外返回 -1。 */
    private int indexAt(Point p) {
        if (items.isEmpty()) return -1;
        Geometry geo = geometry();
        double dx = p.x - geo.cx;
        double dy = geo.cy - p.y;
        double dist = Math.sqrt(dx * dx + dy * dy);
        if (dist < geo.inner || dist > geo.outer) return -1;

        double angle = Math.toDegrees(Math.atan2(dy, dx));   // 右侧 0°，上方 90°
        double rel = (90 - angle + 360) % 360;               // 从正上方顺时针
        double arc = 360.0 / items.size();
        return Math.min((int) (rel / arc), items.size() - 1);
    }

    private Geometry geometry() {
        int w = getWidth(), h = getHeight();
        int outer = (int) (Math.min(w, h) * 0.46);
        outer = Math.min(outer, 300);
        int inner = (int) (outer * 0.54);
        return new Geometry(w / 2, h / 2, inner, outer);
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (items.isEmpty()) return;

        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        Geometry geo = geometry();
        if (geo.outer < 60) {
            g2.dispose();
            return;
        }
        int n = items.size();
        double arc = 360.0 / n;

        // 0) 背景装饰：柔光、虚线环、角落水印图标
        drawBackdrop(g2, geo);

        // 1) 扇区
        for (int i = 0; i < n; i++) {
            double start = 90 - i * arc;
            g2.setColor(SECTOR_COLORS[i % SECTOR_COLORS.length]);
            g2.fill(new Arc2D.Double(geo.cx - geo.outer, geo.cy - geo.outer,
                    geo.outer * 2, geo.outer * 2, start, -arc, Arc2D.PIE));
        }

        // 1.5) 扇区分隔线
        g2.setColor(new Color(255, 255, 255, 95));
        g2.setStroke(new BasicStroke(1.2f));
        for (int i = 0; i < n; i++) {
            double a = Math.toRadians(90 - i * arc);
            int x1 = (int) Math.round(geo.cx + Math.cos(a) * geo.inner);
            int y1 = (int) Math.round(geo.cy - Math.sin(a) * geo.inner);
            int x2 = (int) Math.round(geo.cx + Math.cos(a) * geo.outer);
            int y2 = (int) Math.round(geo.cy - Math.sin(a) * geo.outer);
            g2.drawLine(x1, y1, x2, y2);
        }

        // 2) 悬停高亮
        if (hoverIndex >= 0) {
            double start = 90 - hoverIndex * arc;
            g2.setColor(new Color(255, 255, 255, 62));
            g2.fill(new Arc2D.Double(geo.cx - geo.outer, geo.cy - geo.outer,
                    geo.outer * 2, geo.outer * 2, start, -arc, Arc2D.PIE));
            g2.setColor(new Color(255, 255, 255, 200));
            g2.setStroke(new BasicStroke(2f));
            g2.draw(new Arc2D.Double(geo.cx - geo.outer, geo.cy - geo.outer,
                    geo.outer * 2, geo.outer * 2, start, -arc, Arc2D.PIE));
        }

        // 3) 圆心留白
        int innerD = geo.inner * 2;
        g2.setColor(new Color(255, 255, 255, 246));
        g2.fillOval(geo.cx - geo.inner, geo.cy - geo.inner, innerD, innerD);
        g2.setColor(ThemeUtils.COLOR_BORDER);
        g2.setStroke(new BasicStroke(1f));
        g2.drawOval(geo.cx - geo.inner, geo.cy - geo.inner, innerD, innerD);

        // 4) 圆心图标 + 文字（悬停时换成对应功能的图标）
        ImageIcon centerIcon = SvgIconUtils.get(
                hoverIndex >= 0 ? items.get(hoverIndex).icon : "database",
                34, ThemeUtils.COLOR_PRIMARY);
        centerIcon.paintIcon(this, g2, geo.cx - 17, geo.cy - 72);
        drawCenterText(g2, geo);

        // 5) 扇区内容（图标 + 名称）
        int midR = geo.inner + (geo.outer - geo.inner) / 2;
        double arcPx = 2 * Math.PI * midR * arc / 360.0;      // 扇区在图标半径处的弧长
        int iconSize = clamp((int) (arcPx * 0.20), 12, 30);
        int fontSize = clamp((int) (arcPx / 4.6), 9, 15);
        boolean showTitle = arcPx >= 62;

        for (int i = 0; i < n; i++) {
            double midDeg = 90 - (i + 0.5) * arc;
            double rad = Math.toRadians(midDeg);
            int x = (int) Math.round(geo.cx + Math.cos(rad) * midR);
            int y = (int) Math.round(geo.cy - Math.sin(rad) * midR);

            ImageIcon icon = SvgIconUtils.get(items.get(i).icon, iconSize, Color.WHITE);
            int iconY = y - iconSize / 2 - (showTitle ? 6 : 0);
            icon.paintIcon(this, g2, x - iconSize / 2, iconY);

            if (showTitle) {
                g2.setFont(new Font("Microsoft YaHei", Font.BOLD, fontSize));
                String text = fitText(g2, items.get(i).title, (int) (arcPx - 8));
                FontMetrics fm = g2.getFontMetrics();
                int tx = x - fm.stringWidth(text) / 2;
                int ty = iconY + iconSize + fm.getAscent() + 2;
                g2.setColor(new Color(0, 0, 0, 70));   // 轻微阴影，浅色扇区上也清晰
                g2.drawString(text, tx + 1, ty + 1);
                g2.setColor(Color.WHITE);
                g2.drawString(text, tx, ty);
            }
        }

        g2.dispose();
    }

    /** 首页背景装饰：柔和光晕 + 虚线装饰环 + 角落水印图标，避免画面过于空。 */
    private void drawBackdrop(Graphics2D g2, Geometry geo) {
        // 柔光
        for (int i = 9; i >= 1; i--) {
            g2.setColor(new Color(52, 84, 152, 4));
            g2.fillOval(geo.cx - geo.outer - i, geo.cy - geo.outer - i + 5,
                    (geo.outer + i) * 2, (geo.outer + i) * 2);
        }
        // 虚线装饰环
        int r = geo.outer + 22;
        g2.setColor(new Color(52, 84, 152, 42));
        g2.setStroke(new BasicStroke(1f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND,
                1f, new float[]{5f, 7f}, 0f));
        g2.drawOval(geo.cx - r, geo.cy - r, r * 2, r * 2);

        // 四角水印图标
        int w = getWidth(), h = getHeight();
        drawWatermark(g2, "db-cluster", 112, 78, 80);
        drawWatermark(g2, "cloud-network", 104, w - 90, 78);
        drawWatermark(g2, "db-migrate", 96, 88, h - 76);
        drawWatermark(g2, "chart-donut", 104, w - 94, h - 76);
    }

    private void drawWatermark(Graphics2D g2, String iconName, int size, int x, int y) {
        ImageIcon icon = SvgIconUtils.get(iconName, size, new Color(52, 84, 152, 24));
        icon.paintIcon(this, g2, x - size / 2, y - size / 2);
    }

    private void drawCenterText(Graphics2D g2, Geometry geo) {
        int cx = geo.cx, cy = geo.cy;
        int maxWidth = (int) (geo.inner * 1.7);

        if (hoverIndex >= 0) {
            Item item = items.get(hoverIndex);
            g2.setFont(new Font("Microsoft YaHei", Font.BOLD, 19));
            g2.setColor(ThemeUtils.COLOR_TEXT);
            drawCentered(g2, item.title, cx, cy - 6, maxWidth);
            g2.setFont(new Font("Microsoft YaHei", Font.PLAIN, 12));
            g2.setColor(ThemeUtils.COLOR_TEXT_SECONDARY);
            drawCentered(g2, item.desc, cx, cy + 20, maxWidth);
            g2.setFont(new Font("Microsoft YaHei", Font.PLAIN, 11));
            g2.setColor(ThemeUtils.COLOR_PRIMARY);
            drawCentered(g2, "点击进入", cx, cy + 46, maxWidth);
        } else {
            g2.setFont(new Font("Microsoft YaHei", Font.BOLD, 20));
            g2.setColor(ThemeUtils.COLOR_TEXT);
            drawCentered(g2, "资源管控中心", cx, cy - 6, maxWidth);
            g2.setFont(new Font("Microsoft YaHei", Font.PLAIN, 12));
            g2.setColor(ThemeUtils.COLOR_TEXT_SECONDARY);
            drawCentered(g2, "共 " + items.size() + " 项功能", cx, cy + 20, maxWidth);
            g2.setFont(new Font("Microsoft YaHei", Font.PLAIN, 11));
            g2.setColor(ThemeUtils.COLOR_TEXT_HINT);
            drawCentered(g2, "点击扇区打开", cx, cy + 46, maxWidth);
        }
    }

    private static void drawCentered(Graphics2D g2, String text, int cx, int baseline, int maxWidth) {
        FontMetrics fm = g2.getFontMetrics();
        String shown = text;
        while (shown.length() > 1 && fm.stringWidth(shown) > maxWidth) {
            shown = shown.substring(0, shown.length() - 1);
        }
        if (!shown.equals(text) && shown.length() > 2) shown = shown.substring(0, shown.length() - 1) + "…";
        g2.drawString(shown, cx - fm.stringWidth(shown) / 2, baseline);
    }

    private static String fitText(Graphics2D g2, String text, int maxWidth) {
        FontMetrics fm = g2.getFontMetrics();
        if (fm.stringWidth(text) <= maxWidth) return text;
        String t = text;
        while (t.length() > 1 && fm.stringWidth(t + "…") > maxWidth) {
            t = t.substring(0, t.length() - 1);
        }
        return t + "…";
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static final class Geometry {
        final int cx, cy, inner, outer;

        Geometry(int cx, int cy, int inner, int outer) {
            this.cx = cx;
            this.cy = cy;
            this.inner = inner;
            this.outer = outer;
        }
    }
}
