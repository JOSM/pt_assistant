// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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

    /**
     * Result of building the tag update command.
     *
     * @param command the command that updates the tags, or null if there is nothing to update
     * @param updatedCount the number of route relations whose tags the command updates
     * @param skippedStale the number of relations skipped because their tags changed since the list was made
     * @param skippedConflict the number of relations skipped because their rows ask for conflicting tag values
     */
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
            Map<String, String> merged = TagEdits.merge(relRows, TripChangeRow::tagsToSet, TripChangeRow::tagsToRemove);
            if (merged == null) {
                skippedConflict++;
                continue;
            }
            // Staleness guard: ensure affected tags in the layer match the cached snapshot
            Map<String, String> liveTags = existing.getKeys();
            if (!TagEdits.unchanged(liveTags, relRows.get(0).osmRoute().tags(), merged.keySet())) {
                skippedStale++;
                continue;
            }
            Map<String, String> effective = new LinkedHashMap<>(merged);
            TagEdits.dropNoOps(liveTags, effective);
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
