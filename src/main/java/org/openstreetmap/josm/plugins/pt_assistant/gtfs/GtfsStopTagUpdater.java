// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;

/**
 * Builds undoable JOSM {@link Command}s to apply tag updates from {@link GtfsStopChangeAnalyzer} to OSM stops
 * in a {@link DataSet}, enforcing removal of {@code name:<Op>} whenever {@code name} and {@code name:<Op>} match.
 */
public final class GtfsStopTagUpdater {

    private GtfsStopTagUpdater() {
    }

    /**
     * Builds a single undoable {@link Command} updating the given stop change rows in {@code dataSet}, or returns
     * {@code null} if none of the rows produce any change.
     */
    public static Command buildUpdateCommand(
        DataSet dataSet,
        List<StopChangeRow> rows,
        GtfsOperatorProfile profile
    ) {
        if (dataSet == null || rows == null || rows.isEmpty()) {
            return null;
        }
        String opNameKey = profile != null ? profile.getStopOperatorNameKey() : "";
        List<Command> commands = new ArrayList<>();

        for (StopChangeRow row : rows) {
            if (row == null || !row.hasTagEdits() || row.osmStop() == null) {
                continue;
            }
            OsmPrimitiveType type = "w".equals(row.osmStop().osmType())
                ? OsmPrimitiveType.WAY : OsmPrimitiveType.NODE;
            OsmPrimitive existing = dataSet.getPrimitiveById(new SimplePrimitiveId(row.osmStop().osmId(), type));
            if (existing == null || existing.isDeleted() || existing.isIncomplete()) {
                continue;
            }
            OsmPrimitive updated = clonePrimitive(existing);
            if (updated == null) {
                continue;
            }
            boolean changed = false;
            for (Map.Entry<String, String> e : row.tagsToSet().entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (k == null || k.isBlank() || v == null || v.isBlank()) {
                    continue;
                }
                if (!v.equals(existing.get(k))) {
                    updated.put(k, v);
                    changed = true;
                }
            }
            for (String k : row.tagsToRemove()) {
                if (k != null && !k.isBlank() && updated.hasKey(k)) {
                    updated.remove(k);
                    changed = true;
                }
            }
            // Invariant: whenever name and name:<Op> are equal on the resulting stop, remove name:<Op>
            if (!opNameKey.isEmpty() && updated.hasKey(opNameKey)) {
                String finalName = updated.get("name");
                String finalOpName = updated.get(opNameKey);
                if (finalName != null && finalName.trim().equals(finalOpName == null ? "" : finalOpName.trim())) {
                    updated.remove(opNameKey);
                    changed = true;
                }
            }
            if (changed) {
                commands.add(new ChangeCommand(existing, updated));
            }
        }

        if (commands.isEmpty()) {
            return null;
        }
        String desc = trn("Update tags on {0} stop from GTFS", "Update tags on {0} stops from GTFS",
            commands.size(), commands.size());
        return new SequenceCommand(desc, commands);
    }

    private static OsmPrimitive clonePrimitive(OsmPrimitive p) {
        if (p instanceof Node n) {
            return new Node(n);
        }
        if (p instanceof Way w) {
            return new Way(w);
        }
        return null;
    }
}
