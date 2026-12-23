// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Insets;
import java.util.Collections;
import java.util.List;

import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;

import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.datatransfer.ClipboardUtils;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.HelperJournal;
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

    /** How many lines of the journal are visible without scrolling. */
    private static final int LOG_ROWS = 4;

    private HelperJournal journal;
    private JTextArea log;
    private JScrollPane logScroll;
    private final Runnable journalListener;
    private JLabel progress;

    private void journalChanged() {
        GuiHelper.runInEDT(this::refreshLog);
    }

    /** Returns the progress of the route as the panel shows it; empty when it shows none. */
    public String progressText() {
        return progress == null ? "" : progress.getText().trim();
    }

    /**
     * A panel with the choices, and below them what the helper did so far and why.
     *
     * @param infoText a line above the choices, or null
     * @param variantOptions the ways to choose from
     * @param actionOptions what else the mapper can do
     * @param journal what the helper did so far; null for a panel without it
     */
    public RoutingHelperChoicePanel(String infoText, List<ChoiceOption> variantOptions, List<ChoiceOption> actionOptions,
            HelperJournal journal) {
        this(infoText, variantOptions, actionOptions, journal, ColorPalette.ROUTING_HELPER_BACKGROUND);
    }

    /**
     * A panel with the choices, and below them what the helper did so far and why, with a custom background color.
     *
     * @param infoText a line above the choices, or null
     * @param variantOptions the ways to choose from
     * @param actionOptions what else the mapper can do
     * @param journal what the helper did so far; null for a panel without it
     * @param background the panel background color, or null for the default routing helper background
     */
    public RoutingHelperChoicePanel(String infoText, List<ChoiceOption> variantOptions, List<ChoiceOption> actionOptions,
            HelperJournal journal, Color background) {
        this(journal == null ? infoText : null, journal == null ? variantOptions : Collections.emptyList(),
            journal == null ? actionOptions : Collections.emptyList());
        if (background != null) {
            setBackground(background);
        }
        if (journal == null) {
            return;
        }
        this.journal = journal;
        removeAll();
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        RoutingHelperChoicePanel choices = new RoutingHelperChoicePanel(infoText, variantOptions, actionOptions);
        choices.setOpaque(false);
        choices.setAlignmentX(Component.LEFT_ALIGNMENT);
        add(choices);
        add(createLogRow());
        refreshLog();
    }


    private JPanel createLogRow() {
        JPanel row = new JPanel(new BorderLayout(6, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        log = new JTextArea(LOG_ROWS, 40);
        log.setEditable(false);
        // the choices are made with keys on the map view: the log must never take the keyboard focus from it
        log.setFocusable(false);
        log.setLineWrap(true);
        log.setWrapStyleWord(true);
        logScroll = new JScrollPane(log);
        row.add(logScroll, BorderLayout.CENTER);

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        controls.setOpaque(false);
        progress = GuiUtils.createJLabel(true);
        progress.setToolTipText(I18n.tr("How far the route is: how much of the GPX track its ways cover, or without "
            + "a track how many of the stretches between stops its ways connect"));
        controls.add(progress);
        JLabel label = GuiUtils.createJLabel(false);
        label.setText(I18n.tr("Explain:"));
        controls.add(label);
        JComboBox<HelperJournal.Verbosity> level = new JComboBox<>(HelperJournal.Verbosity.values());
        level.setSelectedItem(journal.verbosity());
        level.setFocusable(false);
        level.setToolTipText(I18n.tr("How much the routing helper tells about what it does to the data, and why"));
        level.addActionListener(e -> {
            HelperJournal.LEVEL.put((HelperJournal.Verbosity) level.getSelectedItem());
            refreshLog();
            MapFrame map = MainApplication.getMap();
            if (map != null) {
                map.mapView.requestFocus();
            }
        });
        controls.add(level);
        JButton copy = GuiUtils.createJButton(I18n.tr("Copy"), () -> ClipboardUtils.copyString(journal.text()));
        copy.setFocusable(false);
        copy.setToolTipText(I18n.tr("Copy everything the routing helper explained during this run"));
        controls.add(copy);
        row.add(controls, BorderLayout.EAST);
        return row;
    }

    private void refreshLog() {
        if (log == null) {
            return;
        }
        String far = journal.progress();
        progress.setText(far == null ? "" : far + "   ");
        boolean show = journal.verbosity() != HelperJournal.Verbosity.OFF && !journal.entries().isEmpty();
        log.setText(journal.text());
        log.setCaretPosition(log.getDocument().getLength());
        if (logScroll.isVisible() != show) {
            logScroll.setVisible(show);
            revalidate();
        }
    }

    @Override
    public void addNotify() {
        super.addNotify();
        if (journal != null) {
            journal.addListener(journalListener);
            refreshLog();
        }
    }

    @Override
    public void removeNotify() {
        if (journal != null) {
            journal.removeListener(journalListener);
        }
        super.removeNotify();
    }

    /** Returns the text of the journal as the panel shows it, or null when the panel has none. */
    public String logText() {
        return log == null ? null : log.getText();
    }

    /** Returns whether the lines of the journal are visible. */
    public boolean isLogVisible() {
        return logScroll != null && logScroll.isVisible();
    }

    /** Returns whether a component of the journal part could take the keyboard focus from the map. */
    public boolean logTakesFocus() {
        return log != null && log.isFocusable();
    }

    public RoutingHelperChoicePanel(String infoText, List<ChoiceOption> variantOptions, List<ChoiceOption> actionOptions) {
        journalListener = this::journalChanged;
        setBackground(ColorPalette.ROUTING_HELPER_BACKGROUND);

        if (infoText != null && !infoText.isBlank()) {
            setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));

            JPanel infoRow = new JPanel(new WrapFlowLayout(FlowLayout.LEFT, 6, 2));
            infoRow.setOpaque(false);
            infoRow.setAlignmentX(Component.LEFT_ALIGNMENT);
            JLabel title = GuiUtils.createJLabel(true);
            title.setText(I18n.tr("Routing helper:"));
            infoRow.add(title);
            JLabel info = GuiUtils.createJLabel(false);
            info.setText(infoText);
            infoRow.add(info);
            add(infoRow);

            JPanel buttonRow = new JPanel(new WrapFlowLayout(FlowLayout.LEFT, 6, 4));
            buttonRow.setOpaque(false);
            buttonRow.setAlignmentX(Component.LEFT_ALIGNMENT);
            for (ChoiceOption option : variantOptions) {
                buttonRow.add(createChoiceButton(option));
            }
            for (ChoiceOption option : actionOptions) {
                buttonRow.add(createChoiceButton(option));
            }
            add(buttonRow);
        } else {
            setLayout(new WrapFlowLayout(FlowLayout.LEFT, 6, 4));
            JLabel title = GuiUtils.createJLabel(true);
            title.setText(I18n.tr("Routing helper:"));
            add(title);
            for (ChoiceOption option : variantOptions) {
                add(createChoiceButton(option));
            }
            for (ChoiceOption option : actionOptions) {
                add(createChoiceButton(option));
            }
        }
    }

    private static final class WrapFlowLayout extends FlowLayout {
        private WrapFlowLayout(int align, int hgap, int vgap) {
            super(align, hgap, vgap);
        }

        @Override
        public Dimension preferredLayoutSize(Container target) {
            synchronized (target.getTreeLock()) {
                int targetWidth = target.getWidth();
                Container parent = target.getParent();
                while (targetWidth == 0 && parent != null) {
                    targetWidth = parent.getWidth();
                    parent = parent.getParent();
                }
                if (targetWidth <= 0) {
                    targetWidth = Integer.MAX_VALUE;
                }

                Insets insets = target.getInsets();
                int maxWidth = targetWidth - (insets.left + insets.right + getHgap() * 2);
                int rowWidth = 0;
                int rowHeight = 0;
                int totalWidth = 0;
                int totalHeight = insets.top + insets.bottom + getVgap() * 2;

                for (int i = 0; i < target.getComponentCount(); i++) {
                    Component m = target.getComponent(i);
                    if (!m.isVisible()) {
                        continue;
                    }
                    Dimension d = m.getPreferredSize();
                    if (rowWidth > 0 && rowWidth + getHgap() + d.width > maxWidth) {
                        totalWidth = Math.max(totalWidth, rowWidth);
                        totalHeight += rowHeight + getVgap();
                        rowWidth = d.width;
                        rowHeight = d.height;
                    } else {
                        rowWidth += (rowWidth > 0 ? getHgap() : 0) + d.width;
                        rowHeight = Math.max(rowHeight, d.height);
                    }
                }
                totalWidth = Math.max(totalWidth, rowWidth) + insets.left + insets.right + getHgap() * 2;
                totalHeight += rowHeight;
                return new Dimension(totalWidth, totalHeight);
            }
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

    /**
     * Shows what the helper did, without any choices: while it is downloading, and after it ended.
     *
     * @param journal what the helper did so far
     */
    public static void showLogOnly(HelperJournal journal) {
        MapFrame map = MainApplication.getMap();
        if (map == null) {
            return;
        }
        ChoiceOption close = new ChoiceOption('⎋', I18n.tr("Close"), null, RoutingHelperChoicePanel::hideFromMap);
        map.removeTopPanel(RoutingHelperChoicePanel.class);
        map.addTopPanel(new RoutingHelperChoicePanel(null, Collections.emptyList(), Collections.singletonList(close),
            journal));
    }

    public static void hideFromMap() {
        MapFrame map = MainApplication.getMap();
        if (map != null) {
            map.removeTopPanel(RoutingHelperChoicePanel.class);
        }
    }

    /**
     * Takes the panel off the map if it is about this run or this route; the panel of another route stays.
     *
     * @param journal the journal of the run
     * @param route the route, or null
     */
    public static void hideFromMap(HelperJournal journal, Relation route) {
        MapFrame map = MainApplication.getMap();
        RoutingHelperChoicePanel shown = map == null ? null : map.getTopPanel(RoutingHelperChoicePanel.class);
        if (shown != null && shown.journal != null
            && (shown.journal == journal || route != null && shown.journal.route() == route)) {
            hideFromMap();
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
