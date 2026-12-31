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
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Stream;

import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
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

    /** The key that is shown for Escape. */
    private static final char ESCAPE = '\u238B';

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
    private JLabel downloading;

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
            setBackground(ColorPalette.forLookAndFeel(background));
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
        if (variantOptions.isEmpty()) {
            // where the choices will be, so that it is clear that there is nothing to choose yet
            downloading = GuiUtils.createJLabel(false);
            downloading.setText(I18n.tr("Downloading..."));
            choices.add(downloading, infoText == null || infoText.isBlank() ? 1 : -1);
        }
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
        if (downloading != null) {
            downloading.setVisible(journal.isDownloading());
        }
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

    /** Returns whether the panel says that the helper is downloading. */
    public boolean saysDownloading() {
        return downloading != null && downloading.isVisible();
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
        setBackground(ColorPalette.forLookAndFeel(ColorPalette.ROUTING_HELPER_BACKGROUND));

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
            addButtons(buttonRow, variantOptions, actionOptions);
            add(buttonRow);
        } else {
            setLayout(new WrapFlowLayout(FlowLayout.LEFT, 6, 4));
            JLabel title = GuiUtils.createJLabel(true);
            title.setText(I18n.tr("Routing helper:"));
            add(title);
            addButtons(this, variantOptions, actionOptions);
        }
    }

    /**
     * Adds the buttons to a row. The one for Escape goes all the way to the right: it stays there whatever the
     * others are, so that nobody closes the panel when a choice appears or goes just before the click.
     */
    private static void addButtons(JPanel row, List<ChoiceOption> variantOptions, List<ChoiceOption> actionOptions) {
        for (List<ChoiceOption> options : List.of(variantOptions, actionOptions)) {
            for (ChoiceOption option : options) {
                JButton button = createChoiceButton(option);
                button.putClientProperty(WrapFlowLayout.AT_RIGHT, option.key() == ESCAPE);
                row.add(button);
            }
        }
    }

    /** Rows from left to right, with some components at the right end of the first row. */
    private static final class WrapFlowLayout extends FlowLayout {
        /** The client property of a component that goes to the right end. */
        private static final String AT_RIGHT = "pt_assistant.at-right";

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
                return arrange(target, targetWidth <= 0 ? Integer.MAX_VALUE : targetWidth, false);
            }
        }

        @Override
        public void layoutContainer(Container target) {
            synchronized (target.getTreeLock()) {
                arrange(target, target.getWidth(), true);
            }
        }

        private static boolean isAtRight(Component c) {
            return c instanceof JComponent j && Boolean.TRUE.equals(j.getClientProperty(AT_RIGHT));
        }

        /** Puts the components in rows of the width, if {@code move}; returns the size that this takes. */
        private Dimension arrange(Container target, int width, boolean move) {
            Insets insets = target.getInsets();
            List<Component> left = new ArrayList<>();
            List<Component> right = new ArrayList<>();
            for (Component c : target.getComponents()) {
                if (c.isVisible()) {
                    (isAtRight(c) ? right : left).add(c);
                }
            }
            int rightWidth = right.stream().mapToInt(c -> c.getPreferredSize().width + getHgap()).sum();
            int start = insets.left + getHgap();
            // nothing goes below the components at the right: that is where the mapper expects only them
            int end = width - insets.right - getHgap() - rightWidth;
            int y = insets.top + getVgap();
            int widest = 0;
            List<Component> row = new ArrayList<>();
            int x = start;
            boolean first = true;
            for (Component c : left) {
                int w = c.getPreferredSize().width;
                if (!row.isEmpty() && x + w > end) {
                    y += place(row, first ? right : List.of(), start, y, width - insets.right, move) + getVgap();
                    first = false;
                    row.clear();
                    x = start;
                }
                row.add(c);
                x += w + getHgap();
                widest = Math.max(widest, x);
            }
            y += place(row, first ? right : List.of(), start, y, width - insets.right, move) + getVgap();
            return new Dimension(Math.max(widest, start) + rightWidth + insets.right, y + insets.bottom);
        }

        /** Puts one row in its place, if {@code move}; returns its height. */
        private int place(List<Component> row, List<Component> right, int start, int y, int end, boolean move) {
            int height = Stream.concat(row.stream(), right.stream()).mapToInt(c -> c.getPreferredSize().height).max()
                .orElse(0);
            if (move) {
                int x = start;
                for (Component c : row) {
                    x = put(c, x, y, height);
                }
                x = end - right.stream().mapToInt(c -> c.getPreferredSize().width + getHgap()).sum();
                for (Component c : right) {
                    x = put(c, x, y, height);
                }
            }
            return height;
        }

        private int put(Component c, int x, int y, int height) {
            Dimension d = c.getPreferredSize();
            c.setBounds(x, y + (height - d.height) / 2, d.width, d.height);
            return x + d.width + getHgap();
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
        ChoiceOption close = new ChoiceOption(ESCAPE, I18n.tr("Close"), null, RoutingHelperChoicePanel::hideFromMap);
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
            && (shown.journal == journal || (route != null && shown.journal.route() == route))) {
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
