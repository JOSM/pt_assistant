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
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopRefRule;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.plugins.pt_assistant.utils.JsonFactories;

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
    private static volatile Path databaseOverride;
    private static boolean schemaReady;
    /** Keys ({@link #key}) of everything in the cache; loaded on first use, guarded by {@link #LOCK}. */
    private static Set<Long> cachedKeys;
    /** What was ingested in this session: key to (version {@code << 1} | fresh). Avoids re-writing unchanged objects. */
    private static final Map<Long, Long> SEEN = new java.util.concurrent.ConcurrentHashMap<>();
    /**
     * What turned out in this session to be deleted or retagged on the server: key to the last version known before
     * that. An older copy, of an open layer or a server that lags, does not bring it back.
     */
    private static final Map<Long, Integer> GONE = new java.util.concurrent.ConcurrentHashMap<>();

    private OsmCacheDb() {
    }

    // ---------------------------------------------------------------- connection

    public static Path databasePath() {
        Path override = databaseOverride;
        if (override != null) {
            return override;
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
            GONE.clear();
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
                    for (String sql : OsmCacheSchema.STATEMENTS) {
                        st.execute(sql);
                    }
                    st.execute("INSERT INTO cache_meta VALUES ('schema_version', '" + SCHEMA_VERSION + "')");
                }
            } else {
                // views, macros and tables added since may be missing; every statement is idempotent
                try (Statement st = conn.createStatement()) {
                    for (String sql : OsmCacheSchema.STATEMENTS) {
                        st.execute(sql);
                    }
                }
            }
            readTripVariantsAgainOnce(conn);
            schemaReady = true;
            return conn;
        } catch (SQLException | RuntimeException | Error e) {
            try {
                conn.close();
            } catch (SQLException suppressed) {
                e.addSuppressed(suppressed);
            }
            throw e;
        }
    }

    @FunctionalInterface
    private interface SqlTransaction<T> {
        T run(Connection conn) throws SQLException;
    }

    @FunctionalInterface
    private interface SqlTransactionVoid {
        void run(Connection conn) throws SQLException;
    }

    private static <T> T callInTransaction(SqlTransaction<T> work) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open()) {
                conn.setAutoCommit(false);
                try {
                    T result = work.run(conn);
                    conn.commit();
                    return result;
                } catch (SQLException | RuntimeException | Error e) {
                    try {
                        conn.rollback();
                    } catch (SQLException suppressed) {
                        e.addSuppressed(suppressed);
                    }
                    throw e;
                }
            }
        }
    }

    private static void withTransaction(SqlTransactionVoid work) throws SQLException {
        callInTransaction(conn -> {
            work.run(conn);
            return null;
        });
    }

    /**
     * How long to wait for another process (e.g. a second JOSM instance) to release the cache file. DuckDB lets only
     * one process open a database file for writing; every cache operation opens and closes the file, so instances
     * take turns.
     */
    static volatile long lockWaitMillis = 30_000;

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

    /**
     * Has the GTFS variants read from the feed again if they were stored when each terminus bay still had opening
     * hours of its own.
     */
    private static void readTripVariantsAgainOnce(Connection conn) throws SQLException {
        try (Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT 1 FROM cache_meta WHERE key = 'trip_variant_bays'")) {
                if (rs.next()) {
                    return;
                }
            }
            st.execute("DELETE FROM gtfs_trip_variant_route");
            st.execute("INSERT INTO cache_meta VALUES ('trip_variant_bays', '1')");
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

    /** Returns the kind of PT object, or null if the cache does not store this primitive. */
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

    /** Returns whether this primitive is a public-transport stop that the cache stores. */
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

    /** Returns whether this primitive is something the cache stores. */
    public static boolean isRelevant(OsmPrimitive p) {
        return kindOf(p) != null;
    }

    /**
     * Returns whether the primitive is as it was downloaded from the server (not new, not edited locally, not a
     * provisioned cache copy). Invisible (server-deleted) primitives count too, so that they can be removed.
     */
    public static boolean isServerCopy(OsmPrimitive p) {
        return p.getUniqueId() > 0 && !p.isNew() && !p.isModified() && !p.isDeleted() && !p.isIncomplete()
            && !isCacheDateMarker(p.get(MARKER_KEY));
    }

    /** Returns whether this primitive is server state the cache should store. */
    public static boolean isServerState(OsmPrimitive p) {
        return isServerCopy(p) && p.isVisible();
    }

    /** Returns whether a {@link #MARKER_KEY} value is a date put there by the cache. */
    public static boolean isCacheDateMarker(String value) {
        return value != null && DATE_MARKER.matcher(value.trim()).matches();
    }

    /**
     * Returns whether the tag key may hold a stop reference. Every such key is stored, so that the keys a feed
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
        if (profile != null) {
            keys.addAll(profile.getOperatorRefKeys());
        }
        if (!keys.contains("gtfs:stop_id")) {
            keys.add("gtfs:stop_id");
        }
        // other operators use ref too, but with a rule it is known to hold the stops of this feed
        if (keys.size() == 1 && profile != null && profile.getStopRefRule() != null
                && profile.getStopRefKeys().contains("ref")) {
            keys.add("ref");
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
        JsonObjectBuilder b = JsonFactories.BUILDER.createObjectBuilder();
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

    /** Returns a snapshot of a relevant primitive, or null if the cache does not store it. Call under a read lock. */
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
     * Returns whether an ingest with this freshness would change anything for the primitive, judging by what was
     * already ingested in this session. Cheap; meant for filtering under the data set's read lock.
     */
    public static boolean needsIngest(OsmPrimitive p, boolean fresh) {
        if (isGone(key(p), p.getVersion())) {
            return false;
        }
        Long seen = SEEN.get(key(typeCode(p), p.getUniqueId()));
        if (seen == null) {
            return true;
        }
        long version = seen >> 1;
        boolean seenFresh = (seen & 1) == 1;
        return version != contentVersion(p) || (fresh && !seenFresh);
    }

    private static boolean isGone(long key, int version) {
        Integer last = GONE.get(key);
        return last != null && version <= last;
    }

    /**
     * Returns a number that changes whenever the cached content changes: the version, and for ways also the
     * versions of their nodes (moving a platform's node does not change the way's version).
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

    /** Returns the key under which the cache knows this primitive, for {@link #cachedKeysCopy}. */
    public static long key(OsmPrimitive p) {
        return key(typeCode(p), p.getUniqueId());
    }

    /**
     * Returns a copy of the keys ({@link #key(OsmPrimitive)}) of everything in the cache. Used to notice cached
     * objects that no longer qualify (retagged or deleted on the server) without touching the database while a
     * data set is locked.
     */
    public static Set<Long> cachedKeysCopy() throws SQLException {
        return cachedKeysCopy(false);
    }

    /**
     * Returns a copy of the keys of the cached objects, optionally read again from the file.
     *
     * @param reload re-read the keys from the file, because another JOSM instance may have changed it
     */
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
     * opening an old file never overwrites newer cached data or makes it look fresh. An object that is gone from the
     * server ({@link #removeGone}) is only stored again in a newer version.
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

    private static IngestResult ingestChunk(List<Snapshot> all, Instant fetchedAt, boolean fresh)
        throws SQLException {
        // stops, routes, route masters, stop areas: in the order of IngestResult
        int[] written = new int[4];
        // what is gone is looked up in the lock too: a download that ends meanwhile may find more of it
        synchronized (LOCK) {
            List<Snapshot> snaps = all.stream().filter(s -> !isGone(s.key(), s.version())).toList();
            if (snaps.isEmpty()) {
                return new IngestResult(0, 0, 0, 0);
            }
            Map<Kind, List<Snapshot>> byKind = new HashMap<>();
            for (Snapshot s : snaps) {
                byKind.computeIfAbsent(s.kind(), k -> new ArrayList<>()).add(s);
            }
            Timestamp ts = Timestamp.from(fetchedAt);
            withTransaction(conn -> {
                written[0] = writeStops(conn, byKind.getOrDefault(Kind.STOP, List.of()), ts);
                written[1] = writeRoutes(conn, byKind.getOrDefault(Kind.ROUTE, List.of()), ts);
                written[2] = writeRelationGroup(conn,
                    byKind.getOrDefault(Kind.ROUTE_MASTER, List.of()), "osm_route_master", ts);
                written[3] = writeRelationGroup(conn,
                    byKind.getOrDefault(Kind.STOP_AREA, List.of()), "osm_stop_area", ts);
                if (cachedKeys == null) {
                    loadCachedKeys(conn);
                }
            });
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

    static org.openstreetmap.josm.data.osm.OsmPrimitiveType primitiveType(String typeCode) {
        return switch (typeCode) {
            case "n" -> org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE;
            case "w" -> org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY;
            default -> org.openstreetmap.josm.data.osm.OsmPrimitiveType.RELATION;
        };
    }

    /**
     * Removes objects from the cache of which these copies are deleted on the server or no longer are PT objects. What
     * the cache has in a newer version than the copy is kept: the copy may be from an old file.
     */
    public static int remove(Collection<? extends OsmPrimitive> primitives) throws SQLException {
        Map<ObjRef, Integer> versions = new HashMap<>();
        for (OsmPrimitive p : primitives) {
            versions.put(new ObjRef(typeCode(p), p.getUniqueId()), p.getVersion());
        }
        return removeRefs(versions, false);
    }

    /** Removes objects from the cache by type and id. */
    public static int removeRefs(Collection<ObjRef> refs) throws SQLException {
        return removeRefs(anyVersion(refs), false);
    }

    /**
     * Removes objects that the server is known to have deleted or retagged. Copies in the version that the cache had
     * are not stored again in this session.
     */
    static int removeGone(Collection<ObjRef> refs) throws SQLException {
        return removeRefs(anyVersion(refs), true);
    }

    private static Map<ObjRef, Integer> anyVersion(Collection<ObjRef> refs) {
        return refs.stream().collect(Collectors.toMap(r -> r, r -> Integer.MAX_VALUE, (a, b) -> a));
    }

    /**
     * Removes objects from the cache.
     *
     * @param refs the objects, each with the newest version of it that may be removed
     * @param gone whether they are gone from the server, so that older copies are not to be stored again
     * @return how many were removed; those that the cache did not have count too
     */
    private static int removeRefs(Map<ObjRef, Integer> refs, boolean gone) throws SQLException {
        if (refs.isEmpty()) {
            return 0;
        }
        Set<ObjRef> removed = new HashSet<>(refs.keySet());
        Map<Long, Integer> versions = new HashMap<>();
        synchronized (LOCK) {
            withTransaction(conn -> {
                try (Statement st = conn.createStatement()) {
                    st.execute("CREATE OR REPLACE TEMP TABLE rm (osm_type VARCHAR, osm_id BIGINT, version INTEGER)");
                    try (PreparedStatement ps = conn.prepareStatement("INSERT INTO rm VALUES (?, ?, ?)")) {
                        for (Map.Entry<ObjRef, Integer> r : refs.entrySet()) {
                            ps.setString(1, r.getKey().type());
                            ps.setLong(2, r.getKey().id());
                            ps.setInt(3, r.getValue());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                    try (ResultSet rs = st.executeQuery("SELECT rm.osm_type, rm.osm_id, o.version, o.version > rm.version "
                            + "FROM rm JOIN (SELECT osm_type, osm_id, version FROM osm_stop "
                            + Stream.of(RELATION_TABLES).map(t -> "UNION ALL SELECT 'r', osm_id, version FROM " + t + " ")
                                .collect(Collectors.joining())
                            + ") o ON o.osm_type = rm.osm_type AND o.osm_id = rm.osm_id")) {
                        while (rs.next()) {
                            ObjRef ref = new ObjRef(rs.getString(1), rs.getLong(2));
                            versions.put(ref.key(), rs.getInt(3));
                            if (rs.getBoolean(4)) {
                                removed.remove(ref);
                            }
                        }
                    }
                    try (PreparedStatement ps = conn.prepareStatement(
                            "DELETE FROM rm WHERE osm_type = ? AND osm_id = ?")) {
                        for (ObjRef r : refs.keySet()) {
                            if (!removed.contains(r)) {
                                ps.setString(1, r.type());
                                ps.setLong(2, r.id());
                                ps.executeUpdate();
                            }
                        }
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
                }
            });
            for (ObjRef r : removed) {
                if (cachedKeys != null) {
                    cachedKeys.remove(r.key());
                }
                SEEN.remove(r.key());
                if (gone && versions.containsKey(r.key())) {
                    GONE.merge(r.key(), versions.get(r.key()), Math::max);
                }
            }
        }
        return removed.size();
    }

    /**
     * Returns the cached objects that belong to the feed's area (its stops, its routes, their route masters and the
     * stop areas of its stops) and were last confirmed before {@code before}; oldest first, at most {@code limit}.
     */
    public static List<ObjRef> staleObjects(String feedId, Instant before, int limit) throws SQLException {
        String inFeed = OsmCacheSchema.IN_FEED.replace("s.lat", "st.lat").replace("s.lon", "st.lon");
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

    /** Separates the values of the members of one relation in a parameter; XML cannot contain it. */
    private static final String MEMBER_SEPARATOR = "\u001f";

    /** All members of a relation at once: a row for each is slow, and the routes of a region have a million. */
    private static final String INSERT_MEMBERS = "INSERT INTO stg_mem SELECT ?, unnest(range(1, ? + 1)), "
        + "unnest(string_split(?, chr(31))), CAST(unnest(string_split(?, chr(31))) AS BIGINT), "
        + "unnest(string_split(?, chr(31)))";

    private static void stageMembers(PreparedStatement mem, Snapshot s) throws SQLException {
        if (s.members().isEmpty()) {
            return;
        }
        mem.setLong(1, s.id());
        mem.setInt(2, s.members().size());
        mem.setString(3, joined(s, CachedMember::type));
        mem.setString(4, joined(s, m -> Long.toString(m.id())));
        mem.setString(5, joined(s, CachedMember::role));
        mem.addBatch();
    }

    private static String joined(Snapshot s, java.util.function.Function<CachedMember, String> value) {
        return s.members().stream().map(value).collect(java.util.stream.Collectors.joining(MEMBER_SEPARATOR));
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
                 PreparedStatement mem = conn.prepareStatement(INSERT_MEMBERS)) {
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

    /** Returns a row for a way near a stop, with the way's simplified geometry. */
    public static StopWayRow stopWayRow(OsmPrimitive stop, Way way, int rank, double distanceMetres, boolean chosen) {
        return stopWayRow(stop, way, rank, distanceMetres, chosen, null, null);
    }

    /** Returns a row for a way near a stop, saying whether vehicles stopping there arrive or depart on it. */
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
        withTransaction(conn -> writeStopWays(conn, stops, rows));
    }

    private static void writeStopWays(Connection conn, Collection<ObjRef> stops, List<StopWayRow> rows)
        throws SQLException {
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
        }
    }

    /**
     * Stores what lies next to the stops as {@link #storeStopAdjacency} does, but only for the stops of which that is
     * known for certain from a data layer, which need not have all roads.
     *
     * @param results what lies next to the stops in the layer
     * @param complete the stops around which everything was downloaded
     * @param loaded the ids of the ways that are in the layer: a stop is also updated if they include all the ways that
     *     the cache has for it
     */
    static void updateStopAdjacency(List<StopAdjacency.Result> results, Set<OsmPrimitive> complete, Set<Long> loaded)
        throws SQLException {
        if (results.isEmpty()) {
            return;
        }
        Map<ObjRef, Boolean> known = new HashMap<>();
        withTransaction(conn -> {
            known.clear();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT way_id FROM osm_stop_way WHERE stop_type = ? AND stop_id = ?")) {
                for (StopAdjacency.Result r : results) {
                    ObjRef ref = new ObjRef(typeCode(r.stop()), r.stop().getUniqueId());
                    ps.setString(1, ref.type());
                    ps.setLong(2, ref.id());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            known.merge(ref, loaded.contains(rs.getLong(1)), Boolean::logicalAnd);
                        }
                    }
                }
            }
        });
        storeStopAdjacency(results.stream().filter(r -> complete.contains(r.stop())
            || known.getOrDefault(new ObjRef(typeCode(r.stop()), r.stop().getUniqueId()), false)).toList());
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
        withTransaction(conn -> {
            writeStopWays(conn, stops, rows);
            try (PreparedStatement del = conn.prepareStatement(
                    "DELETE FROM osm_stop_link WHERE stop_type = ? AND stop_id = ?");
                 PreparedStatement ins = conn.prepareStatement(
                     "INSERT INTO osm_stop_link (stop_type, stop_id, stop_position_id, "
                         + "stop_position_distance_m, in_stop_area, checked_at, arrive_way_id, depart_way_id, ways_from, "
                         + "arrive_forward, depart_forward, both_directions) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)")) {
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
                    setBoolean(ins, 10, r.arriveForward());
                    setBoolean(ins, 11, r.departForward());
                    ins.setBoolean(12, r.bothDirections());
                    ins.addBatch();
                }
                del.executeBatch();
                ins.executeBatch();
            }
        });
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
     * Returns the subset of the feed's stop ids whose cached OSM stops were never looked at for their adjacent ways
     * and stop_position (cached before that was stored).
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
                        String ref = rs.getString(1);
                        if (wanted.contains(ref)) {
                            result.add(ref);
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
                 PreparedStatement mem = conn.prepareStatement(INSERT_MEMBERS)) {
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
        /** Returns this box grown by {@code deg} degrees on every side, clamped to valid coordinates. */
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
            feedStopKeys(profile), profile == null ? null : profile.getStopRefRule());
    }

    /**
     * Copies the stops of a feed to the cache if they are not there yet, or if the profile makes their references
     * by another rule than when they were copied.
     *
     * @param feedId the feed
     * @param feed the feed's data
     * @param profile the operator profile in use
     * @return the feed's bounding box, or null if it has no stops with valid coordinates
     * @throws SQLException if the feed or the cache cannot be read
     */
    public static BBox ensureGtfsStops(String feedId, DuckDbGtfsFeed feed, GtfsOperatorProfile profile)
        throws SQLException {
        BBox box = feedBBox(feedId);
        return box != null && hasStopRefRule(feedId, profile) ? box : syncGtfsStops(feedId, feed, profile);
    }

    private static String ruleText(GtfsStopRefRule rule) {
        return rule == null ? "" : rule.getPattern() + '\n' + rule.getReplacement();
    }

    /** Returns whether the references of the feed's stops in the cache were made by the rule of this profile. */
    static boolean hasStopRefRule(String feedId, GtfsOperatorProfile profile) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open();
                 PreparedStatement ps = conn.prepareStatement("SELECT value FROM cache_meta WHERE key = ?")) {
                ps.setString(1, STOP_REF_RULE_KEY + feedId);
                try (ResultSet rs = ps.executeQuery()) {
                    return ruleText(profile == null ? null : profile.getStopRefRule())
                        .equals(rs.next() ? rs.getString(1) : "");
                }
            }
        }
    }

    private static final String STOP_REF_RULE_KEY = "stop_ref_rule:";

    /** Sets the stop_ref of the feed's stops that the rule applies to, and notes the rule. */
    private static void applyStopRefRule(Connection conn, String feedId, GtfsStopRefRule rule) throws SQLException {
        execute(conn, "DELETE FROM cache_meta WHERE key = ?", STOP_REF_RULE_KEY + feedId);
        if (rule == null) {
            return;
        }
        execute(conn, "INSERT INTO cache_meta VALUES (?, ?)", STOP_REF_RULE_KEY + feedId, ruleText(rule));
        // here and not in SQL: the regular expressions of DuckDB differ from those of Java
        Map<String, String> refs = new HashMap<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT stop_id FROM gtfs_stop WHERE feed_id = ?")) {
            ps.setString(1, feedId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String ref = rule.apply(rs.getString(1));
                    if (!ref.isEmpty()) {
                        refs.put(rs.getString(1), ref);
                    }
                }
            }
        }
        execute(conn, "CREATE OR REPLACE TEMP TABLE rule_ref (stop_id VARCHAR, ref VARCHAR)");
        try (PreparedStatement ins = conn.prepareStatement("INSERT INTO rule_ref VALUES (?, ?)")) {
            for (Map.Entry<String, String> e : refs.entrySet()) {
                ins.setString(1, e.getKey());
                ins.setString(2, e.getValue());
                ins.addBatch();
            }
            if (!refs.isEmpty()) {
                ins.executeBatch();
            }
        }
        execute(conn, "UPDATE gtfs_stop SET stop_ref = r.ref FROM rule_ref r "
            + "WHERE gtfs_stop.feed_id = ? AND gtfs_stop.stop_id = r.stop_id", feedId);
        execute(conn, "DROP TABLE rule_ref");
    }

    /** Does the same without a rule for the stop_ref. */
    static BBox syncGtfsStops(String feedId, String stopsSelect, List<String> stopKeys) throws SQLException {
        return syncGtfsStops(feedId, stopsSelect, stopKeys, null);
    }

    /**
     * Replaces the GTFS stops of a feed in the cache with those that the query returns.
     *
     * @param stopsSelect a query returning (stop_id, stop_name, lat, lon, stop_ref)
     * @param rule how the stop_ref follows from the stop_id instead, or null
     */
    static BBox syncGtfsStops(String feedId, String stopsSelect, List<String> stopKeys, GtfsStopRefRule rule)
        throws SQLException {
        return callInTransaction(conn -> {
            execute(conn, "DELETE FROM gtfs_stop WHERE feed_id = ?", feedId);
            // stopsSelect is built by this plugin from the feed's own file path (DuckDbGtfsFeed)
            execute(conn, "INSERT INTO gtfs_stop SELECT ?, * FROM (" + stopsSelect + ")", feedId); // compliance-ignore: SEC-SQLI internal table expression, path escaped by DuckDbGtfsFeed
            execute(conn, "DELETE FROM gtfs_feed WHERE feed_id = ?", feedId);
            // stops at (0,0) or outside the valid range are data errors and must not blow up the box
            execute(conn, "INSERT INTO gtfs_feed SELECT ?, min(lat), min(lon), max(lat), max(lon), now() "
                + "FROM gtfs_stop WHERE feed_id = ? AND lat BETWEEN -90 AND 90 AND lon BETWEEN -180 AND 180 "
                + "AND NOT (abs(lat) < 1e-6 AND abs(lon) < 1e-6)", feedId, feedId);
            applyStopRefRule(conn, feedId, rule);
            writeFeedKeys(conn, feedId, stopKeys);
            return feedBBox(conn, feedId);
        });
    }

    /** Sets the OSM keys whose values are stop_ids of this feed (they depend on the chosen operator profile). */
    public static void setFeedStopKeys(String feedId, List<String> stopKeys) throws SQLException {
        withTransaction(conn -> writeFeedKeys(conn, feedId, stopKeys));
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

    /**
     * Returns the operators of the cached routes.
     *
     * @return each value of {@code operator}, with the number of routes that have it
     * @throws SQLException if the cache cannot be read
     */
    public static Map<String, Integer> countRouteOperators() throws SQLException {
        Map<String, Integer> out = new HashMap<>();
        for (List<String> row : select("SELECT operator, count(*) FROM osm_route WHERE operator <> '' GROUP BY 1").rows()) {
            for (String operator : row.get(0).split(";")) {
                out.merge(operator.trim(), Integer.parseInt(row.get(1)), Integer::sum);
            }
        }
        return out;
    }

    /** Returns the bounding box of the feed's stops (without margin), or null if unknown. */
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
        withTransaction(conn -> {
            try (PreparedStatement del = conn.prepareStatement("DELETE FROM learned_hop WHERE relation_id = ?");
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
                        setDouble(ins, 9, h.gpxShare());
                        ins.setTimestamp(10, new Timestamp(h.learnedAt()));
                        ins.addBatch();
                    }
                }
                del.executeBatch();
                ins.executeBatch();
            }
        });
    }

    /** Returns everything stored by {@link #storeLearnedHops}, by route. */
    /**
     * Replaces the routes kept for a saved file ({@link SavedRoutes}) with {@code rows}; an empty list forgets them.
     *
     * @param file the absolute path of the file
     * @param savedAt when it was saved
     * @param rows the routes of the file that are new or modified
     */
    public static void storeSavedRoutes(String file, Instant savedAt, List<CachedRouteRow> rows) throws SQLException {
        synchronized (LOCK) {
            withTransaction(conn -> {
                try (PreparedStatement del = conn.prepareStatement("DELETE FROM saved_route WHERE file = ?")) {
                    del.setString(1, file);
                    del.executeUpdate();
                }
                try (PreparedStatement ins = conn.prepareStatement("INSERT INTO saved_route VALUES (?,?,?,?,?,?,?,?)")) {
                    for (CachedRouteRow r : rows) {
                        ins.setString(1, file);
                        ins.setTimestamp(2, Timestamp.from(savedAt));
                        ins.setLong(3, r.osmId());
                        ins.setInt(4, r.version());
                        ins.setString(5, tagsJson(r.tags()));
                        if (r.routeMasterId() == null) {
                            ins.setNull(6, java.sql.Types.BIGINT);
                        } else {
                            ins.setLong(6, r.routeMasterId());
                        }
                        ins.setString(7, tagsJson(r.masterTags()));
                        ins.setString(8, stopsJson(r.stopMembers()));
                        ins.addBatch();
                    }
                    ins.executeBatch();
                }
            });
        }
    }

    /** Returns all routes kept for saved files, oldest save first; see {@link SavedRoutes#overlay}. */
    public static List<SavedRoutes.Saved> loadSavedRoutes() throws SQLException {
        List<SavedRoutes.Saved> out = new ArrayList<>();
        synchronized (LOCK) {
            try (Connection conn = open(); Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT file, saved_at, osm_id, version, tags_json, master_id, "
                     + "master_tags_json, stops_json FROM saved_route ORDER BY saved_at, file, osm_id")) {
                while (rs.next()) {
                    Timestamp ts = rs.getTimestamp(2);
                    Instant at = ts == null ? Instant.EPOCH : ts.toInstant();
                    Map<String, String> t = parseTags(rs.getString(5));
                    long mid = rs.getLong(6);
                    Long masterId = rs.wasNull() ? null : mid;
                    String file = rs.getString(1);
                    out.add(new SavedRoutes.Saved(file, at, new CachedRouteRow(rs.getLong(3), rs.getInt(4),
                        t.get("name"), t.get("ref"), t.get("route"), t.get("from"), t.get("to"), t.get("operator"),
                        t.get("network"), t.get("gtfs:route_id"), t.get("gtfs:shape_id"), t, at, masterId,
                        parseTags(rs.getString(7)), parseStops(rs.getString(8)), file)));
                }
            }
        }
        return out;
    }

    private static String stopsJson(List<CachedRouteStopMember> stops) {
        jakarta.json.JsonArrayBuilder a = JsonFactories.BUILDER.createArrayBuilder();
        for (CachedRouteStopMember m : stops) {
            JsonObjectBuilder b = JsonFactories.BUILDER.createObjectBuilder()
                .add("seq", m.seq()).add("type", m.osmType()).add("id", m.osmId()).add("role", m.role());
            if (m.name() != null) {
                b.add("name", m.name());
            }
            if (!Double.isNaN(m.lat()) && !Double.isNaN(m.lon())) {
                b.add("lat", m.lat()).add("lon", m.lon());
            }
            JsonObjectBuilder tags = JsonFactories.BUILDER.createObjectBuilder();
            m.tags().forEach(tags::add);
            a.add(b.add("tags", tags));
        }
        return a.build().toString();
    }

    private static List<CachedRouteStopMember> parseStops(String json) {
        List<CachedRouteStopMember> out = new ArrayList<>();
        if (json == null) {
            return out;
        }
        try (jakarta.json.JsonReader reader = JsonFactories.READER.createReader(new java.io.StringReader(json))) {
            for (jakarta.json.JsonValue v : reader.readArray()) {
                jakarta.json.JsonObject o = v.asJsonObject();
                Map<String, String> tags = new LinkedHashMap<>();
                jakarta.json.JsonObject t = o.getJsonObject("tags");
                if (t != null) {
                    t.forEach((k, x) -> tags.put(k, t.getString(k)));
                }
                out.add(new CachedRouteStopMember(o.getInt("seq"), o.getString("type"),
                    o.getJsonNumber("id").longValue(), o.getString("role"), o.getString("name", null),
                    o.containsKey("lat") ? o.getJsonNumber("lat").doubleValue() : Double.NaN,
                    o.containsKey("lon") ? o.getJsonNumber("lon").doubleValue() : Double.NaN, tags));
            }
        }
        return out;
    }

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

    /** Returns the stored approximate line of a route relation, or null if it is not known. */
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
     * Returns per stop key of the feed, the values OSM stops would have under it for these GTFS stops:
     * {@code gtfs:stop_id} the stop_id, an operator key the stop_ref.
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

    /** Returns the GTFS stops of the cache within {@code radiusMetres} of the place, nearest first. */
    public static List<GtfsStopNear> gtfsStopsNear(double lat, double lon, double radiusMetres, int limit)
        throws SQLException {
        List<GtfsStopNear> out = new ArrayList<>();
        double dLat = org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.latDeltaDegrees(radiusMetres);
        double dLon = org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils.lonDeltaDegrees(radiusMetres, lat);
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
                if (!out.isEmpty()) {
                    try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT r.osm_type, r.osm_id, s.name, haversine_m(?, ?, s.lat, s.lon) FROM osm_stop_ref r "
                            + "JOIN osm_stop s ON s.osm_type = r.osm_type AND s.osm_id = r.osm_id "
                            + "WHERE r.ref_key = ? AND r.ref_value = ? ORDER BY 4")) {
                        ps.setDouble(1, lat);
                        ps.setDouble(2, lon);
                        for (GtfsStopNear stop : out) {
                            if (stop.refKey() == null || stop.stopRef() == null || stop.stopRef().isBlank()) {
                                continue;
                            }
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
        }
        return out;
    }

    /** Returns {lat, lon} of these GTFS stops of the feed, for those with valid coordinates. */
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
        withTransaction(conn -> {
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
            }
        });
    }

    // ---------------------------------------------------------------- what is missing?

    /** Returns the subset of the feed's stop ids with no matching cached OSM stop and no recent search. */
    public static Set<String> missingStopIds(String feedId, Collection<String> gtfsStopIds) throws SQLException {
        return missing(feedId, gtfsStopIds,
            "SELECT DISTINCT ref_value FROM v_feed_stop_ref WHERE feed_id = ?", "stop");
    }

    /** Returns the subset of the feed's route ids with no cached OSM route relation in its area and no recent search. */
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
        withTransaction(conn -> {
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
            }
        });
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

    /** Returns the column as double, NaN for SQL NULL (getDouble alone would return 0). */
    private static double dbl(ResultSet rs, int col) throws SQLException {
        double v = rs.getDouble(col);
        return rs.wasNull() ? Double.NaN : v;
    }

    private static Map<String, String> parseTags(String json) {
        Map<String, String> tags = new LinkedHashMap<>();
        if (json == null) {
            return tags;
        }
        try (jakarta.json.JsonReader reader = JsonFactories.READER.createReader(new java.io.StringReader(json))) {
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

    /** How far an OSM stop may be from a GTFS stop that no OSM stop refers to. */
    private static final double NEAR_STOP_METRES = 50;
    private static final double NEAR_STOP_LAT_DEG = 0.0005;

    /**
     * Collects the cached objects of a feed, including routes found by line number. For a GTFS stop that no OSM stop
     * refers to, the OSM stops close to it are taken.
     *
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
                // a GTFS stop that no OSM stop refers to: the OSM stops close to it, as the matching does later
                execute(conn, "INSERT INTO sel_stop SELECT DISTINCT s.osm_type, s.osm_id FROM gtfs_stop g "
                    + "JOIN want_stop w ON w.v = g.stop_id JOIN osm_stop s "
                    + "ON s.lat BETWEEN g.lat - " + NEAR_STOP_LAT_DEG + " AND g.lat + " + NEAR_STOP_LAT_DEG
                    + " AND haversine_m(s.lat, s.lon, g.lat, g.lon) <= " + NEAR_STOP_METRES
                    + " WHERE g.feed_id = ? AND s.lifecycle IS NULL AND NOT EXISTS (SELECT 1 FROM v_feed_stop_ref fr "
                    + "WHERE fr.feed_id = g.feed_id AND fr.ref_value = g.stop_id) "
                    + "EXCEPT SELECT osm_type, osm_id FROM sel_stop", feedId);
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

    /**
     * Collects the relations of a table that have the given ids.
     *
     * @param table one of {@link #RELATION_TABLES}
     */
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

    // ---------------------------------------------------------------- stop-bbox snapshots & stop-change queries

    /** Record of a completed Overpass stop download covering a bounding box. */
    public record StopBboxFetch(double minLat, double minLon, double maxLat, double maxLon, Instant fetchedAt,
        int stopCount) {
    }

    /** Cached OSM stop row with parsed tags, for stop-change analysis. */
    public record CachedStopRow(String osmType, long osmId, int version, double lat, double lon, String kind,
        String name, String ref, String lifecycle, Map<String, String> tags, Instant fetchedAt) {
        public ObjRef objRef() {
            return new ObjRef(osmType, osmId);
        }
    }

    /** Profile-dependent GTFS stop metadata stored in {@code gtfs_stop_meta}. */
    public record GtfsStopMetaRow(String stopId, String normalizedName, String routeRef, int tripCount,
        double bearingDeg, String prevRefs, String nextRefs) {
    }

    /**
     * Joined GTFS stop + profile metadata row for stop-change analysis. {@code tripCount} is
     * {@link #TRIPS_UNKNOWN} when the feed has no {@code stop_times} or the stop has no metadata yet, and
     * {@link #TRIPS_NOT_A_STOP} for a station, entrance or other location where no vehicle stops. Without metadata
     * ({@code hasMeta} false) the name is the raw GTFS name, not the profile's normalized one.
     */
    public record GtfsStopRow(String stopId, String stopName, String normalizedName, double lat, double lon,
        String stopRef, String routeRef, int tripCount, double bearingDeg, String prevRefs, String nextRefs,
        boolean hasMeta) {
    }

    /** Trip count of a GTFS stop whose trips are not known. */
    public static final int TRIPS_UNKNOWN = -1;
    /** Trip count of a GTFS location that is not a stop (a station, entrance or node): {@code location_type} > 0. */
    public static final int TRIPS_NOT_A_STOP = -2;

    /** Records a completed Overpass stop download covering {@code bbox}. */
    public static void recordStopBboxFetch(BBox bbox, int stopCount) throws SQLException {
        if (bbox == null) {
            return;
        }
        synchronized (LOCK) {
            withTransaction(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO osm_stop_bbox_fetch VALUES (?, ?, ?, ?, now(), ?)")) {
                    ps.setDouble(1, bbox.minLat());
                    ps.setDouble(2, bbox.minLon());
                    ps.setDouble(3, bbox.maxLat());
                    ps.setDouble(4, bbox.maxLon());
                    ps.setInt(5, stopCount);
                    ps.executeUpdate();
                }
            });
        }
    }

    /**
     * Returns the most recent cached stop-bbox snapshot that completely covers {@code bbox}, or {@code null} if none.
     */
    public static StopBboxFetch latestCoveringStopBboxFetch(BBox bbox) throws SQLException {
        if (bbox == null) {
            return null;
        }
        String sql = "SELECT min_lat, min_lon, max_lat, max_lon, fetched_at, stop_count FROM osm_stop_bbox_fetch "
            + "WHERE min_lat <= ? AND min_lon <= ? AND max_lat >= ? AND max_lon >= ? "
            + "ORDER BY fetched_at DESC LIMIT 1";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setDouble(1, bbox.minLat() + 1e-6);
                ps.setDouble(2, bbox.minLon() + 1e-6);
                ps.setDouble(3, bbox.maxLat() - 1e-6);
                ps.setDouble(4, bbox.maxLon() - 1e-6);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    Timestamp ts = rs.getTimestamp(5);
                    return new StopBboxFetch(rs.getDouble(1), rs.getDouble(2), rs.getDouble(3), rs.getDouble(4),
                        ts == null ? Instant.EPOCH : ts.toInstant(), rs.getInt(6));
                }
            }
        }
    }

    /**
     * How far an Overpass answer may lag behind the OSM API. What the cache stored less than this long before a
     * download started (an upload of the mapper's, for one) may be missing from the answer without being gone.
     */
    public static final java.time.Duration OVERPASS_LAG = java.time.Duration.ofMinutes(15);

    /**
     * Removes cached stops strictly inside {@code bbox} that were not returned by a complete Overpass stop download
     * for that bbox (deleted or untagged on OSM since the previous cache entry). Stops stored at or after
     * {@code storedBefore} are kept: the answer may predate them.
     *
     * @param storedBefore only stops stored before this may be removed; see {@link #OVERPASS_LAG}
     */
    public static int reconcileStopsInBbox(BBox bbox, Collection<ObjRef> presentStops, Instant storedBefore)
        throws SQLException {
        if (bbox == null) {
            return 0;
        }
        List<ObjRef> stale = new ArrayList<>();
        Set<ObjRef> present = new HashSet<>(presentStops);
        String sql = "SELECT osm_type, osm_id FROM osm_stop "
            + "WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ? AND fetched_at < ?";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setDouble(1, bbox.minLat());
                ps.setDouble(2, bbox.maxLat());
                ps.setDouble(3, bbox.minLon());
                ps.setDouble(4, bbox.maxLon());
                ps.setTimestamp(5, Timestamp.from(storedBefore));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ObjRef ref = new ObjRef(rs.getString(1), rs.getLong(2));
                        if (!present.contains(ref)) {
                            stale.add(ref);
                        }
                    }
                }
            }
        }
        return removeGone(stale);
    }

    /** Returns GTFS stop ids inside {@code bbox} that do not yet have metadata for {@code (feedId, profileId)}. */
    public static List<String> gtfsStopIdsNeedingMetaInBbox(String feedId, String profileId, BBox bbox)
        throws SQLException {
        String sql = "SELECT g.stop_id FROM gtfs_stop g "
            + "WHERE g.feed_id = ? AND g.lat BETWEEN ? AND ? AND g.lon BETWEEN ? AND ? "
            + "AND NOT EXISTS (SELECT 1 FROM gtfs_stop_meta m WHERE m.feed_id = g.feed_id "
            + "AND m.profile_id = ? AND m.stop_id = g.stop_id)";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, feedId);
                ps.setDouble(2, bbox.minLat());
                ps.setDouble(3, bbox.maxLat());
                ps.setDouble(4, bbox.minLon());
                ps.setDouble(5, bbox.maxLon());
                ps.setString(6, profileId);
                List<String> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(rs.getString(1));
                    }
                }
                return out;
            }
        }
    }

    // ---------------------------------------------------------------- GTFS trip variants

    /**
     * A stop pattern of a GTFS route with the schedule facts that the trip-change check uses, stored in
     * {@code gtfs_trip_variant}. It does not depend on the operator profile, and the feed id changes with the
     * feed's content, so the row stays valid for as long as the feed id is in use.
     *
     * @param routeId the GTFS route id
     * @param idx the position among the variants of its route
     * @param stopIds the stop ids in the order the trips call at them
     * @param tripCount the number of trips that follow this pattern
     * @param shapeId the representative shape id, "" if none
     * @param headsign the representative headsign, "" if none
     * @param firstTripId the first of the variant's trip ids in sort order, "" if none
     * @param openingHours the opening_hours value of the variant's schedule, "" if unknown
     * @param firstDate the first date the variant runs on, null if unknown
     * @param lastDate the last date the variant runs on, null if unknown
     * @param feedFirstDate the first date the feed covers, null if unknown
     * @param feedLastDate the last date the feed covers, null if unknown
     */
    public record GtfsTripVariantRow(String routeId, int idx, List<String> stopIds, int tripCount, String shapeId,
        String headsign, String firstTripId, String openingHours, LocalDate firstDate, LocalDate lastDate,
        LocalDate feedFirstDate, LocalDate feedLastDate) {
    }

    /** Separates the stop ids in {@code gtfs_trip_variant.stop_ids}, as DuckDbGtfsFeed does in its queries. */
    private static final String STOP_ID_SEPARATOR = "\u001f";

    /** Tells whether the (route, stop) pairs of the feed's trips are stored in {@code gtfs_route_stop}. */
    public static boolean hasGtfsRouteStops(String feedId) throws SQLException {
        synchronized (LOCK) {
            try (Connection conn = open();
                 PreparedStatement ps = conn.prepareStatement(
                     "SELECT 1 FROM gtfs_route_stop_feed WHERE feed_id = ?")) {
                ps.setString(1, feedId);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        }
    }

    /** Stores the distinct (route, stop) pairs of the feed's trips, replacing those stored earlier for it. */
    public static void syncGtfsRouteStops(String feedId, DuckDbGtfsFeed feed) throws SQLException {
        String select = null;
        if (feed.hasTable("trips") && feed.hasTable("stop_times")) {
            select = "SELECT DISTINCT CAST(t.route_id AS VARCHAR), CAST(st.stop_id AS VARCHAR) FROM " // compliance-ignore: SEC-SQLI internal table expression, path escaped by DuckDbGtfsFeed
                + feed.sqlTableExpr("stop_times") + " st JOIN " + feed.sqlTableExpr("trips")
                + " t ON CAST(t.trip_id AS VARCHAR) = CAST(st.trip_id AS VARCHAR)";
        }
        syncGtfsRouteStops(feedId, select);
    }

    /**
     * Replaces the (route, stop) pairs of a feed with those that the query returns.
     *
     * @param routeStopsSelect a query returning (route_id, stop_id), or null for a feed without trips
     */
    static void syncGtfsRouteStops(String feedId, String routeStopsSelect) throws SQLException {
        withTransaction(conn -> {
            execute(conn, "DELETE FROM gtfs_route_stop WHERE feed_id = ?", feedId);
            if (routeStopsSelect != null) {
                // routeStopsSelect is built by this plugin from the feed's own file paths (DuckDbGtfsFeed)
                execute(conn, "INSERT INTO gtfs_route_stop SELECT DISTINCT ?, r, s FROM (" + routeStopsSelect // compliance-ignore: SEC-SQLI internal table expression, path escaped by DuckDbGtfsFeed
                    + ") x(r, s) WHERE r IS NOT NULL AND r <> '' AND s IS NOT NULL", feedId);
            }
            execute(conn, "DELETE FROM gtfs_route_stop_feed WHERE feed_id = ?", feedId);
            execute(conn, "INSERT INTO gtfs_route_stop_feed VALUES (?, now())", feedId);
        });
    }

    /**
     * Returns the ids of the feed's routes that have a trip calling at a stop inside {@code bbox}. Needs the
     * feed's stops ({@link #syncGtfsStops}) and route stops ({@link #syncGtfsRouteStops}) in the cache.
     */
    public static Set<String> gtfsRouteIdsInBbox(String feedId, BBox bbox) throws SQLException {
        String sql = "SELECT DISTINCT rs.route_id FROM gtfs_route_stop rs JOIN gtfs_stop g "
            + "ON g.feed_id = rs.feed_id AND g.stop_id = rs.stop_id "
            + "WHERE rs.feed_id = ? AND g.lat BETWEEN ? AND ? AND g.lon BETWEEN ? AND ? ORDER BY 1";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, feedId);
                ps.setDouble(2, bbox.minLat());
                ps.setDouble(3, bbox.maxLat());
                ps.setDouble(4, bbox.minLon());
                ps.setDouble(5, bbox.maxLon());
                Set<String> out = new LinkedHashSet<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(rs.getString(1));
                    }
                }
                return out;
            }
        }
    }

    /** Returns those of {@code routeIds} whose variants are not stored yet for the feed. */
    public static Set<String> gtfsRoutesWithoutTripVariants(String feedId, Collection<String> routeIds)
        throws SQLException {
        Set<String> out = new LinkedHashSet<>();
        if (routeIds.isEmpty()) {
            return out;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                tempStrings(conn, "want_route", new LinkedHashSet<>(routeIds));
                try (PreparedStatement ps = conn.prepareStatement("SELECT w.v FROM want_route w "
                    + "WHERE NOT EXISTS (SELECT 1 FROM gtfs_trip_variant_route r "
                    + "WHERE r.feed_id = ? AND r.route_id = w.v) ORDER BY 1")) {
                    ps.setString(1, feedId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            out.add(rs.getString(1));
                        }
                    }
                }
                try (Statement st = conn.createStatement()) {
                    st.execute("DROP TABLE want_route");
                }
            }
        }
        return out;
    }

    /**
     * Stores the variants of {@code routeIds}, replacing those stored earlier for these routes. A route of
     * {@code routeIds} without a row counts as stored too: it has no variants.
     */
    public static void replaceGtfsTripVariants(String feedId, Collection<String> routeIds,
        Collection<GtfsTripVariantRow> rows) throws SQLException {
        if (routeIds.isEmpty()) {
            return;
        }
        withTransaction(conn -> {
            tempStrings(conn, "done_route", new LinkedHashSet<>(routeIds));
            execute(conn, "DELETE FROM gtfs_trip_variant WHERE feed_id = ? "
                + "AND route_id IN (SELECT v FROM done_route)", feedId);
            execute(conn, "DELETE FROM gtfs_trip_variant_route WHERE feed_id = ? "
                + "AND route_id IN (SELECT v FROM done_route)", feedId);
            try (PreparedStatement ins = conn.prepareStatement(
                    "INSERT INTO gtfs_trip_variant VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                for (GtfsTripVariantRow r : rows) {
                    ins.setString(1, feedId);
                    ins.setString(2, r.routeId());
                    ins.setInt(3, r.idx());
                    ins.setString(4, String.join(STOP_ID_SEPARATOR, r.stopIds()));
                    ins.setInt(5, r.tripCount());
                    ins.setString(6, r.shapeId());
                    ins.setString(7, r.headsign());
                    ins.setString(8, r.firstTripId());
                    ins.setString(9, r.openingHours());
                    ins.setString(10, isoDate(r.firstDate()));
                    ins.setString(11, isoDate(r.lastDate()));
                    ins.setString(12, isoDate(r.feedFirstDate()));
                    ins.setString(13, isoDate(r.feedLastDate()));
                    ins.addBatch();
                }
                ins.executeBatch();
            }
            execute(conn, "INSERT INTO gtfs_trip_variant_route SELECT ?, v, now() FROM done_route", feedId);
            execute(conn, "DROP TABLE done_route");
        });
    }

    /** Returns the stored variants of {@code routeIds}, by route id and then by their position in the route. */
    public static List<GtfsTripVariantRow> loadGtfsTripVariants(String feedId, Collection<String> routeIds)
        throws SQLException {
        List<GtfsTripVariantRow> out = new ArrayList<>();
        if (routeIds.isEmpty()) {
            return out;
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                tempStrings(conn, "want_route", new LinkedHashSet<>(routeIds));
                try (PreparedStatement ps = conn.prepareStatement("SELECT v.route_id, v.idx, v.stop_ids, "
                    + "v.trip_count, v.shape_id, v.headsign, v.first_trip_id, v.opening_hours, v.first_date, "
                    + "v.last_date, v.feed_first_date, v.feed_last_date FROM gtfs_trip_variant v "
                    + "JOIN want_route w ON w.v = v.route_id WHERE v.feed_id = ? ORDER BY v.route_id, v.idx")) {
                    ps.setString(1, feedId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            String stops = rs.getString(3);
                            out.add(new GtfsTripVariantRow(rs.getString(1), rs.getInt(2),
                                stops == null || stops.isEmpty() ? List.of()
                                    : List.of(stops.split(STOP_ID_SEPARATOR, -1)),
                                rs.getInt(4), nullToEmpty(rs.getString(5)), nullToEmpty(rs.getString(6)),
                                nullToEmpty(rs.getString(7)), nullToEmpty(rs.getString(8)),
                                parseIsoDate(rs.getString(9)), parseIsoDate(rs.getString(10)),
                                parseIsoDate(rs.getString(11)), parseIsoDate(rs.getString(12))));
                        }
                    }
                }
                try (Statement st = conn.createStatement()) {
                    st.execute("DROP TABLE want_route");
                }
            }
        }
        return out;
    }

    private static String isoDate(LocalDate date) {
        return date == null ? null : date.toString();
    }

    private static LocalDate parseIsoDate(String text) {
        return text == null || text.isEmpty() ? null : LocalDate.parse(text);
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** Upserts profile-dependent GTFS stop metadata rows for {@code (feedId, profileId)}. */
    public static void upsertGtfsStopMeta(String feedId, String profileId, Collection<GtfsStopMetaRow> rows)
        throws SQLException {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            withTransaction(conn -> {
                try (PreparedStatement del = conn.prepareStatement(
                        "DELETE FROM gtfs_stop_meta WHERE feed_id = ? AND profile_id = ? AND stop_id = ?")) {
                    for (GtfsStopMetaRow r : rows) {
                        del.setString(1, feedId);
                        del.setString(2, profileId);
                        del.setString(3, r.stopId());
                        del.addBatch();
                    }
                    del.executeBatch();
                }
                try (PreparedStatement ins = conn.prepareStatement(
                        "INSERT INTO gtfs_stop_meta VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                    for (GtfsStopMetaRow r : rows) {
                        ins.setString(1, feedId);
                        ins.setString(2, profileId);
                        ins.setString(3, r.stopId());
                        ins.setString(4, r.normalizedName());
                        ins.setString(5, r.routeRef());
                        ins.setInt(6, r.tripCount());
                        if (Double.isFinite(r.bearingDeg())) {
                            ins.setDouble(7, r.bearingDeg());
                        } else {
                            ins.setNull(7, Types.DOUBLE);
                        }
                        ins.setString(8, r.prevRefs());
                        ins.setString(9, r.nextRefs());
                        ins.addBatch();
                    }
                    ins.executeBatch();
                }
            });
        }
    }

    /** Loads all cached OSM stops inside {@code bbox}. */
    public static List<CachedStopRow> loadCachedStopsInBbox(BBox bbox) throws SQLException {
        String sql = "SELECT osm_type, osm_id, version, lat, lon, kind, name, ref, lifecycle, tags_json, fetched_at "
            + "FROM osm_stop WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setDouble(1, bbox.minLat());
                ps.setDouble(2, bbox.maxLat());
                ps.setDouble(3, bbox.minLon());
                ps.setDouble(4, bbox.maxLon());
                List<CachedStopRow> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Timestamp ts = rs.getTimestamp(11);
                        out.add(new CachedStopRow(
                            rs.getString(1),
                            rs.getLong(2),
                            rs.getInt(3),
                            dbl(rs, 4),
                            dbl(rs, 5),
                            rs.getString(6),
                            rs.getString(7),
                            rs.getString(8),
                            rs.getString(9),
                            parseTags(rs.getString(10)),
                            ts == null ? Instant.EPOCH : ts.toInstant()
                        ));
                    }
                }
                return out;
            }
        }
    }

    /** Loads GTFS stops inside {@code bbox} joined with their profile metadata. */
    public static List<GtfsStopRow> loadGtfsStopsInBbox(String feedId, String profileId, BBox bbox)
        throws SQLException {
        String sql = "SELECT g.stop_id, g.stop_name, COALESCE(m.normalized_name, g.stop_name), g.lat, g.lon, "
            + "g.stop_ref, COALESCE(m.route_ref, ''), COALESCE(m.trip_count, -1), m.bearing_deg, "
            + "COALESCE(m.prev_refs, ''), COALESCE(m.next_refs, ''), m.stop_id IS NOT NULL "
            + "FROM gtfs_stop g LEFT JOIN gtfs_stop_meta m "
            + "ON m.feed_id = g.feed_id AND m.profile_id = ? AND m.stop_id = g.stop_id "
            + "WHERE g.feed_id = ? AND g.lat BETWEEN ? AND ? AND g.lon BETWEEN ? AND ?";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, profileId);
                ps.setString(2, feedId);
                ps.setDouble(3, bbox.minLat());
                ps.setDouble(4, bbox.maxLat());
                ps.setDouble(5, bbox.minLon());
                ps.setDouble(6, bbox.maxLon());
                List<GtfsStopRow> out = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(new GtfsStopRow(
                            rs.getString(1),
                            rs.getString(2),
                            rs.getString(3),
                            dbl(rs, 4),
                            dbl(rs, 5),
                            rs.getString(6),
                            rs.getString(7),
                            rs.getInt(8),
                            dbl(rs, 9),
                            rs.getString(10),
                            rs.getString(11),
                            rs.getBoolean(12)
                        ));
                    }
                }
                return out;
            }
        }
    }

    /**
     * Computes representative travel bearings (degrees 0..360) for cached OSM stops in {@code bbox} using
     * consecutive stops in cached {@code osm_trip_stop} sequences.
     */
    public static Map<ObjRef, Double> loadOsmStopBearingsInBbox(BBox bbox) throws SQLException {
        String sql = "WITH seq AS ("
            + "  SELECT relation_id, pos, COALESCE(platform_type, 'n') AS stype, "
            + "         COALESCE(platform_id, stop_position_id) AS sid "
            + "  FROM osm_trip_stop WHERE COALESCE(platform_id, stop_position_id) IS NOT NULL"
            + "), coords AS ("
            + "  SELECT q.relation_id, q.pos, q.stype, q.sid, s.lat, s.lon "
            + "  FROM seq q JOIN osm_stop s ON s.osm_type = q.stype AND s.osm_id = q.sid"
            + "), pairs AS ("
            + "  SELECT stype, sid, lat, lon, "
            + "         lag(lat) OVER (PARTITION BY relation_id ORDER BY pos) AS plat, "
            + "         lag(lon) OVER (PARTITION BY relation_id ORDER BY pos) AS plon, "
            + "         lead(lat) OVER (PARTITION BY relation_id ORDER BY pos) AS nlat, "
            + "         lead(lon) OVER (PARTITION BY relation_id ORDER BY pos) AS nlon "
            + "  FROM coords"
            + ") SELECT stype, sid, lat, lon, plat, plon, nlat, nlon FROM pairs "
            + "WHERE lat BETWEEN ? AND ? AND lon BETWEEN ? AND ?";
        Map<ObjRef, double[]> sumSinCos = new HashMap<>();
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setDouble(1, bbox.minLat());
                ps.setDouble(2, bbox.maxLat());
                ps.setDouble(3, bbox.minLon());
                ps.setDouble(4, bbox.maxLon());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ObjRef ref = new ObjRef(rs.getString(1), rs.getLong(2));
                        double lat = dbl(rs, 3);
                        double lon = dbl(rs, 4);
                        double plat = dbl(rs, 5);
                        double plon = dbl(rs, 6);
                        double nlat = dbl(rs, 7);
                        double nlon = dbl(rs, 8);
                        double bearing = Double.NaN;
                        if (Double.isFinite(plat) && Double.isFinite(nlat)) {
                            bearing = initialBearingDeg(plat, plon, nlat, nlon);
                        } else if (Double.isFinite(plat)) {
                            bearing = initialBearingDeg(plat, plon, lat, lon);
                        } else if (Double.isFinite(nlat)) {
                            bearing = initialBearingDeg(lat, lon, nlat, nlon);
                        }
                        if (Double.isFinite(bearing)) {
                            double rad = Math.toRadians(bearing);
                            double[] acc = sumSinCos.computeIfAbsent(ref, k -> new double[2]);
                            acc[0] += Math.sin(rad);
                            acc[1] += Math.cos(rad);
                        }
                    }
                }
            }
        }
        Map<ObjRef, Double> out = new HashMap<>(sumSinCos.size());
        for (Map.Entry<ObjRef, double[]> e : sumSinCos.entrySet()) {
            double[] acc = e.getValue();
            if (Math.hypot(acc[0], acc[1]) > 1e-6) {
                double deg = Math.toDegrees(Math.atan2(acc[0], acc[1]));
                out.put(e.getKey(), (deg + 360.0) % 360.0);
            }
        }
        return out;
    }

    /**
     * Returns the set of immediate predecessor/successor GTFS stop refs seen on cached OSM routes for each OSM stop
     * inside {@code bbox}.
     */
    public static Map<ObjRef, Set<String>> loadOsmStopNeighborRefsInBbox(String feedId, BBox bbox) throws SQLException {
        String sql = "WITH seq AS ("
            + "  SELECT relation_id, pos, COALESCE(platform_type, 'n') AS stype, "
            + "         COALESCE(platform_id, stop_position_id) AS sid "
            + "  FROM osm_trip_stop WHERE COALESCE(platform_id, stop_position_id) IS NOT NULL"
            + "), nb AS ("
            + "  SELECT a.stype, a.sid, b.stype AS ntype, b.sid AS nid "
            + "  FROM seq a JOIN seq b ON b.relation_id = a.relation_id AND (b.pos = a.pos - 1 OR b.pos = a.pos + 1)"
            + ") SELECT DISTINCT nb.stype, nb.sid, g.stop_ref "
            + "FROM nb JOIN osm_stop s ON s.osm_type = nb.stype AND s.osm_id = nb.sid "
            + "JOIN v_feed_stop_ref fr ON fr.feed_id = ? AND fr.osm_type = nb.ntype AND fr.osm_id = nb.nid "
            + "JOIN gtfs_stop g ON g.feed_id = fr.feed_id AND g.stop_id = fr.ref_value "
            + "WHERE s.lat BETWEEN ? AND ? AND s.lon BETWEEN ? AND ? AND g.stop_ref IS NOT NULL";
        Map<ObjRef, Set<String>> out = new HashMap<>();
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, feedId);
                ps.setDouble(2, bbox.minLat());
                ps.setDouble(3, bbox.maxLat());
                ps.setDouble(4, bbox.minLon());
                ps.setDouble(5, bbox.maxLon());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.computeIfAbsent(new ObjRef(rs.getString(1), rs.getLong(2)), k -> new HashSet<>())
                            .add(rs.getString(3));
                    }
                }
            }
        }
        return out;
    }

    /**
     * Returns, for each cached OSM stop inside {@code bbox}, the refs (or else the names) of the cached routes that
     * have it as a member.
     *
     * @param bbox the area
     * @param operators only the routes whose {@code operator} tag contains one of these; empty for all routes
     * @return the routes of each stop that is in a route
     * @throws SQLException if the cache cannot be read
     */
    public static Map<ObjRef, Set<String>> loadOsmStopRouteRefsInBbox(BBox bbox, Collection<String> operators)
        throws SQLException {
        String sql = "SELECT DISTINCT s.osm_type, s.osm_id, COALESCE(NULLIF(r.ref, ''), r.name) "
            + "FROM osm_route_member m JOIN osm_stop s ON s.osm_type = m.member_type AND s.osm_id = m.member_id "
            + "JOIN osm_route r ON r.osm_id = m.relation_id "
            + "WHERE s.lat BETWEEN ? AND ? AND s.lon BETWEEN ? AND ? "
            + "AND (? = '' OR EXISTS (SELECT 1 FROM (SELECT unnest(string_split(?, chr(31))) AS op) "
            + "WHERE COALESCE(r.operator, '') LIKE '%' || op || '%'))";
        String op = String.join(STOP_ID_SEPARATOR, operators);
        Map<ObjRef, Set<String>> out = new HashMap<>();
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setDouble(1, bbox.minLat());
                ps.setDouble(2, bbox.maxLat());
                ps.setDouble(3, bbox.minLon());
                ps.setDouble(4, bbox.maxLon());
                ps.setString(5, op);
                ps.setString(6, op);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (rs.getString(3) != null) {
                            out.computeIfAbsent(new ObjRef(rs.getString(1), rs.getLong(2)), k -> new TreeSet<>())
                                .add(rs.getString(3));
                        }
                    }
                }
            }
        }
        return out;
    }

    /**
     * A cached route of another operator that a stop is in.
     *
     * @param label the route's ref, or else its name
     * @param ref the route's ref, or null
     * @param operator the route's operator tag
     */
    public record OtherOperatorRoute(String label, String ref, String operator) {
    }

    /**
     * Returns, for each cached OSM stop inside {@code bbox}, the cached routes of other operators that have it as a
     * member: routes with an {@code operator} tag that does not contain {@code operator}. A route without an operator
     * tag is not counted, as it may be the operator's own.
     *
     * @param bbox the area
     * @param operators the operators of the feed; empty for none, then no route counts as another operator's
     * @return the routes of other operators of each stop that is in one
     * @throws SQLException if the cache cannot be read
     */
    public static Map<ObjRef, Set<OtherOperatorRoute>> loadOsmStopOtherOperatorRoutesInBbox(BBox bbox,
        Collection<String> operators)
        throws SQLException {
        String op = String.join(STOP_ID_SEPARATOR, operators);
        Map<ObjRef, Set<OtherOperatorRoute>> out = new HashMap<>();
        if (op.isEmpty()) {
            return out;
        }
        String sql = "SELECT DISTINCT s.osm_type, s.osm_id, COALESCE(NULLIF(r.ref, ''), r.name), NULLIF(r.ref, ''), "
            + "r.operator FROM osm_route_member m "
            + "JOIN osm_stop s ON s.osm_type = m.member_type AND s.osm_id = m.member_id "
            + "JOIN osm_route r ON r.osm_id = m.relation_id "
            + "WHERE s.lat BETWEEN ? AND ? AND s.lon BETWEEN ? AND ? "
            + "AND COALESCE(r.operator, '') <> '' AND NOT EXISTS (SELECT 1 FROM "
            + "(SELECT unnest(string_split(?, chr(31))) AS op) WHERE r.operator LIKE '%' || op || '%')";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setDouble(1, bbox.minLat());
                ps.setDouble(2, bbox.maxLat());
                ps.setDouble(3, bbox.minLon());
                ps.setDouble(4, bbox.maxLon());
                ps.setString(5, op);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        String label = rs.getString(3);
                        out.computeIfAbsent(new ObjRef(rs.getString(1), rs.getLong(2)), k -> new LinkedHashSet<>())
                            .add(new OtherOperatorRoute(label == null ? "" : label, rs.getString(4), rs.getString(5)));
                    }
                }
            }
        }
        return out;
    }

    /** Collects specific cached stops (including way nodes for platform ways) for provisioning into JOSM. */
    public static List<CachedObject> collectStopsByRef(Collection<ObjRef> refs) throws SQLException {
        if (refs == null || refs.isEmpty()) {
            return List.of();
        }
        synchronized (LOCK) {
            try (Connection conn = open()) {
                try (Statement st = conn.createStatement()) {
                    st.execute("CREATE OR REPLACE TEMP TABLE sel_stop (osm_type VARCHAR, osm_id BIGINT)");
                }
                try (PreparedStatement ps = conn.prepareStatement("INSERT INTO sel_stop VALUES (?, ?)")) {
                    for (ObjRef r : refs) {
                        ps.setString(1, r.type());
                        ps.setLong(2, r.id());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }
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
                List<CachedObject> out = new ArrayList<>();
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
                try (Statement st = conn.createStatement()) {
                    st.execute("DROP TABLE sel_stop");
                }
                return out;
            }
        }
    }

    /** Initial forward bearing in degrees [0, 360) from (lat1, lon1) to (lat2, lon2), or NaN if coincident. */
    public static double initialBearingDeg(double lat1, double lon1, double lat2, double lon2) {
        if (!Double.isFinite(lat1) || !Double.isFinite(lon1) || !Double.isFinite(lat2) || !Double.isFinite(lon2)) {
            return Double.NaN;
        }
        if (Math.abs(lat1 - lat2) < 1e-7 && Math.abs(lon1 - lon2) < 1e-7) {
            return Double.NaN;
        }
        double phi1 = Math.toRadians(lat1);
        double phi2 = Math.toRadians(lat2);
        double dLon = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dLon) * Math.cos(phi2);
        double x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLon);
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0;
    }

    // ---------------------------------------------------------------- route-bbox snapshots & trip-change queries

    /** Record of a completed Overpass route download covering a bounding box. */
    public record RouteBboxFetch(double minLat, double minLon, double maxLat, double maxLon, Instant fetchedAt,
        int routeCount) {
    }

    /** One ordered stop member of a cached OSM route relation, joined with {@code osm_stop} metadata when cached. */
    public record CachedRouteStopMember(int seq, String osmType, long osmId, String role, String name, double lat,
        double lon, Map<String, String> tags) {
    }

    /**
     * Cached OSM PT route relation with its parent {@code route_master} tags and ordered stop members.
     *
     * @param version the server version; for a route saved in a file ({@code savedIn}), the version it was edited
     *        from, 0 if it is new
     * @param fetchedAt when it was fetched, or saved
     * @param savedIn null for a server copy; the file a route that was edited but not uploaded was saved in
     *        ({@link SavedRoutes}). Its {@code osmId} is negative if the route is new: an id of that file only.
     */
    public record CachedRouteRow(long osmId, int version, String name, String ref, String route, String fromTag,
        String toTag, String operator, String network, String gtfsRouteId, String gtfsShapeId,
        Map<String, String> tags, Instant fetchedAt, Long routeMasterId, Map<String, String> masterTags,
        List<CachedRouteStopMember> stopMembers, String savedIn) {

        /** A server copy. */
        public CachedRouteRow(long osmId, int version, String name, String ref, String route, String fromTag,
            String toTag, String operator, String network, String gtfsRouteId, String gtfsShapeId,
            Map<String, String> tags, Instant fetchedAt, Long routeMasterId, Map<String, String> masterTags,
            List<CachedRouteStopMember> stopMembers) {
            this(osmId, version, name, ref, route, fromTag, toTag, operator, network, gtfsRouteId, gtfsShapeId, tags,
                fetchedAt, routeMasterId, masterTags, stopMembers, null);
        }

        public ObjRef objRef() {
            return new ObjRef("r", osmId);
        }

        /** Returns whether this is a route that was edited and saved in a file, but not uploaded. */
        public boolean isSaved() {
            return savedIn != null;
        }

        /** Returns this route under another id. */
        CachedRouteRow withId(long id) {
            return new CachedRouteRow(id, version, name, ref, route, fromTag, toTag, operator, network, gtfsRouteId,
                gtfsShapeId, tags, fetchedAt, routeMasterId, masterTags, stopMembers, savedIn);
        }

        /** Returns this route as saved in {@code file} at {@code savedAt}. */
        CachedRouteRow withSavedIn(String file, Instant savedAt) {
            return new CachedRouteRow(osmId, version, name, ref, route, fromTag, toTag, operator, network, gtfsRouteId,
                gtfsShapeId, tags, savedAt, routeMasterId, masterTags, stopMembers, file);
        }
    }

    /** How much a box may stick out of a downloaded area and still count as covered, in degrees. */
    private static final double AREA_TOLERANCE_DEG = 0.02;

    /** Records that the public transport of these modes in {@code bbox} was downloaded ({@link OsmCacheSeeder}). */
    public static void recordAreaFetch(String feedId, BBox bbox, Collection<String> modes, int routeCount)
        throws SQLException {
        withTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO osm_area_fetch (feed_id, min_lat, min_lon, max_lat, max_lon, modes, fetched_at, "
                        + "route_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setString(1, feedId);
                ps.setDouble(2, bbox.minLat());
                ps.setDouble(3, bbox.minLon());
                ps.setDouble(4, bbox.maxLat());
                ps.setDouble(5, bbox.maxLon());
                ps.setString(6, String.join(";", new java.util.TreeSet<>(modes)));
                ps.setTimestamp(7, Timestamp.from(Instant.now()));
                ps.setInt(8, routeCount);
                ps.executeUpdate();
            }
        });
    }

    /**
     * Returns when all public transport of these modes in {@code bbox} was last downloaded, or null if never. The
     * download may have been for another feed, or an earlier version of the same one with slightly other stops.
     */
    public static Instant latestAreaFetch(BBox bbox, Collection<String> modes) throws SQLException {
        RouteBboxFetch found = latestAreaFetch(bbox, modes, AREA_TOLERANCE_DEG);
        return found == null ? null : found.fetchedAt();
    }

    private static RouteBboxFetch latestAreaFetch(BBox bbox, Collection<String> modes, double toleranceDeg)
        throws SQLException {
        String sql = "SELECT modes, fetched_at, min_lat, min_lon, max_lat, max_lon, COALESCE(route_count, 0) "
            + "FROM osm_area_fetch WHERE min_lat <= ? AND min_lon <= ? "
            + "AND max_lat >= ? AND max_lon >= ? ORDER BY fetched_at DESC";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setDouble(1, bbox.minLat() + toleranceDeg);
                ps.setDouble(2, bbox.minLon() + toleranceDeg);
                ps.setDouble(3, bbox.maxLat() - toleranceDeg);
                ps.setDouble(4, bbox.maxLon() - toleranceDeg);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        if (Set.of(rs.getString(1).split(";")).containsAll(modes)) {
                            return new RouteBboxFetch(rs.getDouble(3), rs.getDouble(4), rs.getDouble(5),
                                rs.getDouble(6), rs.getTimestamp(2).toInstant(), rs.getInt(7));
                        }
                    }
                }
            }
        }
        return null;
    }

    /** Records a completed Overpass route download covering {@code bbox}. */
    public static void recordRouteBboxFetch(BBox bbox, int routeCount) throws SQLException {
        if (bbox == null) {
            return;
        }
        synchronized (LOCK) {
            withTransaction(conn -> {
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO osm_route_bbox_fetch VALUES (?, ?, ?, ?, now(), ?)")) {
                    ps.setDouble(1, bbox.minLat());
                    ps.setDouble(2, bbox.minLon());
                    ps.setDouble(3, bbox.maxLat());
                    ps.setDouble(4, bbox.maxLon());
                    ps.setInt(5, routeCount);
                    ps.executeUpdate();
                }
            });
        }
    }

    /**
     * Returns the most recent download that has all routes of these modes in {@code bbox}, or null if none. It may
     * have been a download of the routes of all modes.
     */
    public static RouteBboxFetch latestCoveringRouteBboxFetch(BBox bbox, Collection<String> modes)
        throws SQLException {
        RouteBboxFetch all = latestCoveringRouteBboxFetch(bbox);
        RouteBboxFetch some = bbox == null || modes.isEmpty() ? null : latestAreaFetch(bbox, modes, 1e-6);
        return all == null || (some != null && some.fetchedAt().isAfter(all.fetchedAt())) ? some : all;
    }

    /**
     * Returns the most recent cached route-bbox snapshot that completely covers {@code bbox}, or {@code null} if none.
     */
    public static RouteBboxFetch latestCoveringRouteBboxFetch(BBox bbox) throws SQLException {
        if (bbox == null) {
            return null;
        }
        String sql = "SELECT min_lat, min_lon, max_lat, max_lon, fetched_at, route_count FROM osm_route_bbox_fetch "
            + "WHERE min_lat <= ? AND min_lon <= ? AND max_lat >= ? AND max_lon >= ? "
            + "ORDER BY fetched_at DESC LIMIT 1";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setDouble(1, bbox.minLat() + 1e-6);
                ps.setDouble(2, bbox.minLon() + 1e-6);
                ps.setDouble(3, bbox.maxLat() - 1e-6);
                ps.setDouble(4, bbox.maxLon() - 1e-6);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return null;
                    }
                    Timestamp ts = rs.getTimestamp(5);
                    return new RouteBboxFetch(rs.getDouble(1), rs.getDouble(2), rs.getDouble(3), rs.getDouble(4),
                        ts == null ? Instant.EPOCH : ts.toInstant(), rs.getInt(6));
                }
            }
        }
    }

    /**
     * Removes cached route relations whose cached stop members all lie inside {@code bbox} and that were not returned
     * by a complete Overpass route download for {@code bbox}. Routes stored at or after {@code storedBefore} are
     * kept: the answer may predate them.
     *
     * @param storedBefore only routes stored before this may be removed; see {@link #OVERPASS_LAG}
     * @param modes the {@code route} values that were downloaded: other routes are kept
     */
    static int reconcileRoutesInBbox(BBox bbox, Collection<ObjRef> presentRoutes, Instant storedBefore,
        Set<String> modes) throws SQLException {
        if (bbox == null) {
            return 0;
        }
        Set<ObjRef> present = new HashSet<>(presentRoutes);
        List<ObjRef> stale = new ArrayList<>();
        String sql = "SELECT DISTINCT rt.osm_id, rt.route FROM osm_route rt "
            + "WHERE rt.fetched_at < ? AND EXISTS (SELECT 1 FROM osm_route_member m JOIN osm_stop s "
            + "  ON s.osm_type = m.member_type AND s.osm_id = m.member_id "
            + "  WHERE m.relation_id = rt.osm_id AND s.lat BETWEEN ? AND ? AND s.lon BETWEEN ? AND ?) "
            + "AND NOT EXISTS (SELECT 1 FROM osm_route_member m JOIN osm_stop s "
            + "  ON s.osm_type = m.member_type AND s.osm_id = m.member_id "
            + "  WHERE m.relation_id = rt.osm_id AND NOT (s.lat BETWEEN ? AND ? AND s.lon BETWEEN ? AND ?))";
        synchronized (LOCK) {
            try (Connection conn = open(); PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setTimestamp(1, Timestamp.from(storedBefore));
                ps.setDouble(2, bbox.minLat());
                ps.setDouble(3, bbox.maxLat());
                ps.setDouble(4, bbox.minLon());
                ps.setDouble(5, bbox.maxLon());
                ps.setDouble(6, bbox.minLat());
                ps.setDouble(7, bbox.maxLat());
                ps.setDouble(8, bbox.minLon());
                ps.setDouble(9, bbox.maxLon());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        ObjRef ref = new ObjRef("r", rs.getLong(1));
                        String mode = rs.getString(2);
                        if (!present.contains(ref) && mode != null && modes.contains(mode)) {
                            stale.add(ref);
                        }
                    }
                }
            }
        }
        return removeGone(stale);
    }

    /**
     * Loads all cached PT route relations that touch {@code bbox} (having at least one cached stop member inside
     * {@code bbox}), together with their parent {@code route_master} tags and ordered stop members.
     */
    public static List<CachedRouteRow> loadCachedRoutesInBbox(BBox bbox) throws SQLException {
        if (bbox == null) {
            return List.of();
        }
        String routeSql = "SELECT rt.osm_id, rt.version, rt.name, rt.ref, rt.route, rt.from_tag, rt.to_tag, "
            + "rt.operator, rt.network, rt.gtfs_route_id, rt.gtfs_shape_id, rt.tags_json, rt.fetched_at, "
            + "rm.osm_id AS master_id, rm.tags_json AS master_tags "
            + "FROM osm_route rt "
            + "LEFT JOIN osm_route_master_member mm ON mm.member_type = 'r' AND mm.member_id = rt.osm_id "
            + "LEFT JOIN osm_route_master rm ON rm.osm_id = mm.relation_id "
            + "WHERE EXISTS (SELECT 1 FROM osm_route_member m JOIN osm_stop s "
            + "  ON s.osm_type = m.member_type AND s.osm_id = m.member_id "
            + "  WHERE m.relation_id = rt.osm_id AND s.lat BETWEEN ? AND ? AND s.lon BETWEEN ? AND ?) "
            + "QUALIFY row_number() OVER (PARTITION BY rt.osm_id ORDER BY rm.osm_id NULLS LAST) = 1";

        String membersSql = "SELECT sm.relation_id, sm.pos, sm.member_type, sm.member_id, sm.role, "
            + "s.name, s.lat, s.lon, s.tags_json "
            + "FROM v_osm_route_stop_members sm "
            + "LEFT JOIN osm_stop s ON s.osm_type = sm.member_type AND s.osm_id = sm.member_id "
            + "WHERE sm.relation_id IN (SELECT DISTINCT m.relation_id FROM osm_route_member m "
            + "  JOIN osm_stop st ON st.osm_type = m.member_type AND st.osm_id = m.member_id "
            + "  WHERE st.lat BETWEEN ? AND ? AND st.lon BETWEEN ? AND ?) "
            + "ORDER BY sm.relation_id, sm.pos";

        synchronized (LOCK) {
            try (Connection conn = open()) {
                Map<Long, List<CachedRouteStopMember>> membersByRoute = new HashMap<>();
                try (PreparedStatement ps = conn.prepareStatement(membersSql)) {
                    ps.setDouble(1, bbox.minLat());
                    ps.setDouble(2, bbox.maxLat());
                    ps.setDouble(3, bbox.minLon());
                    ps.setDouble(4, bbox.maxLon());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            long relId = rs.getLong(1);
                            membersByRoute.computeIfAbsent(relId, k -> new ArrayList<>()).add(
                                new CachedRouteStopMember(
                                    rs.getInt(2),
                                    rs.getString(3),
                                    rs.getLong(4),
                                    rs.getString(5),
                                    rs.getString(6),
                                    dbl(rs, 7),
                                    dbl(rs, 8),
                                    parseTags(rs.getString(9))
                                ));
                        }
                    }
                }
                List<CachedRouteRow> out = new ArrayList<>();
                try (PreparedStatement ps = conn.prepareStatement(routeSql)) {
                    ps.setDouble(1, bbox.minLat());
                    ps.setDouble(2, bbox.maxLat());
                    ps.setDouble(3, bbox.minLon());
                    ps.setDouble(4, bbox.maxLon());
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            long osmId = rs.getLong(1);
                            Timestamp ts = rs.getTimestamp(13);
                            long mid = rs.getLong(14);
                            Long masterId = rs.wasNull() ? null : mid;
                            out.add(new CachedRouteRow(
                                osmId,
                                rs.getInt(2),
                                rs.getString(3),
                                rs.getString(4),
                                rs.getString(5),
                                rs.getString(6),
                                rs.getString(7),
                                rs.getString(8),
                                rs.getString(9),
                                rs.getString(10),
                                rs.getString(11),
                                parseTags(rs.getString(12)),
                                ts == null ? Instant.EPOCH : ts.toInstant(),
                                masterId,
                                parseTags(rs.getString(15)),
                                List.copyOf(membersByRoute.getOrDefault(osmId, List.of()))
                            ));
                        }
                    }
                }
                return out;
            }
        }
    }

    /** Collects specific cached route relations (with their stop members and route_masters) for provisioning. */
    public static List<CachedObject> collectRoutesByIds(Collection<Long> routeIds) throws SQLException {
        if (routeIds == null || routeIds.isEmpty()) {
            return List.of();
        }
        Set<Long> idSet = new LinkedHashSet<>(routeIds);
        synchronized (LOCK) {
            try (Connection conn = open()) {
                List<CachedObject> out = new ArrayList<>();
                collectRelations(conn, out, "osm_route", idSet);
                return out;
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
            + "whether they go in the direction of these ways (forward), and their stop_position; missing ones first");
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

    /** Returns the result set as text; NULL becomes an empty string. */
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
}
