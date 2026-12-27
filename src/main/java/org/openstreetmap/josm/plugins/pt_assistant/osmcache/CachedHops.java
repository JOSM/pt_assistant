// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.io.OsmTransferException;

/** The ways that the routes in the cache take from stop to stop, also of routes that are not loaded. */
public final class CachedHops {

    /** With fewer stops in common than this, a route has no stretch over several stops to offer. */
    private static final int MIN_COMMON_STOPS = 3;
    private static final int MOST_ROUTES = 40;

    /**
     * A route of the cache.
     *
     * @param relationId its id
     * @param ref the public number of its line, or an empty string
     * @param hops its ways from stop to stop, where they join up
     */
    public record Route(long relationId, String ref, List<LearnedHops.Hop> hops) {
    }

    private CachedHops() {
    }

    /**
     * Reads the routes that have at least three of these stops, those with the most of them first. Not for the event
     * dispatch thread: the cache may be busy.
     *
     * @param mode the value of the route tag
     * @param stopKeys the stops, each by {@link LearnedHops#key}
     * @return the routes with their ways from stop to stop
     * @throws SQLException if the cache cannot be read
     */
    public static List<Route> read(String mode, Collection<String> stopKeys) throws SQLException {
        // the keys are a letter and a number
        String keys = stopKeys.stream().filter(k -> k != null && k.matches("[nwr]\\d+")).distinct()
            .map(k -> "'" + k + "'").collect(Collectors.joining(","));
        if (mode == null || keys.isEmpty()) {
            return List.of();
        }
        Map<Long, String> refs = new LinkedHashMap<>();
        for (List<String> row : OsmCacheDb.select("SELECT s.relation_id, any_value(r.ref) FROM osm_trip_stop s "
            + "JOIN osm_route r ON r.osm_id = s.relation_id WHERE r.route = ? AND (s.platform_type || s.platform_id IN ("
            + keys + ") OR 'n' || s.stop_position_id IN (" + keys + ")) GROUP BY s.relation_id "
            + "HAVING count(DISTINCT s.pos) >= " + MIN_COMMON_STOPS + " ORDER BY count(DISTINCT s.pos) DESC, s.relation_id "
            + "LIMIT " + MOST_ROUTES, mode).rows()) {
            refs.put(Long.parseLong(row.get(0)), row.get(1));
        }
        if (refs.isEmpty()) {
            return List.of();
        }
        String of = " WHERE relation_id IN (" + refs.keySet().stream().map(String::valueOf).collect(Collectors.joining(","))
            + ") ORDER BY relation_id, ";
        Map<Long, List<TripSnap.WayRow>> ways = new LinkedHashMap<>();
        for (List<String> row : OsmCacheDb.select("SELECT relation_id, seq, way_id, forward, linked FROM osm_trip_way"
            + of + "seq").rows()) {
            rowsOf(ways, row).add(new TripSnap.WayRow(Integer.parseInt(row.get(1)), Long.parseLong(row.get(2)),
                Boolean.parseBoolean(row.get(3)), null, null, Boolean.parseBoolean(row.get(4)), false));
        }
        Map<Long, List<TripSnap.StopRow>> stops = new LinkedHashMap<>();
        for (List<String> row : OsmCacheDb.select("SELECT relation_id, pos, platform_type, platform_id, "
            + "stop_position_id, name, way_seq FROM osm_trip_stop" + of + "pos").rows()) {
            rowsOf(stops, row).add(new TripSnap.StopRow(Integer.parseInt(row.get(1)), row.get(2).isEmpty() ? null : row.get(2),
                id(row.get(3)), id(row.get(4)), row.get(5), Integer.parseInt(row.get(6)), null));
        }
        Map<Long, List<TripSnap.LegRow>> legs = new LinkedHashMap<>();
        for (List<String> row : OsmCacheDb.select("SELECT relation_id, from_pos, to_pos, way_from, way_to, length_m, gap "
            + "FROM osm_trip_leg" + of + "from_pos").rows()) {
            rowsOf(legs, row).add(new TripSnap.LegRow(Integer.parseInt(row.get(1)), Integer.parseInt(row.get(2)),
                Integer.parseInt(row.get(3)), Integer.parseInt(row.get(4)), Double.parseDouble(row.get(5)),
                Boolean.parseBoolean(row.get(6))));
        }
        List<Route> out = new ArrayList<>();
        refs.forEach((id, ref) -> {
            List<LearnedHops.Hop> hops = LearnedHops.hopsOf(new TripSnap(ways.getOrDefault(id, List.of()),
                stops.getOrDefault(id, List.of()), legs.getOrDefault(id, List.of()), List.of()), id, Double.NaN);
            if (!hops.isEmpty()) {
                out.add(new Route(id, ref, hops));
            }
        });
        return out;
    }

    private static <T> List<T> rowsOf(Map<Long, List<T>> byRoute, List<String> row) {
        return byRoute.computeIfAbsent(Long.parseLong(row.get(0)), k -> new ArrayList<>());
    }

    private static Long id(String value) {
        return value.isEmpty() ? null : Long.valueOf(value);
    }

    /**
     * Fetches ways with their nodes from the OSM API. Those that no longer exist are not in the answer.
     *
     * @param ids the ids of the ways
     * @return the ways
     * @throws OsmTransferException if the server cannot be reached
     */
    public static DataSet fetchWays(Collection<Long> ids) throws OsmTransferException {
        DataSet answer = OsmApiFallback.fetchByIds(ids.stream().map(id -> new OsmCacheDb.ObjRef("w", id)).toList(), false);
        // a way that was deleted on the server must not delete the loaded one here
        for (long id : ids) {
            if (answer.getPrimitiveById(new SimplePrimitiveId(id, OsmPrimitiveType.WAY)) instanceof Way way
                    && (way.isDeleted() || !way.isVisible())) {
                answer.removePrimitive(way);
            }
        }
        return answer;
    }
}
