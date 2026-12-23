// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;

/**
 * Tells the route relations with changes of the mapper that are not uploaded yet from those that only have the
 * changes the GTFS browser made. Applying a GTFS variant to one of the first would overwrite the mapper's work.
 */
final class GtfsUnsavedRoutes {

    /**
     * A route as the GTFS browser left it. Holds no primitives, so that it does not keep the data set alive.
     *
     * @param tags the tags of the route
     * @param members the type, id and role of each member
     */
    private record State(Map<String, String> tags, List<String> members) {
        static State of(Relation route) {
            return new State(Map.copyOf(route.getKeys()), route.getMembers().stream()
                .map(m -> m.getType().getAPIName() + "/" + m.getUniqueId() + "/" + m.getRole()).toList());
        }
    }

    private static final Map<DataSet, Map<Long, State>> APPLIED = new WeakHashMap<>();

    private GtfsUnsavedRoutes() {
    }

    /** Returns whether the route is new or has changes that are not uploaded yet, whoever made them. */
    static boolean isUnsaved(Relation route) {
        return route != null && !route.isDeleted() && (route.isNew() || route.isModified());
    }

    /** Returns whether the route has changes that are not uploaded yet and that the GTFS browser did not make. */
    static synchronized boolean hasOtherChanges(Relation route) {
        return isUnsaved(route)
            && !State.of(route).equals(APPLIED.getOrDefault(route.getDataSet(), Map.of()).get(route.getUniqueId()));
    }

    /** Remembers the routes among {@code primitives} as the GTFS browser has just left them. */
    static synchronized void remember(DataSet dataSet, Collection<? extends OsmPrimitive> primitives) {
        Map<Long, State> states = APPLIED.computeIfAbsent(dataSet, k -> new HashMap<>());
        for (OsmPrimitive p : primitives) {
            if (p instanceof Relation route && route.hasTag("type", "route")) {
                states.put(route.getUniqueId(), State.of(route));
            }
        }
    }
}
