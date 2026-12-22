// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.util.List;
import java.util.Locale;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.border.Border;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.ScheduleCategory;

/**
 * Swing panel displaying 7x24 hourly departure heatmaps, synthesized {@code opening_hours},
 * and schedule classification badges for each GTFS route variant.
 */
public class GtfsScheduleHeatmapPanel extends JPanel {

    public static final class ScheduleCardData {
        private final int variantNumber;
        private final String title;
        private final GtfsVariantSchedule schedule;

        public ScheduleCardData(int variantNumber, String title, GtfsVariantSchedule schedule) {
            this.variantNumber = variantNumber;
            this.title = title;
            this.schedule = schedule;
        }
    }

    private final JPanel cardsContainer = new JPanel();

    public GtfsScheduleHeatmapPanel() {
        super(new BorderLayout());
        cardsContainer.setLayout(new BoxLayout(cardsContainer, BoxLayout.Y_AXIS));
        cardsContainer.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        JScrollPane scroll = new JScrollPane(cardsContainer);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        add(scroll, BorderLayout.CENTER);
    }

    public void setSchedules(List<ScheduleCardData> items) {
        cardsContainer.removeAll();
        if (items == null || items.isEmpty()) {
            JLabel empty = new JLabel(tr("Select a line and click Inspect to view 7x24 GTFS schedule heatmaps."));
            empty.setBorder(BorderFactory.createEmptyBorder(16, 12, 16, 12));
            cardsContainer.add(empty);
        } else {
            for (ScheduleCardData item : items) {
                if (item.schedule != null) {
                    cardsContainer.add(buildCard(item));
                    cardsContainer.add(Box.createVerticalStrut(10));
                }
            }
        }
        cardsContainer.revalidate();
        cardsContainer.repaint();
    }

    private static JPanel buildCard(ScheduleCardData item) {
        GtfsVariantSchedule sched = item.schedule;
        JPanel card = new JPanel(new BorderLayout(6, 6));
        Color borderColor = sched.getCategory() == ScheduleCategory.UNCOMMON
            ? new Color(220, 38, 38) : new Color(180, 180, 180);
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(borderColor, 1, true),
            BorderFactory.createEmptyBorder(8, 10, 8, 10)
        ));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setOpaque(false);

        JPanel titleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        titleRow.setOpaque(false);
        JLabel titleLbl = new JLabel(String.format("#%02d · %s", item.variantNumber, item.title));
        titleLbl.setFont(titleLbl.getFont().deriveFont(Font.BOLD, 13f));
        StringBuilder metaText = new StringBuilder(trn("{0} trip · {1}", "{0} trips · {1}", sched.getTripCount(), sched.getTripCount(),
            trn("{0} active date", "{0} active dates", sched.getActiveDates(), sched.getActiveDates())));
        if (!sched.getInterval().isEmpty()) {
            metaText.append(" · interval=").append(sched.getInterval());
        }
        if (!sched.getDuration().isEmpty()) {
            metaText.append(" · duration=").append(sched.getDuration());
        }
        if (!sched.getFormattedDistanceKm().isEmpty()) {
            metaText.append(" · distance=").append(sched.getFormattedDistanceKm()).append(" km");
        }
        JLabel metaLbl = new JLabel(metaText.toString());
        metaLbl.setForeground(Color.GRAY);
        titleRow.add(titleLbl);
        titleRow.add(metaLbl);
        header.add(titleRow);

        JPanel ohRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        ohRow.setOpaque(false);
        JLabel ohKey = new JLabel("opening_hours:");
        ohKey.setFont(ohKey.getFont().deriveFont(Font.BOLD));
        JLabel ohVal = new JLabel(sched.getOpeningHours().isEmpty() ? "unknown" : sched.getOpeningHours());
        ohVal.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        ohVal.setOpaque(true);
        ohVal.setBackground(new Color(240, 240, 240));
        ohVal.setBorder(BorderFactory.createEmptyBorder(2, 6, 2, 6));
        ohRow.add(ohKey);
        ohRow.add(ohVal);

        for (String note : sched.getNotes()) {
            JLabel badge = new JLabel(note);
            badge.setOpaque(true);
            badge.setFont(badge.getFont().deriveFont(11f));
            if (note.startsWith("Uncommon")) {
                badge.setBackground(new Color(254, 226, 226));
                badge.setBorder(BorderFactory.createLineBorder(new Color(220, 38, 38)));
            } else if (note.startsWith("Single weekday")) {
                badge.setBackground(new Color(237, 233, 254));
                badge.setBorder(BorderFactory.createLineBorder(new Color(124, 58, 237)));
            } else {
                badge.setBackground(new Color(254, 243, 199));
                badge.setBorder(BorderFactory.createLineBorder(new Color(217, 119, 6)));
            }
            ohRow.add(badge);
        }
        header.add(ohRow);
        card.add(header, BorderLayout.NORTH);

        HeatmapTableModel model = new HeatmapTableModel(sched);
        JTable grid = new JTable(model);
        grid.setRowHeight(22);
        grid.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        grid.setCellSelectionEnabled(false);
        grid.setFocusable(false);
        grid.setShowGrid(true);
        grid.setGridColor(new Color(220, 220, 220));
        grid.getTableHeader().setReorderingAllowed(false);

        double maxAvg = computeMaxAvg(sched.getGridAvg());
        HeatmapCellRenderer renderer = new HeatmapCellRenderer(sched, maxAvg);
        grid.getColumnModel().getColumn(0).setPreferredWidth(36);
        grid.getColumnModel().getColumn(0).setCellRenderer(renderer);
        for (int h = 1; h <= 24; h++) {
            grid.getColumnModel().getColumn(h).setPreferredWidth(28);
            grid.getColumnModel().getColumn(h).setCellRenderer(renderer);
        }

        JScrollPane gridScroll = new JScrollPane(grid);
        gridScroll.setPreferredSize(new Dimension(36 + 24 * 28 + 8, 7 * 22 + 28));
        gridScroll.setMaximumSize(new Dimension(36 + 24 * 28 + 20, 7 * 22 + 32));
        card.add(gridScroll, BorderLayout.CENTER);
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 260));
        return card;
    }

    private static double computeMaxAvg(double[][] gridAvg) {
        double max = 0.0;
        if (gridAvg == null) {
            return max;
        }
        for (double[] row : gridAvg) {
            for (double v : row) {
                if (v > max) {
                    max = v;
                }
            }
        }
        return max;
    }

    private static final class HeatmapTableModel extends AbstractTableModel {
        private final GtfsVariantSchedule schedule;

        HeatmapTableModel(GtfsVariantSchedule schedule) {
            this.schedule = schedule;
        }

        @Override
        public int getRowCount() {
            return 7;
        }

        @Override
        public int getColumnCount() {
            return 25;
        }

        @Override
        public String getColumnName(int column) {
            return column == 0 ? "" : String.format("%02d", column - 1);
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            if (columnIndex == 0) {
                return GtfsScheduleAnalyzer.DAY_NAMES.get(rowIndex);
            }
            return schedule.getGridAvg()[rowIndex][columnIndex - 1];
        }
    }

    private static final class HeatmapCellRenderer extends DefaultTableCellRenderer {
        private final GtfsVariantSchedule schedule;
        private final double maxAvg;
        private final Border nightEdgeBorder = BorderFactory.createMatteBorder(0, 2, 0, 0, new Color(110, 110, 110));

        HeatmapCellRenderer(GtfsVariantSchedule schedule, double maxAvg) {
            this.schedule = schedule;
            this.maxAvg = maxAvg;
            setHorizontalAlignment(SwingConstants.CENTER);
            setOpaque(true);
        }

        @Override
        public Component getTableCellRendererComponent(
            JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column
        ) {
            super.getTableCellRendererComponent(table, "", false, false, row, column);
            setBorder(noFocusBorder);

            if (column == 0) {
                setText(String.valueOf(value));
                setFont(table.getFont().deriveFont(Font.BOLD, 11f));
                setBackground(new Color(243, 244, 246));
                setForeground(Color.DARK_GRAY);
                setToolTipText(null);
                return this;
            }

            int hour = column - 1;
            double avg = schedule.getGridAvg()[row][hour];
            int days = schedule.getGridDays()[row][hour];
            if (hour == 6 || hour == 22) {
                setBorder(nightEdgeBorder);
            }

            setFont(table.getFont().deriveFont(10f));
            if (avg <= 0.0) {
                setText("");
                setBackground(Color.WHITE);
                setForeground(Color.BLACK);
                setToolTipText(String.format("%s %02d:00 — no trips", GtfsScheduleAnalyzer.DAY_NAMES.get(row), hour));
            } else {
                double intensity = maxAvg > 0 ? Math.max(0.15, Math.min(1.0, avg / maxAvg)) : 0.5;
                double alpha = 0.20 + 0.75 * intensity;
                // Blend #2563EB over white for crisp opaque Swing rendering.
                int r = (int) Math.round(255 * (1 - alpha) + 37 * alpha);
                int g = (int) Math.round(255 * (1 - alpha) + 99 * alpha);
                int b = (int) Math.round(255 * (1 - alpha) + 235 * alpha);
                setBackground(new Color(r, g, b));
                setForeground(alpha > 0.62 ? Color.WHITE : Color.BLACK);
                setText(avg >= 1.0 ? String.valueOf(Math.round(avg)) : "·");
                setToolTipText(String.format(Locale.ROOT, "%s %02d:00 — avg %.1f trips/day (%d dates)",
                    GtfsScheduleAnalyzer.DAY_NAMES.get(row), hour, avg, days));
            }
            return this;
        }
    }
}
