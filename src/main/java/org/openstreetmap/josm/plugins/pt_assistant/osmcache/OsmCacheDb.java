// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbGtfsFeed;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.spi.preferences.Config;

import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;

/**
 * Persistent DuckDB cache of OSM public-transport objects (stops, route, route_master and stop_area relations),
 * plus a copy of the GTFS stops / stop sequences, and views that compare the two.
 *
 * <p>Stops are matched to GTFS through the "strong" reference keys {@link #STRONG_STOP_KEYS}.
 */
public final class OsmCacheDb {

    /** OSM tag keys whose value is a GTFS stop_id. */
    public static final List<String> STRONG_STOP_KEYS = List.of("gtfs:stop_id", "ref:De_Lijn");
    private static final List<String> WEAK_STOP_KEYS = List.of("ref:IFOPT", "local_ref", "ref");
    private static final String[] LIFECYCLE_PREFIXES = {"disused:", "abandoned:", "was:", "razed:", "removed:"};

    /** Distance in metres beyond which a stop counts as "far" from its GTFS position. */
    public static final int FAR_STOP_METRES = 50;

    /** Tag put on objects that were provisioned from the cache; JOSM discards it on upload. */
    public static final String CONVERTED_BY = "converted_by";

    private static final Object LOCK = new Object();

    private OsmCacheDb() {
    }

    public static Path databasePath() {
        return Config.getDirs().getUserDataDirectory(true).toPath().resolve("pt_assistant").resolve("osm_cache.duckdb");
    }

    /** Opens the persistent cache and makes sure tables and views exist. Caller closes the connection. */
    private static Connection open() throws SQLException {
        try {
            Files.createDirectories(databasePath().getParent());
        } catch (java.io.IOException e) {
            throw new SQLException("Cannot create cache directory", e);
        }
        Connection conn = DuckDbBridge.openFileConnection(databasePath());
        try (Statement st = conn.createStatement()) {
            for (String sql : SCHEMA) {
                st.execute(sql);
            }
        } catch (SQLException e) {
            conn.close();
            throw e;
        }
        return conn;
    }

    // ---------------------------------------------------------------- ingest of OSM data

    /** Counts of what an ingest wrote. */
    public record IngestResult(int stops, int routes, int routeMasters, int stopAreas) {
        public int total() {
            return stops + routes + routeMasters + stopAreas;
        }
    }

    /** @return whether this primitive is a public-transport stop that the cache stores */
    public static boolean isStop(OsmPrimitive p) {
        if (p instanceof Relation) {
            return false;
        }
        String pt = p.get("public_transport");
        if ("platform".equals(pt) || "stop_position".equals(pt)) {
            return true;
        }
        String hw = p.get("highway");
        String rw = p.get("railway");
        return "bus_stop".equals(hw) || "platform".equals(hw)
            || "tram_stop".equals(rw) || "halt".equals(rw) || "stop".equals(rw) || "platform".equals(rw);
    }

    private static boolean isRelationOfType(OsmPrimitive p, String type) {
        return p instanceof Relation && type.equals(p.get("type"));
    }

    /** @return whether this primitive is something the cache stores. */
    public static boolean isRelevant(OsmPrimitive p) {
        return isStop(p) || isRelationOfType(p, "route") || isRelationOfType(p, "route_master")
            || (p instanceof Relation && "stop_area".equals(p.get("public_transport")));
    }

    /** @return whether the primitive reflects server state (not a local edit or new object) */
    public static boolean isServerState(OsmPrimitive p) {
        return !p.hasKey(CONVERTED_BY) && !p.isNew() && !p.isModified() && !p.isDeleted() && !p.isIncomplete() && p.isUsable()
            && p.getUniqueId() > 0;
    }

    /**
     * Stores the given primitives. Primitives that are not server state or not PT-related are ignored.
     */
    public static IngestResult ingest(Collection<? extends OsmPrimitive> primitives) throws SQLException {
        List<OsmPrimitive> stops = new ArrayList<>();
        List<Relation> routes = new ArrayList<>();
        List<Relation> masters = new ArrayList<>();
        List<Relation> areas = new ArrayList<>();
        for (OsmPrimitive p : primitives) {
            if (!isServerState(p) || !isRelevant(p)) {
                continue;
            }
            if (isStop(p)) {
                stops.add(p);
            } else if (isRelationOfType(p, "route")) {
                routes.add((Relation) p);
            } else if (isRelationOfType(p, "route_master")) {
                masters.add((Relation) p);
            } else {
                areas.add((Relation) p);
            }
        }
        if (stops.isEmpty() && routes.isEmpty() && masters.isEmpty() && areas.isEmpty()) {
            return new IngestResult(0, 0, 0, 0);
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try {
                    writeStops(conn, stops);
                    writeRoutes(conn, routes);
                    writeRelationGroup(conn, masters, "osm_route_master", "osm_route_master_member", "master_id");
                    writeRelationGroup(conn, areas, "osm_stop_area", "osm_stop_area_member", "area_id");
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }
        }
        return new IngestResult(stops.size(), routes.size(), masters.size(), areas.size());
    }

    private static String typeCode(OsmPrimitive p) {
        return p instanceof Node ? "n" : p instanceof Way ? "w" : "r";
    }

    private static String typeCode(RelationMember m) {
        return m.isNode() ? "n" : m.isWay() ? "w" : "r";
    }

    private static String tagsJson(OsmPrimitive p) {
        JsonObjectBuilder b = Json.createObjectBuilder();
        p.getKeys().forEach(b::add);
        return b.build().toString();
    }

    private static String lifecycle(OsmPrimitive p) {
        for (String key : p.keySet()) {
            for (String prefix : LIFECYCLE_PREFIXES) {
                if (key.startsWith(prefix) && !key.equals(prefix)) {
                    return prefix.substring(0, prefix.length() - 1);
                }
            }
        }
        if ("yes".equals(p.get("disused"))) {
            return "disused";
        }
        return null;
    }

    private static void deleteByIds(Connection conn, String table, String typeCol, String idCol,
        List<? extends OsmPrimitive> prims) throws SQLException {
        String sql = typeCol == null
            ? "DELETE FROM " + table + " WHERE " + idCol + " = ?"
            : "DELETE FROM " + table + " WHERE " + typeCol + " = ? AND " + idCol + " = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (OsmPrimitive p : prims) {
                int i = 1;
                if (typeCol != null) {
                    ps.setString(i++, typeCode(p));
                }
                ps.setLong(i, p.getUniqueId());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void writeStops(Connection conn, List<OsmPrimitive> stops) throws SQLException {
        if (stops.isEmpty()) {
            return;
        }
        deleteByIds(conn, "osm_stop", "osm_type", "osm_id", stops);
        deleteByIds(conn, "osm_stop_ref", "osm_type", "osm_id", stops);
        try (PreparedStatement del = conn.prepareStatement("DELETE FROM osm_way_node WHERE way_id = ?");
             PreparedStatement wn = conn.prepareStatement("INSERT INTO osm_way_node VALUES (?,?,?,?,?)")) {
            for (OsmPrimitive p : stops) {
                if (p instanceof Way w) {
                    del.setLong(1, w.getUniqueId());
                    del.addBatch();
                    int seq = 0;
                    for (Node n : w.getNodes()) {
                        wn.setLong(1, w.getUniqueId());
                        wn.setInt(2, ++seq);
                        wn.setLong(3, n.getUniqueId());
                        if (n.isLatLonKnown()) {
                            wn.setDouble(4, n.lat());
                            wn.setDouble(5, n.lon());
                        } else {
                            wn.setNull(4, java.sql.Types.DOUBLE);
                            wn.setNull(5, java.sql.Types.DOUBLE);
                        }
                        wn.addBatch();
                    }
                }
            }
            del.executeBatch();
            wn.executeBatch();
        }
        try (PreparedStatement ins = conn.prepareStatement(
                "INSERT INTO osm_stop VALUES (?,?,?,?,?,?,?,?,?,?,?,now())");
             PreparedStatement ref = conn.prepareStatement("INSERT INTO osm_stop_ref VALUES (?,?,?,?,?)")) {
            for (OsmPrimitive p : stops) {
                double lat = Double.NaN;
                double lon = Double.NaN;
                if (p instanceof Node n && n.isLatLonKnown()) {
                    lat = n.lat();
                    lon = n.lon();
                } else if (p.getBBox() != null && p.getBBox().isValid()) {
                    lat = (p.getBBox().getTopLeftLat() + p.getBBox().getBottomRightLat()) / 2;
                    lon = (p.getBBox().getTopLeftLon() + p.getBBox().getBottomRightLon()) / 2;
                }
                String kind = "stop_position".equals(p.get("public_transport")) ? "stop_position" : "platform";
                int i = 1;
                ins.setString(i++, typeCode(p));
                ins.setLong(i++, p.getUniqueId());
                ins.setInt(i++, p.getVersion());
                if (Double.isNaN(lat)) {
                    ins.setNull(i++, java.sql.Types.DOUBLE);
                    ins.setNull(i++, java.sql.Types.DOUBLE);
                } else {
                    ins.setDouble(i++, lat);
                    ins.setDouble(i++, lon);
                }
                ins.setString(i++, kind);
                ins.setString(i++, p.get("name"));
                ins.setString(i++, p.get("ref"));
                ins.setString(i++, p.get("gtfs:stop_id"));
                ins.setString(i++, lifecycle(p));
                ins.setString(i, tagsJson(p));
                ins.addBatch();
                addRefs(ref, p, STRONG_STOP_KEYS, true);
                addRefs(ref, p, WEAK_STOP_KEYS, false);
            }
            ins.executeBatch();
            ref.executeBatch();
        }
    }

    private static void addRefs(PreparedStatement ref, OsmPrimitive p, List<String> keys, boolean strong)
        throws SQLException {
        for (String key : keys) {
            String value = p.get(key);
            if (value == null || value.isBlank()) {
                continue;
            }
            // multi-valued refs: "a;b"
            for (String part : value.split(";")) {
                if (part.isBlank()) {
                    continue;
                }
                ref.setString(1, typeCode(p));
                ref.setLong(2, p.getUniqueId());
                ref.setString(3, key);
                ref.setString(4, part.trim());
                ref.setBoolean(5, strong);
                ref.addBatch();
            }
        }
    }

    private static void writeRoutes(Connection conn, List<Relation> routes) throws SQLException {
        if (routes.isEmpty()) {
            return;
        }
        deleteByIds(conn, "osm_route", null, "osm_id", routes);
        deleteByIds(conn, "osm_route_member", null, "relation_id", routes);
        try (PreparedStatement ins = conn.prepareStatement(
                "INSERT INTO osm_route VALUES (?,?,?,?,?,?,?,?,?,?,?,?,now())");
             PreparedStatement mem = conn.prepareStatement("INSERT INTO osm_route_member VALUES (?,?,?,?,?)")) {
            for (Relation r : routes) {
                int i = 1;
                ins.setLong(i++, r.getUniqueId());
                ins.setInt(i++, r.getVersion());
                ins.setString(i++, r.get("name"));
                ins.setString(i++, r.get("ref"));
                ins.setString(i++, r.get("route"));
                ins.setString(i++, r.get("from"));
                ins.setString(i++, r.get("to"));
                ins.setString(i++, r.get("operator"));
                ins.setString(i++, r.get("network"));
                ins.setString(i++, r.get("gtfs:route_id"));
                ins.setString(i++, r.get("gtfs:shape_id"));
                ins.setString(i, tagsJson(r));
                ins.addBatch();
                addMembers(mem, r.getUniqueId(), r);
            }
            ins.executeBatch();
            mem.executeBatch();
        }
    }

    private static void addMembers(PreparedStatement mem, long relId, Relation r) throws SQLException {
        int seq = 0;
        for (RelationMember m : r.getMembers()) {
            mem.setLong(1, relId);
            mem.setInt(2, ++seq);
            mem.setString(3, typeCode(m));
            mem.setLong(4, m.getMember().getUniqueId());
            mem.setString(5, m.getRole());
            mem.addBatch();
        }
    }

    private static void writeRelationGroup(Connection conn, List<Relation> rels, String table, String memberTable,
        String idCol) throws SQLException {
        if (rels.isEmpty()) {
            return;
        }
        deleteByIds(conn, table, null, "osm_id", rels);
        deleteByIds(conn, memberTable, null, idCol, rels);
        try (PreparedStatement ins = conn.prepareStatement("INSERT INTO " + table + " VALUES (?,?,?,?,?,?,?,?,now())");
             PreparedStatement mem = conn.prepareStatement("INSERT INTO " + memberTable + " VALUES (?,?,?,?,?)")) {
            for (Relation r : rels) {
                int i = 1;
                ins.setLong(i++, r.getUniqueId());
                ins.setInt(i++, r.getVersion());
                ins.setString(i++, r.get("name"));
                ins.setString(i++, r.get("ref"));
                ins.setString(i++, r.get("operator"));
                ins.setString(i++, r.get("network"));
                ins.setString(i++, r.get("gtfs:route_id"));
                ins.setString(i, tagsJson(r));
                ins.addBatch();
                addMembers(mem, r.getUniqueId(), r);
            }
            ins.executeBatch();
            mem.executeBatch();
        }
    }

    // ---------------------------------------------------------------- GTFS side

    /** Replaces the cached copy of all stops of a feed. */
    public static int syncGtfsStops(String feedId, DuckDbGtfsFeed feed) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open(); Statement st = conn.createStatement()) {
                st.execute("DELETE FROM gtfs_stop WHERE feed_id = '" + DuckDbBridge.escapeSqlString(feedId) + "'");
                return st.executeUpdate("INSERT INTO gtfs_stop SELECT '" + DuckDbBridge.escapeSqlString(feedId)
                    + "', CAST(stop_id AS VARCHAR), CAST(stop_name AS VARCHAR), TRY_CAST(stop_lat AS DOUBLE), "
                    + "TRY_CAST(stop_lon AS DOUBLE) FROM " + feed.sqlTableExpr("stops"));
            }
        }
    }

    /** Stores the stop sequences of variants; replaces earlier rows for the same feed and routes. */
    public static void syncGtfsVariants(String feedId, Collection<GtfsVariant> variants) throws SQLException {
        if (variants.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (PreparedStatement del = conn.prepareStatement(
                        "DELETE FROM gtfs_variant_stop WHERE feed_id = ? AND route_id = ? AND shape_id = ?");
                     PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO gtfs_variant_stop VALUES (?,?,?,?,?)")) {
                    for (GtfsVariant v : variants) {
                        String shape = v.getShapeId() == null ? "" : v.getShapeId();
                        del.setString(1, feedId);
                        del.setString(2, v.getRouteId());
                        del.setString(3, shape);
                        del.addBatch();
                    }
                    del.executeBatch();
                    Set<String> done = new HashSet<>();
                    for (GtfsVariant v : variants) {
                        String shape = v.getShapeId() == null ? "" : v.getShapeId();
                        // several variants may share route+shape; keep the first (most frequent) one
                        if (!done.add(v.getRouteId() + "|" + shape)) {
                            continue;
                        }
                        int seq = 0;
                        for (String stopId : v.getStopIds()) {
                            ins.setString(1, feedId);
                            ins.setString(2, v.getRouteId());
                            ins.setString(3, shape);
                            ins.setInt(4, ++seq);
                            ins.setString(5, stopId);
                            ins.addBatch();
                        }
                    }
                    ins.executeBatch();
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }
        }
    }

    // ---------------------------------------------------------------- what is missing?

    /** @return the subset of the given GTFS stop ids that are neither cached nor recently searched for */
    public static Set<String> missingStopIds(Collection<String> gtfsStopIds) throws SQLException {
        return missing(gtfsStopIds, "SELECT DISTINCT ref_value FROM osm_stop_ref WHERE strong", "stop");
    }

    /** @return the subset of the given GTFS route ids with no cached OSM route relation and no recent search */
    public static Set<String> missingRouteIds(Collection<String> gtfsRouteIds) throws SQLException {
        return missing(gtfsRouteIds, "SELECT DISTINCT gtfs_route_id FROM osm_route WHERE gtfs_route_id IS NOT NULL",
            "route");
    }

    private static Set<String> missing(Collection<String> wanted, String knownSql, String kind) throws SQLException {
        Set<String> result = new HashSet<>(wanted);
        if (result.isEmpty()) {
            return result;
        }
        synchronized (LOCK) {
            try (Connection conn = open(); Statement st = conn.createStatement()) {
                try (ResultSet rs = st.executeQuery(knownSql)) {
                    while (rs.next()) {
                        result.remove(rs.getString(1));
                    }
                }
                try (ResultSet rs = st.executeQuery("SELECT key FROM osm_fetch_attempt WHERE kind = '" + kind
                    + "' AND attempted_at > now() - INTERVAL 7 DAY")) {
                    while (rs.next()) {
                        result.remove(rs.getString(1));
                    }
                }
            }
        }
        return result;
    }

    /** Remembers that we asked Overpass for these keys, so that unfindable ones are not asked again for a week. */
    public static void recordFetchAttempt(String kind, Collection<String> keys) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open()) {
                try (PreparedStatement del = conn.prepareStatement(
                        "DELETE FROM osm_fetch_attempt WHERE kind = ? AND key = ?");
                     PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO osm_fetch_attempt VALUES (?, ?, now())")) {
                    for (String k : keys) {
                        del.setString(1, kind);
                        del.setString(2, k);
                        del.addBatch();
                        ins.setString(1, kind);
                        ins.setString(2, k);
                        ins.addBatch();
                    }
                    del.executeBatch();
                    ins.executeBatch();
                }
            }
        }
    }


    // ---------------------------------------------------------------- provisioning

    /** One cached object, ready to be turned into a JOSM primitive. */
    public record CachedObject(String type, long id, int version, double lat, double lon, String tagsJson,
        java.time.LocalDate fetched, List<CachedMember> members, List<long[]> wayNodes) {
    }

    /** Member of a cached relation. */
    public record CachedMember(String type, long id, String role) {
    }

    private static String idList(Collection<Long> ids) {
        return ids.isEmpty() ? "NULL" : ids.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
    }

    private static String strList(Collection<String> values) {
        return values.isEmpty() ? "NULL" : values.stream().map(v -> "'" + DuckDbBridge.escapeSqlString(v) + "'")
            .collect(java.util.stream.Collectors.joining(","));
    }

    private static java.time.LocalDate date(ResultSet rs, int col) throws SQLException {
        java.sql.Timestamp t = rs.getTimestamp(col);
        return t == null ? java.time.LocalDate.now() : t.toLocalDateTime().toLocalDate();
    }

    private static List<CachedMember> members(Statement st, String table, String idCol, long id)
        throws SQLException {
        List<CachedMember> list = new ArrayList<>();
        try (ResultSet rs = st.executeQuery("SELECT member_type, member_id, role FROM " + table + " WHERE " + idCol
            + " = " + id + " ORDER BY seq")) {
            while (rs.next()) {
                list.add(new CachedMember(rs.getString(1), rs.getLong(2), rs.getString(3)));
            }
        }
        return list;
    }

    /**
     * Collects what the cache knows about the given GTFS stops and routes: the stops and routes, the stops that
     * the routes use, their route_masters and the stop_areas of the stops.
     */
    public static List<CachedObject> collect(Collection<String> gtfsStopIds, Collection<String> gtfsRouteIds)
        throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open(); Statement st = conn.createStatement()) {
                List<CachedObject> out = new ArrayList<>();
                Set<Long> routeIds = new java.util.LinkedHashSet<>();
                try (ResultSet rs = st.executeQuery("SELECT osm_id FROM osm_route WHERE gtfs_route_id IN ("
                    + strList(gtfsRouteIds) + ")")) {
                    while (rs.next()) {
                        routeIds.add(rs.getLong(1));
                    }
                }
                // stops: by GTFS id or used by those routes
                Set<String> stopKeys = new java.util.LinkedHashSet<>();
                try (ResultSet rs = st.executeQuery("SELECT DISTINCT osm_type || ':' || osm_id FROM osm_stop_ref "
                    + "WHERE strong AND ref_value IN (" + strList(gtfsStopIds) + ") UNION SELECT DISTINCT "
                    + "m.member_type || ':' || m.member_id FROM osm_route_member m JOIN osm_stop s "
                    + "ON s.osm_type = m.member_type AND s.osm_id = m.member_id WHERE m.relation_id IN ("
                    + idList(routeIds) + ")")) {
                    while (rs.next()) {
                        stopKeys.add(rs.getString(1));
                    }
                }
                List<long[]> stopIdsByType = new ArrayList<>();
                try (ResultSet rs = st.executeQuery("SELECT osm_type, osm_id, version, lat, lon, tags_json, "
                    + "fetched_at FROM osm_stop WHERE osm_type || ':' || osm_id IN (" + strList(stopKeys) + ")")) {
                    List<Object[]> rows = new ArrayList<>();
                    while (rs.next()) {
                        rows.add(new Object[] {rs.getString(1), rs.getLong(2), rs.getInt(3), rs.getDouble(4),
                            rs.getDouble(5), rs.getString(6), date(rs, 7)});
                    }
                    for (Object[] r : rows) {
                        List<long[]> wayNodes = new ArrayList<>();
                        if ("w".equals(r[0])) {
                            try (ResultSet w = st.executeQuery("SELECT node_id, lat, lon FROM osm_way_node "
                                + "WHERE way_id = " + r[1] + " ORDER BY seq")) {
                                while (w.next()) {
                                    wayNodes.add(new long[] {w.getLong(1),
                                        Double.doubleToLongBits(w.getDouble(2)),
                                        Double.doubleToLongBits(w.getDouble(3))});
                                }
                            }
                        }
                        out.add(new CachedObject((String) r[0], (Long) r[1], (Integer) r[2], (Double) r[3],
                            (Double) r[4], (String) r[5], (java.time.LocalDate) r[6], List.of(), wayNodes));
                    }
                }
                collectRelations(st, out, "osm_route", "osm_route_member", "relation_id", routeIds);
                Set<Long> masterIds = new java.util.LinkedHashSet<>();
                try (ResultSet rs = st.executeQuery("SELECT DISTINCT master_id FROM osm_route_master_member "
                    + "WHERE member_type = 'r' AND member_id IN (" + idList(routeIds) + ")")) {
                    while (rs.next()) {
                        masterIds.add(rs.getLong(1));
                    }
                }
                collectRelations(st, out, "osm_route_master", "osm_route_master_member", "master_id", masterIds);
                Set<Long> areaIds = new java.util.LinkedHashSet<>();
                try (ResultSet rs = st.executeQuery("SELECT DISTINCT area_id FROM osm_stop_area_member "
                    + "WHERE member_type || ':' || member_id IN (" + strList(stopKeys) + ")")) {
                    while (rs.next()) {
                        areaIds.add(rs.getLong(1));
                    }
                }
                collectRelations(st, out, "osm_stop_area", "osm_stop_area_member", "area_id", areaIds);
                return out;
            }
        }
    }

    private static void collectRelations(Statement st, List<CachedObject> out, String table, String memberTable,
        String idCol, Set<Long> ids) throws SQLException {
        if (ids.isEmpty()) {
            return;
        }
        List<Object[]> rows = new ArrayList<>();
        try (ResultSet rs = st.executeQuery("SELECT osm_id, version, tags_json, fetched_at FROM " + table
            + " WHERE osm_id IN (" + idList(ids) + ")")) {
            while (rs.next()) {
                rows.add(new Object[] {rs.getLong(1), rs.getInt(2), rs.getString(3), date(rs, 4)});
            }
        }
        for (Object[] r : rows) {
            out.add(new CachedObject("r", (Long) r[0], (Integer) r[1], Double.NaN, Double.NaN, (String) r[2],
                (java.time.LocalDate) r[3], members(st, memberTable, idCol, (Long) r[0]), List.of()));
        }
    }

    // ---------------------------------------------------------------- reporting

    /** The comparison views offered to the user: view name to description. */
    public static final java.util.Map<String, String> REPORT_VIEWS;
    static {
        java.util.Map<String, String> m = new java.util.LinkedHashMap<>();
        m.put("v_osm_stop_not_current", "OSM stops that are disused, or whose GTFS stop id no longer exists");
        m.put("v_osm_stop_far", "OSM stops drawn more than " + FAR_STOP_METRES + " m from their GTFS position");
        m.put("v_gtfs_stop_not_in_osm", "GTFS stops without an OSM stop in the cache");
        m.put("v_route_stop_issues", "Route relations: number of missing / extra / misordered stops");
        m.put("v_route_missing_stops", "Stops in the GTFS pattern that the OSM route lacks");
        m.put("v_route_extra_stops", "Stops in the OSM route that the GTFS pattern does not serve");
        m.put("v_route_wrong_order", "Stops whose rank differs between OSM route and GTFS pattern");
        m.put("v_cache_summary", "Number of cached objects");
        REPORT_VIEWS = java.util.Collections.unmodifiableMap(m);
    }

    /** Result of a query, as strings. */
    public record Table(List<String> columns, List<List<String>> rows) {
    }

    /** Runs {@code SELECT * FROM <view>}; {@code view} must be one of {@link #REPORT_VIEWS}. */
    public static Table query(String view) throws SQLException {
        if (!REPORT_VIEWS.containsKey(view)) {
            throw new IllegalArgumentException("Unknown view " + view);
        }
        synchronized (LOCK) {
            try (Connection conn = open(); Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT * FROM " + view + " LIMIT 5000")) {
                ResultSetMetaData md = rs.getMetaData();
                List<String> cols = new ArrayList<>();
                for (int i = 1; i <= md.getColumnCount(); i++) {
                    cols.add(md.getColumnLabel(i));
                }
                List<List<String>> rows = new ArrayList<>();
                while (rs.next()) {
                    List<String> row = new ArrayList<>();
                    for (int i = 1; i <= cols.size(); i++) {
                        String v = rs.getString(i);
                        row.add(v == null ? "" : v);
                    }
                    rows.add(row);
                }
                return new Table(cols, rows);
            }
        }
    }

    // ---------------------------------------------------------------- schema

    private static final String HAVERSINE = "2 * 6371000 * asin(sqrt(pow(sin(radians((lat2 - lat1) / 2)), 2) "
        + "+ cos(radians(lat1)) * cos(radians(lat2)) * pow(sin(radians((lon2 - lon1) / 2)), 2)))";

    private static final String VARIANT_JOIN = "gv.feed_id = rv.feed_id AND gv.route_id = rv.route_id "
        + "AND gv.shape_id = rv.shape_id";

    private static final String[] SCHEMA = {
        // OSM side. osm_type is 'n', 'w' or 'r'.
        "CREATE TABLE IF NOT EXISTS osm_stop (osm_type VARCHAR, osm_id BIGINT, version INTEGER, lat DOUBLE, "
            + "lon DOUBLE, kind VARCHAR, name VARCHAR, ref VARCHAR, gtfs_stop_id VARCHAR, lifecycle VARCHAR, "
            + "tags_json VARCHAR, fetched_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS osm_way_node (way_id BIGINT, seq INTEGER, node_id BIGINT, lat DOUBLE, "
            + "lon DOUBLE)",
        "CREATE TABLE IF NOT EXISTS osm_stop_ref (osm_type VARCHAR, osm_id BIGINT, ref_key VARCHAR, "
            + "ref_value VARCHAR, strong BOOLEAN)",
        "CREATE TABLE IF NOT EXISTS osm_route (osm_id BIGINT, version INTEGER, name VARCHAR, ref VARCHAR, "
            + "route VARCHAR, from_tag VARCHAR, to_tag VARCHAR, operator VARCHAR, network VARCHAR, "
            + "gtfs_route_id VARCHAR, gtfs_shape_id VARCHAR, tags_json VARCHAR, fetched_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS osm_route_member (relation_id BIGINT, seq INTEGER, member_type VARCHAR, "
            + "member_id BIGINT, role VARCHAR)",
        "CREATE TABLE IF NOT EXISTS osm_route_master (osm_id BIGINT, version INTEGER, name VARCHAR, ref VARCHAR, "
            + "operator VARCHAR, network VARCHAR, gtfs_route_id VARCHAR, tags_json VARCHAR, fetched_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS osm_route_master_member (master_id BIGINT, seq INTEGER, member_type VARCHAR, "
            + "member_id BIGINT, role VARCHAR)",
        "CREATE TABLE IF NOT EXISTS osm_stop_area (osm_id BIGINT, version INTEGER, name VARCHAR, ref VARCHAR, "
            + "operator VARCHAR, network VARCHAR, gtfs_route_id VARCHAR, tags_json VARCHAR, fetched_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS osm_stop_area_member (area_id BIGINT, seq INTEGER, member_type VARCHAR, "
            + "member_id BIGINT, role VARCHAR)",
        // GTFS side
        "CREATE TABLE IF NOT EXISTS gtfs_stop (feed_id VARCHAR, stop_id VARCHAR, stop_name VARCHAR, lat DOUBLE, "
            + "lon DOUBLE)",
        "CREATE TABLE IF NOT EXISTS gtfs_variant_stop (feed_id VARCHAR, route_id VARCHAR, shape_id VARCHAR, "
            + "seq INTEGER, stop_id VARCHAR)",
        "CREATE TABLE IF NOT EXISTS osm_fetch_attempt (kind VARCHAR, key VARCHAR, attempted_at TIMESTAMP)",

        "CREATE OR REPLACE MACRO haversine_m(lat1, lon1, lat2, lon2) AS " + HAVERSINE,

        // stops
        "CREATE OR REPLACE VIEW v_osm_stop_gtfs_match AS "
            + "SELECT s.osm_type, s.osm_id, s.name AS osm_name, s.lat AS osm_lat, s.lon AS osm_lon, s.lifecycle, "
            + "r.ref_key, g.feed_id, g.stop_id AS gtfs_stop_id, g.stop_name AS gtfs_name, g.lat AS gtfs_lat, "
            + "g.lon AS gtfs_lon, round(haversine_m(s.lat, s.lon, g.lat, g.lon)) AS distance_m "
            + "FROM osm_stop s JOIN osm_stop_ref r ON r.osm_type = s.osm_type AND r.osm_id = s.osm_id AND r.strong "
            + "JOIN gtfs_stop g ON g.stop_id = r.ref_value",
        "CREATE OR REPLACE VIEW v_osm_stop_far AS SELECT * FROM v_osm_stop_gtfs_match "
            + "WHERE distance_m > " + FAR_STOP_METRES + " ORDER BY distance_m DESC",
        "CREATE OR REPLACE VIEW v_osm_stop_not_current AS "
            + "SELECT s.osm_type, s.osm_id, s.name, 'lifecycle tag: ' || s.lifecycle AS reason, "
            + "CAST(NULL AS VARCHAR) AS gtfs_stop_id FROM osm_stop s WHERE s.lifecycle IS NOT NULL "
            + "UNION ALL "
            + "SELECT s.osm_type, s.osm_id, s.name, 'GTFS stop id not in any loaded feed', r.ref_value "
            + "FROM osm_stop s JOIN osm_stop_ref r ON r.osm_type = s.osm_type AND r.osm_id = s.osm_id AND r.strong "
            + "WHERE EXISTS (SELECT 1 FROM gtfs_stop) "
            + "AND NOT EXISTS (SELECT 1 FROM gtfs_stop g WHERE g.stop_id = r.ref_value)",
        "CREATE OR REPLACE VIEW v_gtfs_stop_not_in_osm AS SELECT g.* FROM gtfs_stop g WHERE NOT EXISTS "
            + "(SELECT 1 FROM osm_stop_ref r WHERE r.strong AND r.ref_value = g.stop_id)",

        // routes
        "CREATE OR REPLACE VIEW v_osm_route_stop_members AS "
            + "WITH m AS (SELECT relation_id, seq, member_type, member_id, role, "
            + "CASE WHEN role LIKE 'platform%' THEN 'platform' ELSE 'stop' END AS kind FROM osm_route_member "
            + "WHERE role LIKE 'platform%' OR role LIKE 'stop%'), "
            + "pref AS (SELECT relation_id, CASE WHEN bool_or(kind = 'platform') THEN 'platform' ELSE 'stop' END "
            + "AS kind FROM m GROUP BY relation_id) "
            + "SELECT m.relation_id, row_number() OVER (PARTITION BY m.relation_id ORDER BY m.seq) AS pos, "
            + "m.member_type, m.member_id, m.role FROM m JOIN pref ON pref.relation_id = m.relation_id "
            + "AND pref.kind = m.kind",
        "CREATE OR REPLACE VIEW v_osm_route_stop_ids AS "
            + "SELECT sm.relation_id, sm.pos, sm.member_type, sm.member_id, r.ref_value AS gtfs_stop_id "
            + "FROM v_osm_route_stop_members sm LEFT JOIN osm_stop_ref r ON r.osm_type = sm.member_type "
            + "AND r.osm_id = sm.member_id AND r.strong",
        "CREATE OR REPLACE VIEW v_route_variant AS "
            + "SELECT rt.osm_id AS relation_id, rt.name, rt.ref, v.feed_id, v.route_id, v.shape_id "
            + "FROM osm_route rt JOIN (SELECT DISTINCT feed_id, route_id, shape_id FROM gtfs_variant_stop) v "
            + "ON v.route_id = rt.gtfs_route_id AND v.shape_id = COALESCE(rt.gtfs_shape_id, '')",
        "CREATE OR REPLACE VIEW v_route_missing_stops AS "
            + "SELECT rv.relation_id, rv.name, rv.ref, gv.seq AS gtfs_seq, gv.stop_id AS gtfs_stop_id, "
            + "gs.stop_name FROM v_route_variant rv JOIN gtfs_variant_stop gv ON " + VARIANT_JOIN + " "
            + "LEFT JOIN gtfs_stop gs ON gs.feed_id = gv.feed_id AND gs.stop_id = gv.stop_id "
            + "WHERE NOT EXISTS (SELECT 1 FROM v_osm_route_stop_ids o WHERE o.relation_id = rv.relation_id "
            + "AND o.gtfs_stop_id = gv.stop_id) ORDER BY rv.relation_id, gv.seq",
        "CREATE OR REPLACE VIEW v_route_extra_stops AS "
            + "SELECT rv.relation_id, rv.name, rv.ref, o.pos AS osm_pos, o.member_type, o.member_id, "
            + "o.gtfs_stop_id, st.name AS stop_name, CASE WHEN o.gtfs_stop_id IS NULL "
            + "THEN 'member has no GTFS stop id (or is not in the cache)' "
            + "ELSE 'stop not served by the GTFS pattern' END AS reason "
            + "FROM v_route_variant rv JOIN v_osm_route_stop_ids o ON o.relation_id = rv.relation_id "
            + "LEFT JOIN osm_stop st ON st.osm_type = o.member_type AND st.osm_id = o.member_id "
            + "WHERE NOT EXISTS (SELECT 1 FROM gtfs_variant_stop gv WHERE " + VARIANT_JOIN
            + " AND gv.stop_id = o.gtfs_stop_id) ORDER BY rv.relation_id, o.pos",
        "CREATE OR REPLACE VIEW v_route_wrong_order AS "
            + "WITH o AS (SELECT relation_id, gtfs_stop_id, MIN(pos) AS pos FROM v_osm_route_stop_ids "
            + "WHERE gtfs_stop_id IS NOT NULL GROUP BY relation_id, gtfs_stop_id), "
            + "g AS (SELECT rv.relation_id, gv.stop_id, MIN(gv.seq) AS seq FROM v_route_variant rv "
            + "JOIN gtfs_variant_stop gv ON " + VARIANT_JOIN + " GROUP BY rv.relation_id, gv.stop_id), "
            + "j AS (SELECT o.relation_id, o.gtfs_stop_id, o.pos, g.seq FROM o JOIN g "
            + "ON g.relation_id = o.relation_id AND g.stop_id = o.gtfs_stop_id), "
            + "r AS (SELECT *, row_number() OVER (PARTITION BY relation_id ORDER BY pos) AS osm_rank, "
            + "row_number() OVER (PARTITION BY relation_id ORDER BY seq) AS gtfs_rank FROM j) "
            + "SELECT relation_id, gtfs_stop_id, pos AS osm_pos, seq AS gtfs_seq, osm_rank, gtfs_rank FROM r "
            + "WHERE osm_rank <> gtfs_rank ORDER BY relation_id, osm_pos",
        "CREATE OR REPLACE VIEW v_route_stop_issues AS SELECT * FROM (SELECT rv.relation_id, rv.name, rv.ref, rv.route_id AS gtfs_route_id, rv.shape_id AS gtfs_shape_id, "
            + "(SELECT count(*) FROM v_route_missing_stops x WHERE x.relation_id = rv.relation_id) AS missing, "
            + "(SELECT count(*) FROM v_route_extra_stops x WHERE x.relation_id = rv.relation_id) AS extra, "
            + "(SELECT count(*) FROM v_route_wrong_order x WHERE x.relation_id = rv.relation_id) AS misordered "
            + "FROM v_route_variant rv) ORDER BY missing + extra + misordered DESC",

        "CREATE OR REPLACE VIEW v_cache_summary AS "
            + "SELECT 'stops' AS what, count(*) AS n, max(fetched_at) AS newest FROM osm_stop "
            + "UNION ALL SELECT 'route relations', count(*), max(fetched_at) FROM osm_route "
            + "UNION ALL SELECT 'route_master relations', count(*), max(fetched_at) FROM osm_route_master "
            + "UNION ALL SELECT 'stop_area relations', count(*), max(fetched_at) FROM osm_stop_area "
            + "UNION ALL SELECT 'GTFS stops', count(*), NULL FROM gtfs_stop",
    };
}
