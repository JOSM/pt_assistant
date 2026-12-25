// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.stoparea;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagLayout;
import java.awt.Window;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsProfileEditorDialog;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.BBox;
import org.openstreetmap.josm.tools.GBC;
import org.openstreetmap.josm.tools.Logging;

/** Shows and changes the settings of one area. */
final class AreaSettingsDialog extends JPanel {
    private static final long serialVersionUID = 1L;

    private final transient MappingArea before;
    private final transient BBox shown;
    private final JTextField name;
    private final JCheckBox move = new JCheckBox(tr("Make it the part of the map that is shown now"));
    private final JComboBox<GtfsOperatorProfile> profiles = new JComboBox<>();
    private final StopAreaPanel stopAreas;

    /**
     * Creates the settings of an area.
     *
     * @param before the area; null for a new one
     * @param shown the part of the map that is shown
     */
    AreaSettingsDialog(MappingArea before, BBox shown) {
        super(new BorderLayout());
        this.before = before;
        this.shown = shown;
        name = new JTextField(before == null ? "" : before.name(), 25);
        fillProfiles(before == null ? "" : before.profile());
        profiles.setRenderer(new DefaultListCellRenderer() {
            private static final long serialVersionUID = 1L;

            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean selected,
                    boolean focused) {
                return super.getListCellRendererComponent(list, value instanceof GtfsOperatorProfile p ? p.getName() : value,
                    index, selected, focused);
            }
        });

        JPanel top = new JPanel(new GridBagLayout());
        top.add(new JLabel(tr("Name of the area:")), GBC.std().insets(8, 4, 6, 2));
        top.add(name, GBC.eol().fill(GBC.HORIZONTAL).insets(0, 4, 8, 2));
        if (before != null) {
            top.add(move, GBC.eol().insets(8, 0, 0, 2));
        }
        top.add(new JLabel(tr("Profile for routes without a feed:")), GBC.std().insets(8, 2, 6, 2));
        top.add(profiles, GBC.std().fill(GBC.HORIZONTAL).insets(0, 2, 4, 2));
        JButton edit = new JButton(tr("Edit Profile..."));
        edit.setToolTipText(tr("How stops and routes are tagged: which members a stop gets, the roles of the first and "
            + "last stop, the names of the routes, the driving side"));
        edit.addActionListener(e -> editProfile());
        top.add(edit, GBC.eol().insets(0, 2, 8, 2));
        add(top, BorderLayout.NORTH);
        stopAreas = new StopAreaPanel(before == null || before.feeds().isEmpty()
            ? tr("No GTFS feed is linked to this area.")
            : tr("GTFS feeds that are used here: {0}", feedNames(before)), before == null ? null : before.stopAreas());
        add(stopAreas, BorderLayout.CENTER);
        // the texts only know how high they are once they are shown
        setPreferredSize(new Dimension(640, 540));
    }

    private static String feedNames(MappingArea area) {
        Map<String, String> names = GtfsOperatorProfile.loadAllProfiles().stream()
            .collect(Collectors.toMap(GtfsOperatorProfile::getId, GtfsOperatorProfile::getName, (a, b) -> b));
        return area.feeds().stream().map(id -> names.getOrDefault(id, id)).collect(Collectors.joining(", "));
    }

    private void fillProfiles(String id) {
        List<GtfsOperatorProfile> all = GtfsOperatorProfile.loadAllProfiles();
        profiles.removeAllItems();
        all.forEach(profiles::addItem);
        String wanted = id.isEmpty() ? GtfsOperatorProfile.GENERIC.getId() : id;
        all.stream().filter(p -> p.getId().equals(wanted)).findFirst().ifPresent(profiles::setSelectedItem);
    }

    /** Opens the profile, or a new one for this area if it still has the generic one. */
    private void editProfile() {
        GtfsOperatorProfile profile = (GtfsOperatorProfile) profiles.getSelectedItem();
        if (profile == null) {
            return;
        }
        if (profile.getId().equals(GtfsOperatorProfile.GENERIC.getId())) {
            if (name.getText().isBlank()) {
                JOptionPane.showMessageDialog(this, tr("Give the area a name first."));
                return;
            }
            profile = profile.asNewProfile(name.getText().trim());
        }
        Window owner = javax.swing.SwingUtilities.getWindowAncestor(this);
        GtfsProfileEditorDialog editor = new GtfsProfileEditorDialog(owner, profile, List.of(), Map.of());
        editor.setVisible(true);
        if (editor.isSavedOrReset()) {
            fillProfiles(editor.getSelectedProfileId());
        }
    }

    /** Returns the area as it is chosen. */
    MappingArea result() {
        GtfsOperatorProfile chosen = (GtfsOperatorProfile) profiles.getSelectedItem();
        String profile = chosen == null || chosen.getId().equals(GtfsOperatorProfile.GENERIC.getId()) ? "" : chosen.getId();
        return new MappingArea(name.getText().trim(), before == null || move.isSelected() ? shown : before.bounds(),
            stopAreas.chosen(), before == null ? List.of() : before.feeds(), profile);
    }

    /** Returns what is wrong with what was typed; null if nothing is. */
    String problem() {
        String typed = name.getText().trim();
        if (typed.isEmpty()) {
            return tr("Give the area a name first.");
        }
        boolean taken = MappingAreas.all().stream().anyMatch(a -> a.name().equals(typed))
            && (before == null || !before.name().equals(typed));
        return taken ? tr("There is an area with the name ''{0}'' already.", typed) : null;
    }

    /**
     * Shows the settings of the area at a place.
     *
     * @param at the place; null for the middle of the map
     * @return whether they were saved
     */
    static boolean ask(ILatLon at) {
        MapView view = MainApplication.getMap().mapView;
        Bounds b = view.getRealBounds();
        BBox shown = new BBox(b.getMinLat(), b.getMinLon(), b.getMaxLat(), b.getMaxLon());
        ILatLon place = at == null ? b.getCenter() : at;
        MappingArea area = choose(MappingAreas.at(place));
        if (area == null) {
            return false;
        }
        boolean fresh = area.bounds() == null;
        if (fresh && !(new MappingArea("", shown, null, List.of(), "").contains(place))) {
            JOptionPane.showMessageDialog(MainApplication.getMainFrame(), tr("Show the area you are mapping on the map "
                + "first: a new area is the part of the map that is shown."));
            return false;
        }
        return edit(new AreaSettingsDialog(fresh ? null : area, shown), area);
    }

    private static boolean edit(AreaSettingsDialog panel, MappingArea area) {
        boolean fresh = panel.before == null;
        Object[] options = fresh ? new Object[] {tr("Save"), tr("Cancel")}
            : new Object[] {tr("Save"), tr("Cancel"), tr("Forget this area")};
        while (true) {
            int answer = JOptionPane.showOptionDialog(MainApplication.getMainFrame(), panel, tr("Settings for this area"),
                JOptionPane.DEFAULT_OPTION, JOptionPane.PLAIN_MESSAGE, null, options, options[0]);
            try {
                if (answer == 2) {
                    MappingAreas.remove(area.name());
                    return false;
                } else if (answer != 0) {
                    return false;
                }
                String problem = panel.problem();
                if (problem == null) {
                    MappingAreas.save(fresh ? null : area.name(), panel.result());
                    panel.stopAreas.styleChanges().forEach(c -> c.apply().run());
                    return true;
                }
                JOptionPane.showMessageDialog(MainApplication.getMainFrame(), problem);
            } catch (IOException e) {
                Logging.warn(e);
                JOptionPane.showMessageDialog(MainApplication.getMainFrame(),
                    tr("Could not save the settings of the area:\n{0}", e.getMessage()));
                return false;
            }
        }
    }

    /** Returns the area to set, one without bounds for a new one, or null if the mapper cancelled. */
    private static MappingArea choose(List<MappingArea> here) {
        MappingArea fresh = new MappingArea(tr("A new area: the part of the map that is shown"), null, null, List.of(), "");
        if (here.isEmpty()) {
            return fresh;
        }
        List<MappingArea> options = new ArrayList<>(here);
        options.add(fresh);
        Object[] names = options.stream().map(MappingArea::name).toArray();
        Object chosen = JOptionPane.showInputDialog(MainApplication.getMainFrame(), tr("Which area do you want to set?"),
            tr("Settings for this area"), JOptionPane.QUESTION_MESSAGE, null, names, names[0]);
        return chosen == null ? null : options.get(java.util.Arrays.asList(names).indexOf(chosen));
    }
}
