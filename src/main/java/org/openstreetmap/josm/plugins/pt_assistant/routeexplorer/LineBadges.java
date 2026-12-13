// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import java.awt.FlowLayout;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JPanel;

import org.openstreetmap.josm.plugins.pt_assistant.network.LineColors;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineInfo;
import org.openstreetmap.josm.tools.I18n;

/** Small coloured badges with the public numbers of lines, as on a network map. */
public final class LineBadges {

    private LineBadges() {
    }

    public static JLabel badge(LineInfo line) {
        String ref = line.ref() == null || line.ref().isBlank() ? "?" : line.ref();
        JLabel label = new JLabel(ref);
        label.setOpaque(true);
        label.setBackground(LineColors.badgeBackground(line));
        label.setForeground(LineColors.badgeForeground(line));
        label.setBorder(BorderFactory.createEmptyBorder(1, 5, 1, 5));
        StringBuilder tip = new StringBuilder("<html>");
        if (line.name() != null) {
            tip.append(line.name()).append("<br>");
        }
        if (line.operatorRef() != null) {
            tip.append(line.operatorRefKey()).append('=').append(line.operatorRef()).append("<br>");
        }
        if (line.gtfsRouteId() != null) {
            tip.append("gtfs:route_id=").append(line.gtfsRouteId()).append("<br>");
        }
        if (line.colour() == null) {
            tip.append(I18n.tr("no colour tagged"));
        }
        label.setToolTipText(tip.toString());
        return label;
    }

    /** Fills the panel with one badge per line. */
    public static void fill(JPanel panel, List<LineInfo> lines) {
        panel.removeAll();
        if (!lines.isEmpty()) {
            panel.add(new JLabel(I18n.trn("line:", "lines:", lines.size())));
        }
        for (LineInfo line : lines) {
            panel.add(badge(line));
        }
        panel.revalidate();
        panel.repaint();
    }

    public static JPanel panel() {
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 3, 0));
        panel.setOpaque(false);
        return panel;
    }
}
