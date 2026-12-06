// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import java.awt.Color;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.util.List;

import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;

import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GuiUtils;
import org.openstreetmap.josm.tools.I18n;

/**
 * Top panel shown by the routing helper to present clickable candidate choices
 * ({@code 1, 2, 3...} or {@code A, B, C...}) alongside keyboard shortcuts.
 */
public class RoutingHelperChoicePanel extends JPanel {
    public record ChoiceOption(char key, String label, Color badgeColor, Runnable onSelect) {}

    public RoutingHelperChoicePanel(List<ChoiceOption> variantOptions, List<ChoiceOption> actionOptions) {
        this(null, variantOptions, actionOptions);
    }

    public RoutingHelperChoicePanel(String infoText, List<ChoiceOption> variantOptions, List<ChoiceOption> actionOptions) {
        setBackground(ColorPalette.ROUTING_HELPER_BACKGROUND);
        setLayout(new FlowLayout(FlowLayout.LEFT, 6, 4));

        JLabel title = GuiUtils.createJLabel(true);
        title.setText(I18n.tr("Routing helper:"));
        add(title);

        if (infoText != null && !infoText.isBlank()) {
            JLabel info = GuiUtils.createJLabel(false);
            info.setText(infoText);
            add(info);
        }

        for (ChoiceOption option : variantOptions) {
            add(createChoiceButton(option));
        }
        for (ChoiceOption option : actionOptions) {
            add(createChoiceButton(option));
        }
    }

    private static JButton createChoiceButton(ChoiceOption option) {
        String text = option.label() == null || option.label().isBlank()
            ? String.valueOf(option.key())
            : option.key() + ": " + option.label();
        JButton button = GuiUtils.createJButton(text, option.onSelect());
        if (option.badgeColor() != null) {
            button.setIcon(new ColorSwatchIcon(option.badgeColor()));
        }
        return button;
    }

    /**
     * Formats a concise label for a candidate way (or multi-way chain).
     */
    public static String describeWays(List<Way> ways) {
        if (ways == null || ways.isEmpty()) {
            return "";
        }
        Way first = ways.get(0);
        String name = first.get("name");
        if (name == null || name.isBlank()) {
            name = first.get("highway");
        }
        if (name == null || name.isBlank()) {
            name = "#" + first.getId();
        }
        if (ways.size() > 1) {
            return name + " (+" + (ways.size() - 1) + ")";
        }
        return name;
    }

    public static void showOnMap(RoutingHelperChoicePanel panel) {
        MapFrame map = MainApplication.getMap();
        if (map == null) {
            return;
        }
        map.removeTopPanel(RoutingHelperChoicePanel.class);
        map.addTopPanel(panel);
        map.mapView.requestFocus();
    }

    public static void hideFromMap() {
        MapFrame map = MainApplication.getMap();
        if (map != null) {
            map.removeTopPanel(RoutingHelperChoicePanel.class);
        }
    }

    private static final class ColorSwatchIcon implements Icon {
        private final Color color;

        private ColorSwatchIcon(Color color) {
            this.color = color;
        }

        @Override
        public void paintIcon(Component c, Graphics g, int x, int y) {
            g.setColor(color);
            g.fillRect(x, y, getIconWidth(), getIconHeight());
            g.setColor(Color.DARK_GRAY);
            g.drawRect(x, y, getIconWidth() - 1, getIconHeight() - 1);
        }

        @Override
        public int getIconWidth() {
            return 10;
        }

        @Override
        public int getIconHeight() {
            return 10;
        }
    }
}
