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
import javax.swing.JPanel;

import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.MoveCommand;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;

/**
 * Conflict resolution modal shown when a matched OSM stop diverges from GTFS
 * in position (&gt; profile threshold), {@code name}, or {@code route_ref}.
 */
public class GtfsStopConflictDialog extends JDialog {

    private final JComboBox<String> positionChoice = new JComboBox<>();
    private final JComboBox<String> nameChoice = new JComboBox<>();
    private final JComboBox<String> routeRefChoice = new JComboBox<>();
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
        super(owner, tr("Resolve Stop Conflicts — {0}", stopId), ModalityType.APPLICATION_MODAL);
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
            addRow(grid, gbc, row++, tr("name:"), nameChoice);
        }

        String safeOsmRef = osmRouteRef == null ? "" : osmRouteRef.trim();
        String safeGtfsRef = gtfsRouteRef == null ? "" : gtfsRouteRef.trim();
        if (!safeGtfsRef.isEmpty() && !safeOsmRef.equals(safeGtfsRef)) {
            routeRefChoice.addItem(tr("Keep OSM: ''{0}''", safeOsmRef));
            routeRefChoice.addItem(tr("Use GTFS: ''{0}''", safeGtfsRef));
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

    private static void addRow(JPanel panel, GridBagConstraints gbc, int row, String label, JComboBox<String> combo) {
        gbc.gridx = 0;
        gbc.gridy = row;
        gbc.weightx = 0;
        panel.add(new JLabel(label), gbc);
        gbc.gridx = 1;
        gbc.weightx = 1.0;
        panel.add(combo, gbc);
    }

    public boolean isApplyClicked() {
        return applyClicked;
    }

    public Command buildCommand(OsmPrimitive osmStop, LatLon gtfsCoor, String gtfsName, String gtfsRouteRef) {
        if (!applyClicked || osmStop == null) {
            return null;
        }
        List<Command> cmds = new ArrayList<>();
        if (positionChoice.getItemCount() > 0 && positionChoice.getSelectedIndex() == 1 && osmStop instanceof Node n) {
            cmds.add(new MoveCommand(n, gtfsCoor));
        }
        boolean updateName = nameChoice.getItemCount() > 0 && nameChoice.getSelectedIndex() == 1;
        int refIdx = routeRefChoice.getItemCount() > 0 ? routeRefChoice.getSelectedIndex() : 0;
        if (updateName || refIdx > 0) {
            OsmPrimitive target = osmStop instanceof Node n ? new Node(n) : null;
            if (target != null) {
                if (updateName) {
                    target.put("name", gtfsName);
                }
                if (refIdx == 1) {
                    target.put("route_ref", gtfsRouteRef);
                } else if (refIdx == 2) {
                    target.put("route_ref", mergeRefs(osmStop.get("route_ref"), gtfsRouteRef));
                }
                cmds.add(new ChangeCommand(osmStop, target));
            }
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
