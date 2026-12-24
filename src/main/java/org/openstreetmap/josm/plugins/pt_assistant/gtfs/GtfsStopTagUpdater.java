// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedStopRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.ObjRef;

/**
 * Builds undoable JOSM {@link Command}s to apply tag updates from {@link GtfsStopChangeAnalyzer} to OSM stops
 * in a {@link DataSet}.
 * <p>
 * The edits were worked out from the cached copy of each stop. A stop whose affected tags differ in the data set
 * (edited by the mapper, or newer on the server than in the cache) is left alone, and so is a stop for which the
 * selected rows propose different values for the same tag. The tags that come off a stop are decided by
 * {@link GtfsOperatorProfile#completeStopEdit}, as in the analyzer, once the rows of a stop are merged.
 */
public final class GtfsStopTagUpdater {

    /**
     * What applying a selection of rows would do.
     *
     * @param command the undoable command, or {@code null} if no stop changes
     * @param stopsChanged the number of stops that the command changes
     * @param stopsOutdated the number of stops skipped because their tags changed since the analysis
     * @param stopsConflicting the number of stops skipped because their selected rows disagree
     */
    public record UpdatePlan(Command command, int stopsChanged, int stopsOutdated, int stopsConflicting) {
    }

    private GtfsStopTagUpdater() {
    }

    /** Builds the update of the given stop change rows in {@code dataSet}. */
    public static UpdatePlan buildUpdate(DataSet dataSet, List<StopChangeRow> rows, GtfsOperatorProfile profile) {
        if (dataSet == null || rows == null || rows.isEmpty()) {
            return new UpdatePlan(null, 0, 0, 0);
        }
        GtfsOperatorProfile active = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        List<String> opNameKeys = active.getStopOperatorNameKeys();

        Map<ObjRef, List<StopChangeRow>> byStop = new LinkedHashMap<>();
        for (StopChangeRow row : rows) {
            if (row != null && row.hasTagEdits() && row.osmStop() != null) {
                byStop.computeIfAbsent(row.osmStop().objRef(), k -> new ArrayList<>()).add(row);
            }
        }

        List<Command> commands = new ArrayList<>();
        int outdated = 0;
        int conflicting = 0;
        for (List<StopChangeRow> stopRows : byStop.values()) {
            CachedStopRow cached = stopRows.get(0).osmStop();
            OsmPrimitiveType type = "w".equals(cached.osmType()) ? OsmPrimitiveType.WAY : OsmPrimitiveType.NODE;
            OsmPrimitive existing = dataSet.getPrimitiveById(new SimplePrimitiveId(cached.osmId(), type));
            if (existing == null || existing.isDeleted() || existing.isIncomplete()) {
                continue;
            }

            Map<String, String> edits = TagEdits.merge(stopRows, StopChangeRow::tagsToSet, StopChangeRow::tagsToRemove);
            if (edits == null) {
                conflicting++;
                continue;
            }

            Set<String> affected = new LinkedHashSet<>(edits.keySet());
            for (String opNameKey : opNameKeys) {
                if (affected.contains("name") || affected.contains(opNameKey)) {
                    // whether name:<Op> is redundant depends on both
                    affected.add("name");
                    affected.add(opNameKey);
                }
            }
            Map<String, String> liveTags = existing.getKeys();
            if (!TagEdits.unchanged(liveTags, cached.tags(), affected)) {
                outdated++;
                continue;
            }

            active.completeStopEdit(liveTags, edits);
            if (!edits.isEmpty()) {
                // a null value removes the tag
                commands.add(new ChangePropertyCommand(dataSet, List.of(existing), edits));
            }
        }

        if (commands.isEmpty()) {
            return new UpdatePlan(null, 0, outdated, conflicting);
        }
        String desc = trn("Update tags on {0} stop from GTFS", "Update tags on {0} stops from GTFS",
            commands.size(), commands.size());
        return new UpdatePlan(new SequenceCommand(desc, commands), commands.size(), outdated, conflicting);
    }
}
