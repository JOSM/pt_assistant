// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbBridge;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.DuckDbGtfsFeed;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.spi.preferences.Config;

import jakarta.json.Json;
import jakarta.json.JsonObjectBuilder;

/**
 * Persistent DuckDB cache of OSM public-transport objects (stops, route, route_master and stop_area relations),
 * plus a copy of the GTFS stops / stop sequences, and views that compare the two.
 *
 * <p>Everything GTFS-related is scoped to a feed: a feed has a bounding box (from its stops) and a list of OSM
 * tag keys whose values are its stop_ids (see {@link #feedStopKeys}). An OSM stop only matches a feed's stop when
 * it lies inside the feed's bounding box and carries one of those keys, so that short ids such as "1234" that
 * other agencies also use do not get mixed up.
 */
public final class OsmCacheDb {

    /** Bumped whenever the table layout changes; an older cache file is discarded and rebuilt. */
    static final int SCHEMA_VERSION = 3;

    private static final String[] LIFECYCLE_PREFIXES = {"disused:", "abandoned:", "was:", "razed:", "removed:"};

    /** Distance in metres beyond which a stop counts as "far" from its GTFS position. */
    public static final int FAR_STOP_METRES = 50;

    /** Margin in degrees (about 1 km) added around a feed's stop bounding box. */
    public static final double BBOX_MARGIN_DEG = 0.01;

    /**
     * Tag put on provisioned objects that were not fetched today, with the date of their last update. {@code fid} is
     * one of JOSM's discardable keys ({@code AbstractPrimitive.getDiscardableKeys()}), so it never reaches the OSM
     * server. ({@code converted_by} is not on that list.) Only a date value counts as the marker
     * ({@link #isCacheDateMarker}), since imported data may carry a {@code fid} of its own.
     */
    public static final String MARKER_KEY = "fid";

    private static final Pattern DATE_MARKER = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

    private static final Object LOCK = new Object();
    private static Path databaseOverride;
    private static boolean schemaReady;
    /** Keys ({@link #key}) of everything in the cache; loaded on first use, guarded by {@link #LOCK}. */
    private static Set<Long> cachedKeys;
    /** What was ingested in this session: key to (version {@code << 1} | fresh). Avoids re-writing unchanged objects. */
    private static final Map<Long, Long> SEEN = new java.util.concurrent.ConcurrentHashMap<>();

    private OsmCacheDb() {
    }

    // ---------------------------------------------------------------- connection

    public static Path databasePath() {
        if (databaseOverride != null) {
            return databaseOverride;
        }
        return Config.getDirs().getUserDataDirectory(true).toPath().resolve("pt_assistant").resolve("osm_cache.duckdb");
    }

    /** For tests: use another database file and forget all session state. */
    static void useDatabase(Path file) {
        synchronized (LOCK) {
            databaseOverride = file;
            schemaReady = false;
            cachedKeys = null;
            SEEN.clear();
        }
    }

    /** Opens the persistent cache and makes sure tables and views exist. Caller holds LOCK and closes. */
    private static Connection open() throws SQLException {
        Path path = databasePath();
        try {
            Files.createDirectories(path.getParent());
        } catch (IOException e) {
            throw new SQLException("Cannot create cache directory", e);
        }
        Connection conn = openFile(path);
        if (schemaReady) {
            return conn;
        }
        try {
            if (!hasCurrentSchema(conn)) {
                if (hasAnyTable(conn)) {
                    // outdated layout: it is only a cache, so start over
                    conn.close();
                    deleteDatabaseFiles(path);
                    conn = openFile(path);
                }
                try (Statement st = conn.createStatement()) {
                    for (String sql : SCHEMA) {
                        st.execute(sql);
                    }
                    st.execute("INSERT INTO cache_meta VALUES ('schema_version', '" + SCHEMA_VERSION + "')");
                }
            } else {
                // views, macros and tables added since may be missing; every statement is idempotent
                try (Statement st = conn.createStatement()) {
                    for (String sql : SCHEMA) {
                        st.execute(sql);
                    }
                }
            }
            schemaReady = true;
            return conn;
        } catch (SQLException e) {
            conn.close();
            throw e;
        }
    }

    /**
     * How long to wait for another process (e.g. a second JOSM instance) to release the cache file. DuckDB lets only
     * one process open a database file for writing; every cache operation opens and closes the file, so instances
     * take turns.
     */
    static long lockWaitMillis = 30_000;

    private static boolean isLockConflict(SQLException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = String.valueOf(t.getMessage());
            if (msg.contains("Could not set lock") || msg.contains("Conflicting lock")) {
                return true;
            }
        }
        return false;
    }

    private static Connection openFile(Path path) throws SQLException {
        long deadline = System.currentTimeMillis() + lockWaitMillis;
        long pause = 50;
        while (true) {
            try {
                return DuckDbBridge.openFileConnection(path);
            } catch (SQLException e) {
                if (!isLockConflict(e)) {
                    throw e;
                }
                if (System.currentTimeMillis() + pause > deadline) {
                    throw new SQLException("The OSM cache " + path + " stayed in use by another program "
                        + "(another JOSM instance?) for " + (lockWaitMillis / 1000) + " s", e);
                }
                try {
                    Thread.sleep(pause);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("Interrupted while waiting for the OSM cache", ie);
                }
                pause = Math.min(1000, pause * 2);
            }
        }
    }

    private static boolean hasCurrentSchema(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT count(*) FROM information_schema.tables WHERE table_name = 'cache_meta'")) {
            rs.next();
            if (rs.getInt(1) == 0) {
                return false;
            }
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT value FROM cache_meta WHERE key = 'schema_version'")) {
            return rs.next() && String.valueOf(SCHEMA_VERSION).equals(rs.getString(1));
        }
    }

    private static boolean hasAnyTable(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT count(*) FROM information_schema.tables "
                 + "WHERE table_schema = 'main'")) {
            rs.next();
            return rs.getInt(1) > 0;
        }
    }

    private static void deleteDatabaseFiles(Path path) throws SQLException {
        try {
            Files.deleteIfExists(path);
            Files.deleteIfExists(path.resolveSibling(path.getFileName() + ".wal"));
        } catch (IOException e) {
            throw new SQLException("Cannot replace outdated cache " + path, e);
        }
    }

    // ---------------------------------------------------------------- classification

    /** What kind of object the cache stores. */
    public enum Kind {
        STOP, ROUTE, ROUTE_MASTER, STOP_AREA
    }

    /** @return the kind of PT object, or null if the cache does not store this primitive */
    public static Kind kindOf(OsmPrimitive p) {
        if (p instanceof Relation) {
            String type = p.get("type");
            if ("route".equals(type)) {
                return Kind.ROUTE;
            }
            if ("route_master".equals(type)) {
                return Kind.ROUTE_MASTER;
            }
            return "stop_area".equals(p.get("public_transport")) ? Kind.STOP_AREA : null;
        }
        return isStop(p) ? Kind.STOP : null;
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

    /** @return whether this primitive is something the cache stores. */
    public static boolean isRelevant(OsmPrimitive p) {
        return kindOf(p) != null;
    }

    /**
     * @return whether the primitive is as it was downloaded from the server (not new, not edited locally, not a
     * provisioned cache copy). Invisible (server-deleted) primitives count too, so that they can be removed.
     */
    public static boolean isServerCopy(OsmPrimitive p) {
        return p.getUniqueId() > 0 && !p.isNew() && !p.isModified() && !p.isDeleted() && !p.isIncomplete()
            && !isCacheDateMarker(p.get(MARKER_KEY));
    }

    /** @return whether this primitive is server state the cache should store */
    public static boolean isServerState(OsmPrimitive p) {
        return isServerCopy(p) && p.isVisible();
    }

    /** @return whether a {@link #MARKER_KEY} value is a date put there by the cache */
    public static boolean isCacheDateMarker(String value) {
        return value != null && DATE_MARKER.matcher(value.trim()).matches();
    }

    /**
     * @return whether the tag key may hold a stop reference. Every such key is stored, so that the keys a feed
     * uses can be chosen when comparing ({@link #feedStopKeys}).
     */
    static boolean isRefKey(String key) {
        return key.startsWith("ref") || key.startsWith("gtfs:") || "local_ref".equals(key);
    }

    /**
     * The OSM keys whose values are stop_ids of a feed with this profile: the operator's own reference key (if the
     * profile has one) and {@code gtfs:stop_id}. The first one is the feed's primary key.
     */
    public static List<String> feedStopKeys(GtfsOperatorProfile profile) {
        List<String> keys = new ArrayList<>();
        String op = profile == null ? "" : profile.getOperatorRefKey();
        if (op != null && !op.isBlank()) {
            keys.add(op.trim());
        }
        if (!keys.contains("gtfs:stop_id")) {
            keys.add("gtfs:stop_id");
        }
        return keys;
    }

    static String typeCode(OsmPrimitive p) {
        return p instanceof Node ? "n" : p instanceof Way ? "w" : "r";
    }

    private static String typeCode(RelationMember m) {
        return m.isNode() ? "n" : m.isWay() ? "w" : "r";
    }

    private static long key(String type, long id) {
        int t = "n".equals(type) ? 0 : "w".equals(type) ? 1 : 2;
        return (id << 2) | t;
    }

    private static String tagsJson(Map<String, String> tags) {
        JsonObjectBuilder b = Json.createObjectBuilder();
        tags.forEach(b::add);
        return b.build().toString();
    }

    private static String lifecycle(Map<String, String> tags) {
        for (String key : tags.keySet()) {
            for (String prefix : LIFECYCLE_PREFIXES) {
                if (key.startsWith(prefix) && !key.equals(prefix)) {
                    return prefix.substring(0, prefix.length() - 1);
                }
            }
        }
        if ("yes".equals(tags.get("disused"))) {
            return "disused";
        }
        return null;
    }

    // ---------------------------------------------------------------- snapshots

    /** A way node of a cached way stop, with everything needed to recreate it faithfully. */
    public record WayNodeSnap(long id, int version, double lat, double lon, Map<String, String> tags) {
    }

    /** Member of a cached relation. */
    public record CachedMember(String type, long id, String role) {
    }

    /**
     * An immutable copy of a primitive, taken while holding the data set's read lock, so that it can be stored from a
     * background thread while the user keeps editing.
     */
    public record Snapshot(Kind kind, String type, long id, int version, double lat, double lon,
        Map<String, String> tags, List<CachedMember> members, List<WayNodeSnap> wayNodes, RouteShape shape,
        long content, TripSnap trip) {

        long key() {
            return OsmCacheDb.key(type, id);
        }
    }

    /**
     * Approximate line of a route relation: its ways chained in member order and simplified to
     * {@link ShapeCodec#TOLERANCE_M}, as an encoded polyline. Only known when all its ways were loaded.
     */
    public record RouteShape(String encoded, double lengthMetres, boolean hasGaps) {
    }

    /** @return a snapshot of a relevant primitive, or null if the cache does not store it. Call under a read lock. */
    public static Snapshot snapshot(OsmPrimitive p) {
        Kind kind = kindOf(p);
        if (kind == null) {
            return null;
        }
        double lat = Double.NaN;
        double lon = Double.NaN;
        List<WayNodeSnap> wayNodes = List.of();
        List<CachedMember> members = List.of();
        if (p instanceof Node n && n.isLatLonKnown()) {
            lat = n.lat();
            lon = n.lon();
        } else if (p instanceof Way w) {
            wayNodes = new ArrayList<>(w.getNodesCount());
            for (Node n : w.getNodes()) {
                boolean known = n.isLatLonKnown();
                wayNodes.add(new WayNodeSnap(n.getUniqueId(), n.getVersion(), known ? n.lat() : Double.NaN,
                    known ? n.lon() : Double.NaN, n.getKeys()));
            }
        } else if (p instanceof Relation r) {
            members = new ArrayList<>(r.getMembersCount());
            for (RelationMember m : r.getMembers()) {
                members.add(new CachedMember(typeCode(m), m.getMember().getUniqueId(), m.getRole()));
            }
        }
        if (Double.isNaN(lat) && !(p instanceof Relation) && p.getBBox() != null && p.getBBox().isValid()) {
            lat = (p.getBBox().getTopLeftLat() + p.getBBox().getBottomRightLat()) / 2;
            lon = (p.getBBox().getTopLeftLon() + p.getBBox().getBottomRightLon()) / 2;
        }
        RouteShape shape = null;
        TripSnap trip = null;
        if (kind == Kind.ROUTE && p instanceof Relation r) {
            trip = TripSnap.of(r);
            GpxRouteComparison.OsmShape line = GpxRouteComparison.osmShape(r);
            if (line != null) {
                shape = new RouteShape(ShapeCodec.encode(ShapeCodec.simplify(line.points(), ShapeCodec.TOLERANCE_M)),
                    ShapeCodec.lengthMetres(line.points()), line.hasGaps());
            }
        }
        return new Snapshot(kind, typeCode(p), p.getUniqueId(), p.getVersion(), lat, lon, p.getKeys(), members,
            wayNodes, shape, contentVersion(p), trip);
    }

    /**
     * @return whether an ingest with this freshness would change anything for the primitive, judging by what was
     * already ingested in this session. Cheap; meant for filtering under the data set's read lock.
     */
    public static boolean needsIngest(OsmPrimitive p, boolean fresh) {
        Long seen = SEEN.get(key(typeCode(p), p.getUniqueId()));
        if (seen == null) {
            return true;
        }
        long version = seen >> 1;
        boolean seenFresh = (seen & 1) == 1;
        return version != contentVersion(p) || (fresh && !seenFresh);
    }

    /**
     * @return a number that changes whenever the cached content changes: the version, and for ways also the
     * versions of their nodes (moving a platform's node does not change the way's version)
     */
    private static long contentVersion(OsmPrimitive p) {
        long v = p.getVersion();
        if (p instanceof Way w) {
            for (Node n : w.getNodes()) {
                v = v * 31 + n.getVersion();
            }
        } else if (p instanceof Relation r) {
            // a route's shape becomes known once its ways are loaded, without the relation changing
            for (RelationMember m : r.getMembers()) {
                if (m.isWay()) {
                    Way w = m.getWay();
                    v = v * 31 + (w.isIncomplete() ? 0 : w.getVersion() + 1L);
                } else if (m.isNode()) {
                    // where a stop lies on the path is stored with the route
                    v = v * 31 + m.getNode().getVersion();
                }
            }
        }
        return v & 0x3FFF_FFFF_FFFF_FFFFL;
    }

    /** @return the key under which the cache knows this primitive, for {@link #cachedKeysCopy} */
    public static long key(OsmPrimitive p) {
        return key(typeCode(p), p.getUniqueId());
    }

    /**
     * @return a copy of the keys ({@link #key(OsmPrimitive)}) of everything in the cache. Used to notice cached
     * objects that no longer qualify (retagged or deleted on the server) without touching the database while a
     * data set is locked.
     */
    public static Set<Long> cachedKeysCopy() throws SQLException {
        return cachedKeysCopy(false);
    }

    /** @param reload re-read the keys from the file, because another JOSM instance may have changed it */
    public static Set<Long> cachedKeysCopy(boolean reload) throws SQLException {
        synchronized (LOCK) {
            if (cachedKeys == null || reload) {
                try (Connection conn = open()) {
                    loadCachedKeys(conn);
                }
            }
            return new HashSet<>(cachedKeys);
        }
    }

    private static void loadCachedKeys(Connection conn) throws SQLException {
        Set<Long> keys = new HashSet<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT osm_type, osm_id FROM osm_stop UNION ALL "
                 + "SELECT 'r', osm_id FROM osm_route UNION ALL SELECT 'r', osm_id FROM osm_route_master "
                 + "UNION ALL SELECT 'r', osm_id FROM osm_stop_area")) {
            while (rs.next()) {
                keys.add(key(rs.getString(1), rs.getLong(2)));
            }
        }
        cachedKeys = keys;
    }

    // ---------------------------------------------------------------- ingest of OSM data

    /** Counts of what an ingest wrote. */
    public record IngestResult(int stops, int routes, int routeMasters, int stopAreas) {
        public int total() {
            return stops + routes + routeMasters + stopAreas;
        }
    }

    /** Convenience for data that nobody else edits (e.g. a freshly parsed Overpass result). */
    public static IngestResult ingest(Collection<? extends OsmPrimitive> primitives) throws SQLException {
        List<Snapshot> snaps = new ArrayList<>();
        for (OsmPrimitive p : primitives) {
            if (isServerState(p)) {
                Snapshot s = snapshot(p);
                if (s != null) {
                    snaps.add(s);
                }
            }
        }
        return ingestSnapshots(snaps, Instant.now(), true);
    }

    /**
     * Stores snapshots. A row is only replaced by a newer version, or by the same version seen more recently; so
     * opening an old file never overwrites newer cached data or makes it look fresh.
     *
     * @param fetchedAt when the data was known to be current on the server
     * @param fresh whether {@code fetchedAt} is "now" (downloaded in this session)
     */
    public static IngestResult ingestSnapshots(List<Snapshot> snaps, Instant fetchedAt, boolean fresh)
        throws SQLException {
        // in chunks, each in its own short transaction, so that another JOSM instance gets its turn in between
        int[] sum = new int[4];
        for (int i = 0; i < snaps.size(); i += INGEST_CHUNK) {
            IngestResult r = ingestChunk(snaps.subList(i, Math.min(snaps.size(), i + INGEST_CHUNK)), fetchedAt, fresh);
            sum[0] += r.stops();
            sum[1] += r.routes();
            sum[2] += r.routeMasters();
            sum[3] += r.stopAreas();
        }
        return new IngestResult(sum[0], sum[1], sum[2], sum[3]);
    }

    private static final int INGEST_CHUNK = 5000;

    private static IngestResult ingestChunk(List<Snapshot> snaps, Instant fetchedAt, boolean fresh)
        throws SQLException {
        if (snaps.isEmpty()) {
            return new IngestResult(0, 0, 0, 0);
        }
        Map<Kind, List<Snapshot>> byKind = new HashMap<>();
        for (Snapshot s : snaps) {
            byKind.computeIfAbsent(s.kind(), k -> new ArrayList<>()).add(s);
        }
        Timestamp ts = Timestamp.from(fetchedAt);
        int[] written = new int[Kind.values().length];
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try {
                    written[Kind.STOP.ordinal()] = writeStops(conn, byKind.getOrDefault(Kind.STOP, List.of()), ts);
                    written[Kind.ROUTE.ordinal()] = writeRoutes(conn, byKind.getOrDefault(Kind.ROUTE, List.of()), ts);
                    written[Kind.ROUTE_MASTER.ordinal()] = writeRelationGroup(conn,
                        byKind.getOrDefault(Kind.ROUTE_MASTER, List.of()), "osm_route_master", ts);
                    written[Kind.STOP_AREA.ordinal()] = writeRelationGroup(conn,
                        byKind.getOrDefault(Kind.STOP_AREA, List.of()), "osm_stop_area", ts);
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
                if (cachedKeys == null) {
                    loadCachedKeys(conn);
                }
            }
            for (Snapshot s : snaps) {
                cachedKeys.add(s.key());
                long mark = (s.content() << 1) | (fresh ? 1 : 0);
                SEEN.merge(s.key(), mark, (a, b) -> (a >> 1) == (b >> 1) ? (a | b) : b);
            }
        }
        return new IngestResult(written[0], written[1], written[2], written[3]);
    }

    /** Type ('n', 'w', 'r') and id of a cached object. */
    public record ObjRef(String type, long id) {
        long key() {
            return OsmCacheDb.key(type, id);
        }
    }

    /** Removes objects from the cache, e.g. because they were deleted on the server or no longer are PT objects. */
    public static int remove(Collection<? extends OsmPrimitive> primitives) throws SQLException {
        List<ObjRef> refs = new ArrayList<>(primitives.size());
        for (OsmPrimitive p : primitives) {
            refs.add(new ObjRef(typeCode(p), p.getUniqueId()));
        }
        return removeRefs(refs);
    }

    /** Removes objects from the cache by type and id. */
    public static int removeRefs(Collection<ObjRef> refs) throws SQLException {
        if (refs.isEmpty()) {
            return 0;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (Statement st = conn.createStatement()) {
                    st.execute("CREATE OR REPLACE TEMP TABLE rm (osm_type VARCHAR, osm_id BIGINT)");
                    try (PreparedStatement ps = conn.prepareStatement("INSERT INTO rm VALUES (?, ?)")) {
                        for (ObjRef r : refs) {
                            ps.setString(1, r.type());
                            ps.setLong(2, r.id());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                    st.execute("DELETE FROM osm_stop USING rm WHERE osm_stop.osm_type = rm.osm_type "
                        + "AND osm_stop.osm_id = rm.osm_id");
                    st.execute("DELETE FROM osm_stop_ref USING rm WHERE osm_stop_ref.osm_type = rm.osm_type "
                        + "AND osm_stop_ref.osm_id = rm.osm_id");
                    st.execute("DELETE FROM osm_stop_way USING rm WHERE osm_stop_way.stop_type = rm.osm_type "
                        + "AND osm_stop_way.stop_id = rm.osm_id");
                    st.execute("DELETE FROM osm_stop_link USING rm WHERE osm_stop_link.stop_type = rm.osm_type "
                        + "AND osm_stop_link.stop_id = rm.osm_id");
                    st.execute("DELETE FROM osm_way_node USING rm WHERE rm.osm_type = 'w' "
                        + "AND osm_way_node.way_id = rm.osm_id");
                    for (String table : RELATION_TABLES) {
                        st.execute("DELETE FROM " + table + " USING rm WHERE rm.osm_type = 'r' AND "
                            + table + ".osm_id = rm.osm_id");
                        st.execute("DELETE FROM " + table + "_member USING rm WHERE rm.osm_type = 'r' AND "
                            + table + "_member.relation_id = rm.osm_id");
                    }
                    st.execute("DROP TABLE rm");
                    dropOutdatedTrips(st);
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }
            for (ObjRef r : refs) {
                if (cachedKeys != null) {
                    cachedKeys.remove(r.key());
                }
                SEEN.remove(r.key());
            }
        }
        return refs.size();
    }

    /**
     * @return the cached objects that belong to the feed's area (its stops, its routes, their route masters and the
     * stop areas of its stops) and were last confirmed before {@code before}; oldest first, at most {@code limit}
     */
    public static List<ObjRef> staleObjects(String feedId, Instant before, int limit) throws SQLException {
        String inFeed = IN_FEED.replace("s.lat", "st.lat").replace("s.lon", "st.lon");
        String sql = "SELECT osm_type, osm_id FROM ("
            + "SELECT st.osm_type, st.osm_id, st.fetched_at FROM osm_stop st JOIN gtfs_feed f ON" + inFeed // compliance-ignore: SEC-SQLI only constant SQL fragments are concatenated; values are bound parameters
            + "WHERE f.feed_id = ? "
            + "UNION ALL SELECT 'r', rt.osm_id, rt.fetched_at FROM osm_route rt JOIN v_route_in_feed rf "
            + "ON rf.relation_id = rt.osm_id WHERE rf.feed_id = ? "
            + "UNION ALL SELECT 'r', m.osm_id, m.fetched_at FROM osm_route_master m WHERE EXISTS (SELECT 1 "
            + "FROM osm_route_master_member mm JOIN v_route_in_feed rf ON mm.member_type = 'r' "
            + "AND mm.member_id = rf.relation_id WHERE mm.relation_id = m.osm_id AND rf.feed_id = ?) "
            + "UNION ALL SELECT 'r', a.osm_id, a.fetched_at FROM osm_stop_area a WHERE EXISTS (SELECT 1 "
            + "FROM osm_stop_area_member am JOIN osm_stop st ON st.osm_type = am.member_type "
            + "AND st.osm_id = am.member_id JOIN gtfs_feed f ON" + inFeed
            + "WHERE am.relation_id = a.osm_id AND f.feed_id = ?)"
            + ") WHERE fetched_at < ? ORDER BY fetched_at LIMIT ?";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                for (int i = 1; i <= 4; i++) {
                    ps.setString(i, feedId);
                }
                ps.setTimestamp(5, Timestamp.from(before));
                ps.setInt(6, limit);
                List<ObjRef> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new ObjRef(rs.getString(1), rs.getLong(2)));
                    }
                }
                return out;
            }
        }
    }

    private static final String[] RELATION_TABLES = {"osm_route", "osm_route_master", "osm_stop_area"};

    /**
     * Set-based replacement of rows: the new rows are put in staging table {@code stg} (same layout as
     * {@code table}), rows that would not be an improvement are dropped from it, and the rest replace the old rows.
     */
    private static void pruneStage(Statement st, String table, String keyJoin) throws SQLException {
        st.execute("DELETE FROM stg USING " + table + " o WHERE " + keyJoin
            + " AND (o.version > stg.version OR (o.version = stg.version AND o.fetched_at >= stg.fetched_at))");
    }

    private static int stageCount(Statement st) throws SQLException {
        try (ResultSet rs = st.executeQuery("SELECT count(*) FROM stg")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void setDouble(PreparedStatement ps, int i, double v) throws SQLException {
        if (Double.isNaN(v)) {
            ps.setNull(i, Types.DOUBLE);
        } else {
            ps.setDouble(i, v);
        }
    }

    private static int writeStops(Connection conn, List<Snapshot> stops, Timestamp ts) throws SQLException {
        if (stops.isEmpty()) {
            return 0;
        }
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE OR REPLACE TEMP TABLE stg AS SELECT * FROM osm_stop LIMIT 0");
            st.execute("CREATE OR REPLACE TEMP TABLE stg_ref AS SELECT * FROM osm_stop_ref LIMIT 0");
            st.execute("CREATE OR REPLACE TEMP TABLE stg_wn AS SELECT * FROM osm_way_node LIMIT 0");
            try (PreparedStatement ins = conn.prepareStatement("INSERT INTO stg VALUES (?,?,?,?,?,?,?,?,?,?,?)");
                 PreparedStatement ref = conn.prepareStatement("INSERT INTO stg_ref VALUES (?,?,?,?)");
                 PreparedStatement wn = conn.prepareStatement("INSERT INTO stg_wn VALUES (?,?,?,?,?,?,?)")) {
                for (Snapshot s : stops) {
                    int i = 1;
                    ins.setString(i++, s.type());
                    ins.setLong(i++, s.id());
                    ins.setInt(i++, s.version());
                    setDouble(ins, i++, s.lat());
                    setDouble(ins, i++, s.lon());
                    ins.setString(i++, "stop_position".equals(s.tags().get("public_transport"))
                        ? "stop_position" : "platform");
                    ins.setString(i++, s.tags().get("name"));
                    ins.setString(i++, s.tags().get("ref"));
                    ins.setString(i++, lifecycle(s.tags()));
                    ins.setString(i++, tagsJson(s.tags()));
                    ins.setTimestamp(i, ts);
                    ins.addBatch();
                    addRefs(ref, s);
                    int seq = 0;
                    for (WayNodeSnap n : s.wayNodes()) {
                        wn.setLong(1, s.id());
                        wn.setInt(2, ++seq);
                        wn.setLong(3, n.id());
                        wn.setInt(4, n.version());
                        setDouble(wn, 5, n.lat());
                        setDouble(wn, 6, n.lon());
                        wn.setString(7, tagsJson(n.tags()));
                        wn.addBatch();
                    }
                }
                ins.executeBatch();
                ref.executeBatch();
                wn.executeBatch();
            }
            pruneStage(st, "osm_stop", "o.osm_type = stg.osm_type AND o.osm_id = stg.osm_id");
            int n = stageCount(st);
            st.execute("DELETE FROM osm_stop USING stg WHERE osm_stop.osm_type = stg.osm_type "
                + "AND osm_stop.osm_id = stg.osm_id");
            st.execute("DELETE FROM osm_stop_ref USING stg WHERE osm_stop_ref.osm_type = stg.osm_type "
                + "AND osm_stop_ref.osm_id = stg.osm_id");
            st.execute("DELETE FROM osm_way_node USING stg WHERE stg.osm_type = 'w' AND osm_way_node.way_id = stg.osm_id");
            st.execute("INSERT INTO osm_stop SELECT * FROM stg");
            st.execute("INSERT INTO osm_stop_ref SELECT r.* FROM stg_ref r WHERE EXISTS (SELECT 1 FROM stg "
                + "WHERE stg.osm_type = r.osm_type AND stg.osm_id = r.osm_id)");
            st.execute("INSERT INTO osm_way_node SELECT w.* FROM stg_wn w WHERE EXISTS (SELECT 1 FROM stg "
                + "WHERE stg.osm_type = 'w' AND stg.osm_id = w.way_id)");
            st.execute("DROP TABLE stg");
            st.execute("DROP TABLE stg_ref");
            st.execute("DROP TABLE stg_wn");
            return n;
        }
    }

    private static void addRefs(PreparedStatement ref, Snapshot s) throws SQLException {
        for (Map.Entry<String, String> e : s.tags().entrySet()) {
            if (!isRefKey(e.getKey()) || e.getValue() == null || e.getValue().isBlank()) {
                continue;
            }
            // multi-valued refs: "a;b"
            for (String part : e.getValue().split(";")) {
                if (part.isBlank()) {
                    continue;
                }
                ref.setString(1, s.type());
                ref.setLong(2, s.id());
                ref.setString(3, e.getKey());
                ref.setString(4, part.trim());
                ref.addBatch();
            }
        }
    }

    private static void stageMembers(PreparedStatement mem, Snapshot s) throws SQLException {
        int seq = 0;
        for (CachedMember m : s.members()) {
            mem.setLong(1, s.id());
            mem.setInt(2, ++seq);
            mem.setString(3, m.type());
            mem.setLong(4, m.id());
            mem.setString(5, m.role());
            mem.addBatch();
        }
    }

    /** Moves the pruned staging rows of a relation table (and their members) into place. */
    private static int commitRelationStage(Statement st, String table) throws SQLException {
        pruneStage(st, table, "o.osm_id = stg.osm_id");
        int n = stageCount(st);
        for (String t : RELATION_TABLES) {
            // also from the other relation tables, in case the relation changed its type
            st.execute("DELETE FROM " + t + " USING stg WHERE " + t + ".osm_id = stg.osm_id");
            st.execute("DELETE FROM " + t + "_member USING stg WHERE " + t + "_member.relation_id = stg.osm_id");
        }
        st.execute("INSERT INTO " + table + " SELECT * FROM stg");
        st.execute("INSERT INTO " + table + "_member SELECT m.* FROM stg_mem m WHERE EXISTS "
            + "(SELECT 1 FROM stg WHERE stg.osm_id = m.relation_id)");
        st.execute("DROP TABLE stg");
        st.execute("DROP TABLE stg_mem");
        return n;
    }

    private static int writeRoutes(Connection conn, List<Snapshot> routes, Timestamp ts) throws SQLException {
        if (routes.isEmpty()) {
            return 0;
        }
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE OR REPLACE TEMP TABLE stg AS SELECT * FROM osm_route LIMIT 0");
            st.execute("CREATE OR REPLACE TEMP TABLE stg_mem AS SELECT * FROM osm_route_member LIMIT 0");
            try (PreparedStatement ins = conn.prepareStatement(
                    "INSERT INTO stg VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
                 PreparedStatement mem = conn.prepareStatement("INSERT INTO stg_mem VALUES (?,?,?,?,?)")) {
                for (Snapshot r : routes) {
                    Map<String, String> t = r.tags();
                    int i = 1;
                    ins.setLong(i++, r.id());
                    ins.setInt(i++, r.version());
                    ins.setString(i++, t.get("name"));
                    ins.setString(i++, t.get("ref"));
                    ins.setString(i++, t.get("route"));
                    ins.setString(i++, t.get("from"));
                    ins.setString(i++, t.get("to"));
                    ins.setString(i++, t.get("operator"));
                    ins.setString(i++, t.get("network"));
                    ins.setString(i++, t.get("gtfs:route_id"));
                    ins.setString(i++, t.get("gtfs:shape_id"));
                    ins.setString(i++, tagsJson(t));
                    ins.setTimestamp(i++, ts);
                    RouteShape shape = r.shape();
                    ins.setString(i++, shape == null ? null : shape.encoded());
                    if (shape == null) {
                        ins.setNull(i++, java.sql.Types.DOUBLE);
                        ins.setNull(i, java.sql.Types.BOOLEAN);
                    } else {
                        ins.setDouble(i++, shape.lengthMetres());
                        ins.setBoolean(i, shape.hasGaps());
                    }
                    ins.addBatch();
                    stageMembers(mem, r);
                }
                ins.executeBatch();
                mem.executeBatch();
            }
            // a shape belongs to the relation version: a copy without loaded ways keeps the known shape, and a
            // known shape is kept even if the copy that brought it is not stored (an older file)
            st.execute("UPDATE osm_route SET shape = stg.shape, shape_length_m = stg.shape_length_m, "
                + "shape_gaps = stg.shape_gaps FROM stg WHERE osm_route.osm_id = stg.osm_id "
                + "AND osm_route.version = stg.version AND stg.shape IS NOT NULL");
            st.execute("UPDATE stg SET shape = o.shape, shape_length_m = o.shape_length_m, shape_gaps = o.shape_gaps "
                + "FROM osm_route o WHERE o.osm_id = stg.osm_id AND o.version = stg.version AND stg.shape IS NULL");
            int n = commitRelationStage(st, "osm_route");
            writeTrips(conn, routes);
            return n;
        }
    }

    /**
     * A way found near a stop.
     *
     * @param rank 0 for the nearest
     * @param chosen whether it is the way the route was given for the stop
     */
    public record StopWayRow(String stopType, long stopId, long wayId, int wayVersion, int rank, double distanceMetres,
        boolean chosen, String shape, Boolean arrive, Boolean depart) {
    }

    /** @return a row for a way near a stop, with the way's simplified geometry */
    public static StopWayRow stopWayRow(OsmPrimitive stop, Way way, int rank, double distanceMetres, boolean chosen) {
        return stopWayRow(stop, way, rank, distanceMetres, chosen, null, null);
    }

    /** @return a row for a way near a stop, saying whether vehicles stopping there arrive or depart on it */
    public static StopWayRow stopWayRow(OsmPrimitive stop, Way way, int rank, double distanceMetres, boolean chosen,
        Boolean arrive, Boolean depart) {
        List<LatLon> points = new ArrayList<>();
        for (Node n : way.getNodes()) {
            if (n.isLatLonKnown()) {
                points.add(n.getCoor());
            }
        }
        return new StopWayRow(typeCode(stop), stop.getUniqueId(), way.getUniqueId(), way.getVersion(), rank,
            distanceMetres, chosen, ShapeCodec.encode(ShapeCodec.simplify(points, ShapeCodec.TOLERANCE_M)), arrive,
            depart);
    }

    /** Replaces the ways stored for the stops of {@code rows} (and for {@code stops} that got none). */
    public static void storeStopWays(Collection<ObjRef> stops, List<StopWayRow> rows) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (PreparedStatement del = conn.prepareStatement(
                        "DELETE FROM osm_stop_way WHERE stop_type = ? AND stop_id = ?");
                     PreparedStatement ins = conn.prepareStatement(
                         "INSERT INTO osm_stop_way (stop_type, stop_id, way_id, way_version, rank, distance_m, chosen, "
                             + "shape, fetched_at, arrive, depart) VALUES (?,?,?,?,?,?,?,?,?,?,?)")) {
                    for (ObjRef s : stops) {
                        del.setString(1, s.type());
                        del.setLong(2, s.id());
                        del.addBatch();
                    }
                    del.executeBatch();
                    Timestamp now = Timestamp.from(Instant.now());
                    for (StopWayRow r : rows) {
                        ins.setString(1, r.stopType());
                        ins.setLong(2, r.stopId());
                        ins.setLong(3, r.wayId());
                        ins.setInt(4, r.wayVersion());
                        ins.setInt(5, r.rank());
                        ins.setDouble(6, r.distanceMetres());
                        ins.setBoolean(7, r.chosen());
                        ins.setString(8, r.shape());
                        ins.setTimestamp(9, now);
                        setBoolean(ins, 10, r.arrive());
                        setBoolean(ins, 11, r.depart());
                        ins.addBatch();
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

    /**
     * Replaces, for each stop of {@code results}, the ways stored near it (the chosen ones marked) and its
     * stop_position; a stop with neither is still recorded as looked at.
     */
    public static void storeStopAdjacency(List<StopAdjacency.Result> results) throws SQLException {
        if (results.isEmpty()) {
            return;
        }
        List<ObjRef> stops = new ArrayList<>();
        List<StopWayRow> rows = new ArrayList<>();
        for (StopAdjacency.Result r : results) {
            stops.add(new ObjRef(typeCode(r.stop()), r.stop().getUniqueId()));
            for (int i = 0; i < r.candidates().size(); i++) {
                Way w = r.candidates().get(i).way();
                if (!w.isNew()) {
                    boolean known = r.arrive() != null;
                    rows.add(stopWayRow(r.stop(), w, i, r.candidates().get(i).distanceMetres(),
                        r.chosen().contains(w), known ? w == r.arrive() : null, known ? w == r.depart() : null));
                }
            }
        }
        storeStopWays(stops, rows);
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (PreparedStatement del = conn.prepareStatement(
                        "DELETE FROM osm_stop_link WHERE stop_type = ? AND stop_id = ?");
                     PreparedStatement ins = conn.prepareStatement(
                         "INSERT INTO osm_stop_link (stop_type, stop_id, stop_position_id, "
                             + "stop_position_distance_m, in_stop_area, checked_at, arrive_way_id, depart_way_id, ways_from) "
                             + "VALUES (?,?,?,?,?,?,?,?,?)")) {
                    Timestamp now = Timestamp.from(Instant.now());
                    for (StopAdjacency.Result r : results) {
                        String type = typeCode(r.stop());
                        long id = r.stop().getUniqueId();
                        del.setString(1, type);
                        del.setLong(2, id);
                        del.addBatch();
                        ins.setString(1, type);
                        ins.setLong(2, id);
                        Node p = r.stopPosition();
                        if (p == null || p.isNew()) {
                            ins.setNull(3, Types.BIGINT);
                            ins.setNull(4, Types.DOUBLE);
                            ins.setNull(5, Types.BOOLEAN);
                        } else {
                            ins.setLong(3, p.getUniqueId());
                            ins.setDouble(4, r.stopPositionMetres());
                            ins.setBoolean(5, r.inStopArea());
                        }
                        ins.setTimestamp(6, now);
                        setWayId(ins, 7, r.arrive());
                        setWayId(ins, 8, r.depart());
                        ins.setString(9, r.waysFrom());
                        ins.addBatch();
                    }
                    del.executeBatch();
                    ins.executeBatch();
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }
        }
    }

    private static void setBoolean(PreparedStatement ps, int i, Boolean value) throws SQLException {
        if (value == null) {
            ps.setNull(i, Types.BOOLEAN);
        } else {
            ps.setBoolean(i, value);
        }
    }

    private static void setWayId(PreparedStatement ps, int i, Way way) throws SQLException {
        if (way == null || way.isNew()) {
            ps.setNull(i, Types.BIGINT);
        } else {
            ps.setLong(i, way.getUniqueId());
        }
    }

    /**
     * @return the subset of the feed's stop ids whose cached OSM stops were never looked at for their adjacent ways
     * and stop_position (cached before that was stored)
     */
    public static Set<String> unlinkedStopIds(String feedId, Collection<String> gtfsStopIds) throws SQLException {
        Set<String> result = new LinkedHashSet<>();
        if (gtfsStopIds.isEmpty()) {
            return result;
        }
        Set<String> wanted = new HashSet<>(gtfsStopIds);
        synchronized (LOCK) {
            try (Connection conn = open();
                 PreparedStatement ps = conn.prepareStatement("SELECT DISTINCT r.ref_value FROM v_feed_stop_ref r "
                     + "WHERE r.feed_id = ? AND NOT EXISTS (SELECT 1 FROM osm_stop_link l "
                     + "WHERE l.stop_type = r.osm_type AND l.stop_id = r.osm_id AND l.ways_from IS NOT NULL)")) {
                ps.setString(1, feedId);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (wanted.contains(rs.getString(1))) {
                            result.add(rs.getString(1));
                        }
                    }
                }
            }
        }
        return result;
    }

    /** Tables holding the network model of each route (see {@link TripSnap}), keyed by relation_id. */
    private static final String[] TRIP_TABLES = {"osm_trip_way", "osm_trip_stop", "osm_trip_leg", "osm_trip_meta"};

    /**
     * Stores the trips of routes whose ways were loaded. A trip replaces the stored one only if the route row now
     * stored is of the same version; rows of an older relation version are dropped, and so are way geometries no
     * route uses any more.
     */
    private static void writeTrips(Connection conn, List<Snapshot> routes) throws SQLException {
        List<Snapshot> withTrip = routes.stream().filter(r -> r.trip() != null).toList();
        try (Statement st = conn.createStatement()) {
            if (!withTrip.isEmpty()) {
                for (String t : TRIP_TABLES) {
                    st.execute("CREATE OR REPLACE TEMP TABLE stg_" + t + " AS SELECT * FROM " + t + " LIMIT 0");
                }
                st.execute("CREATE OR REPLACE TEMP TABLE stg_pw AS SELECT * FROM osm_path_way LIMIT 0");
                Timestamp now = Timestamp.from(Instant.now());
                try (PreparedStatement way = conn.prepareStatement("INSERT INTO stg_osm_trip_way VALUES (?,?,?,?,?,?,?,?)");
                     PreparedStatement stop = conn.prepareStatement(
                         "INSERT INTO stg_osm_trip_stop VALUES (?,?,?,?,?,?,?,?)");
                     PreparedStatement leg = conn.prepareStatement("INSERT INTO stg_osm_trip_leg VALUES (?,?,?,?,?,?,?)");
                     PreparedStatement meta = conn.prepareStatement("INSERT INTO stg_osm_trip_meta VALUES (?,?,?)");
                     PreparedStatement pw = conn.prepareStatement("INSERT INTO stg_pw VALUES (?,?,?,?,?,?,?,?)")) {
                    for (Snapshot r : withTrip) {
                        TripSnap trip = r.trip();
                        for (TripSnap.WayRow w : trip.ways()) {
                            way.setLong(1, r.id());
                            way.setInt(2, w.seq());
                            way.setLong(3, w.wayId());
                            way.setBoolean(4, w.forward());
                            setLong(way, 5, w.entryNode());
                            setLong(way, 6, w.exitNode());
                            way.setBoolean(7, w.linked());
                            way.setBoolean(8, w.againstOneway());
                            way.addBatch();
                        }
                        for (TripSnap.StopRow s : trip.stops()) {
                            stop.setLong(1, r.id());
                            stop.setInt(2, s.pos());
                            stop.setString(3, s.platformType());
                            setLong(stop, 4, s.platformId());
                            setLong(stop, 5, s.stopPositionId());
                            stop.setString(6, s.name());
                            stop.setInt(7, s.waySeq());
                            setLong(stop, 8, s.nodeId());
                            stop.addBatch();
                        }
                        for (TripSnap.LegRow l : trip.legs()) {
                            leg.setLong(1, r.id());
                            leg.setInt(2, l.fromPos());
                            leg.setInt(3, l.toPos());
                            leg.setInt(4, l.wayFrom());
                            leg.setInt(5, l.wayTo());
                            leg.setDouble(6, l.lengthMetres());
                            leg.setBoolean(7, l.gap());
                            leg.addBatch();
                        }
                        meta.setLong(1, r.id());
                        meta.setInt(2, r.version());
                        meta.setTimestamp(3, now);
                        meta.addBatch();
                        for (TripSnap.PathWay g : trip.pathWays()) {
                            pw.setLong(1, g.wayId());
                            pw.setInt(2, g.version());
                            pw.setString(3, g.shape());
                            pw.setDouble(4, g.lengthMetres());
                            pw.setDouble(5, g.minLat());
                            pw.setDouble(6, g.minLon());
                            pw.setDouble(7, g.maxLat());
                            pw.setDouble(8, g.maxLon());
                            pw.addBatch();
                        }
                    }
                    way.executeBatch();
                    stop.executeBatch();
                    leg.executeBatch();
                    meta.executeBatch();
                    pw.executeBatch();
                }
                // a trip belongs to the relation version that is stored (an older file must not replace newer data)
                st.execute("DELETE FROM stg_osm_trip_meta WHERE NOT EXISTS (SELECT 1 FROM osm_route o "
                    + "WHERE o.osm_id = stg_osm_trip_meta.relation_id AND o.version = stg_osm_trip_meta.version)");
                for (String t : TRIP_TABLES) {
                    st.execute("DELETE FROM " + t + " USING stg_osm_trip_meta m WHERE " + t + ".relation_id = "
                        + "m.relation_id");
                    st.execute("INSERT INTO " + t + " SELECT s.* FROM stg_" + t + " s WHERE EXISTS "
                        + "(SELECT 1 FROM stg_osm_trip_meta m WHERE m.relation_id = s.relation_id)");
                }
                st.execute("DELETE FROM stg_pw WHERE EXISTS (SELECT 1 FROM osm_path_way o "
                    + "WHERE o.way_id = stg_pw.way_id AND o.version > stg_pw.version)");
                st.execute("DELETE FROM osm_path_way USING stg_pw WHERE osm_path_way.way_id = stg_pw.way_id");
                st.execute("INSERT INTO osm_path_way SELECT * FROM stg_pw "
                    + "QUALIFY row_number() OVER (PARTITION BY way_id ORDER BY version DESC) = 1");
                for (String t : TRIP_TABLES) {
                    st.execute("DROP TABLE stg_" + t);
                }
                st.execute("DROP TABLE stg_pw");
            }
            dropOutdatedTrips(st);
        }
    }

    /** Drops trips of relation versions that are no longer the stored one, and geometry no trip uses. */
    private static void dropOutdatedTrips(Statement st) throws SQLException {
        st.execute("CREATE OR REPLACE TEMP TABLE old_trip AS SELECT m.relation_id FROM osm_trip_meta m "
            + "WHERE NOT EXISTS (SELECT 1 FROM osm_route o WHERE o.osm_id = m.relation_id AND o.version = m.version)");
        for (String t : TRIP_TABLES) {
            st.execute("DELETE FROM " + t + " USING old_trip WHERE " + t + ".relation_id = old_trip.relation_id");
        }
        st.execute("DROP TABLE old_trip");
        st.execute("DELETE FROM osm_path_way WHERE NOT EXISTS "
            + "(SELECT 1 FROM osm_trip_way t WHERE t.way_id = osm_path_way.way_id)");
    }

    private static void setLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static int writeRelationGroup(Connection conn, List<Snapshot> rels, String table, Timestamp ts)
        throws SQLException {
        if (rels.isEmpty()) {
            return 0;
        }
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE OR REPLACE TEMP TABLE stg AS SELECT * FROM " + table + " LIMIT 0");
            st.execute("CREATE OR REPLACE TEMP TABLE stg_mem AS SELECT * FROM " + table + "_member LIMIT 0");
            try (PreparedStatement ins = conn.prepareStatement("INSERT INTO stg VALUES (?,?,?,?,?,?,?,?,?)");
                 PreparedStatement mem = conn.prepareStatement("INSERT INTO stg_mem VALUES (?,?,?,?,?)")) {
                for (Snapshot r : rels) {
                    Map<String, String> t = r.tags();
                    int i = 1;
                    ins.setLong(i++, r.id());
                    ins.setInt(i++, r.version());
                    ins.setString(i++, t.get("name"));
                    ins.setString(i++, t.get("ref"));
                    ins.setString(i++, t.get("operator"));
                    ins.setString(i++, t.get("network"));
                    ins.setString(i++, t.get("gtfs:route_id"));
                    ins.setString(i++, tagsJson(t));
                    ins.setTimestamp(i, ts);
                    ins.addBatch();
                    stageMembers(mem, r);
                }
                ins.executeBatch();
                mem.executeBatch();
            }
            return commitRelationStage(st, table);
        }
    }

    // ---------------------------------------------------------------- GTFS side

    /** Bounding box of a feed's stops, without margin. */
    public record BBox(double minLat, double minLon, double maxLat, double maxLon) {
        /** @return this box grown by {@code deg} degrees on every side, clamped to valid coordinates */
        public BBox grow(double deg) {
            return new BBox(Math.max(-90, minLat - deg), Math.max(-180, minLon - deg),
                Math.min(90, maxLat + deg), Math.min(180, maxLon + deg));
        }
    }

    /**
     * Replaces the cached copy of all stops of a feed and recomputes its bounding box, in one transaction.
     *
     * @return the feed's bounding box, or null if it has no stops with valid coordinates
     */
    public static BBox syncGtfsStops(String feedId, DuckDbGtfsFeed feed, GtfsOperatorProfile profile)
        throws SQLException {
        String src = feed.sqlTableExpr("stops");
        String digits = "NULLIF(regexp_extract(CAST(stop_id AS VARCHAR), '([0-9]+)$', 1), '')";
        String ref = feed.hasColumn("stops", "stop_code")
            ? "COALESCE(NULLIF(trim(CAST(stop_code AS VARCHAR)), ''), " + digits + ")" : digits;
        return syncGtfsStops(feedId, "SELECT CAST(stop_id AS VARCHAR), CAST(stop_name AS VARCHAR), "
            + "TRY_CAST(stop_lat AS DOUBLE), TRY_CAST(stop_lon AS DOUBLE), " + ref + " FROM " + src,
            feedStopKeys(profile));
    }

    /** @param stopsSelect a query returning (stop_id, stop_name, lat, lon, stop_ref) */
    static BBox syncGtfsStops(String feedId, String stopsSelect, List<String> stopKeys) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (Statement st = conn.createStatement()) {
                    execute(conn, "DELETE FROM gtfs_stop WHERE feed_id = ?", feedId);
                    // stopsSelect is built by this plugin from the feed's own file path (DuckDbGtfsFeed)
                    execute(conn, "INSERT INTO gtfs_stop SELECT ?, * FROM (" + stopsSelect + ")", feedId); // compliance-ignore: SEC-SQLI internal table expression, path escaped by DuckDbGtfsFeed
                    execute(conn, "DELETE FROM gtfs_feed WHERE feed_id = ?", feedId);
                    // stops at (0,0) or outside the valid range are data errors and must not blow up the box
                    execute(conn, "INSERT INTO gtfs_feed SELECT ?, min(lat), min(lon), max(lat), max(lon), now() "
                        + "FROM gtfs_stop WHERE feed_id = ? AND lat BETWEEN -90 AND 90 AND lon BETWEEN -180 AND 180 "
                        + "AND NOT (abs(lat) < 1e-6 AND abs(lon) < 1e-6)", feedId, feedId);
                    writeFeedKeys(conn, feedId, stopKeys);
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
                return feedBBox(conn, feedId);
            }
        }
    }

    /** Sets the OSM keys whose values are stop_ids of this feed (they depend on the chosen operator profile). */
    public static void setFeedStopKeys(String feedId, List<String> stopKeys) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try {
                    writeFeedKeys(conn, feedId, stopKeys);
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }
        }
    }

    private static void writeFeedKeys(Connection conn, String feedId, List<String> stopKeys) throws SQLException {
        try (PreparedStatement del = conn.prepareStatement("DELETE FROM gtfs_feed_key WHERE feed_id = ?");
             PreparedStatement ins = conn.prepareStatement("INSERT INTO gtfs_feed_key VALUES (?, ?, ?)")) {
            del.setString(1, feedId);
            del.execute();
            boolean first = true;
            for (String k : stopKeys) {
                ins.setString(1, feedId);
                ins.setString(2, k);
                ins.setBoolean(3, first);
                ins.addBatch();
                first = false;
            }
            ins.executeBatch();
        }
    }

    /** @return the bounding box of the feed's stops (without margin), or null if unknown */
    public static BBox feedBBox(String feedId) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open()) {
                return feedBBox(conn, feedId);
            }
        }
    }

    private static BBox feedBBox(Connection conn, String feedId) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT min_lat, min_lon, max_lat, max_lon FROM gtfs_feed WHERE feed_id = ?")) {
            ps.setString(1, feedId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                double minLat = rs.getDouble(1);
                if (rs.wasNull()) {
                    return null;
                }
                return new BBox(minLat, rs.getDouble(2), rs.getDouble(3), rs.getDouble(4));
            }
        }
    }

    /**
     * Stores what was learned from routes, replacing what was stored for them. Only hops whose route, stops and
     * ways exist on the server are kept: the others mean nothing in a later session.
     */
    public static void storeLearnedHops(Map<Long, List<LearnedHops.Hop>> hopsByRelation) throws SQLException {
        if (hopsByRelation.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            try (Connection conn = open();
                 PreparedStatement del = conn.prepareStatement("DELETE FROM learned_hop WHERE relation_id = ?");
                 PreparedStatement ins = conn.prepareStatement("INSERT INTO learned_hop VALUES (?,?,?,?,?,?,?,?,?,?)")) {
                for (Map.Entry<Long, List<LearnedHops.Hop>> e : hopsByRelation.entrySet()) {
                    del.setLong(1, e.getKey());
                    del.addBatch();
                    for (LearnedHops.Hop h : e.getValue()) {
                        if (!h.persistent()) {
                            continue;
                        }
                        ins.setLong(1, h.relationId());
                        ins.setInt(2, h.fromPos());
                        ins.setString(3, h.fromPlatform());
                        ins.setString(4, h.fromPosition());
                        ins.setString(5, h.toPlatform());
                        ins.setString(6, h.toPosition());
                        ins.setString(7, h.wayIds().stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
                        ins.setDouble(8, h.lengthMetres());
                        if (Double.isNaN(h.gpxShare())) {
                            ins.setNull(9, Types.DOUBLE);
                        } else {
                            ins.setDouble(9, h.gpxShare());
                        }
                        ins.setTimestamp(10, new Timestamp(h.learnedAt()));
                        ins.addBatch();
                    }
                }
                del.executeBatch();
                ins.executeBatch();
            }
        }
    }

    /** @return everything stored by {@link #storeLearnedHops}, by route */
    public static Map<Long, List<LearnedHops.Hop>> loadLearnedHops() throws SQLException {
        Map<Long, List<LearnedHops.Hop>> out = new LinkedHashMap<>();
        synchronized (LOCK) {
            try (Connection conn = open(); Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT relation_id, from_pos, from_platform, from_position, "
                     + "to_platform, to_position, way_ids, length_m, gpx_share, learned_at FROM learned_hop "
                     + "ORDER BY relation_id, from_pos")) {
                while (rs.next()) {
                    List<Long> ways = new ArrayList<>();
                    for (String id : rs.getString(7).split(",")) {
                        ways.add(Long.parseLong(id));
                    }
                    Timestamp at = rs.getTimestamp(10);
                    out.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new LearnedHops.Hop(rs.getLong(1),
                        rs.getInt(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6), ways,
                        rs.getDouble(8), dbl(rs, 9), at == null ? 0 : at.getTime()));
                }
            }
        }
        return out;
    }

    /** @return the stored approximate line of a route relation, or null if it is not known */
    public static GpxRouteComparison.OsmShape routeShape(long relationId) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open();
                 PreparedStatement ps = conn.prepareStatement(
                     "SELECT shape, shape_gaps FROM osm_route WHERE osm_id = ? AND shape IS NOT NULL")) {
                ps.setLong(1, relationId);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    List<LatLon> points = ShapeCodec.decode(rs.getString(1));
                    return points.size() < 2 ? null : new GpxRouteComparison.OsmShape(points, rs.getBoolean(2));
                }
            }
        }
    }

    /**
     * @return per stop key of the feed, the values OSM stops would have under it for these GTFS stops:
     * {@code gtfs:stop_id} the stop_id, an operator key the stop_ref
     */
    public static Map<String, Set<String>> stopKeyValues(String feedId, List<String> stopKeys,
        Collection<String> stopIds) throws SQLException {
        Map<String, Set<String>> out = new LinkedHashMap<>();
        for (String k : stopKeys) {
            out.put(k, new java.util.TreeSet<>());
        }
        if (stopIds.isEmpty()) {
            return out;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                tempStrings(conn, "want_stop", stopIds);
                try (PreparedStatement ps = conn.prepareStatement("SELECT g.stop_id, g.stop_ref FROM gtfs_stop g "
                    + "JOIN want_stop w ON w.v = g.stop_id WHERE g.feed_id = ?")) {
                    ps.setString(1, feedId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            for (Map.Entry<String, Set<String>> e : out.entrySet()) {
                                String v = "gtfs:stop_id".equals(e.getKey()) ? rs.getString(1) : rs.getString(2);
                                if (v != null && !v.isBlank()) {
                                    e.getValue().add(v);
                                }
                            }
                        }
                    }
                }
                try (Statement st = conn.createStatement()) {
                    st.execute("DROP TABLE want_stop");
                }
            }
        }
        return out;
    }

    /** An OSM stop of the cache that carries a GTFS stop's reference. */
    public record RefHolder(String osmType, long osmId, String name, double distanceMetres) {
    }

    /**
     * A GTFS stop close to a place.
     *
     * @param refKey the OSM key of the feed's operator reference (e.g. {@code ref:De_Lijn}), or null
     * @param stopRef the value that key has for the stop
     * @param holders the OSM stops of the cache that carry this reference
     */
    public record GtfsStopNear(String feedId, String stopId, String name, double lat, double lon, String refKey,
        String stopRef, double distanceMetres, List<RefHolder> holders) {
    }

    /** @return the GTFS stops of the cache within {@code radiusMetres} of the place, nearest first */
    public static List<GtfsStopNear> gtfsStopsNear(double lat, double lon, double radiusMetres, int limit)
        throws SQLException {
        List<GtfsStopNear> out = new ArrayList<>();
        double dLat = radiusMetres / 111_320.0;
        double dLon = dLat / Math.max(0.01, Math.cos(Math.toRadians(lat)));
        synchronized (LOCK) {
            try (Connection conn = open()) {
                try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT g.feed_id, g.stop_id, g.stop_name, g.lat, g.lon, g.stop_ref, haversine_m(?, ?, g.lat, g.lon) AS d, "
                        + "(SELECT k.ref_key FROM gtfs_feed_key k WHERE k.feed_id = g.feed_id AND k.ref_key <> 'gtfs:stop_id' "
                        + "ORDER BY k.is_primary DESC LIMIT 1) FROM gtfs_stop g "
                        + "WHERE g.lat BETWEEN ? AND ? AND g.lon BETWEEN ? AND ? AND haversine_m(?, ?, g.lat, g.lon) <= ? "
                        + "ORDER BY d LIMIT ?")) {
                    ps.setDouble(1, lat);
                    ps.setDouble(2, lon);
                    ps.setDouble(3, lat - dLat);
                    ps.setDouble(4, lat + dLat);
                    ps.setDouble(5, lon - dLon);
                    ps.setDouble(6, lon + dLon);
                    ps.setDouble(7, lat);
                    ps.setDouble(8, lon);
                    ps.setDouble(9, radiusMetres);
                    ps.setInt(10, limit);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.add(new GtfsStopNear(rs.getString(1), rs.getString(2), rs.getString(3), rs.getDouble(4),
                                rs.getDouble(5), rs.getString(8), rs.getString(6), rs.getDouble(7), new ArrayList<>()));
                        }
                    }
                }
                for (GtfsStopNear stop : out) {
                    if (stop.refKey() == null || stop.stopRef() == null || stop.stopRef().isBlank()) {
                        continue;
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT r.osm_type, r.osm_id, s.name, haversine_m(?, ?, s.lat, s.lon) FROM osm_stop_ref r "
                            + "JOIN osm_stop s ON s.osm_type = r.osm_type AND s.osm_id = r.osm_id "
                            + "WHERE r.ref_key = ? AND r.ref_value = ? ORDER BY 4")) {
                        ps.setDouble(1, lat);
                        ps.setDouble(2, lon);
                        ps.setString(3, stop.refKey());
                        ps.setString(4, stop.stopRef());
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                stop.holders().add(new RefHolder(rs.getString(1), rs.getLong(2), rs.getString(3),
                                    rs.getDouble(4)));
                            }
                        }
                    }
                }
            }
        }
        return out;
    }

    /** @return {lat, lon} of these GTFS stops of the feed, for those with valid coordinates */
    public static List<double[]> gtfsStopCoords(String feedId, Collection<String> stopIds) throws SQLException {
        List<double[]> out = new ArrayList<>();
        if (stopIds.isEmpty()) {
            return out;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                tempStrings(conn, "want_stop", stopIds);
                try (PreparedStatement ps = conn.prepareStatement("SELECT DISTINCT g.lat, g.lon FROM gtfs_stop g "
                    + "JOIN want_stop w ON w.v = g.stop_id WHERE g.feed_id = ? AND g.lat BETWEEN -90 AND 90 "
                    + "AND g.lon BETWEEN -180 AND 180 AND NOT (abs(g.lat) < 1e-6 AND abs(g.lon) < 1e-6)")) {
                    ps.setString(1, feedId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.add(new double[] {rs.getDouble(1), rs.getDouble(2)});
                        }
                    }
                }
                try (Statement st = conn.createStatement()) {
                    st.execute("DROP TABLE want_stop");
                }
            }
        }
        return out;
    }

    /** Stores the stop sequences of variants; replaces earlier rows for the same feed and routes. */
    public static void syncGtfsVariants(String feedId, Collection<GtfsVariant> variants) throws SQLException {
        if (variants.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (Statement st = conn.createStatement();
                     PreparedStatement ins = prepareAfter(conn, st,
                        "CREATE OR REPLACE TEMP TABLE stg_v AS SELECT * FROM gtfs_variant_stop LIMIT 0",
                        "INSERT INTO stg_v VALUES (?,?,?,?,?)")) {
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
                    st.execute("DELETE FROM gtfs_variant_stop USING (SELECT DISTINCT feed_id, route_id, shape_id "
                        + "FROM stg_v) s WHERE gtfs_variant_stop.feed_id = s.feed_id "
                        + "AND gtfs_variant_stop.route_id = s.route_id AND gtfs_variant_stop.shape_id = s.shape_id");
                    st.execute("INSERT INTO gtfs_variant_stop SELECT * FROM stg_v");
                    st.execute("DROP TABLE stg_v");
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }
        }
    }

    // ---------------------------------------------------------------- what is missing?

    /** @return the subset of the feed's stop ids with no matching cached OSM stop and no recent search */
    public static Set<String> missingStopIds(String feedId, Collection<String> gtfsStopIds) throws SQLException {
        return missing(feedId, gtfsStopIds,
            "SELECT DISTINCT ref_value FROM v_feed_stop_ref WHERE feed_id = ?", "stop");
    }

    /** @return the subset of the feed's route ids with no cached OSM route relation in its area and no recent search */
    public static Set<String> missingRouteIds(String feedId, Collection<String> gtfsRouteIds) throws SQLException {
        return missing(feedId, gtfsRouteIds, "SELECT DISTINCT rt.gtfs_route_id FROM osm_route rt "
            + "JOIN v_route_in_feed rf ON rf.relation_id = rt.osm_id WHERE rf.feed_id = ?", "route");
    }

    private static Set<String> missing(String feedId, Collection<String> wanted, String knownSql, String kind)
        throws SQLException {
        Set<String> result = new LinkedHashSet<>(wanted);
        if (result.isEmpty()) {
            return result;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                try (PreparedStatement ps = conn.prepareStatement(knownSql)) {
                    ps.setString(1, feedId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            result.remove(rs.getString(1));
                        }
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("SELECT key FROM osm_fetch_attempt "
                    + "WHERE feed_id = ? AND kind = ? AND attempted_at > now() - INTERVAL 7 DAY")) {
                    ps.setString(1, feedId);
                    ps.setString(2, kind);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            result.remove(rs.getString(1));
                        }
                    }
                }
            }
        }
        return result;
    }

    /**
     * Remembers that we asked Overpass (successfully, with a complete answer) for these keys, so that unfindable
     * ones are not asked again for a week.
     */
    public static void recordFetchAttempt(String feedId, String kind, Collection<String> keys) throws SQLException {
        if (keys.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try (Statement st = conn.createStatement();
                     PreparedStatement ins = prepareAfter(conn, st,
                        "CREATE OR REPLACE TEMP TABLE stg_fa AS SELECT * FROM osm_fetch_attempt LIMIT 0",
                        "INSERT INTO stg_fa VALUES (?, ?, ?, now())")) {
                    for (String k : keys) {
                        ins.setString(1, feedId);
                        ins.setString(2, kind);
                        ins.setString(3, k);
                        ins.addBatch();
                    }
                    ins.executeBatch();
                    st.execute("DELETE FROM osm_fetch_attempt USING stg_fa WHERE osm_fetch_attempt.feed_id = "
                        + "stg_fa.feed_id AND osm_fetch_attempt.kind = stg_fa.kind AND osm_fetch_attempt.key = stg_fa.key");
                    st.execute("INSERT INTO osm_fetch_attempt SELECT * FROM stg_fa");
                    st.execute("DROP TABLE stg_fa");
                    conn.commit();
                } catch (SQLException | RuntimeException e) {
                    conn.rollback();
                    throw e;
                }
            }
        }
    }

    // ---------------------------------------------------------------- provisioning

    /** One cached object, ready to be turned into a JOSM primitive. */
    public record CachedObject(String type, long id, int version, double lat, double lon, String tagsJson,
        LocalDate fetched, List<CachedMember> members, List<WayNodeSnap> wayNodes) {
    }

    /** Runs {@code ddl} (e.g. creating a staging table), then prepares {@code sql}, which may refer to it. */
    private static PreparedStatement prepareAfter(Connection conn, Statement st, String ddl, String sql)
        throws SQLException {
        st.execute(ddl);
        return conn.prepareStatement(sql);
    }

    /** Runs a statement with string parameters. */
    private static void execute(Connection conn, String sql, String... params) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                ps.setString(i + 1, params[i]);
            }
            ps.execute();
        }
    }

    /** Fills a one-column temp table {@code name(v)} with the values, so that queries can join it. */
    private static void tempStrings(Connection conn, String name, Collection<String> values) throws SQLException {
        try (Statement st = conn.createStatement()) {
            st.execute("CREATE OR REPLACE TEMP TABLE " + name + " (v VARCHAR)");
        }
        if (values.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = conn.prepareStatement("INSERT INTO " + name + " VALUES (?)")) {
            for (String v : values) {
                ps.setString(1, v);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static Set<Long> longs(PreparedStatement ps) throws SQLException {
        Set<Long> out = new LinkedHashSet<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                out.add(rs.getLong(1));
            }
        }
        return out;
    }

    private static LocalDate date(ResultSet rs, int col) throws SQLException {
        Timestamp t = rs.getTimestamp(col);
        // unknown: treat as old, so the object gets the "check me" marker
        return t == null ? LocalDate.EPOCH : t.toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
    }

    /** @return the column as double, NaN for SQL NULL (getDouble alone would return 0) */
    private static double dbl(ResultSet rs, int col) throws SQLException {
        double v = rs.getDouble(col);
        return rs.wasNull() ? Double.NaN : v;
    }

    private static Map<String, String> parseTags(String json) {
        Map<String, String> tags = new LinkedHashMap<>();
        if (json == null) {
            return tags;
        }
        try (jakarta.json.JsonReader reader = Json.createReader(new java.io.StringReader(json))) {
            jakarta.json.JsonObject obj = reader.readObject();
            obj.forEach((k, v) -> tags.put(k, obj.getString(k)));
        }
        return tags;
    }

    /**
     * Collects what the cache knows about the given GTFS stops and routes of a feed: the stops and routes, the
     * stops that the routes use, their route_masters and the stop_areas of the stops. Only objects in the feed's
     * area are considered.
     */
    public static List<CachedObject> collect(String feedId, Collection<String> gtfsStopIds,
        Collection<String> gtfsRouteIds) throws SQLException {
        return collect(feedId, gtfsStopIds, gtfsRouteIds, List.of());
    }

    /**
     * @param lineRefs public line numbers (GTFS route_short_name): OSM routes that serve one of the stops and have
     * one of these as {@code ref} are collected too, since few OSM routes carry {@code gtfs:route_id}
     */
    public static List<CachedObject> collect(String feedId, Collection<String> gtfsStopIds,
        Collection<String> gtfsRouteIds, Collection<String> lineRefs) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open()) {
                tempStrings(conn, "want_stop", gtfsStopIds);
                tempStrings(conn, "want_route", gtfsRouteIds);
                tempStrings(conn, "want_ref", lineRefs.stream().filter(r -> r != null && !r.isBlank())
                    .map(r -> r.trim().toLowerCase(java.util.Locale.ROOT)).toList());
                try (Statement st = conn.createStatement()) {
                    st.execute("CREATE OR REPLACE TEMP TABLE sel_route (osm_id BIGINT)");
                    st.execute("CREATE OR REPLACE TEMP TABLE sel_stop (osm_type VARCHAR, osm_id BIGINT)");
                }
                // stops by GTFS id
                execute(conn, "INSERT INTO sel_stop SELECT DISTINCT fr.osm_type, fr.osm_id FROM v_feed_stop_ref fr "
                    + "JOIN want_stop w ON w.v = fr.ref_value WHERE fr.feed_id = ?", feedId);
                // routes: by gtfs:route_id, or serving one of those stops under the line's public number
                execute(conn, "INSERT INTO sel_route SELECT DISTINCT rt.osm_id FROM osm_route rt "
                    + "JOIN v_route_in_feed rf ON rf.relation_id = rt.osm_id AND rf.feed_id = ? "
                    + "JOIN want_route w ON w.v = rt.gtfs_route_id "
                    + "UNION SELECT DISTINCT rt.osm_id FROM osm_route rt "
                    + "JOIN osm_route_member m ON m.relation_id = rt.osm_id "
                    + "JOIN sel_stop s ON s.osm_type = m.member_type AND s.osm_id = m.member_id "
                    + "WHERE EXISTS (SELECT 1 FROM want_ref w, unnest(string_split(lower(rt.ref), ';')) AS t(r) "
                    + "WHERE trim(t.r) = w.v)", feedId);
                // plus the stops those routes use
                execute(conn, "INSERT INTO sel_stop SELECT DISTINCT m.member_type, m.member_id "
                    + "FROM osm_route_member m JOIN sel_route r ON r.osm_id = m.relation_id "
                    + "JOIN osm_stop s ON s.osm_type = m.member_type AND s.osm_id = m.member_id "
                    + "EXCEPT SELECT osm_type, osm_id FROM sel_stop");

                List<CachedObject> out = new ArrayList<>();
                Map<Long, List<WayNodeSnap>> wayNodes = new HashMap<>();
                try (PreparedStatement ps = conn.prepareStatement("SELECT w.way_id, w.node_id, w.node_version, "
                        + "w.lat, w.lon, w.tags_json FROM osm_way_node w JOIN sel_stop s ON s.osm_type = 'w' "
                        + "AND s.osm_id = w.way_id ORDER BY w.way_id, w.seq");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        wayNodes.computeIfAbsent(rs.getLong(1), k -> new ArrayList<>()).add(new WayNodeSnap(
                            rs.getLong(2), rs.getInt(3), dbl(rs, 4), dbl(rs, 5), parseTags(rs.getString(6))));
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("SELECT o.osm_type, o.osm_id, o.version, o.lat, "
                        + "o.lon, o.tags_json, o.fetched_at FROM osm_stop o JOIN sel_stop s "
                        + "ON s.osm_type = o.osm_type AND s.osm_id = o.osm_id");
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String type = rs.getString(1);
                        long id = rs.getLong(2);
                        out.add(new CachedObject(type, id, rs.getInt(3), dbl(rs, 4), dbl(rs, 5), rs.getString(6),
                            date(rs, 7), List.of(), "w".equals(type)
                                ? wayNodes.getOrDefault(id, List.of()) : List.of()));
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("SELECT osm_id FROM sel_route")) {
                    collectRelations(conn, out, "osm_route", longs(ps));
                }
                try (PreparedStatement ps = conn.prepareStatement("SELECT DISTINCT m.relation_id "
                        + "FROM osm_route_master_member m JOIN sel_route r ON m.member_type = 'r' "
                        + "AND m.member_id = r.osm_id")) {
                    collectRelations(conn, out, "osm_route_master", longs(ps));
                }
                try (PreparedStatement ps = conn.prepareStatement("SELECT DISTINCT m.relation_id "
                        + "FROM osm_stop_area_member m JOIN sel_stop s ON s.osm_type = m.member_type "
                        + "AND s.osm_id = m.member_id")) {
                    collectRelations(conn, out, "osm_stop_area", longs(ps));
                }
                try (Statement st = conn.createStatement()) {
                    for (String t : new String[] {"want_stop", "want_route", "want_ref", "sel_route", "sel_stop"}) {
                        st.execute("DROP TABLE " + t);
                    }
                }
                return out;
            }
        }
    }

    /** @param table one of {@link #RELATION_TABLES} */
    private static void collectRelations(Connection conn, List<CachedObject> out, String table, Set<Long> ids)
        throws SQLException {
        if (ids.isEmpty()) {
            return;
        }
        try (PreparedStatement mem = conn.prepareStatement("SELECT member_type, member_id, role FROM " + table
                + "_member WHERE relation_id = ? ORDER BY seq");
             PreparedStatement rel = conn.prepareStatement("SELECT version, tags_json, fetched_at FROM " + table
                + " WHERE osm_id = ?")) {
            for (long id : ids) {
                rel.setLong(1, id);
                try (ResultSet rs = rel.executeQuery()) {
                    if (!rs.next()) {
                        continue;
                    }
                    List<CachedMember> members = new ArrayList<>();
                    mem.setLong(1, id);
                    try (ResultSet m = mem.executeQuery()) {
                        while (m.next()) {
                            members.add(new CachedMember(m.getString(1), m.getLong(2), m.getString(3)));
                        }
                    }
                    out.add(new CachedObject("r", id, rs.getInt(1), Double.NaN, Double.NaN, rs.getString(2),
                        date(rs, 3), members, List.of()));
                }
            }
        }
    }

    // ---------------------------------------------------------------- reporting

    /** The comparison views offered to the user: view name to description. */
    public static final Map<String, String> REPORT_VIEWS;
    static {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("v_osm_stop_not_current", "OSM stops in a feed's area that are disused, or whose stop id is not in the feed");
        m.put("v_osm_stop_far", "OSM stops drawn more than " + FAR_STOP_METRES + " m from their GTFS position");
        m.put("v_gtfs_stop_not_in_osm", "GTFS stops without an OSM stop in the cache");
        m.put("v_route_stop_issues", "Route relations: number of missing / extra / misordered stops");
        m.put("v_route_missing_stops", "Stops in the GTFS pattern that the OSM route lacks");
        m.put("v_route_extra_stops", "Stops in the OSM route that the GTFS pattern does not serve");
        m.put("v_route_wrong_order", "Stops whose rank differs between OSM route and GTFS pattern");
        m.put("v_route_health", "Route relations with a stored path: unplaced stops, gaps, ways against oneway, "
            + "stop differences with GTFS; worst first");
        m.put("v_gtfs_hop_not_in_osm", "Stop-to-stop hops of a GTFS route that its OSM routes do not run, and the "
            + "OSM lines that do");
        m.put("v_osm_hop_not_in_gtfs", "Stop-to-stop hops of an OSM route that no pattern of its GTFS route has");
        m.put("v_bundle_segment", "Stretches travelled in one direction by the same routes (bundle segments), "
            + "over all cached routes with a stored path; most lines first");
        m.put("v_line_shared", "Pairs of lines and the metres of street they share");
        m.put("v_stop_adjacent", "Stops: the way(s) next to them that vehicles stop on, the ones they arrive and depart on, "
            + "and their stop_position; "
            + "missing ones first");
        m.put("v_learned_hop", "Ways between two consecutive stops, learned from routes that were created or fixed "
            + "here; trusted when the route follows a GPX track for 97 %");
        m.put("v_cache_summary", "Number of cached objects");
        REPORT_VIEWS = Collections.unmodifiableMap(m);
    }

    /** Result of a query, as strings. */
    public record Table(List<String> columns, List<List<String>> rows) {
    }

    /** Runs {@code SELECT * FROM <view>}; {@code view} must be one of {@link #REPORT_VIEWS}. */
    public static Table query(String view) throws SQLException {
        if (!REPORT_VIEWS.containsKey(view)) {
            throw new IllegalArgumentException("Unknown view " + view);
        }
        return select("SELECT * FROM " + view + " LIMIT 5000");
    }

    /** Runs a query of this class's own (never user input) and returns the result as strings. */
    static Table select(String sql, Object... params) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement st = conn.prepareStatement(sql)) {
                for (int i = 0; i < params.length; i++) {
                    st.setObject(i + 1, params[i]);
                }
                try (ResultSet rs = st.executeQuery()) {
                    return table(rs);
                }
            }
        }
    }

    /** @return the result set as text; NULL becomes an empty string */
    private static Table table(ResultSet rs) throws SQLException {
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

    // ---------------------------------------------------------------- schema

    private static final String HAVERSINE = "2 * 6371000 * asin(sqrt(pow(sin(radians((lat2 - lat1) / 2)), 2) "
        + "+ cos(radians(lat1)) * cos(radians(lat2)) * pow(sin(radians((lon2 - lon1) / 2)), 2)))";

    /** SQL condition: stop {@code s} lies in the (grown) box of feed {@code f}. */
    private static final String IN_FEED = " s.lat BETWEEN f.min_lat - " + BBOX_MARGIN_DEG + " AND f.max_lat + "
        + BBOX_MARGIN_DEG + " AND s.lon BETWEEN f.min_lon - " + BBOX_MARGIN_DEG + " AND f.max_lon + "
        + BBOX_MARGIN_DEG + " ";

    private static final String VARIANT_JOIN = "gv.feed_id = rv.feed_id AND gv.route_id = rv.route_id "
        + "AND gv.shape_id = rv.shape_id";

    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS cache_meta (key VARCHAR, value VARCHAR)",
        // OSM side. osm_type is 'n', 'w' or 'r'.
        "CREATE TABLE IF NOT EXISTS osm_stop (osm_type VARCHAR, osm_id BIGINT, version INTEGER, lat DOUBLE, "
            + "lon DOUBLE, kind VARCHAR, name VARCHAR, ref VARCHAR, lifecycle VARCHAR, tags_json VARCHAR, "
            + "fetched_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS osm_way_node (way_id BIGINT, seq INTEGER, node_id BIGINT, node_version INTEGER, "
            + "lat DOUBLE, lon DOUBLE, tags_json VARCHAR)",
        // every ref-like tag of a stop (see isRefKey); which keys count depends on the feed (gtfs_feed_key)
        "CREATE TABLE IF NOT EXISTS osm_stop_ref (osm_type VARCHAR, osm_id BIGINT, ref_key VARCHAR, "
            + "ref_value VARCHAR)",
        "CREATE TABLE IF NOT EXISTS osm_route (osm_id BIGINT, version INTEGER, name VARCHAR, ref VARCHAR, "
            + "route VARCHAR, from_tag VARCHAR, to_tag VARCHAR, operator VARCHAR, network VARCHAR, "
            + "gtfs_route_id VARCHAR, gtfs_shape_id VARCHAR, tags_json VARCHAR, fetched_at TIMESTAMP)",
        // approximate line of the route (RouteShape), added after schema version 3 without a rebuild
        "ALTER TABLE osm_route ADD COLUMN IF NOT EXISTS shape VARCHAR",
        "ALTER TABLE osm_route ADD COLUMN IF NOT EXISTS shape_length_m DOUBLE",
        "ALTER TABLE osm_route ADD COLUMN IF NOT EXISTS shape_gaps BOOLEAN",
        "CREATE TABLE IF NOT EXISTS osm_route_member (relation_id BIGINT, seq INTEGER, member_type VARCHAR, "
            + "member_id BIGINT, role VARCHAR)",
        // the network model of each route whose ways were loaded (TripSnap); bundle segments are derived in views
        "CREATE TABLE IF NOT EXISTS osm_trip_meta (relation_id BIGINT, version INTEGER, computed_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS osm_trip_way (relation_id BIGINT, seq INTEGER, way_id BIGINT, forward BOOLEAN, "
            + "entry_node BIGINT, exit_node BIGINT, linked BOOLEAN, against_oneway BOOLEAN)",
        "CREATE TABLE IF NOT EXISTS osm_trip_stop (relation_id BIGINT, pos INTEGER, platform_type VARCHAR, "
            + "platform_id BIGINT, stop_position_id BIGINT, name VARCHAR, way_seq INTEGER, node_id BIGINT)",
        "CREATE TABLE IF NOT EXISTS osm_trip_leg (relation_id BIGINT, from_pos INTEGER, to_pos INTEGER, "
            + "way_from INTEGER, way_to INTEGER, length_m DOUBLE, gap BOOLEAN)",
        // what routes that a mapper created or fixed teach: the ways between two consecutive stops (LearnedHops)
        "CREATE TABLE IF NOT EXISTS learned_hop (relation_id BIGINT, from_pos INTEGER, from_platform VARCHAR, "
            + "from_position VARCHAR, to_platform VARCHAR, to_position VARCHAR, way_ids VARCHAR, length_m DOUBLE, "
            + "gpx_share DOUBLE, learned_at TIMESTAMP)",
        "CREATE OR REPLACE VIEW v_learned_hop AS "
            + "SELECT h.relation_id, rt.ref, rt.name, h.from_pos, COALESCE(h.from_platform, h.from_position) AS from_stop, "
            + "COALESCE(h.to_platform, h.to_position) AS to_stop, "
            + "len(string_split(h.way_ids, ',')) AS ways, round(h.length_m) AS length_m, "
            + "round(100 * h.gpx_share, 1) AS gpx_pct, COALESCE(h.gpx_share >= " + LearnedHops.TRUSTED_SHARE + ", FALSE) AS trusted, "
            + "h.learned_at FROM learned_hop h LEFT JOIN osm_route rt ON rt.osm_id = h.relation_id "
            + "ORDER BY h.learned_at DESC, h.relation_id, h.from_pos",
        "CREATE TABLE IF NOT EXISTS osm_path_way (way_id BIGINT, version INTEGER, shape VARCHAR, length_m DOUBLE, "
            + "min_lat DOUBLE, min_lon DOUBLE, max_lat DOUBLE, max_lon DOUBLE)",
        // ways found near stops, nearest first; chosen: the one or two a vehicle stopping there runs on
        "CREATE TABLE IF NOT EXISTS osm_stop_way (stop_type VARCHAR, stop_id BIGINT, way_id BIGINT, "
            + "way_version INTEGER, rank INTEGER, distance_m DOUBLE, chosen BOOLEAN, shape VARCHAR, "
            + "fetched_at TIMESTAMP)",
        // arrive / depart: the way a vehicle stopping there arrives on and departs on (both for a single way)
        "ALTER TABLE osm_stop_way ADD COLUMN IF NOT EXISTS arrive BOOLEAN",
        "ALTER TABLE osm_stop_way ADD COLUMN IF NOT EXISTS depart BOOLEAN",
        // one row per stop whose surroundings were looked at (StopAdjacency); stop_position_id is null if none
        "CREATE TABLE IF NOT EXISTS osm_stop_link (stop_type VARCHAR, stop_id BIGINT, stop_position_id BIGINT, "
            + "stop_position_distance_m DOUBLE, in_stop_area BOOLEAN, checked_at TIMESTAMP)",
        // ways_from: how they were found (StopAdjacency.SOURCE_*); null for stops looked at before it was stored
        "ALTER TABLE osm_stop_link ADD COLUMN IF NOT EXISTS arrive_way_id BIGINT",
        "ALTER TABLE osm_stop_link ADD COLUMN IF NOT EXISTS depart_way_id BIGINT",
        "ALTER TABLE osm_stop_link ADD COLUMN IF NOT EXISTS ways_from VARCHAR",
        "CREATE TABLE IF NOT EXISTS osm_route_master (osm_id BIGINT, version INTEGER, name VARCHAR, ref VARCHAR, "
            + "operator VARCHAR, network VARCHAR, gtfs_route_id VARCHAR, tags_json VARCHAR, fetched_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS osm_route_master_member (relation_id BIGINT, seq INTEGER, member_type VARCHAR, "
            + "member_id BIGINT, role VARCHAR)",
        "CREATE TABLE IF NOT EXISTS osm_stop_area (osm_id BIGINT, version INTEGER, name VARCHAR, ref VARCHAR, "
            + "operator VARCHAR, network VARCHAR, gtfs_route_id VARCHAR, tags_json VARCHAR, fetched_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS osm_stop_area_member (relation_id BIGINT, seq INTEGER, member_type VARCHAR, "
            + "member_id BIGINT, role VARCHAR)",
        // GTFS side
        "CREATE TABLE IF NOT EXISTS gtfs_feed (feed_id VARCHAR, min_lat DOUBLE, min_lon DOUBLE, max_lat DOUBLE, "
            + "max_lon DOUBLE, synced_at TIMESTAMP)",
        "CREATE TABLE IF NOT EXISTS gtfs_feed_key (feed_id VARCHAR, ref_key VARCHAR, is_primary BOOLEAN)",
        // stop_ref: the value an operator reference key (e.g. ref:De_Lijn) has for the stop: its stop_code, or
        // the trailing digits of its stop_id (GtfsStop.getEffectiveRef)
        "CREATE TABLE IF NOT EXISTS gtfs_stop (feed_id VARCHAR, stop_id VARCHAR, stop_name VARCHAR, lat DOUBLE, "
            + "lon DOUBLE, stop_ref VARCHAR)",
        "CREATE TABLE IF NOT EXISTS gtfs_variant_stop (feed_id VARCHAR, route_id VARCHAR, shape_id VARCHAR, "
            + "seq INTEGER, stop_id VARCHAR)",
        "CREATE TABLE IF NOT EXISTS osm_fetch_attempt (feed_id VARCHAR, kind VARCHAR, key VARCHAR, "
            + "attempted_at TIMESTAMP)",

        "CREATE OR REPLACE MACRO haversine_m(lat1, lon1, lat2, lon2) AS " + HAVERSINE,

        // OSM stop references that count for a feed: a key of the feed, on a stop inside the feed's area
        "CREATE OR REPLACE VIEW v_feed_osm_ref AS "
            + "SELECT f.feed_id, r.osm_type, r.osm_id, r.ref_key, r.ref_value AS osm_value, k.is_primary "
            + "FROM gtfs_feed f JOIN gtfs_feed_key k ON k.feed_id = f.feed_id "
            + "JOIN osm_stop_ref r ON r.ref_key = k.ref_key "
            + "JOIN osm_stop s ON s.osm_type = r.osm_type AND s.osm_id = r.osm_id WHERE" + IN_FEED,
        // ... and the GTFS stops they denote (ref_value is the GTFS stop_id): gtfs:stop_id holds the stop_id,
        // an operator key holds the stop_ref
        "CREATE OR REPLACE VIEW v_feed_stop_ref AS "
            + "SELECT o.feed_id, o.osm_type, o.osm_id, o.ref_key, g.stop_id AS ref_value, o.is_primary "
            + "FROM v_feed_osm_ref o JOIN gtfs_stop g ON g.feed_id = o.feed_id AND g.stop_id = o.osm_value "
            + "WHERE o.ref_key = 'gtfs:stop_id' "
            + "UNION ALL SELECT o.feed_id, o.osm_type, o.osm_id, o.ref_key, g.stop_id, o.is_primary "
            + "FROM v_feed_osm_ref o JOIN gtfs_stop g ON g.feed_id = o.feed_id AND g.stop_ref = o.osm_value "
            + "WHERE o.ref_key <> 'gtfs:stop_id'",

        // stops
        "CREATE OR REPLACE VIEW v_osm_stop_gtfs_match AS "
            + "SELECT fr.feed_id, s.osm_type, s.osm_id, s.name AS osm_name, s.lat AS osm_lat, s.lon AS osm_lon, "
            + "s.lifecycle, fr.ref_key, g.stop_id AS gtfs_stop_id, g.stop_name AS gtfs_name, g.lat AS gtfs_lat, "
            + "g.lon AS gtfs_lon, round(haversine_m(s.lat, s.lon, g.lat, g.lon)) AS distance_m "
            + "FROM v_feed_stop_ref fr JOIN osm_stop s ON s.osm_type = fr.osm_type AND s.osm_id = fr.osm_id "
            + "JOIN gtfs_stop g ON g.feed_id = fr.feed_id AND g.stop_id = fr.ref_value "
            + "QUALIFY row_number() OVER (PARTITION BY fr.feed_id, s.osm_type, s.osm_id, g.stop_id "
            + "ORDER BY fr.is_primary DESC, fr.ref_key) = 1",
        "CREATE OR REPLACE VIEW v_osm_stop_far AS SELECT * FROM v_osm_stop_gtfs_match "
            + "WHERE distance_m > " + FAR_STOP_METRES + " ORDER BY distance_m DESC",
        "CREATE OR REPLACE VIEW v_osm_stop_not_current AS "
            + "SELECT f.feed_id, s.osm_type, s.osm_id, s.name, 'lifecycle tag: ' || s.lifecycle AS reason, "
            + "CAST(NULL AS VARCHAR) AS stop_ref FROM osm_stop s JOIN gtfs_feed f ON" + IN_FEED
            + "WHERE s.lifecycle IS NOT NULL "
            + "UNION ALL "
            // only the feed's primary key: other keys (e.g. gtfs:stop_id) may belong to another operator's feed
            + "SELECT fr.feed_id, s.osm_type, s.osm_id, s.name, fr.ref_key || ' not in the GTFS feed', fr.osm_value "
            + "FROM v_feed_osm_ref fr JOIN osm_stop s ON s.osm_type = fr.osm_type AND s.osm_id = fr.osm_id "
            + "WHERE fr.is_primary AND s.lifecycle IS NULL "
            + "AND NOT EXISTS (SELECT 1 FROM v_feed_stop_ref m WHERE m.feed_id = fr.feed_id "
            + "AND m.osm_type = fr.osm_type AND m.osm_id = fr.osm_id AND m.ref_key = fr.ref_key)",
        "CREATE OR REPLACE VIEW v_gtfs_stop_not_in_osm AS SELECT g.* FROM gtfs_stop g WHERE NOT EXISTS "
            + "(SELECT 1 FROM v_feed_stop_ref fr WHERE fr.feed_id = g.feed_id AND fr.ref_value = g.stop_id)",

        // routes. A route belongs to a feed's area if one of its cached stops lies in it, or if none is cached.
        "CREATE OR REPLACE VIEW v_route_in_feed AS "
            + "WITH rs AS (SELECT m.relation_id, s.lat, s.lon FROM osm_route_member m JOIN osm_stop s "
            + "ON s.osm_type = m.member_type AND s.osm_id = m.member_id) "
            + "SELECT f.feed_id, rt.osm_id AS relation_id FROM osm_route rt CROSS JOIN gtfs_feed f "
            + "WHERE EXISTS (SELECT 1 FROM rs s WHERE s.relation_id = rt.osm_id AND" + IN_FEED + ") "
            + "OR NOT EXISTS (SELECT 1 FROM rs WHERE rs.relation_id = rt.osm_id)",
        "CREATE OR REPLACE VIEW v_osm_route_stop_members AS "
            + "WITH m AS (SELECT relation_id, seq, member_type, member_id, role, "
            + "CASE WHEN role LIKE 'platform%' THEN 'platform' ELSE 'stop' END AS kind FROM osm_route_member "
            + "WHERE role LIKE 'platform%' OR role LIKE 'stop%'), "
            + "pref AS (SELECT relation_id, CASE WHEN bool_or(kind = 'platform') THEN 'platform' ELSE 'stop' END "
            + "AS kind FROM m GROUP BY relation_id) "
            + "SELECT m.relation_id, row_number() OVER (PARTITION BY m.relation_id ORDER BY m.seq) AS pos, "
            + "m.member_type, m.member_id, m.role FROM m JOIN pref ON pref.relation_id = m.relation_id "
            + "AND pref.kind = m.kind",
        // GTFS stop ids of the stop members, per feed (a member can have several, under different keys)
        "CREATE OR REPLACE VIEW v_osm_route_stop_ids AS "
            + "SELECT DISTINCT fr.feed_id, sm.relation_id, sm.pos, sm.member_type, sm.member_id, "
            + "fr.ref_value AS gtfs_stop_id FROM v_osm_route_stop_members sm JOIN v_feed_stop_ref fr "
            + "ON fr.osm_type = sm.member_type AND fr.osm_id = sm.member_id",
        // the GTFS variant an OSM route is compared with: same route_id; the variant named by gtfs:shape_id if
        // there is one, otherwise the one sharing most stops with the OSM route
        "CREATE OR REPLACE VIEW v_route_variant AS "
            + "WITH cand AS (SELECT rt.osm_id AS relation_id, rt.name, rt.ref, rt.gtfs_shape_id, v.feed_id, "
            + "v.route_id, v.shape_id FROM osm_route rt JOIN v_route_in_feed rf ON rf.relation_id = rt.osm_id "
            + "JOIN (SELECT DISTINCT feed_id, route_id, shape_id FROM gtfs_variant_stop) v "
            + "ON v.feed_id = rf.feed_id AND v.route_id = rt.gtfs_route_id), "
            + "scored AS (SELECT c.*, COALESCE(c.gtfs_shape_id = c.shape_id, false) AS shape_match, "
            + "(SELECT count(DISTINCT gv.stop_id) FROM gtfs_variant_stop gv JOIN v_osm_route_stop_ids o "
            + "ON o.feed_id = gv.feed_id AND o.gtfs_stop_id = gv.stop_id WHERE o.relation_id = c.relation_id "
            + "AND gv.feed_id = c.feed_id AND gv.route_id = c.route_id AND gv.shape_id = c.shape_id) AS overlap "
            + "FROM cand c) "
            + "SELECT relation_id, name, ref, feed_id, route_id, shape_id, "
            + "CASE WHEN shape_match THEN 'gtfs:shape_id' ELSE 'most shared stops' END AS matched_by, overlap "
            + "FROM scored QUALIFY row_number() OVER (PARTITION BY relation_id "
            + "ORDER BY shape_match DESC, overlap DESC, feed_id, shape_id) = 1",
        "CREATE OR REPLACE VIEW v_route_missing_stops AS "
            + "SELECT rv.relation_id, rv.name, rv.ref, gv.seq AS gtfs_seq, gv.stop_id AS gtfs_stop_id, "
            + "gs.stop_name FROM v_route_variant rv JOIN gtfs_variant_stop gv ON " + VARIANT_JOIN + " "
            + "LEFT JOIN gtfs_stop gs ON gs.feed_id = gv.feed_id AND gs.stop_id = gv.stop_id "
            + "WHERE NOT EXISTS (SELECT 1 FROM v_osm_route_stop_ids o WHERE o.feed_id = rv.feed_id "
            + "AND o.relation_id = rv.relation_id AND o.gtfs_stop_id = gv.stop_id) ORDER BY rv.relation_id, gv.seq",
        "CREATE OR REPLACE VIEW v_route_extra_stops AS "
            + "SELECT rv.relation_id, rv.name, rv.ref, sm.pos AS osm_pos, sm.member_type, sm.member_id, "
            + "(SELECT min(o.gtfs_stop_id) FROM v_osm_route_stop_ids o WHERE o.feed_id = rv.feed_id "
            + "AND o.relation_id = sm.relation_id AND o.pos = sm.pos) AS gtfs_stop_id, st.name AS stop_name, "
            + "CASE WHEN NOT EXISTS (SELECT 1 FROM v_osm_route_stop_ids o WHERE o.feed_id = rv.feed_id "
            + "AND o.relation_id = sm.relation_id AND o.pos = sm.pos) "
            + "THEN 'member has no stop id of this feed (or is not in the cache)' "
            + "ELSE 'stop not served by the GTFS pattern' END AS reason "
            + "FROM v_route_variant rv JOIN v_osm_route_stop_members sm ON sm.relation_id = rv.relation_id "
            + "LEFT JOIN osm_stop st ON st.osm_type = sm.member_type AND st.osm_id = sm.member_id "
            + "WHERE NOT EXISTS (SELECT 1 FROM v_osm_route_stop_ids o JOIN gtfs_variant_stop gv "
            + "ON gv.feed_id = o.feed_id AND gv.stop_id = o.gtfs_stop_id WHERE " + VARIANT_JOIN
            + " AND o.relation_id = sm.relation_id AND o.pos = sm.pos) ORDER BY rv.relation_id, sm.pos",
        "CREATE OR REPLACE VIEW v_route_wrong_order AS "
            + "WITH o AS (SELECT feed_id, relation_id, gtfs_stop_id, MIN(pos) AS pos FROM v_osm_route_stop_ids "
            + "GROUP BY feed_id, relation_id, gtfs_stop_id), "
            + "g AS (SELECT rv.relation_id, rv.feed_id, gv.stop_id, MIN(gv.seq) AS seq FROM v_route_variant rv "
            + "JOIN gtfs_variant_stop gv ON " + VARIANT_JOIN + " GROUP BY rv.relation_id, rv.feed_id, gv.stop_id), "
            + "j AS (SELECT o.relation_id, o.gtfs_stop_id, o.pos, g.seq FROM o JOIN g "
            + "ON g.relation_id = o.relation_id AND g.feed_id = o.feed_id AND g.stop_id = o.gtfs_stop_id), "
            + "r AS (SELECT *, row_number() OVER (PARTITION BY relation_id ORDER BY pos) AS osm_rank, "
            + "row_number() OVER (PARTITION BY relation_id ORDER BY seq) AS gtfs_rank FROM j) "
            + "SELECT relation_id, gtfs_stop_id, pos AS osm_pos, seq AS gtfs_seq, osm_rank, gtfs_rank FROM r "
            + "WHERE osm_rank <> gtfs_rank ORDER BY relation_id, osm_pos",
        "CREATE OR REPLACE VIEW v_route_stop_issues AS SELECT * FROM (SELECT rv.relation_id, rv.name, rv.ref, "
            + "rv.feed_id, rv.route_id AS gtfs_route_id, rv.shape_id AS gtfs_shape_id, rv.matched_by, "
            + "(SELECT count(*) FROM v_route_missing_stops x WHERE x.relation_id = rv.relation_id) AS missing, "
            + "(SELECT count(*) FROM v_route_extra_stops x WHERE x.relation_id = rv.relation_id) AS extra, "
            + "(SELECT count(*) FROM v_route_wrong_order x WHERE x.relation_id = rv.relation_id) AS misordered "
            + "FROM v_route_variant rv) ORDER BY missing + extra + misordered DESC",

        // ---- the network, from the routes' stored paths (osm_trip_way)
        // the line of a route: its route_master, else ref, operator and network (as PtNetworkBuilder.lineOf)
        "CREATE OR REPLACE VIEW v_route_line AS "
            + "SELECT rt.osm_id AS relation_id, rm.osm_id AS route_master_id, COALESCE(rm.ref, rt.ref) AS line_ref, "
            + "CASE WHEN rm.osm_id IS NOT NULL THEN 'm' || rm.osm_id ELSE 'r:' || COALESCE(rt.ref, 'null') || '|' "
            + "|| COALESCE(rt.operator, 'null') || '|' || COALESCE(rt.network, 'null') END AS line_key, "
            + "COALESCE(NULLIF(regexp_extract(rm.tags_json, '\"colour\":\"([^\"]*)\"', 1), ''), "
            + "NULLIF(regexp_extract(rt.tags_json, '\"colour\":\"([^\"]*)\"', 1), '')) AS colour "
            + "FROM osm_route rt LEFT JOIN osm_route_master_member mm ON mm.member_type = 'r' "
            + "AND mm.member_id = rt.osm_id LEFT JOIN osm_route_master rm ON rm.osm_id = mm.relation_id "
            + "QUALIFY row_number() OVER (PARTITION BY rt.osm_id ORDER BY rm.osm_id NULLS LAST) = 1",
        // a way as travelled: way, entry and exit node (dkey), and the way before it on the same route
        "CREATE OR REPLACE VIEW v_trip_way_dir AS "
            + "SELECT relation_id, seq, way_id, forward, linked, entry_node IS NOT NULL AS known, "
            + "CAST(way_id AS VARCHAR) || ':' || COALESCE(CAST(entry_node AS VARCHAR), '') || ':' "
            + "|| COALESCE(CAST(exit_node AS VARCHAR), '') AS dkey, "
            + "lag(CAST(way_id AS VARCHAR) || ':' || COALESCE(CAST(entry_node AS VARCHAR), '') || ':' "
            + "|| COALESCE(CAST(exit_node AS VARCHAR), '')) OVER w AS prev_dkey, "
            + "lag(entry_node IS NOT NULL) OVER w AS prev_known "
            + "FROM osm_trip_way WINDOW w AS (PARTITION BY relation_id ORDER BY seq)",
        // every way of every route, numbered by the bundle segment it belongs to along that route. As in
        // PtNetworkBuilder.joined: a segment goes on while the path is joined, both directions are known, the same
        // routes use both ways, and every use of the previous way goes on to this one and every use of this one
        // comes from the previous one
        "CREATE OR REPLACE VIEW v_trip_segment_way AS "
            + "WITH u AS (SELECT dkey, list_sort(list(DISTINCT relation_id)) AS routes, count(*) AS uses "
            + "FROM v_trip_way_dir GROUP BY dkey), "
            + "p AS (SELECT prev_dkey, dkey, count(*) AS n FROM v_trip_way_dir WHERE seq > 0 AND linked AND known "
            + "AND prev_known GROUP BY prev_dkey, dkey), "
            + "s AS (SELECT d.relation_id, d.seq, d.way_id, d.forward, d.dkey, u.routes, "
            + "CASE WHEN d.seq = 0 OR NOT d.linked OR NOT d.known OR NOT d.prev_known OR u.routes <> up.routes "
            + "OR COALESCE(p.n, 0) <> up.uses OR COALESCE(p.n, 0) <> u.uses THEN 1 ELSE 0 END AS starts "
            + "FROM v_trip_way_dir d JOIN u ON u.dkey = d.dkey LEFT JOIN u up ON up.dkey = d.prev_dkey "
            + "LEFT JOIN p ON p.prev_dkey = d.prev_dkey AND p.dkey = d.dkey) "
            + "SELECT relation_id, seq, way_id, forward, dkey, routes, "
            + "sum(starts) OVER (PARTITION BY relation_id ORDER BY seq ROWS UNBOUNDED PRECEDING) AS island FROM s",
        // the bundle segments of everything cached: stretches travelled in one direction by the same routes
        "CREATE OR REPLACE VIEW v_bundle_segment AS "
            + "WITH w AS (SELECT t.*, pw.length_m FROM v_trip_segment_way t "
            + "LEFT JOIN osm_path_way pw ON pw.way_id = t.way_id), "
            + "seg AS (SELECT relation_id, island, string_agg(dkey, ',' ORDER BY seq) AS way_key, count(*) AS ways, "
            + "sum(COALESCE(length_m, 0)) AS length_m, arg_min(way_id, seq) AS first_way_id, "
            + "arg_max(way_id, seq) AS last_way_id, any_value(routes) AS routes FROM w GROUP BY relation_id, island), "
            + "uniq AS (SELECT way_key, any_value(ways) AS ways, any_value(length_m) AS length_m, "
            + "any_value(first_way_id) AS first_way_id, any_value(last_way_id) AS last_way_id, "
            + "any_value(routes) AS routes FROM seg GROUP BY way_key), "
            + "lines AS (SELECT u.way_key, count(DISTINCT l.line_key) AS lines, "
            + "string_agg(DISTINCT l.line_ref, ', ' ORDER BY l.line_ref) AS line_refs "
            + "FROM uniq u, unnest(u.routes) AS r(relation_id) JOIN v_route_line l ON l.relation_id = r.relation_id "
            + "GROUP BY u.way_key) "
            + "SELECT substr(md5(u.way_key), 1, 12) AS segment_id, l.line_refs, l.lines, len(u.routes) AS routes, "
            + "u.ways, round(u.length_m) AS length_m, u.first_way_id, u.last_way_id "
            + "FROM uniq u LEFT JOIN lines l ON l.way_key = u.way_key ORDER BY l.lines DESC, u.length_m DESC",
        // how much street two lines share (either direction), also as a share of each line's own street
        "CREATE OR REPLACE VIEW v_line_shared AS "
            + "WITH wl AS (SELECT DISTINCT t.way_id, l.line_key, l.line_ref FROM osm_trip_way t "
            + "JOIN v_route_line l ON l.relation_id = t.relation_id), "
            + "len AS (SELECT wl.line_key, sum(pw.length_m) AS total_m FROM wl "
            + "JOIN osm_path_way pw ON pw.way_id = wl.way_id GROUP BY wl.line_key) "
            + "SELECT a.line_ref AS line, b.line_ref AS other_line, count(*) AS shared_ways, "
            + "round(sum(pw.length_m)) AS shared_m, round(100 * sum(pw.length_m) / la.total_m) AS pct_of_line, "
            + "round(100 * sum(pw.length_m) / lb.total_m) AS pct_of_other_line, a.line_key, "
            + "b.line_key AS other_line_key "
            + "FROM wl a JOIN wl b ON a.way_id = b.way_id AND a.line_key < b.line_key "
            + "JOIN osm_path_way pw ON pw.way_id = a.way_id "
            + "JOIN len la ON la.line_key = a.line_key JOIN len lb ON lb.line_key = b.line_key "
            + "GROUP BY a.line_ref, b.line_ref, a.line_key, b.line_key, la.total_m, lb.total_m "
            + "ORDER BY shared_m DESC",

        // ---- stop-to-stop hops: OSM (consecutive stops of a stored trip) against GTFS (consecutive pattern stops)
        // the GTFS stop ids of each stop of a stored trip, through its platform or its stop_position
        "CREATE OR REPLACE VIEW v_trip_stop_gtfs AS "
            + "SELECT DISTINCT fr.feed_id, s.relation_id, s.pos, fr.ref_value AS gtfs_stop_id FROM osm_trip_stop s "
            + "JOIN v_feed_stop_ref fr ON fr.osm_type = s.platform_type AND fr.osm_id = s.platform_id "
            + "UNION SELECT fr.feed_id, s.relation_id, s.pos, fr.ref_value FROM osm_trip_stop s "
            + "JOIN v_feed_stop_ref fr ON fr.osm_type = 'n' AND fr.osm_id = s.stop_position_id",
        "CREATE OR REPLACE VIEW v_osm_hop AS "
            + "WITH h AS (SELECT relation_id, pos AS from_pos, lead(pos) OVER (PARTITION BY relation_id ORDER BY pos) "
            + "AS to_pos FROM osm_trip_stop) "
            + "SELECT a.feed_id, h.relation_id, h.from_pos, h.to_pos, a.gtfs_stop_id AS from_stop_id, "
            + "b.gtfs_stop_id AS to_stop_id FROM h "
            + "JOIN v_trip_stop_gtfs a ON a.relation_id = h.relation_id AND a.pos = h.from_pos "
            + "JOIN v_trip_stop_gtfs b ON b.relation_id = h.relation_id AND b.pos = h.to_pos AND b.feed_id = a.feed_id "
            + "WHERE h.to_pos IS NOT NULL",
        "CREATE OR REPLACE VIEW v_gtfs_hop AS "
            + "SELECT * FROM (SELECT feed_id, route_id, shape_id, seq, stop_id AS from_stop_id, "
            + "lead(stop_id) OVER (PARTITION BY feed_id, route_id, shape_id ORDER BY seq) AS to_stop_id "
            + "FROM gtfs_variant_stop) WHERE to_stop_id IS NOT NULL AND to_stop_id <> from_stop_id",
        // hops of a GTFS route that its OSM routes do not run (both stops are in OSM, the line is cached), with the
        // OSM lines that do run them
        "CREATE OR REPLACE VIEW v_gtfs_hop_not_in_osm AS "
            + "WITH mapped AS (SELECT DISTINCT feed_id, route_id, ref FROM v_route_variant), "
            + "own AS (SELECT DISTINCT rv.feed_id, rv.route_id, o.from_stop_id, o.to_stop_id FROM v_osm_hop o "
            + "JOIN v_route_variant rv ON rv.relation_id = o.relation_id AND rv.feed_id = o.feed_id), "
            + "hop AS (SELECT feed_id, route_id, from_stop_id, to_stop_id, count(DISTINCT shape_id) AS variants "
            + "FROM v_gtfs_hop GROUP BY ALL), "
            + "in_osm AS (SELECT DISTINCT feed_id, ref_value AS stop_id FROM v_feed_stop_ref) "
            + "SELECT h.feed_id, h.route_id AS gtfs_route_id, any_value(m.ref) AS ref, h.from_stop_id, "
            + "any_value(gf.stop_name) AS from_name, h.to_stop_id, any_value(gt.stop_name) AS to_name, "
            + "any_value(h.variants) AS variants, "
            + "(SELECT string_agg(DISTINCT l.line_ref, ', ' ORDER BY l.line_ref) FROM v_osm_hop o "
            + "JOIN v_route_line l ON l.relation_id = o.relation_id WHERE o.feed_id = h.feed_id "
            + "AND o.from_stop_id = h.from_stop_id AND o.to_stop_id = h.to_stop_id) AS run_by_osm_lines "
            + "FROM hop h JOIN mapped m ON m.feed_id = h.feed_id AND m.route_id = h.route_id "
            + "JOIN in_osm a ON a.feed_id = h.feed_id AND a.stop_id = h.from_stop_id "
            + "JOIN in_osm b ON b.feed_id = h.feed_id AND b.stop_id = h.to_stop_id "
            + "LEFT JOIN gtfs_stop gf ON gf.feed_id = h.feed_id AND gf.stop_id = h.from_stop_id "
            + "LEFT JOIN gtfs_stop gt ON gt.feed_id = h.feed_id AND gt.stop_id = h.to_stop_id "
            + "WHERE NOT EXISTS (SELECT 1 FROM own WHERE own.feed_id = h.feed_id AND own.route_id = h.route_id "
            + "AND own.from_stop_id = h.from_stop_id AND own.to_stop_id = h.to_stop_id) "
            + "GROUP BY h.feed_id, h.route_id, h.from_stop_id, h.to_stop_id "
            + "ORDER BY h.feed_id, ref, h.route_id, h.from_stop_id",
        // hops of an OSM route that no pattern of its GTFS route has (whatever stop ids its stops carry)
        "CREATE OR REPLACE VIEW v_osm_hop_not_in_gtfs AS "
            + "WITH pair AS (SELECT o.relation_id, o.from_pos, o.to_pos, rv.feed_id, rv.route_id, "
            + "bool_or(EXISTS (SELECT 1 FROM v_gtfs_hop g WHERE g.feed_id = o.feed_id AND g.route_id = rv.route_id "
            + "AND g.from_stop_id = o.from_stop_id AND g.to_stop_id = o.to_stop_id)) AS in_gtfs, "
            + "min(o.from_stop_id) AS from_stop_id, min(o.to_stop_id) AS to_stop_id FROM v_osm_hop o "
            + "JOIN v_route_variant rv ON rv.relation_id = o.relation_id AND rv.feed_id = o.feed_id GROUP BY ALL) "
            + "SELECT p.relation_id, rt.name, rt.ref, p.route_id AS gtfs_route_id, p.from_pos, sf.name AS from_name, "
            + "p.from_stop_id, p.to_pos, st.name AS to_name, p.to_stop_id, round(l.length_m) AS length_m "
            + "FROM pair p JOIN osm_route rt ON rt.osm_id = p.relation_id "
            + "JOIN osm_trip_stop sf ON sf.relation_id = p.relation_id AND sf.pos = p.from_pos "
            + "JOIN osm_trip_stop st ON st.relation_id = p.relation_id AND st.pos = p.to_pos "
            + "LEFT JOIN osm_trip_leg l ON l.relation_id = p.relation_id AND l.from_pos = p.from_pos "
            + "AND l.to_pos = p.to_pos WHERE NOT p.in_gtfs ORDER BY p.relation_id, p.from_pos",
        // one row per route with a stored path: what is wrong with it, worst first
        "CREATE OR REPLACE VIEW v_route_health AS "
            + "WITH s AS (SELECT relation_id, count(*) AS stops, count(*) FILTER (WHERE way_seq < 0) AS unplaced "
            + "FROM osm_trip_stop GROUP BY relation_id), "
            + "w AS (SELECT t.relation_id, count(*) AS ways, count(*) FILTER (WHERE t.seq > 0 AND NOT t.linked) AS gaps, "
            + "count(*) FILTER (WHERE t.against_oneway) AS against_oneway, sum(pw.length_m) AS path_m "
            + "FROM osm_trip_way t LEFT JOIN osm_path_way pw ON pw.way_id = t.way_id GROUP BY t.relation_id), "
            + "l AS (SELECT relation_id, count(*) AS legs, count(*) FILTER (WHERE gap) AS legs_with_gap "
            + "FROM osm_trip_leg GROUP BY relation_id), "
            + "g AS (SELECT rv.relation_id, count(*) AS gtfs_stops FROM v_route_variant rv "
            + "JOIN gtfs_variant_stop gv ON " + VARIANT_JOIN + " GROUP BY rv.relation_id), "
            + "x AS (SELECT relation_id, count(*) AS hops_not_in_gtfs FROM v_osm_hop_not_in_gtfs GROUP BY relation_id) "
            + "SELECT m.relation_id, rt.name, rt.ref, s.stops, s.unplaced, w.ways, w.gaps, w.against_oneway, l.legs, "
            + "l.legs_with_gap, round(w.path_m) AS path_m, g.gtfs_stops, i.missing, i.extra, i.misordered, "
            + "COALESCE(x.hops_not_in_gtfs, 0) AS hops_not_in_gtfs, "
            + "s.unplaced + w.gaps + w.against_oneway + COALESCE(i.missing, 0) + COALESCE(i.extra, 0) "
            + "+ COALESCE(i.misordered, 0) + COALESCE(x.hops_not_in_gtfs, 0) AS problems, rt.fetched_at "
            + "FROM osm_trip_meta m JOIN osm_route rt ON rt.osm_id = m.relation_id "
            + "LEFT JOIN s ON s.relation_id = m.relation_id LEFT JOIN w ON w.relation_id = m.relation_id "
            + "LEFT JOIN l ON l.relation_id = m.relation_id LEFT JOIN g ON g.relation_id = m.relation_id "
            + "LEFT JOIN v_route_stop_issues i ON i.relation_id = m.relation_id "
            + "LEFT JOIN x ON x.relation_id = m.relation_id ORDER BY problems DESC, rt.ref, m.relation_id",

        "CREATE OR REPLACE VIEW v_stop_adjacent AS "
            + "SELECT s.osm_type, s.osm_id, s.kind, s.name, s.ref, "
            + "string_agg(CAST(w.way_id AS VARCHAR), ';' ORDER BY w.rank) FILTER (WHERE w.chosen) AS way_ids, "
            + "min(w.distance_m) FILTER (WHERE w.chosen) AS way_distance_m, "
            + "l.arrive_way_id, l.depart_way_id, l.ways_from, "
            + "l.stop_position_id, l.stop_position_distance_m, l.in_stop_area, l.checked_at "
            + "FROM osm_stop s JOIN osm_stop_link l ON l.stop_type = s.osm_type AND l.stop_id = s.osm_id "
            + "LEFT JOIN osm_stop_way w ON w.stop_type = s.osm_type AND w.stop_id = s.osm_id "
            + "GROUP BY s.osm_type, s.osm_id, s.kind, s.name, s.ref, l.arrive_way_id, l.depart_way_id, l.ways_from, "
            + "l.stop_position_id, "
            + "l.stop_position_distance_m, l.in_stop_area, l.checked_at "
            + "ORDER BY (way_ids IS NULL) DESC, (l.stop_position_id IS NULL) DESC, s.name",

        "CREATE OR REPLACE VIEW v_cache_summary AS "
            + "SELECT 'stops' AS what, count(*) AS n, max(fetched_at) AS newest FROM osm_stop "
            + "UNION ALL SELECT 'route relations', count(*), max(fetched_at) FROM osm_route "
            + "UNION ALL SELECT 'route shapes', count(shape), NULL FROM osm_route "
            + "UNION ALL SELECT 'routes with path and stops', count(*), max(computed_at) FROM osm_trip_meta "
            + "UNION ALL SELECT 'ways of route paths', count(*), NULL FROM osm_path_way "
            + "UNION ALL SELECT 'ways found near stops', count(*), max(fetched_at) FROM osm_stop_way "
            + "UNION ALL SELECT 'stops with their adjacent way', count(DISTINCT (stop_type, stop_id)), NULL "
            + "FROM osm_stop_way WHERE chosen "
            + "UNION ALL SELECT 'stops with a stop_position', count(stop_position_id), max(checked_at) "
            + "FROM osm_stop_link "
            + "UNION ALL SELECT 'route_master relations', count(*), max(fetched_at) FROM osm_route_master "
            + "UNION ALL SELECT 'stop_area relations', count(*), max(fetched_at) FROM osm_stop_area "
            + "UNION ALL SELECT 'GTFS feeds', count(*), max(synced_at) FROM gtfs_feed "
            + "UNION ALL SELECT 'GTFS stops', count(*), NULL FROM gtfs_stop",
    };
}
