// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import javax.swing.JComponent;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.UIManager;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.TransportNameFormat;
import org.openstreetmap.josm.plugins.pt_assistant.network.DirectedWay;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineInfo;
import org.openstreetmap.josm.plugins.pt_assistant.network.PtStop;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.I18n;

/**
 * Draws a {@link RouteStrip}: the trip's ways as a column of bars travelled bottom to top, the stops beside them on
 * the side where passengers wait (right for right-hand traffic, left for left-hand traffic).
 */
public final class RouteStripPanel extends JComponent implements Scrollable {

    private static final int WIDTH = 760;
    private static final int BAR_OFFSET = 330;
    private static final int ROW_MIN = 34;
    private static final int STOP_SPACING = 30;
    private static final int BADGE_HEIGHT = 16;
    private static final int MARGIN = 14;
    private static final Color GAP = new Color(0xD32F2F);
    private static final Color SELECTION = new Color(0x2196F3);

    private RouteStrip strip;
    private final List<Rectangle> rowBounds = new ArrayList<>();
    private final List<Rectangle> stopBounds = new ArrayList<>();
    /** per row: the way label to draw, or null when the row continues the same street within the same segment */
    private final List<String> rowLabels = new ArrayList<>();
    /** per row with a label: how many rows its street runs over */
    private final List<Integer> rowRuns = new ArrayList<>();
    private Object selected;
    private Consumer<Object> selectionListener = s -> { };
    private Consumer<Object> activationListener = s -> { };
    private Consumer<OsmPrimitive> hoverListener = p -> { };

    public RouteStripPanel() {
        setOpaque(true);
        setBackground(UIManager.getColor("Panel.background"));
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                Object hit = hit(e.getX(), e.getY());
                setSelected(hit);
                selectionListener.accept(hit);
                if (e.getClickCount() == 2 && hit != null) {
                    activationListener.accept(hit);
                }
                requestFocusInWindow();
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                Object hit = hit(e.getX(), e.getY());
                hoverListener.accept(primitiveOf(hit));
                setToolTipText(tooltip(hit));
            }

            @Override
            public void mouseExited(MouseEvent e) {
                hoverListener.accept(null);
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
        setFocusable(true);
    }

    /** Shows a strip; keeps the selection when the same way or stop is still there. */
    public void setStrip(RouteStrip strip) {
        Object previous = selected;
        this.strip = strip;
        layoutStrip();
        selected = rematch(previous);
        revalidate();
        repaint();
    }

    public RouteStrip strip() {
        return strip;
    }

    /**
     * Sets the listener that is told which row or stop is selected.
     *
     * @param listener receives the selected {@link RouteStrip.Row}, {@link RouteStrip.StopMark} or null
     */
    public void onSelection(Consumer<Object> listener) {
        this.selectionListener = listener;
    }

    /**
     * Sets the listener that is told which row or stop is double-clicked.
     *
     * @param listener receives a double-clicked row or stop
     */
    public void onActivation(Consumer<Object> listener) {
        this.activationListener = listener;
    }

    /**
     * Sets the listener that is told which way or stop is hovered.
     *
     * @param listener receives the hovered way or stop primitive, or null
     */
    public void onHover(Consumer<OsmPrimitive> listener) {
        this.hoverListener = listener;
    }

    public Object selected() {
        return selected;
    }

    public void setSelected(Object item) {
        selected = item;
        repaint();
    }

    /** Selects and scrolls to the row of a way or the mark of a stop. */
    public void reveal(Object item) {
        setSelected(item);
        Rectangle r = boundsOf(item);
        if (r != null) {
            scrollRectToVisible(new Rectangle(r.x, r.y - 40, r.width, r.height + 80));
        }
    }

    static OsmPrimitive primitiveOf(Object item) {
        if (item instanceof RouteStrip.Row row) {
            return row.way().way().way();
        }
        if (item instanceof RouteStrip.StopMark mark) {
            return mark.visit().stop().primitive();
        }
        return null;
    }

    private Object rematch(Object previous) {
        if (strip == null || previous == null) {
            return null;
        }
        if (previous instanceof RouteStrip.Row row) {
            int index = row.index();
            List<RouteStrip.Row> rows = strip.rows();
            if (index < rows.size() && rows.get(index).way().way().way() == row.way().way().way()) {
                return rows.get(index);
            }
            int found = strip.rowOf(row.way().way().way());
            return found >= 0 ? rows.get(found) : null;
        }
        if (previous instanceof RouteStrip.StopMark mark) {
            return strip.markOf(mark.visit().stop().primitive());
        }
        return null;
    }

    // ------------------------------------------------------------------ layout

    private int totalHeight;

    private int barX() {
        return strip != null && strip.leftHand() ? WIDTH - BAR_OFFSET : BAR_OFFSET;
    }

    private void layoutStrip() {
        rowBounds.clear();
        stopBounds.clear();
        if (strip == null) {
            totalHeight = 0;
            return;
        }
        List<RouteStrip.Row> rows = strip.rows();
        int[] heights = new int[rows.size()];
        int sum = 0;
        for (int i = 0; i < rows.size(); i++) {
            RouteStrip.Row row = rows.get(i);
            int h = Math.max(ROW_MIN, row.stops().size() * STOP_SPACING + 8);
            if (row.segmentStart()) {
                h += BADGE_HEIGHT + 4;
            }
            heights[i] = h;
            sum += h;
        }
        totalHeight = sum + 2 * MARGIN;
        int bottom = totalHeight - MARGIN;
        for (int i = 0; i < rows.size(); i++) {
            Rectangle r = new Rectangle(0, bottom - heights[i], WIDTH, heights[i]);
            rowBounds.add(r);
            bottom -= heights[i];
        }
        for (RouteStrip.StopMark mark : strip.marks()) {
            stopBounds.add(stopRect(mark));
        }
        rowLabels.clear();
        rowRuns.clear();
        for (int i = 0; i < rows.size(); i++) {
            String label = wayLabel(rows.get(i));
            int run = 1;
            while (i + run < rows.size() && !rows.get(i + run).segmentStart() && !rows.get(i + run).gapBefore()
                && label.equals(wayLabel(rows.get(i + run)))) {
                run++;
            }
            rowLabels.add(run > 1 ? label + "  ×" + run : label);
            rowRuns.add(run);
            for (int k = 1; k < run; k++) {
                rowLabels.add(null);
                rowRuns.add(0);
            }
            i += run - 1;
        }
    }

    /** Returns the index of the last row of the bundle segment that starts at row {@code start}. */
    private int segmentEnd(int start) {
        List<RouteStrip.Row> rows = strip.rows();
        int end = start;
        while (end + 1 < rows.size() && !rows.get(end + 1).segmentStart() && !rows.get(end + 1).gapBefore()) {
            end++;
        }
        return end;
    }

    /** The y of a stop's marker on the bar: the fraction along the way, from the bottom of the row upwards. */
    private int markerY(RouteStrip.StopMark mark) {
        Rectangle r = rowBounds.get(mark.row());
        int top = r.y + (strip.rows().get(mark.row()).segmentStart() ? BADGE_HEIGHT + 4 : 0);
        double f = Math.max(0, Math.min(1, mark.fraction()));
        return (int) Math.round(r.y + r.height - f * (r.y + r.height - top));
    }

    /** Label positions: stacked upwards so that stops on the same way do not overlap. */
    private Rectangle stopRect(RouteStrip.StopMark mark) {
        RouteStrip.Row row = strip.rows().get(mark.row());
        int order = row.stops().indexOf(mark);
        Rectangle r = rowBounds.get(mark.row());
        int labelBottom = r.y + r.height - 4 - order * STOP_SPACING;
        int y = Math.min(labelBottom - STOP_SPACING + 4, markerY(mark) - STOP_SPACING / 2);
        y = Math.max(y, r.y + (row.segmentStart() ? BADGE_HEIGHT + 4 : 0));
        int x = strip.leftHand() ? MARGIN : barX() + 28;
        return new Rectangle(x, y, WIDTH - BAR_OFFSET - 40 - MARGIN, STOP_SPACING - 4);
    }

    private Rectangle boundsOf(Object item) {
        if (item instanceof RouteStrip.Row row && row.index() < rowBounds.size()) {
            return rowBounds.get(row.index());
        }
        if (item instanceof RouteStrip.StopMark mark) {
            int i = strip.marks().indexOf(mark);
            return i >= 0 && i < stopBounds.size() ? stopBounds.get(i) : null;
        }
        return null;
    }

    private Object hit(int x, int y) {
        if (strip == null) {
            return null;
        }
        for (int i = 0; i < stopBounds.size(); i++) {
            if (stopBounds.get(i).contains(x, y)) {
                return strip.marks().get(i);
            }
        }
        for (int i = 0; i < rowBounds.size(); i++) {
            if (rowBounds.get(i).contains(x, y)) {
                return strip.rows().get(i);
            }
        }
        return null;
    }

    private static final BasicStroke STROKE_GAP = new BasicStroke(
        2f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {4f, 3f}, 0f);
    private static final BasicStroke STROKE_THIN = new BasicStroke(1f);
    private static final Color SELECTION_FILL = new Color(SELECTION.getRed(), SELECTION.getGreen(), SELECTION.getBlue(), 40);

    private static String escapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String tooltip(Object hit) {
        if (hit instanceof RouteStrip.Row row) {
            List<LineInfo> lines = row.way().segment().lines();
            return "<html>" + escapeHtml(wayLabel(row)) + "<br>"
                + escapeHtml(I18n.trn("bundle segment of {0} way, {1} m", "bundle segment of {0} ways, {1} m",
                    row.way().segment().ways().size(), row.way().segment().ways().size(),
                    String.format(Locale.ROOT, "%.0f", row.way().segment().lengthMetres())))
                + "<br>" + escapeHtml(I18n.trn("shared by {0} route", "shared by {0} routes",
                    row.way().segment().routes().size(), row.way().segment().routes().size()))
                + (lines.isEmpty() ? "" : "<br>" + escapeHtml(I18n.tr("lines: {0}",
                    String.join(", ", lines.stream().map(l -> l.ref() == null ? "?" : l.ref()).toList()))))
                + "</html>";
        }
        if (hit instanceof RouteStrip.StopMark mark) {
            return "<html>" + escapeHtml(stopLabel(mark.visit().stop())) + "<br>"
                + escapeHtml(stopDetail(mark.visit())) + "</html>";
        }
        return null;
    }

    // ------------------------------------------------------------------ painting

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        try {
            g.setColor(getBackground());
            g.fillRect(0, 0, getWidth(), getHeight());
            if (strip == null) {
                return;
            }
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            paintBundleLoops(g);
            for (RouteStrip.Row row : strip.rows()) {
                paintRow(g, row);
            }
            for (int i = 0; i < strip.marks().size(); i++) {
                paintStop(g, strip.marks().get(i), stopBounds.get(i));
            }
            paintDirection(g);
        } finally {
            g.dispose();
        }
    }

    private void paintDirection(Graphics2D g) {
        g.setColor(Color.GRAY);
        g.setFont(getFont().deriveFont(Font.PLAIN, 11f));
        String text = I18n.tr("↑ direction of travel");
        int x = strip.leftHand() ? WIDTH - MARGIN - g.getFontMetrics().stringWidth(text) : MARGIN;
        g.drawString(text, x, MARGIN);
    }

    private void paintRow(Graphics2D g, RouteStrip.Row row) {
        Rectangle r = rowBounds.get(row.index());
        int bar = barX();
        if (row == selected) {
            g.setColor(SELECTION_FILL);
            g.fillRect(r.x, r.y, r.width, r.height);
        }
        int barTop = r.y + (row.segmentStart() ? BADGE_HEIGHT + 4 : 0) + 2;
        int barBottom = r.y + r.height - 2;
        List<LineInfo> lines = row.way().segment().lines();
        int stripes = Math.max(1, Math.min(6, lines.size()));
        int stripe = 4;
        int barLeft = bar - stripes * stripe / 2;
        for (int s = 0; s < stripes; s++) {
            g.setColor(lines.isEmpty() ? LineColors.UNTAGGED : LineColors.badgeBackground(lines.get(s)));
            g.fillRect(barLeft + s * stripe, barTop, stripe, barBottom - barTop);
        }
        // the trip's own way outline
        g.setColor(Color.DARK_GRAY);
        g.drawRect(barLeft - 1, barTop, stripes * stripe + 1, barBottom - barTop);
        if (row.gapBefore()) {
            g.setColor(GAP);
            g.setStroke(STROKE_GAP);
            g.drawLine(bar - 40, r.y + r.height, bar + 40, r.y + r.height);
            g.setStroke(STROKE_THIN);
            g.setFont(getFont().deriveFont(Font.BOLD, 11f));
            drawAligned(g, I18n.tr("gap"), strip.leftHand() ? bar - 46 : bar + 46, r.y + r.height + 4,
                strip.leftHand());
        }
        int side = strip.leftHand() ? 1 : -1;
        if (row.segmentStart() && !lines.isEmpty()) {
            paintBadges(g, lines, r.y + 2, bar);
        }
        // way label on the side away from the stops
        g.setFont(getFont().deriveFont(Font.PLAIN, 12f));
        g.setColor(UIManager.getColor("Label.foreground"));
        int labelY = barTop + (barBottom - barTop) / 2 + 4;
        boolean againstOneway = againstOneway(row.way().way());
        String label = row.index() < rowLabels.size() ? rowLabels.get(row.index()) : wayLabel(row);
        int labelX = bar + side * 18;
        if (label != null) {
            int run = rowRuns.get(row.index());
            if (run > 1) {
                labelY = (r.y + r.height + rowBounds.get(row.index() + run - 1).y) / 2 + 4;
            }
            drawAligned(g, label, labelX, labelY, !strip.leftHand());
        }
        if (againstOneway) {
            g.setColor(GAP);
            g.setFont(getFont().deriveFont(Font.BOLD, 11f));
            drawAligned(g, I18n.tr("against oneway"), labelX, labelY + 13, !strip.leftHand());
        }
    }

    /**
     * Draws a loop around the ways of each bundle segment of more than one way (travelled by the same set of
     * routes), around their bar and their labels, tinted with the segment's first line colour.
     */
    private void paintBundleLoops(Graphics2D g) {
        List<RouteStrip.Row> rows = strip.rows();
        int bar = barX();
        int side = strip.leftHand() ? 1 : -1;
        FontMetrics fm = g.getFontMetrics(getFont().deriveFont(Font.PLAIN, 12f));
        for (int start = 0; start < rows.size(); start++) {
            RouteStrip.Row first = rows.get(start);
            if (start > 0 && !first.segmentStart() && !first.gapBefore()) {
                continue;
            }
            int end = segmentEnd(start);
            if (end == start) {
                continue;
            }
            int labelWidth = 0;
            for (int i = start; i <= end; i++) {
                String label = i < rowLabels.size() ? rowLabels.get(i) : null;
                if (label != null) {
                    labelWidth = Math.max(labelWidth, fm.stringWidth(label));
                }
            }
            int inner = bar - side * 12;
            int outer = bar + side * (18 + labelWidth + 8);
            int x = Math.min(inner, outer);
            int width = Math.abs(outer - inner);
            Rectangle bottomRow = rowBounds.get(start);
            int top = rowBounds.get(end).y + 1;
            int bottom = bottomRow.y + bottomRow.height - 1;
            List<LineInfo> lines = first.way().segment().lines();
            Color tint = lines.isEmpty() ? LineColors.UNTAGGED : LineColors.badgeBackground(lines.get(0));
            g.setColor(new Color(tint.getRed(), tint.getGreen(), tint.getBlue(), 28));
            g.fillRoundRect(x, top, width, bottom - top, 16, 16);
            g.setColor(new Color(tint.getRed(), tint.getGreen(), tint.getBlue(), 150));
            g.setStroke(new BasicStroke(1.5f));
            g.drawRoundRect(x, top, width, bottom - top, 16, 16);
            g.setStroke(new BasicStroke(1f));
            start = end;
        }
    }

    private void paintBadges(Graphics2D g, List<LineInfo> lines, int y, int bar) {
        g.setFont(getFont().deriveFont(Font.BOLD, 11f));
        FontMetrics fm = g.getFontMetrics();
        int x = strip.leftHand() ? bar + 14 : bar - 14;
        for (LineInfo line : lines) {
            String ref = line.ref() == null || line.ref().isBlank() ? "?" : line.ref();
            int w = fm.stringWidth(ref) + 8;
            int left = strip.leftHand() ? x : x - w;
            g.setColor(LineColors.badgeBackground(line));
            g.fillRoundRect(left, y, w, BADGE_HEIGHT - 2, 4, 4);
            g.setColor(LineColors.badgeForeground(line));
            g.drawString(ref, left + 4, y + BADGE_HEIGHT - 5);
            x = strip.leftHand() ? x + w + 3 : x - w - 3;
        }
    }

    private void paintStop(Graphics2D g, RouteStrip.StopMark mark, Rectangle label) {
        int bar = barX();
        int y = markerY(mark);
        boolean isSelected = mark == selected;
        int side = strip.leftHand() ? -1 : 1;
        int edge = bar + side * 14;
        int labelY = label.y + label.height / 2;
        g.setColor(Color.GRAY);
        g.drawLine(bar, y, edge, y);
        g.drawLine(edge, y, edge + side * 10, labelY);
        g.setColor(isSelected ? SELECTION : Color.WHITE);
        g.fillOval(bar - 6, y - 6, 12, 12);
        g.setColor(Color.BLACK);
        g.setStroke(new BasicStroke(2f));
        g.drawOval(bar - 6, y - 6, 12, 12);
        g.setStroke(new BasicStroke(1f));
        if (isSelected) {
            g.setColor(new Color(SELECTION.getRed(), SELECTION.getGreen(), SELECTION.getBlue(), 50));
            g.fillRoundRect(label.x, label.y, label.width, label.height, 6, 6);
        }
        int textX = edge + side * 14;
        g.setColor(UIManager.getColor("Label.foreground"));
        g.setFont(getFont().deriveFont(Font.BOLD, 12f));
        drawAligned(g, stopLabel(mark.visit().stop()), textX, label.y + 12, strip.leftHand());
        g.setColor(Color.GRAY);
        g.setFont(getFont().deriveFont(Font.PLAIN, 11f));
        drawAligned(g, stopDetail(mark.visit()), textX, label.y + 24, strip.leftHand());
    }

    private static void drawAligned(Graphics2D g, String text, int x, int y, boolean alignRight) {
        int w = g.getFontMetrics().stringWidth(text);
        g.drawString(text, alignRight ? x - w : x, y);
    }

    static String wayLabel(RouteStrip.Row row) {
        return wayName(row.way().way().way());
    }

    static String wayName(Way way) {
        StringBuilder sb = new StringBuilder();
        String name = way.get("name");
        String ref = way.get("ref");
        if (name != null) {
            sb.append(name);
        }
        if (ref != null) {
            sb.append(sb.length() > 0 ? " (" + ref + ")" : ref);
        }
        if (sb.length() == 0) {
            String highway = way.get("highway");
            sb.append(highway != null ? highway : I18n.tr("way"));
        }
        return sb.toString();
    }

    private static boolean againstOneway(DirectedWay way) {
        if (!way.known()) {
            return false;
        }
        int oneway = RouteUtils.isOnewayForPublicTransport(way.way());
        return (oneway == 1 && !way.forward()) || (oneway == -1 && way.forward());
    }

    static String stopLabel(PtStop stop) {
        OsmPrimitive p = stop.primitive();
        StringBuilder sb = new StringBuilder(TransportNameFormat.withPlatform(
            stop.name().isEmpty() ? I18n.tr("(unnamed stop)") : stop.name(), p == null ? null : p.get("local_ref")));
        if (p != null) {
            String ref = p.get("ref");
            if (ref != null) {
                sb.append("  ").append(ref);
            }
        }
        return sb.toString();
    }

    static String stopDetail(StopVisit visit) {
        PtStop stop = visit.stop();
        String kind = stop.platform() != null && stop.stopPosition() != null ? I18n.tr("platform + stop position")
            : stop.platform() != null ? I18n.tr("platform") : I18n.tr("stop position");
        if (visit.arrivalWay() != null && visit.departureWay() != null && visit.arrivalWay() != visit.departureWay()) {
            String from = wayName(visit.arrivalWay());
            String to = wayName(visit.departureWay());
            return from.equals(to) ? kind : I18n.tr("{0} · from {1} onto {2}", kind, from, to);
        }
        return kind;
    }

    // ------------------------------------------------------------------ Scrollable

    @Override
    public Dimension getPreferredSize() {
        return new Dimension(WIDTH, Math.max(totalHeight, 100));
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return new Dimension(WIDTH, 600);
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
        return ROW_MIN;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
        return orientation == SwingConstants.VERTICAL ? visibleRect.height - ROW_MIN : visibleRect.width;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return false;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return false;
    }
}
