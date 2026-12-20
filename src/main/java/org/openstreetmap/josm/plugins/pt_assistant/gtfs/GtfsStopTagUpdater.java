// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.HashMap;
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
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.CachedStopRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.ObjRef;

/**
 * Builds undoable JOSM {@link Command}s to apply tag updates from {@link GtfsStopChangeAnalyzer} to OSM stops
 * in a {@link DataSet}, enforcing removal of {@code name:<Op>} whenever {@code name} and {@code name:<Op>} match.
 * <p>
 * The edits were worked out from the cached copy of each stop. A stop whose affected tags differ in the data set
 * (edited by the mapper, or newer on the server than in the cache) is left alone, and so is a stop for which the
 * selected rows propose different values for the same tag. On every stop it changes, it also removes the tags that
 * the profile lists under "Stop tags to remove" ({@link GtfsOperatorProfile#stopTagsToRemoveAmong}).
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
        String opNameKey = profile != null ? profile.getStopOperatorNameKey() : "";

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

            Map<String, String> toSet = new LinkedHashMap<>();
            Set<String> toRemove = new LinkedHashSet<>();
            if (!merge(stopRows, toSet, toRemove)) {
                conflicting++;
                continue;
            }

            Set<String> affected = new LinkedHashSet<>(toSet.keySet());
            affected.addAll(toRemove);
            if (!opNameKey.isEmpty() && (affected.contains("name") || affected.contains(opNameKey))) {
                // whether name:<Op> is redundant depends on both
                affected.add("name");
                affected.add(opNameKey);
            }
            if (!unchangedSinceAnalysis(existing, cached, affected)) {
                outdated++;
                continue;
            }

            // null removes the tag (ChangePropertyCommand)
            Map<String, String> target = new HashMap<>();
            toSet.forEach((k, v) -> {
                if (!v.equals(existing.get(k))) {
                    target.put(k, v);
                }
            });
            for (String k : toRemove) {
                if (existing.hasKey(k)) {
                    target.put(k, null);
                }
            }
            // Invariant: whenever name and name:<Op> are equal on the resulting stop, remove name:<Op>
            if (!opNameKey.isEmpty()) {
                String finalName = target.containsKey("name") ? target.get("name") : existing.get("name");
                String finalOpName = target.containsKey(opNameKey) ? target.get(opNameKey) : existing.get(opNameKey);
                if (finalName != null && finalOpName != null && finalName.trim().equals(finalOpName.trim())) {
                    target.put(opNameKey, null);
                }
            }
            if (!target.isEmpty() && profile != null) {
                // the tags that the profile takes off every stop it changes (network, *:wikidata, ...)
                for (String k : profile.stopTagsToRemoveAmong(existing.keySet())) {
                    target.putIfAbsent(k, null);
                }
            }
            if (!target.isEmpty()) {
                commands.add(new ChangePropertyCommand(dataSet, List.of(existing), target));
            }
        }

        if (commands.isEmpty()) {
            return new UpdatePlan(null, 0, outdated, conflicting);
        }
        String desc = trn("Update tags on {0} stop from GTFS", "Update tags on {0} stops from GTFS",
            commands.size(), commands.size());
        return new UpdatePlan(new SequenceCommand(desc, commands), commands.size(), outdated, conflicting);
    }

    /**
     * Collects the edits of all rows of one stop into {@code toSet} and {@code toRemove}. Returns false if two rows
     * disagree: different values for one key, or one sets a key that another removes.
     */
    private static boolean merge(List<StopChangeRow> rows, Map<String, String> toSet, Set<String> toRemove) {
        for (StopChangeRow row : rows) {
            for (Map.Entry<String, String> e : row.tagsToSet().entrySet()) {
                String k = e.getKey();
                String v = e.getValue();
                if (k == null || k.isBlank() || v == null || v.isBlank()) {
                    continue;
                }
                String previous = toSet.putIfAbsent(k, v);
                if (previous != null && !previous.equals(v)) {
                    return false;
                }
            }
            for (String k : row.tagsToRemove()) {
                if (k != null && !k.isBlank()) {
                    toRemove.add(k);
                }
            }
        }
        for (String k : toRemove) {
            if (toSet.containsKey(k)) {
                return false;
            }
        }
        return true;
    }

    /** Returns whether every key in {@code keys} has the same value on {@code live} as in the cached copy. */
    private static boolean unchangedSinceAnalysis(OsmPrimitive live, CachedStopRow cached, Set<String> keys) {
        for (String k : keys) {
            if (!Objects.equals(trimToNull(live.get(k)), trimToNull(cached.tags().get(k)))) {
                return false;
            }
        }
        return true;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
