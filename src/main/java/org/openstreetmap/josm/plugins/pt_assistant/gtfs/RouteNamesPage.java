// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.GridBagLayout;
import java.io.IOException;
import java.util.List;

import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardDialog;
import org.openstreetmap.josm.plugins.pt_assistant.wizard.WizardPage;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.Logging;

/** A wizard page for the names of the routes that no GTFS feed is set up for. */
public final class RouteNamesPage implements WizardPage {

    private final GtfsOperatorProfile profile = GtfsOperatorProfile.loadAllProfiles().stream()
        .filter(p -> p.getId().equals(GtfsOperatorProfile.GENERIC.getId())).findFirst().orElse(GtfsOperatorProfile.GENERIC);
    private final JPanel panel = new JPanel(new GridBagLayout());
    private RouteNames names = profile.getRouteNames();

    /** Creates the page. */
    public RouteNamesPage() {
        panel.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        panel.add(WizardDialog.text(introduction()), GBC.eol().fill(GBC.HORIZONTAL));
        panel.add(new RouteNamesPanel(names, "", n -> names = n), GBC.eol().insets(4, 6, 0, 6));
        panel.add(WizardDialog.text(tr("This is for routes of operators without a GTFS feed that you set up. Each feed has "
            + "this choice in its own settings.")), GBC.eol().fill(GBC.HORIZONTAL));
        panel.add(new JPanel(), GBC.eol().fill(GBC.BOTH));
    }

    /** Returns what the choice is about. */
    static String introduction() {
        return tr("The name of a route follows from its operator, number and termini. Some mappers put it in the "
            + "name tag, others find that this tag is for real names only. JOSM can show the name without the tag.");
    }

    void choose(RouteNames chosen) {
        names = chosen;
    }

    @Override
    public String getTitle() {
        return tr("Route names");
    }

    @Override
    public JComponent getComponent() {
        return panel;
    }

    @Override
    public List<Change> getChanges() {
        if (names.equals(profile.getRouteNames())) {
            return List.of();
        }
        RouteNames chosen = names;
        return List.of(new Change(String.join("; ", chosen.describe()), () -> save(chosen)));
    }

    private void save(RouteNames chosen) {
        try {
            GtfsOperatorProfile.saveToUserDirectory(profile.withRouteNames(chosen));
        } catch (IOException e) {
            Logging.error(e);
            JOptionPane.showMessageDialog(MainApplication.getMainFrame(), tr("Could not save profile:\n{0}", e.getMessage()),
                tr("Profile Save Error"), JOptionPane.ERROR_MESSAGE);
        }
    }
}
