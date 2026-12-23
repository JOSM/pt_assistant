// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;

import org.openstreetmap.josm.actions.JosmAction;

/**
 * Menu action opening the DuckDB-powered GTFS Browser dialog.
 */
public class GtfsBrowserAction extends JosmAction {

    public GtfsBrowserAction() {
        super(
            tr("GTFS Browser..."),
            "gtfs",
            tr("Browse GTFS Parquet/CSV feeds, inspect schedules, load GPX shapes, and integrate into OSM"),
            null,
            true,
            "pt_assistant/gtfsbrowser",
            true
        );
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        DuckDbInstaller.runWithDuckDb(tr("The GTFS Browser"), () -> new GtfsBrowserDialog().setVisible(true));
    }
}
