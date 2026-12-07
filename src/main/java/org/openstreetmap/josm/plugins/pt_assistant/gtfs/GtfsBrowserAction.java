// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;

import javax.swing.JOptionPane;

import org.openstreetmap.josm.actions.JosmAction;
import org.openstreetmap.josm.gui.MainApplication;

/**
 * Menu action opening the DuckDB-powered GTFS Browser dialog.
 */
public class GtfsBrowserAction extends JosmAction {

    public GtfsBrowserAction() {
        super(
            tr("GTFS Browser..."),
            "bus",
            tr("Browse GTFS Parquet/CSV feeds, inspect schedules, load GPX shapes, and integrate into OSM"),
            null,
            false
        );
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        if (!DuckDbBridge.isAvailable()) {
            JOptionPane.showMessageDialog(
                MainApplication.getMainFrame(),
                tr("The GTFS Browser requires the ''duckdb-geoparquet'' JOSM plugin.\n"
                    + "Please install and enable duckdb-geoparquet.jar, then restart JOSM."),
                tr("DuckDB Plugin Required"),
                JOptionPane.WARNING_MESSAGE
            );
            return;
        }
        new GtfsBrowserDialog().setVisible(true);
    }
}
