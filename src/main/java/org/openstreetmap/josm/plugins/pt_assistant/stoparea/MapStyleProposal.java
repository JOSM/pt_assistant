// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.List;

import org.openstreetmap.josm.gui.mappaint.MapPaintStyles;
import org.openstreetmap.josm.gui.mappaint.StyleSource;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.PTWizard;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardPage;

/**
 * What to do with the map style Public Transport v2. It puts a warning triangle on every stop that is in no
 * stop_area, so it helps those who want one for all stops, and hinders everybody else.
 */
enum MapStyleProposal {
    KEEP, ADD, TURN_ON, TURN_OFF;

    private static final String PAGE = "PublicTransportV2";
    static final String TITLE = "Public Transport v2";

    /**
     * Returns what goes with a choice of relations.
     *
     * @param style the choice
     * @param present whether JOSM has the map style
     * @param active whether it is shown
     */
    static MapStyleProposal of(StopAreaStyle style, boolean present, boolean active) {
        if (style == null) {
            return KEEP;
        }
        if (style.isForAllStops()) {
            return !present ? ADD : active ? KEEP : TURN_ON;
        }
        return present && active ? TURN_OFF : KEEP;
    }

    /** Returns what goes with a choice of relations, for the map styles that JOSM has now. */
    static MapStyleProposal of(StopAreaStyle style) {
        int index = index();
        return of(style, index >= 0, index >= 0 && MapPaintStyles.getStyles().getStyleSources().get(index).active);
    }

    /** Returns why this is proposed. */
    String reason() {
        return switch (this) {
            case KEEP -> "";
            case ADD, TURN_ON -> tr("It shows the stop areas in colour, and puts a warning triangle on each stop that is "
                + "in none.");
            case TURN_OFF -> tr("It puts a warning triangle on each stop that is in no stop area, which will be most of "
                + "them. Without it, its coloured lines along the routes are gone too.");
        };
    }

    /** Returns the change itself. */
    WizardPage.Change change() {
        return switch (this) {
            case KEEP -> null;
            case ADD -> new WizardPage.Change(tr("Add the map style ''{0}''", TITLE), () -> PTWizard.addStyle(PAGE, TITLE));
            case TURN_ON -> new WizardPage.Change(tr("Turn on the map style ''{0}''", TITLE), () -> toggle(false));
            case TURN_OFF -> new WizardPage.Change(tr("Turn off the map style ''{0}''", TITLE), () -> toggle(true));
        };
    }

    private static void toggle(boolean from) {
        int index = index();
        if (index >= 0 && MapPaintStyles.getStyles().getStyleSources().get(index).active == from) {
            MapPaintStyles.toggleStyleActive(index);
        }
    }

    private static int index() {
        List<StyleSource> sources = MapPaintStyles.getStyles().getStyleSources();
        for (int i = 0; i < sources.size(); i++) {
            if (PTWizard.isStyle(sources.get(i), PAGE)) {
                return i;
            }
        }
        return -1;
    }
}
