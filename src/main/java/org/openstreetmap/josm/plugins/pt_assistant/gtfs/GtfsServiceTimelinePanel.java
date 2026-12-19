// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseEvent;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.ToolTipManager;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;

/**
 * TransitLens-style 24-hour service timeline showing every scheduled departure
 * across the day for each inspected route variant, making peak hours and gaps
 * immediately visible.
 */
public class GtfsServiceTimelinePanel extends JPanel {

    public static final class TimelineRowData {
        private final int variantNumber;
        private final String label;
        private final GtfsVariantSchedule schedule;

        public TimelineRowData(int variantNumber, String label, GtfsVariantSchedule schedule) {
            this.variantNumber = variantNumber;
            this.label = label;
            this.schedule = schedule;
        }
    }

    private final JPanel container = new JPanel();
    private final JLabel emptyLabel = new JLabel(
        tr("Inspect one or more lines to view route-by-route 24h departure timelines."));

    public GtfsServiceTimelinePanel() {
        super(new BorderLayout());
        container.setLayout(new BoxLayout(container, BoxLayout.Y_AXIS));
        container.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        container.add(emptyLabel);

        JScrollPane scroll = new JScrollPane(container);
        scroll.getVerticalScrollBar().setUnitIncrement(18);
        add(scroll, BorderLayout.CENTER);
    }

    public void setTimelines(List<TimelineRowData> rows) {
        container.removeAll();
        if (rows == null || rows.isEmpty()) {
            container.add(emptyLabel);
        } else {
            for (TimelineRowData row : rows) {
                container.add(buildCard(row));
                container.add(Box.createVerticalStrut(8));
            }
        }
        container.revalidate();
        container.repaint();
    }

    private JPanel buildCard(TimelineRowData row) {
        JPanel card = new JPanel(new BorderLayout(4, 4));
        card.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(new Color(203, 213, 225)),
            BorderFactory.createEmptyBorder(6, 10, 6, 10)
        ));
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 96));

        GtfsVariantSchedule sc = row.schedule;
        String meta = sc == null ? ""
            : trn("{0} trip · {1} · interval: {2} · duration: {3}", "{0} trips · {1} · interval: {2} · duration: {3}",
                sc.getTripCount(), sc.getTripCount(),
                sc.getOpeningHours().isEmpty() ? "-" : sc.getOpeningHours(),
                sc.getInterval().isEmpty() ? "-" : sc.getInterval(),
                sc.getDuration().isEmpty() ? "-" : sc.getDuration());

        JLabel header = new JLabel("GTFS #" + row.variantNumber + " — " + row.label);
        header.setFont(header.getFont().deriveFont(Font.BOLD, 12f));
        JLabel sub = new JLabel(meta);
        sub.setFont(sub.getFont().deriveFont(11f));
        sub.setForeground(new Color(71, 85, 105));

        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setOpaque(false);
        top.add(header, BorderLayout.WEST);
        top.add(sub, BorderLayout.EAST);

        List<Integer> deps = sc == null ? List.of() : sc.getDepartureMinutes();
        card.add(top, BorderLayout.NORTH);
        card.add(new TimelineCanvas(deps), BorderLayout.CENTER);
        return card;
    }

    private static final class TimelineCanvas extends JPanel {
        private final List<Integer> departureMinutes;

        TimelineCanvas(List<Integer> departureMinutes) {
            this.departureMinutes = departureMinutes;
            setPreferredSize(new Dimension(600, 44));
            setMinimumSize(new Dimension(300, 44));
            setBackground(Color.WHITE);
            ToolTipManager.sharedInstance().registerComponent(this);
        }

        @Override
        public String getToolTipText(MouseEvent event) {
            if (departureMinutes.isEmpty()) {
                return tr("No scheduled departures");
            }
            int padLeft = 12;
            int padRight = 12;
            int w = Math.max(1, getWidth() - padLeft - padRight);
            int relX = Math.max(0, Math.min(w, event.getX() - padLeft));
            int centerMin = (int) Math.round((relX / (double) w) * 1440.0);
            int lo = Math.max(0, centerMin - 15);
            int hi = Math.min(1439, centerMin + 15);
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (int m : departureMinutes) {
                if (m >= lo && m <= hi) {
                    if (count > 0) {
                        sb.append(", ");
                    }
                    if (count < 10) {
                        sb.append(GtfsScheduleAnalyzer.formatHhMm(m));
                    }
                    count++;
                }
            }
            if (count == 0) {
                return tr("{0} — no departures within ±15 min", GtfsScheduleAnalyzer.formatHhMm(centerMin));
            }
            if (count > 10) {
                sb.append(" ... (+").append(count - 10).append(")");
            }
            return sb.toString();
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            try {
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                int padLeft = 12;
                int padRight = 12;
                int w = Math.max(1, getWidth() - padLeft - padRight);
                int h = getHeight();
                int trackY = 6;
                int trackH = 20;

                // Background track
                g2.setColor(new Color(241, 245, 249));
                g2.fillRoundRect(padLeft, trackY, w, trackH, 4, 4);

                // Hour gridlines & labels (00, 03, 06, ..., 24)
                g2.setFont(getFont().deriveFont(9.5f));
                for (int hr = 0; hr <= 24; hr += 3) {
                    int x = padLeft + (int) Math.round((hr / 24.0) * w);
                    g2.setColor(new Color(203, 213, 225));
                    g2.drawLine(x, trackY, x, trackY + trackH);
                    g2.setColor(new Color(100, 116, 139));
                    String lbl = String.format("%02d", hr);
                    int lw = g2.getFontMetrics().stringWidth(lbl);
                    g2.drawString(lbl, Math.max(2, Math.min(getWidth() - lw - 2, x - lw / 2)), h - 3);
                }

                // Departure bars
                g2.setColor(new Color(2, 132, 199, 210));
                for (int min : departureMinutes) {
                    int x = padLeft + (int) Math.round((min / 1440.0) * w);
                    g2.fillRect(x - 1, trackY + 2, 2, trackH - 4);
                }
            } finally {
                g2.dispose();
            }
        }
    }
}
