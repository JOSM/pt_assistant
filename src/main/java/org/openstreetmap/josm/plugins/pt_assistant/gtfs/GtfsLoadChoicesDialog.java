// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Window;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSeparator;

import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Modal dialog allowing the user to pick which layers and actions to run for the selected GTFS variants, with an
 * optional "Remember choices" checkbox persisted in JOSM preferences.
 */
public final class GtfsLoadChoicesDialog extends JDialog {

    static final String PREF_REMEMBER = "pt_assistant.gtfs.load.remember";
    static final String PREF_OSM = "pt_assistant.gtfs.load.osm";
    static final String PREF_GPX = "pt_assistant.gtfs.load.gpx";
    static final String PREF_REFERENCE = "pt_assistant.gtfs.load.reference";
    static final String PREF_APPLY = "pt_assistant.gtfs.load.apply";
    static final String PREF_SELECT = "pt_assistant.gtfs.load.select";

    /** Selected actions to perform for the chosen GTFS variants. */
    public record LoadChoices(
        boolean loadOsm,
        boolean loadGpx,
        boolean createReference,
        boolean applyOsm,
        boolean selectOsm,
        boolean remember
    ) {
        public boolean anySelected() {
            return loadOsm || loadGpx || createReference || applyOsm || selectOsm;
        }
    }

    private final JCheckBox osmBox;
    private final JCheckBox gpxBox;
    private final JCheckBox referenceBox;
    private final JCheckBox applyBox;
    private final JCheckBox selectBox;
    private final JCheckBox rememberBox;
    private final JButton runBtn = new JButton(tr("Run"));

    private boolean confirmed;

    private GtfsLoadChoicesDialog(Window owner, LoadChoices initial) {
        super(owner, tr("Load / Apply Selected Variants"), ModalityType.APPLICATION_MODAL);
        this.osmBox = new JCheckBox(tr("Load OSM data (stops, routes, route masters, stop areas)"), initial.loadOsm());
        this.gpxBox = new JCheckBox(tr("Load GPX tracks"), initial.loadGpx());
        this.referenceBox = new JCheckBox(tr("Show GTFS data as a layer"), initial.createReference());
        this.applyBox = new JCheckBox(tr("Create / update OSM routes (route_master + routes)"), initial.applyOsm());
        this.applyBox.setToolTipText(tr("A variant that matches no route in OSM gets a new one. To use routes that "
            + "exist, select them in JOSM first: you are asked which one goes with which variant."));
        this.selectBox = new JCheckBox(tr("Select matched OSM relations"), initial.selectOsm());
        this.rememberBox = new JCheckBox(tr("Remember choices"), initial.remember());

        setLayout(new BorderLayout(8, 8));
        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBorder(BorderFactory.createEmptyBorder(12, 14, 6, 14));

        JLabel header = new JLabel(tr("Choose which layers and actions to run for the selected variants:"));
        header.setAlignmentX(LEFT_ALIGNMENT);
        content.add(header);
        content.add(Box.createVerticalStrut(8));

        for (JCheckBox cb : new JCheckBox[] {osmBox, gpxBox, referenceBox, applyBox, selectBox}) {
            cb.setAlignmentX(LEFT_ALIGNMENT);
            cb.addActionListener(e -> updateRunEnabled());
            content.add(cb);
            content.add(Box.createVerticalStrut(2));
        }

        content.add(Box.createVerticalStrut(6));
        JSeparator sep = new JSeparator();
        sep.setAlignmentX(LEFT_ALIGNMENT);
        content.add(sep);
        content.add(Box.createVerticalStrut(6));

        rememberBox.setAlignmentX(LEFT_ALIGNMENT);
        content.add(rememberBox);

        add(content, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        JButton cancelBtn = new JButton(tr("Cancel"));
        runBtn.addActionListener(e -> {
            confirmed = true;
            dispose();
        });
        cancelBtn.addActionListener(e -> dispose());
        buttons.add(runBtn);
        buttons.add(cancelBtn);
        add(buttons, BorderLayout.SOUTH);

        getRootPane().setDefaultButton(runBtn);
        updateRunEnabled();
        pack();
        setLocationRelativeTo(owner);
    }

    private void updateRunEnabled() {
        runBtn.setEnabled(currentChoices().anySelected());
    }

    private LoadChoices currentChoices() {
        return new LoadChoices(
            osmBox.isSelected(),
            gpxBox.isSelected(),
            referenceBox.isSelected(),
            applyBox.isSelected(),
            selectBox.isSelected(),
            rememberBox.isSelected()
        );
    }

    /** Loads the initial checkbox state: remembered preferences if enabled, otherwise all ticked and remember unticked. */
    static LoadChoices loadInitialChoices() {
        boolean remember = Config.getPref().getBoolean(PREF_REMEMBER, false);
        if (!remember) {
            return new LoadChoices(true, true, true, true, true, false);
        }
        return new LoadChoices(
            Config.getPref().getBoolean(PREF_OSM, true),
            Config.getPref().getBoolean(PREF_GPX, true),
            Config.getPref().getBoolean(PREF_REFERENCE, true),
            Config.getPref().getBoolean(PREF_APPLY, true),
            Config.getPref().getBoolean(PREF_SELECT, true),
            true
        );
    }

    /** Saves or clears remembered choices in JOSM preferences. */
    static void persistChoices(LoadChoices c) {
        if (c == null) {
            return;
        }
        Config.getPref().putBoolean(PREF_REMEMBER, c.remember());
        if (c.remember()) {
            Config.getPref().putBoolean(PREF_OSM, c.loadOsm());
            Config.getPref().putBoolean(PREF_GPX, c.loadGpx());
            Config.getPref().putBoolean(PREF_REFERENCE, c.createReference());
            Config.getPref().putBoolean(PREF_APPLY, c.applyOsm());
            Config.getPref().putBoolean(PREF_SELECT, c.selectOsm());
        }
    }

    /**
     * Shows the choices dialog and returns the confirmed {@link LoadChoices}, or {@code null} if cancelled.
     */
    public static LoadChoices showDialog(Window owner) {
        GtfsLoadChoicesDialog dlg = new GtfsLoadChoicesDialog(owner, loadInitialChoices());
        dlg.setVisible(true);
        if (!dlg.confirmed) {
            return null;
        }
        LoadChoices choices = dlg.currentChoices();
        persistChoices(choices);
        return choices;
    }
}
