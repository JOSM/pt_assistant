// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;

import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.MoveCommand;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Way;

/**
 * Conflict resolution modal shown when a matched OSM stop diverges from GTFS
 * in position (&gt; profile threshold), {@code name}, or {@code route_ref}.
 */
public class GtfsStopConflictDialog extends JDialog {

    private final JComboBox<String> positionChoice = new JComboBox<>();
    private final JComboBox<String> nameChoice = new JComboBox<>();
    private final JComboBox<String> routeRefChoice = new JComboBox<>();
    private final GtfsOperatorProfile profile;
    private boolean applyClicked;

    public GtfsStopConflictDialog(
        Window owner,
        String stopId,
        OsmPrimitive osmStop,
        double distanceMeters,
        double maxDistMeters,
        LatLon gtfsCoor,
        String osmName,
        String gtfsName,
        String osmRouteRef,
        String gtfsRouteRef
    ) {
        this(owner, stopId, osmStop, distanceMeters, maxDistMeters, gtfsCoor,
            osmName, gtfsName, osmRouteRef, gtfsRouteRef, null);
    }

    public GtfsStopConflictDialog(
        Window owner,
        String stopId,
        OsmPrimitive osmStop,
        double distanceMeters,
        double maxDistMeters,
        LatLon gtfsCoor,
        String osmName,
        String gtfsName,
        String osmRouteRef,
        String gtfsRouteRef,
        GtfsOperatorProfile profile
    ) {
        super(owner, tr("Resolve Stop Conflicts — {0}", stopId), ModalityType.APPLICATION_MODAL);
        this.profile = profile;
        setLayout(new BorderLayout(8, 8));

        JPanel grid = new JPanel(new GridBagLayout());
        grid.setBorder(BorderFactory.createEmptyBorder(12, 12, 8, 12));
        GridBagConstraints gbc = new GridBagConstraints();
        gbc.insets = new Insets(4, 6, 4, 6);
        gbc.anchor = GridBagConstraints.WEST;
        gbc.fill = GridBagConstraints.HORIZONTAL;

        int row = 0;
        if (distanceMeters > maxDistMeters && osmStop instanceof Node && gtfsCoor != null && gtfsCoor.isValid()) {
            positionChoice.addItem(tr("Keep OSM position ({0} m away)", String.format(Locale.ROOT, "%.1f", distanceMeters)));
            positionChoice.addItem(tr("Move OSM node to GTFS ({0}, {1})",
                String.format(Locale.ROOT, "%.6f", gtfsCoor.lat()),
                String.format(Locale.ROOT, "%.6f", gtfsCoor.lon())));
            addRow(grid, gbc, row++, tr("Position (>{0} m):", String.format(Locale.ROOT, "%.0f", maxDistMeters)),
                positionChoice);
        }

        String safeOsmName = osmName == null ? "" : osmName.trim();
        String safeGtfsName = gtfsName == null ? "" : gtfsName.trim();
        if (!safeGtfsName.isEmpty() && !safeOsmName.equals(safeGtfsName)) {
            nameChoice.addItem(tr("Keep OSM: ''{0}''", safeOsmName));
            nameChoice.addItem(tr("Use GTFS: ''{0}''", safeGtfsName));
            nameChoice.setSelectedIndex(1);
            JPanel namePanel = new JPanel(new BorderLayout(4, 0));
            namePanel.add(nameChoice, BorderLayout.CENTER);
            if (profile != null && !safeOsmName.isEmpty()) {
                JButton addRuleBtn = new JButton(tr("Add Rule..."));
                addRuleBtn.setToolTipText(tr("Add a profile rule converting ''{0}'' -> ''{1}''", safeGtfsName, safeOsmName));
                addRuleBtn.addActionListener(e -> addNameRuleFromOsm(owner, profile, safeGtfsName, safeOsmName));
                namePanel.add(addRuleBtn, BorderLayout.EAST);
            }
            addRow(grid, gbc, row++, tr("name:"), namePanel);
        }

        String safeOsmRef = osmRouteRef == null ? "" : osmRouteRef.trim();
        String safeGtfsRef = gtfsRouteRef == null ? "" : gtfsRouteRef.trim();
        if (!safeGtfsRef.isEmpty() && !safeOsmRef.equals(safeGtfsRef)) {
            routeRefChoice.addItem(tr("Keep OSM: ''{0}''", safeOsmRef));
            routeRefChoice.addItem(tr("Use GTFS: ''{0}''", safeGtfsRef));
            routeRefChoice.setSelectedIndex(1);
            if (!safeOsmRef.isEmpty()) {
                routeRefChoice.addItem(tr("Merge both: ''{0}''", mergeRefs(safeOsmRef, safeGtfsRef)));
            }
            addRow(grid, gbc, row++, tr("route_ref:"), routeRefChoice);
        }

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 6));
        JButton applyBtn = new JButton(tr("Apply Selected"));
        applyBtn.addActionListener(e -> {
            applyClicked = true;
            dispose();
        });
        JButton cancelBtn = new JButton(tr("Keep OSM / Close"));
        cancelBtn.addActionListener(e -> dispose());
        buttons.add(applyBtn);
        buttons.add(cancelBtn);

        add(grid, BorderLayout.CENTER);
        add(buttons, BorderLayout.SOUTH);
        pack();
        setLocationRelativeTo(owner);
    }

    private static void addRow(JPanel panel, GridBagConstraints gbc, int row, String label, java.awt.Component comp) {
        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.weightx = 0;
        panel.add(new JLabel(label), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        panel.add(comp, gbc);
    }

    private static void addNameRuleFromOsm(
        Window owner,
        GtfsOperatorProfile profile,
        String gtfsName,
        String osmName
    ) {
        String pattern = JOptionPane.showInputDialog(owner,
            tr("Pattern to replace (from GTFS stop name):"), gtfsName);
        if (pattern == null || pattern.trim().isEmpty()) {
            return;
        }
        String replacement = JOptionPane.showInputDialog(owner,
            tr("Replacement (from OSM name):"), osmName);
        if (replacement == null) {
            return;
        }
        List<GtfsNameConverter.Rule> updatedRules = new ArrayList<>(profile.getNameConverter().getRules());
        updatedRules.add(0, new GtfsNameConverter.Rule(100, true, false, false, pattern.trim(), replacement.trim()));
        GtfsNameConverter oldConv = profile.getNameConverter();
        java.util.regex.Pattern leavePat = oldConv.getLeaveCityNameRegex().isEmpty() ? null
            : java.util.regex.Pattern.compile(oldConv.getLeaveCityNameRegex(),
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.UNICODE_CASE);
        GtfsNameConverter newConv = new GtfsNameConverter(
            updatedRules, leavePat, oldConv.getKeepCityZones(),
            oldConv.getKeepCitySubstrings(), oldConv.getCityOmissions());
        GtfsOperatorProfile updatedProfile = new GtfsOperatorProfile(
            profile.getId(), profile.getName(), profile.getAutoDetectRouteIdPrefix(),
            profile.getOperatorTag(), profile.getOperatorRefKey(), profile.getStopRefKeys(),
            profile.getLineIdRegex().isEmpty() ? null : java.util.regex.Pattern.compile(profile.getLineIdRegex()),
            profile.getNetworkByLinePrefix(), newConv,
            profile.getStopMatchDistanceMeters(), profile.getStopRouteRefKey(),
            profile.getStopDefaultTags(), profile.getExcludeRouteRefRegexes(),
            profile.getNetworkDisplayNames(), profile.getStopTagsToRemove())
            .withLeftHandTraffic(profile.isLeftHandTraffic())
            .withStopMembers(profile.getStopMembers());
        try {
            GtfsOperatorProfile.saveToUserDirectory(updatedProfile);
            JOptionPane.showMessageDialog(owner,
                tr("Saved rule ''{0}'' -> ''{1}'' to profile ''{2}''.",
                    pattern.trim(), replacement.trim(), profile.getName()));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(owner,
                tr("Could not save rule:\n{0}", ex.getMessage()),
                tr("Profile Save Error"), JOptionPane.ERROR_MESSAGE);
        }
    }

    public boolean isApplyClicked() {
        return applyClicked;
    }

    public Command buildCommand(OsmPrimitive osmStop, LatLon gtfsCoor, String gtfsName, String gtfsRouteRef) {
        if (!applyClicked || osmStop == null) {
            return null;
        }
        List<Command> cmds = new ArrayList<>();
        boolean updateName = nameChoice.getItemCount() > 0 && nameChoice.getSelectedIndex() == 1;
        int refIdx = routeRefChoice.getItemCount() > 0 ? routeRefChoice.getSelectedIndex() : 0;
        String routeRefKey = profile != null ? profile.getStopRouteRefKey() : "route_ref";

        OsmPrimitive target = osmStop instanceof Node n ? new Node(n)
            : (osmStop instanceof Way w ? new Way(w) : null);
        if (target != null) {
            if (profile != null) {
                for (String key : profile.stopTagsToRemoveAmong(target.keySet())) {
                    target.remove(key);
                }
            }
            if (updateName) {
                target.put("name", gtfsName);
            }
            if (refIdx == 1) {
                target.put(routeRefKey, gtfsRouteRef);
            } else if (refIdx == 2) {
                String existingRef = osmStop.get(routeRefKey) != null
                    ? osmStop.get(routeRefKey) : osmStop.get("route_ref");
                target.put(routeRefKey, mergeRefs(existingRef, gtfsRouteRef));
            }
            if (!target.getKeys().equals(osmStop.getKeys())) {
                cmds.add(new ChangeCommand(osmStop, target));
            }
        }
        if (positionChoice.getItemCount() > 0 && positionChoice.getSelectedIndex() == 1
            && osmStop instanceof Node n && gtfsCoor != null && gtfsCoor.isValid()) {
            cmds.add(new MoveCommand(n, gtfsCoor));
        }
        if (cmds.isEmpty()) {
            return null;
        }
        return cmds.size() == 1 ? cmds.get(0) : new SequenceCommand(tr("Resolve GTFS stop conflicts"), cmds);
    }

    private static String mergeRefs(String a, String b) {
        Set<String> merged = new LinkedHashSet<>();
        for (String part : (a == null ? "" : a).split(";")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                merged.add(t);
            }
        }
        for (String part : (b == null ? "" : b).split(";")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                merged.add(t);
            }
        }
        return String.join(";", merged);
    }
}
