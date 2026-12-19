// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.tools.Logging;

/**
 * The legs between the stops of a route as the cache has them (what was stored when the route was last loaded from the
 * server), for drawing next to the legs of the data being edited.
 */
public final class CachedLegs {

    /** One leg: the paths of its ways in the direction of travel. */
    public record Leg(int fromPos, int toPos, List<List<LatLon>> ways) {
    }

    private record Entry(long loadedAt, List<Leg> legs) {
    }

    private static final long MAX_AGE_MILLIS = 60_000;
    private static final Map<Long, Entry> ENTRIES = new ConcurrentHashMap<>();
    private static final ExecutorService LOADER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pt_assistant cached legs");
        t.setDaemon(true);
        return t;
    });

    private CachedLegs() {
    }

    /**
     * Returns the cached legs of the route, reading them in the background.
     *
     * @param onLoaded run when the legs have been read, for a repaint
     * @return the cached legs of the route, or an empty list while they are not read yet or the cache has none
     */
    public static List<Leg> of(long relationId, Runnable onLoaded) {
        if (relationId <= 0) {
            return List.of();
        }
        Entry entry = ENTRIES.get(relationId);
        if (entry == null || System.currentTimeMillis() - entry.loadedAt() > MAX_AGE_MILLIS) {
            // the old answer stays until the new one is there; asked again no sooner than a minute from now
            ENTRIES.put(relationId, new Entry(System.currentTimeMillis(), entry == null ? List.of() : entry.legs()));
            LOADER.submit(() -> {
                List<Leg> legs = List.of();
                try {
                    legs = read(relationId);
                } catch (Exception | LinkageError e) {
                    Logging.debug(e);
                }
                ENTRIES.put(relationId, new Entry(System.currentTimeMillis(), legs));
                if (onLoaded != null) {
                    onLoaded.run();
                }
            });
        }
        return ENTRIES.get(relationId).legs();
    }

    /** Returns the legs of a route as stored in the cache, in the order of the route. */
    static List<Leg> read(long relationId) throws java.sql.SQLException {
        OsmCacheDb.Table rows = OsmCacheDb.select(
            "SELECT l.from_pos, l.to_pos, t.seq, t.forward, "
                + "(SELECT p.shape FROM osm_path_way p WHERE p.way_id = t.way_id ORDER BY p.version DESC LIMIT 1) "
                + "FROM osm_trip_leg l JOIN osm_trip_way t ON t.relation_id = l.relation_id "
                + "AND t.seq BETWEEN l.way_from AND l.way_to WHERE l.relation_id = ? ORDER BY l.from_pos, t.seq",
            relationId);
        List<Leg> legs = new ArrayList<>();
        int currentFrom = Integer.MIN_VALUE;
        int currentTo = 0;
        List<List<LatLon>> ways = null;
        for (List<String> row : rows.rows()) {
            int from = Integer.parseInt(row.get(0));
            if (from != currentFrom) {
                if (ways != null) {
                    legs.add(new Leg(currentFrom, currentTo, ways));
                }
                currentFrom = from;
                currentTo = Integer.parseInt(row.get(1));
                ways = new ArrayList<>();
            }
            if (row.get(4) == null || row.get(4).isEmpty()) {
                continue;
            }
            List<LatLon> points = new ArrayList<>(ShapeCodec.decode(row.get(4)));
            if (!Boolean.parseBoolean(row.get(3))) {
                Collections.reverse(points);
            }
            ways.add(points);
        }
        if (ways != null) {
            legs.add(new Leg(currentFrom, currentTo, ways));
        }
        return legs;
    }
}
