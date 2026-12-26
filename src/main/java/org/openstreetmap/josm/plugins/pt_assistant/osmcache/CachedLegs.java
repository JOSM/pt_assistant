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
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.tools.Logging;

/**
 * The legs between the stops of a route as the cache has them (what was stored when the route was last loaded from the
 * server), for drawing next to the legs of the data being edited.
 */
public final class CachedLegs {

    /** One leg: the paths of its ways in the direction of travel. */
    public record Leg(int fromPos, int toPos, List<CachedWay> ways) {
    }

    /**
     * A way of a leg.
     *
     * @param id the id of the way
     * @param forward whether the route takes the way in its own direction
     * @param points the simplified shape of the way in the direction of travel: a slight bend is a straight line in it
     */
    public record CachedWay(long id, boolean forward, List<LatLon> points) {

        /** How far the ends of the way may have moved since it was stored, which rounds them to about 1 m. */
        private static final double SAME_END_METRES = 3;

        /**
         * Returns the line of the way in the direction of travel, with all its bends if the data has the way.
         *
         * @param data the data that is being edited
         * @return the points of the way in the data, or the simplified shape if the way is not there or no longer goes
         *         from the same point to the same point, for example because it was split
         */
        public List<LatLon> line(DataSet data) {
            if (!(data.getPrimitiveById(id, OsmPrimitiveType.WAY) instanceof Way way) || !way.isUsable()
                    || way.getNodesCount() < 2 || points.isEmpty()
                    || !way.getNodes().stream().allMatch(Node::isLatLonKnown)) {
                return points;
            }
            List<LatLon> line = new ArrayList<>(way.getNodes().stream().map(Node::getCoor).toList());
            if (!forward) {
                Collections.reverse(line);
            }
            return same(line.get(0), points.get(0)) && same(line.get(line.size() - 1), points.get(points.size() - 1))
                ? line : points;
        }

        private static boolean same(LatLon a, LatLon b) {
            return a.greatCircleDistance(b) <= SAME_END_METRES;
        }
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
            "SELECT l.from_pos, l.to_pos, t.way_id, t.forward, "
                + "(SELECT p.shape FROM osm_path_way p WHERE p.way_id = t.way_id ORDER BY p.version DESC LIMIT 1) "
                + "FROM osm_trip_leg l JOIN osm_trip_way t ON t.relation_id = l.relation_id "
                + "AND t.seq BETWEEN l.way_from AND l.way_to WHERE l.relation_id = ? ORDER BY l.from_pos, t.seq",
            relationId);
        List<Leg> legs = new ArrayList<>();
        int currentFrom = Integer.MIN_VALUE;
        int currentTo = 0;
        List<CachedWay> ways = null;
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
            boolean forward = Boolean.parseBoolean(row.get(3));
            if (!forward) {
                Collections.reverse(points);
            }
            ways.add(new CachedWay(Long.parseLong(row.get(2)), forward, points));
        }
        if (ways != null) {
            legs.add(new Leg(currentFrom, currentTo, ways));
        }
        return legs;
    }
}
