// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer.TripChangeRow;

/**
 * Safely builds undoable JOSM {@link Command}s to apply tag updates from {@link GtfsTripChangeAnalyzer} to OSM
 * {@code route} relations in a {@link DataSet}. Skips relations whose affected tags in the layer have diverged from
 * the cached copy the list was computed from.
 */
public final class GtfsTripTagUpdater {

    /** Result of building the tag update command. */
    public record BuildResult(Command command, int updatedCount, int skippedStale, int skippedConflict) {
    }

    private GtfsTripTagUpdater() {
    }

    /**
     * Builds a single undoable {@link Command} applying tag edits from {@code rows} to matching relations in
     * {@code dataSet}.
     */
    public static BuildResult buildUpdateCommand(DataSet dataSet, List<TripChangeRow> rows) {
        if (dataSet == null || rows == null || rows.isEmpty()) {
            return new BuildResult(null, 0, 0, 0);
        }
        Map<Long, List<TripChangeRow>> byRelation = new LinkedHashMap<>();
        for (TripChangeRow row : rows) {
            if (row != null && row.hasTagEdits() && row.osmRoute() != null) {
                byRelation.computeIfAbsent(row.osmRoute().osmId(), k -> new ArrayList<>()).add(row);
            }
        }

        List<Command> commands = new ArrayList<>();
        int skippedStale = 0;
        int skippedConflict = 0;

        for (Map.Entry<Long, List<TripChangeRow>> entry : byRelation.entrySet()) {
            long relId = entry.getKey();
            List<TripChangeRow> relRows = entry.getValue();
            OsmPrimitive existing = dataSet.getPrimitiveById(new SimplePrimitiveId(relId, OsmPrimitiveType.RELATION));
            if (existing == null || existing.isDeleted() || existing.isIncomplete()) {
                continue;
            }
            // Merge all proposed tag edits for this relation; detect conflicts
            Map<String, String> merged = new LinkedHashMap<>();
            Set<String> affectedKeys = new LinkedHashSet<>();
            boolean conflict = false;
            for (TripChangeRow r : relRows) {
                for (Map.Entry<String, String> e : r.tagsToSet().entrySet()) {
                    String k = e.getKey();
                    String v = e.getValue();
                    if (k == null || k.isBlank() || v == null || v.isBlank()) {
                        continue;
                    }
                    affectedKeys.add(k);
                    if (merged.containsKey(k) && !Objects.equals(merged.get(k), v)) {
                        conflict = true;
                        break;
                    }
                    merged.put(k, v);
                }
                if (conflict) {
                    break;
                }
                for (String k : r.tagsToRemove()) {
                    if (k == null || k.isBlank()) {
                        continue;
                    }
                    affectedKeys.add(k);
                    if (merged.containsKey(k) && merged.get(k) != null) {
                        conflict = true;
                        break;
                    }
                    merged.put(k, null);
                }
                if (conflict) {
                    break;
                }
            }
            if (conflict) {
                skippedConflict++;
                continue;
            }
            // Staleness guard: ensure affected tags in the layer match the cached snapshot
            Map<String, String> cachedTags = relRows.get(0).osmRoute().tags();
            boolean stale = false;
            for (String k : affectedKeys) {
                String inLayer = existing.get(k);
                String inCache = cachedTags.get(k);
                if (!Objects.equals(inLayer, inCache)) {
                    stale = true;
                    break;
                }
            }
            if (stale) {
                skippedStale++;
                continue;
            }
            // Remove no-ops
            Map<String, String> effective = new LinkedHashMap<>();
            for (Map.Entry<String, String> e : merged.entrySet()) {
                String cur = existing.get(e.getKey());
                if (!Objects.equals(cur, e.getValue())) {
                    effective.put(e.getKey(), e.getValue());
                }
            }
            if (!effective.isEmpty()) {
                commands.add(new ChangePropertyCommand(dataSet, List.of(existing), effective));
            }
        }

        if (commands.isEmpty()) {
            return new BuildResult(null, 0, skippedStale, skippedConflict);
        }
        String desc = trn("Update tags on {0} route relation from GTFS",
            "Update tags on {0} route relations from GTFS", commands.size(), commands.size());
        return new BuildResult(new SequenceCommand(desc, commands), commands.size(), skippedStale, skippedConflict);
    }
}
