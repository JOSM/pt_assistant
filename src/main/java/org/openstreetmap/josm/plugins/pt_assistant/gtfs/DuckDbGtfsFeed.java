// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb;

/**
 * DuckDB-backed GTFS feed reader supporting both GTFS Parquet ({@code *.parquet})
 * and standard GTFS CSV ({@code *.txt}) directories.
 */
public class DuckDbGtfsFeed {

    private static final String UNIT_SEP = "\u001F";
    /** Stops with the same name this close together belong to the same place. */
    private static final double NAMESAKE_METRES = VariantCalls.SAME_PLACE_METRES;
    private static final Pattern SAFE_TABLE_NAME = Pattern.compile("[A-Za-z0-9_]+");
    private volatile Map<String, GtfsVia.Use> stationUse;
    private final Path directory;
    private final Path normalizedDirectory;
    private final Map<String, Set<String>> columnsCache = new ConcurrentHashMap<>();
    private volatile GtfsShapes.StopIndex stopIndex;

    public DuckDbGtfsFeed(Path directory) {
        this.directory = Objects.requireNonNull(directory, "directory");
        this.normalizedDirectory = this.directory.toAbsolutePath().normalize();
    }

    /**
     * Opens a GTFS Parquet folder, CSV folder, or {@code .zip} archive, automatically converting
     * CSV/{@code .zip} inputs to a cached Parquet directory for fast queries.
     */
    public static DuckDbGtfsFeed open(Path source, Path cacheRoot) throws java.io.IOException, SQLException {
        Path parquetDir = GtfsParquetCache.prepareParquetDirectory(source, cacheRoot);
        return new DuckDbGtfsFeed(parquetDir);
    }

    public static DuckDbGtfsFeed open(Path source) throws java.io.IOException, SQLException {
        return open(source, GtfsParquetCache.defaultCacheRoot());
    }

    public Path getDirectory() {
        return directory;
    }

    public boolean hasTable(String tableName) {
        return resolveTablePath(tableName) != null;
    }

    private Path resolveTablePath(String tableName) {
        if (tableName == null || !SAFE_TABLE_NAME.matcher(tableName).matches()) {
            return null;
        }
        Path parquet = directory.resolve(tableName + ".parquet");
        if (parquet.toAbsolutePath().normalize().startsWith(normalizedDirectory) && Files.isRegularFile(parquet)) {
            return parquet;
        }
        Path txt = directory.resolve(tableName + ".txt");
        if (txt.toAbsolutePath().normalize().startsWith(normalizedDirectory) && Files.isRegularFile(txt)) {
            return txt;
        }
        return null;
    }

    /** Returns a SQL table expression (read_parquet/read_csv_auto) for a GTFS table in this feed. */
    public String sqlTableExpr(String tableName) throws SQLException {
        return tableExpr(tableName);
    }

    private String tableExpr(String tableName) throws SQLException {
        Path path = resolveTablePath(tableName);
        if (path == null) {
            throw new SQLException("Missing GTFS table '" + tableName + "' (.parquet or .txt) in " + directory);
        }
        String escaped = DuckDbBridge.escapeSqlString(path.toAbsolutePath().toString());
        if (path.getFileName().toString().endsWith(".parquet")) {
            return "read_parquet('" + escaped + "')";
        }
        return "read_csv_auto('" + escaped + "', ALL_VARCHAR=true, HEADER=true)";
    }

    /** Returns whether the feed's table (e.g. "stops") has this column. */
    public boolean hasColumn(String tableName, String column) throws SQLException {
        try (Connection conn = DuckDbBridge.openConnection()) {
            return tableColumns(conn, tableName).contains(column.toLowerCase(Locale.ROOT));
        }
    }

    private Set<String> tableColumns(Connection conn, String tableName) throws SQLException {
        Set<String> cached = columnsCache.get(tableName);
        if (cached != null) {
            return cached;
        }
        Set<String> cols = new HashSet<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("DESCRIBE SELECT * FROM " + tableExpr(tableName))) {
            while (rs.next()) {
                cols.add(rs.getString("column_name").toLowerCase(Locale.ROOT));
            }
        }
        Set<String> immutable = Set.copyOf(cols);
        columnsCache.put(tableName, immutable);
        return immutable;
    }

    public List<GtfsRoute> loadRoutes() throws SQLException {
        List<GtfsRoute> routes = new ArrayList<>();
        try (Connection conn = DuckDbBridge.openConnection()) {
            Set<String> cols = tableColumns(conn, "routes");
            String shortCol = cols.contains("route_short_name") ? "CAST(route_short_name AS VARCHAR)" : "''";
            String longCol = cols.contains("route_long_name") ? "CAST(route_long_name AS VARCHAR)" : "''";
            String typeCol = cols.contains("route_type") ? "COALESCE(TRY_CAST(route_type AS INTEGER), 3)" : "3";
            String colorCol = cols.contains("route_color") ? "CAST(route_color AS VARCHAR)" : "''";
            String textColorCol = cols.contains("route_text_color") ? "CAST(route_text_color AS VARCHAR)" : "''";
            String agencyCol = cols.contains("agency_id") ? "CAST(agency_id AS VARCHAR)" : "''";

            String sql = "SELECT CAST(route_id AS VARCHAR) AS rid, " + shortCol + " AS sname, "
                + longCol + " AS lname, " + typeCol + " AS rtype, " + colorCol + " AS rcolor, "
                + textColorCol + " AS rtcolor, " + agencyCol + " AS ragency "
                + "FROM " + tableExpr("routes")
                + " ORDER BY sname, rid";
            try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                while (rs.next()) {
                    routes.add(new GtfsRoute(
                        rs.getString("rid"),
                        rs.getString("sname"),
                        rs.getString("lname"),
                        rs.getInt("rtype"),
                        rs.getString("rcolor"),
                        rs.getString("rtcolor"),
                        rs.getString("ragency")
                    ));
                }
            }
        }
        return routes;
    }

    Map<String, Set<String>> loadRouteIdsForShapes(Collection<String> shapeIds) throws SQLException {
        Map<String, Set<String>> routes = new HashMap<>();
        if (shapeIds.isEmpty()) {
            return routes;
        }
        try (Connection conn = DuckDbBridge.openConnection()) {
            if (!tableColumns(conn, "trips").contains("shape_id")) {
                return routes;
            }
            String sql = "SELECT DISTINCT CAST(shape_id AS VARCHAR), CAST(route_id AS VARCHAR) FROM "
                + tableExpr("trips") + " WHERE CAST(shape_id AS VARCHAR) IN (" + sqlStringInClause(shapeIds) + ")";
            try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                while (rs.next()) {
                    routes.computeIfAbsent(rs.getString(1), ignored -> new HashSet<>()).add(rs.getString(2));
                }
            }
        }
        return routes;
    }

    public List<GtfsVariant> loadStopPatterns(Collection<String> routeIds, boolean dropShorter, int minTrips)
        throws SQLException {
        if (routeIds == null || routeIds.isEmpty()) {
            return List.of();
        }
        String inClause = sqlStringInClause(routeIds);

        Map<VariantKey, VariantAccumulator> accumulators = new LinkedHashMap<>();
        try (Connection conn = DuckDbBridge.openConnection()) {
            Set<String> tripCols = tableColumns(conn, "trips");
            String shapeExpr = tripCols.contains("shape_id") ? "COALESCE(CAST(t.shape_id AS VARCHAR), '')" : "''";
            String headsignExpr = tripCols.contains("trip_headsign")
                ? "COALESCE(CAST(t.trip_headsign AS VARCHAR), '')" : "''";

            String sql = "WITH sel_trips AS ("
                + "  SELECT CAST(trip_id AS VARCHAR) AS trip_id, CAST(route_id AS VARCHAR) AS route_id, "
                + "         " + shapeExpr + " AS shape_id, " + headsignExpr + " AS headsign "
                + "  FROM " + tableExpr("trips") + " t "
                + "  WHERE CAST(t.route_id AS VARCHAR) IN (" + inClause + ")"
                + "), seqs AS ("
                + "  SELECT CAST(st.trip_id AS VARCHAR) AS trip_id, "
                + "         STRING_AGG(CAST(st.stop_id AS VARCHAR), chr(31) "
                + "                    ORDER BY TRY_CAST(st.stop_sequence AS BIGINT)) AS stop_seq "
                + "  FROM " + tableExpr("stop_times") + " st "
                + "  INNER JOIN sel_trips t ON CAST(st.trip_id AS VARCHAR) = t.trip_id "
                + "  GROUP BY CAST(st.trip_id AS VARCHAR)"
                + ") "
                + "SELECT t.route_id, s.stop_seq, t.shape_id, t.headsign, t.trip_id "
                + "FROM sel_trips t INNER JOIN seqs s ON t.trip_id = s.trip_id";

            try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                while (rs.next()) {
                    String routeId = GtfsModels.safe(rs.getString(1));
                    String stopSeqRaw = rs.getString(2);
                    if (stopSeqRaw == null || stopSeqRaw.isEmpty()) {
                        continue;
                    }
                    List<String> stops = Arrays.asList(stopSeqRaw.split(UNIT_SEP, -1));
                    String shapeId = GtfsModels.safe(rs.getString(3));
                    String headsign = GtfsModels.safe(rs.getString(4));

                    VariantKey key = new VariantKey(routeId, stops);
                    VariantAccumulator acc = accumulators.computeIfAbsent(key, k -> new VariantAccumulator());
                    acc.tripIds.add(rs.getString(5));
                    if (!shapeId.isEmpty()) {
                        acc.shapeCounts.merge(shapeId, 1, Integer::sum);
                    }
                    if (!headsign.isEmpty()) {
                        acc.headsignCounts.merge(headsign, 1, Integer::sum);
                    }
                }
            }
        }

        List<GtfsVariant> patterns = new ArrayList<>();
        for (Map.Entry<VariantKey, VariantAccumulator> entry : accumulators.entrySet()) {
            VariantAccumulator acc = entry.getValue();
            if (acc.tripIds.size() < minTrips) {
                continue;
            }
            acc.tripIds.sort(Comparator.naturalOrder());
            patterns.add(new GtfsVariant(
                entry.getKey().routeId,
                entry.getKey().stops,
                acc.tripIds.size(),
                representative(acc.shapeCounts),
                representative(acc.headsignCounts),
                acc.tripIds
            ));
        }

        patterns.sort(Comparator
            .comparing(GtfsVariant::getRouteId)
            .thenComparing(Comparator.comparingInt(GtfsVariant::getTripCount).reversed())
            .thenComparing(GtfsVariant::getShapeId));

        return dropShorter ? dropShorter(patterns) : patterns;
    }

    /**
     * Returns the variants of the routes for making OSM routes of them: those that differ only in the bay of a
     * terminus are one variant ({@link GtfsVariant#getBayVariants()}).
     *
     * @param routeIds the GTFS routes
     * @param dropShorter whether a variant that runs over a part of another one goes with that one
     * @return the variants, per route the one with most trips first
     * @throws SQLException if the feed cannot be read
     */
    public List<GtfsVariant> loadRouteVariants(Collection<String> routeIds, boolean dropShorter) throws SQLException {
        List<GtfsVariant> variants = foldTerminusBays(loadStopPatterns(routeIds, false, 1));
        return dropShorter ? dropShorter(variants) : variants;
    }

    /** Returns the variants, with those that differ only in the bay of a terminus as one. */
    List<GtfsVariant> foldTerminusBays(List<GtfsVariant> variants) throws SQLException {
        List<GtfsVariant> folded = new ArrayList<>(
            GtfsTerminusBays.fold(variants, loadStops(GtfsTerminusBays.terminusIds(variants))));
        // together they may have more trips than one that came before them
        folded.sort(Comparator.comparing(GtfsVariant::getRouteId)
            .thenComparing(Comparator.comparingInt(GtfsVariant::getTripCount).reversed()));
        return folded;
    }

    private static List<GtfsVariant> dropShorter(List<GtfsVariant> patterns) {
        Map<String, List<GtfsVariant>> byRoute = new LinkedHashMap<>();
        for (GtfsVariant row : patterns) {
            byRoute.computeIfAbsent(row.getRouteId(), k -> new ArrayList<>()).add(row);
        }
        List<GtfsVariant> kept = new ArrayList<>();
        // a shorter variant goes with the longest variant it is a part of; of equally long ones the busiest
        IdentityHashMap<GtfsVariant, List<GtfsVariant>> shorter = new IdentityHashMap<>();
        for (GtfsVariant row : patterns) {
            GtfsVariant container = null;
            GtfsVariant part = null;
            for (GtfsVariant other : byRoute.get(row.getRouteId())) {
                if (other == row || container != null
                    && other.getStopIds().size() <= container.getStopIds().size()) {
                    continue;
                }
                GtfsVariant bay = bayThatIsPartOf(row, other);
                if (bay != null) {
                    container = other;
                    part = row.atBay(bay);
                }
            }
            if (container == null) {
                kept.add(row);
            } else {
                shorter.computeIfAbsent(container, k -> new ArrayList<>()).add(part);
            }
        }
        List<GtfsVariant> filtered = new ArrayList<>(kept.size());
        for (GtfsVariant row : kept) {
            List<GtfsVariant> parts = shorter.get(row);
            filtered.add(parts == null ? row : row.withSubVariants(parts));
        }
        return filtered;
    }

    /** Returns which of the variants {@code row} stands for runs over a part of {@code other}, or null. */
    private static GtfsVariant bayThatIsPartOf(GtfsVariant row, GtfsVariant other) {
        for (GtfsVariant bay : row.bayVariantsOrSelf()) {
            for (GtfsVariant longer : other.bayVariantsOrSelf()) {
                if (isContiguousPart(bay.getStopIds(), longer.getStopIds())) {
                    return bay;
                }
            }
        }
        return null;
    }

    public Map<String, GtfsStop> loadStops(Collection<String> stopIds) throws SQLException {
        Map<String, GtfsStop> result = new LinkedHashMap<>();
        if (stopIds == null || stopIds.isEmpty()) {
            return result;
        }
        return loadStopsWhere(" WHERE CAST(stop_id AS VARCHAR) IN (" + sqlStringInClause(stopIds) + ")");
    }

    /**
     * Reads stops, and the other ones with the same name near them: the feed may have one for each side of the street.
     *
     * @param stopIds the stop_ids
     * @return the stops by stop_id
     * @throws SQLException if the feed cannot be read
     */
    public Map<String, GtfsStop> loadStopsAndNamesakes(Collection<String> stopIds) throws SQLException {
        Map<String, GtfsStop> stops = loadStops(stopIds);
        Map<String, List<LatLon>> places = new HashMap<>();
        for (GtfsStop stop : stops.values()) {
            if (stop.hasValidCoords() && !stop.getStopName().isEmpty()) {
                places.computeIfAbsent(stop.getStopName(), k -> new ArrayList<>())
                    .add(new LatLon(stop.getLat(), stop.getLon()));
            }
        }
        if (places.isEmpty()) {
            return stops;
        }
        // a station or an entrance is not a place where a vehicle stops
        String onlyStops = hasColumn("stops", "location_type")
            ? " AND COALESCE(TRY_CAST(location_type AS INTEGER), 0) = 0" : "";
        loadStopsWhere(" WHERE CAST(stop_name AS VARCHAR) IN (" + sqlStringInClause(places.keySet()) + ")" + onlyStops)
            .forEach((id, stop) -> {
                if (stop.hasValidCoords() && places.getOrDefault(stop.getStopName(), List.of()).stream()
                    .anyMatch(at -> at.greatCircleDistance(new LatLon(stop.getLat(), stop.getLon())) <= NAMESAKE_METRES)) {
                    stops.putIfAbsent(id, stop);
                }
            });
        return stops;
    }

    /**
     * Reads all the stops of the feed.
     *
     * @return the stops by stop_id
     * @throws SQLException if the feed cannot be read
     */
    public Map<String, GtfsStop> loadAllStops() throws SQLException {
        return loadStopsWhere("");
    }

    /**
     * Returns the agencies of the feed.
     *
     * @return the names by agency_id, in the order of the names; empty if the agencies have no id
     * @throws SQLException if the feed cannot be read
     */
    public Map<String, String> loadAgencies() throws SQLException {
        Map<String, String> agencies = new LinkedHashMap<>();
        if (!hasTable("agency") || !hasColumn("agency", "agency_name") || !hasColumn("agency", "agency_id")) {
            return agencies;
        }
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement();
            ResultSet rs = stmt.executeQuery("SELECT TRIM(CAST(agency_id AS VARCHAR)), "
                + "TRIM(CAST(agency_name AS VARCHAR)) FROM " + tableExpr("agency")
                + " WHERE agency_id IS NOT NULL ORDER BY 2, 1")) {
            while (rs.next()) {
                agencies.put(rs.getString(1), GtfsModels.safe(rs.getString(2)));
            }
        }
        return agencies;
    }

    /**
     * Returns which agencies call at each stop.
     *
     * @return the agency_ids by stop_id
     * @throws SQLException if the feed cannot be read
     */
    public Map<String, Set<String>> loadStopAgencies() throws SQLException {
        Map<String, Set<String>> agencies = new HashMap<>();
        if (!hasTable("trips") || !hasTable("stop_times") || !hasColumn("routes", "agency_id")) {
            return agencies;
        }
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement();
            ResultSet rs = stmt.executeQuery("SELECT DISTINCT CAST(st.stop_id AS VARCHAR), "
                + "TRIM(CAST(r.agency_id AS VARCHAR)) FROM " + tableExpr("stop_times") + " st JOIN "
                + tableExpr("trips") + " t ON CAST(t.trip_id AS VARCHAR) = CAST(st.trip_id AS VARCHAR) JOIN "
                + tableExpr("routes") + " r ON CAST(r.route_id AS VARCHAR) = CAST(t.route_id AS VARCHAR) "
                + "WHERE st.stop_id IS NOT NULL AND r.agency_id IS NOT NULL")) {
            while (rs.next()) {
                agencies.computeIfAbsent(rs.getString(1), k -> new HashSet<>()).add(rs.getString(2));
            }
        }
        return agencies;
    }

    /**
     * Returns how much each stop of the feed is used, together with the other stops of its station. Read once.
     *
     * @return the use by stop_id; empty if the feed has no trips
     * @throws SQLException if the feed cannot be read
     */
    Map<String, GtfsVia.Use> loadStationUse() throws SQLException {
        Map<String, GtfsVia.Use> use = stationUse;
        if (use == null) {
            Map<String, Map<String, Integer>> trips = new HashMap<>();
            if (hasTable("trips") && hasTable("stop_times")) {
                try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement();
                    ResultSet rs = stmt.executeQuery("SELECT CAST(st.stop_id AS VARCHAR), CAST(t.route_id AS VARCHAR), "
                        + "COUNT(*) FROM " + tableExpr("stop_times") + " st JOIN " + tableExpr("trips")
                        + " t ON CAST(t.trip_id AS VARCHAR) = CAST(st.trip_id AS VARCHAR) "
                        + "WHERE st.stop_id IS NOT NULL AND t.route_id IS NOT NULL GROUP BY 1, 2")) {
                    while (rs.next()) {
                        trips.computeIfAbsent(rs.getString(1), k -> new HashMap<>()).put(rs.getString(2), rs.getInt(3));
                    }
                }
            }
            use = GtfsVia.use(loadAllStops().values(), trips);
            stationUse = use;
        }
        return use;
    }

    /**
     * Reads the names of the agencies in the feed.
     *
     * @return the names, sorted; empty if the feed has none
     * @throws SQLException if the feed cannot be read
     */
    public List<String> loadAgencyNames() throws SQLException {
        List<String> names = new ArrayList<>();
        if (!hasTable("agency") || !hasColumn("agency", "agency_name")) {
            return names;
        }
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement();
            ResultSet rs = stmt.executeQuery("SELECT DISTINCT TRIM(CAST(agency_name AS VARCHAR)) AS aname FROM "
                + tableExpr("agency") + " WHERE agency_name IS NOT NULL ORDER BY 1")) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }

    private Map<String, GtfsStop> loadStopsWhere(String where) throws SQLException {
        Map<String, GtfsStop> result = new LinkedHashMap<>();
        try (Connection conn = DuckDbBridge.openConnection()) {
            Set<String> cols = tableColumns(conn, "stops");
            String codeExpr = cols.contains("stop_code") ? "COALESCE(CAST(stop_code AS VARCHAR), '')" : "''";
            String nameExpr = cols.contains("stop_name") ? "COALESCE(CAST(stop_name AS VARCHAR), '')" : "''";
            String zoneExpr = cols.contains("zone_id") ? "COALESCE(CAST(zone_id AS VARCHAR), '')" : "''";
            String parentExpr = cols.contains("parent_station")
                ? "COALESCE(CAST(parent_station AS VARCHAR), '')" : "''";
            String sql = "SELECT CAST(stop_id AS VARCHAR) AS sid, " + codeExpr + " AS scode, "
                + nameExpr + " AS sname, TRY_CAST(stop_lat AS DOUBLE) AS slat, TRY_CAST(stop_lon AS DOUBLE) AS slon, "
                + zoneExpr + " AS szone, " + parentExpr + " AS sparent "
                + "FROM " + tableExpr("stops") + where;
            try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                while (rs.next()) {
                    String sid = GtfsModels.safe(rs.getString("sid"));
                    double lat = rs.getDouble("slat");
                    boolean latNull = rs.wasNull();
                    double lon = rs.getDouble("slon");
                    boolean lonNull = rs.wasNull();
                    result.put(sid, new GtfsStop(
                        sid,
                        rs.getString("scode"),
                        rs.getString("sname"),
                        latNull ? Double.NaN : lat,
                        lonNull ? Double.NaN : lon,
                        rs.getString("szone"),
                        rs.getString("sparent")
                    ));
                }
            }
        }
        return result;
    }

    /**
     * Returns the shapes that say something about the road: those that only connect the stops with straight lines
     * are left out.
     *
     * @param shapeIds the ids of the shapes
     * @return the points of the shapes by shape id
     * @throws SQLException if the feed cannot be read
     */
    public Map<String, List<GtfsShapePoint>> loadShapes(Collection<String> shapeIds) throws SQLException {
        List<String> nonEmpty = shapeIds == null ? List.of()
            : shapeIds.stream().filter(s -> s != null && !s.isBlank()).distinct().collect(Collectors.toList());
        if (nonEmpty.isEmpty() || !hasTable("shapes")) {
            return new LinkedHashMap<>();
        }
        try (Connection conn = DuckDbBridge.openConnection()) {
            return loadShapes(conn, nonEmpty);
        }
    }

    private Map<String, List<GtfsShapePoint>> loadShapes(Connection conn, Collection<String> shapeIds)
        throws SQLException {
        Map<String, List<GtfsShapePoint>> shapes = loadAllShapes(conn, shapeIds);
        if (!shapes.isEmpty()) {
            GtfsShapes.StopIndex stops = stopIndex(conn);
            shapes.values().removeIf(shape -> GtfsShapes.onlyConnectsStops(shape, stops));
        }
        return shapes;
    }

    /** Returns which of the shapes {@link #loadShapes} leaves out as they only connect the stops. */
    Set<String> shapesThatOnlyConnectStops(Collection<String> shapeIds) throws SQLException {
        if (shapeIds.isEmpty() || !hasTable("shapes")) {
            return Set.of();
        }
        try (Connection conn = DuckDbBridge.openConnection()) {
            GtfsShapes.StopIndex stops = stopIndex(conn);
            Map<String, List<GtfsShapePoint>> shapes = loadAllShapes(conn, shapeIds);
            shapes.values().removeIf(shape -> !GtfsShapes.onlyConnectsStops(shape, stops));
            return shapes.keySet();
        }
    }

    private GtfsShapes.StopIndex stopIndex(Connection conn) throws SQLException {
        GtfsShapes.StopIndex index = stopIndex;
        if (index == null) {
            index = new GtfsShapes.StopIndex();
            if (hasTable("stops")) {
                try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(
                    "SELECT lat, lon FROM (SELECT TRY_CAST(stop_lat AS DOUBLE) AS lat, TRY_CAST(stop_lon AS DOUBLE) AS lon FROM "
                        + tableExpr("stops") + ") WHERE lat IS NOT NULL AND lon IS NOT NULL")) {
                    while (rs.next()) {
                        index.add(rs.getDouble(1), rs.getDouble(2));
                    }
                }
            }
            stopIndex = index;
        }
        return index;
    }

    /** Returns the routes with a trip that has this shape. */
    Set<String> routesOfShape(String shapeId) throws SQLException {
        Set<String> routeIds = new LinkedHashSet<>();
        if (!hasTable("trips") || !hasColumn("trips", "shape_id")) {
            return routeIds;
        }
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT DISTINCT CAST(route_id AS VARCHAR) FROM " + tableExpr("trips")
                 + " WHERE CAST(shape_id AS VARCHAR) = '" + DuckDbBridge.escapeSqlString(shapeId) + "' ORDER BY 1")) {
            while (rs.next()) {
                routeIds.add(rs.getString(1));
            }
        }
        return routeIds;
    }

    /** Returns whether the feed says of any trip which shape it has. */
    boolean linksShapes() throws SQLException {
        if (!hasTable("trips") || !hasColumn("trips", "shape_id")) {
            return false;
        }
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT 1 FROM " + tableExpr("trips")
                 + " WHERE TRIM(COALESCE(CAST(shape_id AS VARCHAR), '')) <> '' LIMIT 1")) {
            return rs.next();
        }
    }

    /**
     * Finds the shapes that follow the road and pass the stops of a variant, for a feed that does not say which
     * shape a trip has.
     *
     * @param variants the variants
     * @param stops their stops by id
     * @return per variant the shapes that fit, the closest first; empty if none does
     * @throws SQLException if the feed cannot be read
     */
    Map<GtfsVariant, List<GtfsShapes.Candidate>> findShapes(Collection<GtfsVariant> variants, Map<String, GtfsStop> stops)
        throws SQLException {
        Map<GtfsVariant, List<GtfsShapes.Candidate>> found = new IdentityHashMap<>();
        if (variants.isEmpty() || !hasTable("shapes")) {
            return found;
        }
        try (Connection conn = DuckDbBridge.openConnection()) {
            Map<String, GtfsShapePoint[]> ends = shapeEnds(conn);
            Map<GtfsVariant, List<String>> near = new IdentityHashMap<>();
            for (GtfsVariant variant : variants) {
                List<GtfsStop> path = variant.getStopIds().stream().map(stops::get).toList();
                // a stop without a position cannot be checked
                if (path.size() >= 2 && path.stream().allMatch(stop -> stop != null && stop.hasValidCoords())) {
                    near.put(variant, ends.entrySet().stream()
                        .filter(e -> GtfsShapes.startsAndEndsAt(path, e.getValue()[0], e.getValue()[1]))
                        .map(Map.Entry::getKey).toList());
                }
            }
            Map<String, List<GtfsShapePoint>> shapes = loadShapes(conn,
                near.values().stream().flatMap(List::stream).distinct().toList());
            for (Map.Entry<GtfsVariant, List<String>> entry : near.entrySet()) {
                Map<String, List<GtfsShapePoint>> own = new LinkedHashMap<>();
                entry.getValue().stream().filter(shapes::containsKey).forEach(id -> own.put(id, shapes.get(id)));
                found.put(entry.getKey(),
                    GtfsShapes.candidates(entry.getKey().getStopIds().stream().map(stops::get).toList(), own));
            }
        }
        return found;
    }

    /** Returns the first and the last point of every shape. */
    private Map<String, GtfsShapePoint[]> shapeEnds(Connection conn) throws SQLException {
        Map<String, GtfsShapePoint[]> ends = new LinkedHashMap<>();
        String sql = "SELECT sid, arg_min(lat, seq), arg_min(lon, seq), arg_max(lat, seq), arg_max(lon, seq) FROM ("
            + "SELECT CAST(shape_id AS VARCHAR) AS sid, TRY_CAST(shape_pt_lat AS DOUBLE) AS lat, "
            + "TRY_CAST(shape_pt_lon AS DOUBLE) AS lon, COALESCE(TRY_CAST(shape_pt_sequence AS INTEGER), 0) AS seq FROM "
            + tableExpr("shapes") + ") WHERE lat IS NOT NULL AND lon IS NOT NULL AND sid IS NOT NULL GROUP BY sid ORDER BY sid";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                ends.put(rs.getString(1), new GtfsShapePoint[] {new GtfsShapePoint(rs.getDouble(2), rs.getDouble(3), 0),
                    new GtfsShapePoint(rs.getDouble(4), rs.getDouble(5), 0)});
            }
        }
        return ends;
    }

    private Map<String, List<GtfsShapePoint>> loadAllShapes(Connection conn, Collection<String> shapeIds)
        throws SQLException {
        Map<String, List<GtfsShapePoint>> result = new LinkedHashMap<>();
        List<String> nonEmpty = shapeIds == null ? List.of()
            : shapeIds.stream().filter(s -> s != null && !s.isBlank()).distinct().collect(Collectors.toList());
        if (nonEmpty.isEmpty() || !hasTable("shapes")) {
            return result;
        }
        String inClause = sqlStringInClause(nonEmpty);
        String sql = "SELECT CAST(shape_id AS VARCHAR) AS sid, "
            + "TRY_CAST(shape_pt_lat AS DOUBLE) AS lat, "
            + "TRY_CAST(shape_pt_lon AS DOUBLE) AS lon, "
            + "COALESCE(TRY_CAST(shape_pt_sequence AS INTEGER), 0) AS seq "
            + "FROM " + tableExpr("shapes")
            + " WHERE CAST(shape_id AS VARCHAR) IN (" + inClause + ") "
            + "ORDER BY sid, seq";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String sid = GtfsModels.safe(rs.getString("sid"));
                double lat = rs.getDouble("lat");
                if (rs.wasNull()) {
                    continue;
                }
                double lon = rs.getDouble("lon");
                if (rs.wasNull()) {
                    continue;
                }
                int seq = rs.getInt("seq");
                result.computeIfAbsent(sid, k -> new ArrayList<>()).add(new GtfsShapePoint(lat, lon, seq));
            }
        }
        return result;
    }

    private record ServiceOffset(String serviceId, int dayOffset) {
    }

    public List<GtfsVariantSchedule> loadSchedules(Collection<String> routeIds, List<GtfsVariant> variants)
        throws SQLException {
        if (routeIds == null || routeIds.isEmpty() || variants == null || variants.isEmpty()) {
            return List.of();
        }
        Map<VariantKey, Integer> patternIndex = new HashMap<>();
        for (int i = 0; i < variants.size(); i++) {
            GtfsVariant v = variants.get(i);
            // the trips of all the bays count
            for (GtfsVariant bay : v.bayVariantsOrSelf()) {
                patternIndex.put(new VariantKey(bay.getRouteId(), bay.getStopIds()), i);
            }
        }

        int n = variants.size();
        int[][][] hourTripTotals = new int[n][7][24];
        @SuppressWarnings("unchecked")
        Set<ServiceOffset>[][][] hourCellServices = new Set[n][7][24];
        List<List<Set<Integer>>> minutesByDay = new ArrayList<>(n);
        // the same by the day of service, going on after 24:00, for opening_hours
        List<List<Set<Integer>>> minutesByServiceDay = new ArrayList<>(n);
        List<Set<Integer>> rawMinutes = new ArrayList<>(n);
        List<Set<LocalDate>> variantDates = new ArrayList<>(n);
        List<List<Integer>> variantDurationsSec = new ArrayList<>(n);
        List<Map<ServiceOffset, List<Integer>>> variantDepsByServiceSec = new ArrayList<>(n);
        int[] variantTrips = new int[n];
        Map<String, List<Integer>> variantIndicesByRoute = new HashMap<>();
        for (int i = 0; i < n; i++) {
            variantIndicesByRoute.computeIfAbsent(variants.get(i).getRouteId(), k -> new ArrayList<>()).add(i);
        }

        for (int i = 0; i < n; i++) {
            List<Set<Integer>> byDay = new ArrayList<>(7);
            List<Set<Integer>> byServiceDay = new ArrayList<>(7);
            for (int d = 0; d < 7; d++) {
                byDay.add(new HashSet<>());
                byServiceDay.add(new HashSet<>());
                for (int h = 0; h < 24; h++) {
                    hourCellServices[i][d][h] = new HashSet<>();
                }
            }
            minutesByDay.add(byDay);
            minutesByServiceDay.add(byServiceDay);
            rawMinutes.add(new HashSet<>());
            variantDates.add(new HashSet<>());
            variantDurationsSec.add(new ArrayList<>());
            variantDepsByServiceSec.add(new HashMap<>());
        }

        String inClause = sqlStringInClause(routeIds);
        int[] feedWeekdayCounts = new int[7];
        Map<String, Set<LocalDate>> datesByService = Map.of();
        Map<String, List<GtfsShapePoint>> shapesById = Map.of();
        LocalDate[] feedRange = {null, null};

        try (Connection conn = DuckDbBridge.openConnection()) {
            feedRange = loadFeedDateRange(conn);
            Set<String> tripCols = tableColumns(conn, "trips");
            Set<String> stCols = tableColumns(conn, "stop_times");
            boolean hasServiceId = tripCols.contains("service_id");
            String depCol = stCols.contains("departure_time") ? "departure_time"
                : (stCols.contains("arrival_time") ? "arrival_time" : null);
            String arrCol = stCols.contains("arrival_time") ? "arrival_time" : depCol;
            if (depCol == null) {
                return List.of();
            }

            String serviceExpr = hasServiceId ? "COALESCE(CAST(t.service_id AS VARCHAR), '')" : "''";
            String sql = "WITH sel_trips AS ("
                + "  SELECT CAST(trip_id AS VARCHAR) AS trip_id, CAST(route_id AS VARCHAR) AS route_id, "
                + "         " + serviceExpr + " AS service_id "
                + "  FROM " + tableExpr("trips") + " t "
                + "  WHERE CAST(t.route_id AS VARCHAR) IN (" + inClause + ")"
                + "), numbered_st AS ("
                + "  SELECT CAST(st.trip_id AS VARCHAR) AS trip_id, "
                + "         CAST(st.stop_id AS VARCHAR) AS stop_id, "
                + "         TRY_CAST(st.stop_sequence AS BIGINT) AS stop_seq_num, "
                + "         CAST(st." + depCol + " AS VARCHAR) AS dep_val, "
                + "         CAST(st." + arrCol + " AS VARCHAR) AS arr_val, "
                + "         ROW_NUMBER() OVER (PARTITION BY CAST(st.trip_id AS VARCHAR) "
                + "                            ORDER BY TRY_CAST(st.stop_sequence AS BIGINT)) AS pos "
                + "  FROM " + tableExpr("stop_times") + " st "
                + "  INNER JOIN sel_trips t ON CAST(st.trip_id AS VARCHAR) = t.trip_id"
                + "), seqs AS ("
                + "  SELECT trip_id, "
                + "         STRING_AGG(stop_id, chr(31) ORDER BY stop_seq_num) AS stop_seq, "
                + "         FIRST(dep_val ORDER BY stop_seq_num) FILTER (WHERE dep_val IS NOT NULL) AS first_dep, "
                + "         LAST(arr_val ORDER BY stop_seq_num) FILTER (WHERE arr_val IS NOT NULL) AS last_arr, "
                + "         MIN(pos) FILTER (WHERE dep_val IS NOT NULL) AS first_timed_pos, "
                + "         MAX(pos) FILTER (WHERE arr_val IS NOT NULL) AS last_timed_pos "
                + "  FROM numbered_st "
                + "  GROUP BY trip_id"
                + ") "
                + "SELECT t.trip_id, t.route_id, t.service_id, s.stop_seq, s.first_dep, s.last_arr, "
                + "       COALESCE(s.first_timed_pos, 0), COALESCE(s.last_timed_pos, 0) "
                + "FROM sel_trips t INNER JOIN seqs s ON t.trip_id = s.trip_id";

            List<TripScheduleRow> rawRows = new ArrayList<>();
            Set<String> tripIds = new HashSet<>();
            Set<String> serviceIds = new HashSet<>();
            try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                while (rs.next()) {
                    String tid = GtfsModels.safe(rs.getString(1));
                    String rid = GtfsModels.safe(rs.getString(2));
                    String sid = GtfsModels.safe(rs.getString(3));
                    String stopSeqRaw = rs.getString(4);
                    String firstDep = rs.getString(5);
                    String lastArr = rs.getString(6);
                    int firstTimedPos = rs.getInt(7);
                    int lastTimedPos = rs.getInt(8);
                    if (stopSeqRaw == null || stopSeqRaw.isEmpty()) {
                        continue;
                    }
                    List<String> tripStops = Arrays.asList(stopSeqRaw.split(UNIT_SEP, -1));
                    int timedSpanStops = (firstTimedPos > 0 && lastTimedPos >= firstTimedPos)
                        ? (lastTimedPos - firstTimedPos + 1) : 0;
                    Integer depSec = GtfsScheduleAnalyzer.parseGtfsSeconds(firstDep);
                    Integer arrSec = GtfsScheduleAnalyzer.parseGtfsSeconds(lastArr);

                    Integer idx = patternIndex.get(new VariantKey(rid, tripStops));
                    if (idx == null) {
                        // Also allow near-full runs (>= 90% of a full variant's stops in order, with >= 90% timed span)
                        // to contribute to that variant's duration calculation, while excluding short turnbacks.
                        if (depSec != null && arrSec != null && arrSec > depSec) {
                            int nearIdx = findNearFullVariantForDuration(
                                rid, tripStops, timedSpanStops, variants, variantIndicesByRoute);
                            if (nearIdx >= 0) {
                                variantDurationsSec.get(nearIdx).add(arrSec - depSec);
                            }
                        }
                        continue;
                    }
                    int minTimedStops = (int) Math.ceil(0.90 * variants.get(idx).getStopIds().size());
                    boolean fullOrNearFullTimed = timedSpanStops >= minTimedStops;
                    rawRows.add(new TripScheduleRow(tid, idx, sid, depSec, arrSec, fullOrNearFullTimed));
                    if (!tid.isEmpty()) {
                        tripIds.add(tid);
                    }
                    if (hasServiceId && !sid.isEmpty()) {
                        serviceIds.add(sid);
                    }
                }
            }

            // Expand GTFS frequencies.txt windows if present.
            Map<String, List<FrequencyWindow>> freqByTrip = loadFrequencies(conn, tripIds);
            List<TripScheduleRow> rows = new ArrayList<>(rawRows.size());
            for (TripScheduleRow r : rawRows) {
                List<FrequencyWindow> windows = freqByTrip.get(r.tripId);
                if (windows == null || windows.isEmpty()) {
                    rows.add(r);
                } else {
                    int durSec = (r.depSec != null && r.arrSec != null && r.arrSec > r.depSec)
                        ? (r.arrSec - r.depSec) : 0;
                    for (FrequencyWindow w : windows) {
                        int emitted = 0;
                        for (int dep = w.startSec; dep < w.endSec && emitted < 20_000; dep += w.headwaySec, emitted++) {
                            rows.add(new TripScheduleRow(
                                r.tripId, r.variantIdx, r.serviceId, dep, durSec > 0 ? dep + durSec : null,
                                r.fullOrNearFullTimed));
                        }
                    }
                }
            }

            datesByService = hasServiceId && !serviceIds.isEmpty()
                ? loadServiceDates(conn, serviceIds) : Map.of();

            // Precompute per-service weekday date counts so we never materialize O(trips * dates) maps.
            Map<String, int[]> serviceWeekdayCounts = new HashMap<>();
            Set<LocalDate> allFeedDates = new HashSet<>();
            for (Map.Entry<String, Set<LocalDate>> entry : datesByService.entrySet()) {
                int[] counts = new int[7];
                for (LocalDate d : entry.getValue()) {
                    counts[d.getDayOfWeek().getValue() - 1]++;
                    allFeedDates.add(d);
                }
                serviceWeekdayCounts.put(entry.getKey(), counts);
            }
            for (LocalDate d : allFeedDates) {
                feedWeekdayCounts[d.getDayOfWeek().getValue() - 1]++;
            }

            // Track which (serviceId, dayOffset) pairs are active per variant so variantDates is computed once per service.
            @SuppressWarnings("unchecked")
            Set<ServiceOffset>[] seenServiceOffsets = new Set[n];
            for (int i = 0; i < n; i++) {
                seenServiceOffsets[i] = new HashSet<>();
            }

            for (TripScheduleRow r : rows) {
                int idx = r.variantIdx;
                variantTrips[idx]++;
                if (r.fullOrNearFullTimed && r.depSec != null && r.arrSec != null && r.arrSec > r.depSec) {
                    variantDurationsSec.get(idx).add(r.arrSec - r.depSec);
                }
                if (r.depSec == null) {
                    continue;
                }
                int depMin = r.depSec / 60;
                int dayOffset = Math.floorDiv(depMin, 1440);
                int modMin = Math.floorMod(depMin, 1440);
                rawMinutes.get(idx).add(modMin);

                Set<LocalDate> dates = datesByService.get(r.serviceId);
                if (dates == null || dates.isEmpty()) {
                    continue;
                }
                ServiceOffset offsetKey = new ServiceOffset(r.serviceId, dayOffset);
                int modSec = Math.floorMod(r.depSec, 86_400);
                variantDepsByServiceSec.get(idx).computeIfAbsent(offsetKey, k -> new ArrayList<>()).add(modSec);

                if (seenServiceOffsets[idx].add(offsetKey)) {
                    for (LocalDate d : dates) {
                        variantDates.get(idx).add(d.plusDays(dayOffset));
                    }
                }

                int hour = modMin / 60;
                Integer arrMin = (r.arrSec != null && r.arrSec >= r.depSec) ? (r.arrSec / 60) : null;
                int arrDayOffset = arrMin != null ? Math.floorDiv(arrMin, 1440) : dayOffset;
                int arrModMin = arrMin != null ? Math.floorMod(arrMin, 1440) : modMin;
                int[] svcWd = serviceWeekdayCounts.get(r.serviceId);
                for (int baseWd = 0; baseWd < 7; baseWd++) {
                    if (svcWd[baseWd] <= 0) {
                        continue;
                    }
                    int actualWd = Math.floorMod(baseWd + dayOffset, 7);
                    minutesByDay.get(idx).get(actualWd).add(modMin);
                    minutesByServiceDay.get(idx).get(baseWd).add(depMin);
                    if (arrMin != null) {
                        minutesByServiceDay.get(idx).get(baseWd).add(arrMin);
                        int arrActualWd = Math.floorMod(baseWd + arrDayOffset, 7);
                        minutesByDay.get(idx).get(arrActualWd).add(arrModMin);
                    }
                    hourTripTotals[idx][actualWd][hour] += svcWd[baseWd];
                    hourCellServices[idx][actualWd][hour].add(offsetKey);
                }
            }

            // Compute shape distances (km) for variants that have shapes on the same connection.
            Set<String> shapeIds = variants.stream()
                .map(GtfsVariant::getShapeId)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toSet());
            if (!shapeIds.isEmpty()) {
                shapesById = loadShapes(conn, shapeIds);
            }
        }

        List<GtfsVariantSchedule> schedules = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int[] variantWeekdayTotals = new int[7];
            for (LocalDate d : variantDates.get(i)) {
                variantWeekdayTotals[d.getDayOfWeek().getValue() - 1]++;
            }

            double[][] gridAvg = new double[7][24];
            int[][] gridDays = new int[7][24];
            Set<Integer> activeWeekdays = new HashSet<>();
            for (int wd = 0; wd < 7; wd++) {
                for (int h = 0; h < 24; h++) {
                    int totalTrips = hourTripTotals[i][wd][h];
                    if (totalTrips > 0) {
                        activeWeekdays.add(wd + 1);
                        Set<LocalDate> cellDates = new HashSet<>();
                        for (ServiceOffset offsetKey : hourCellServices[i][wd][h]) {
                            for (LocalDate d : datesByService.getOrDefault(offsetKey.serviceId(), Set.of())) {
                                LocalDate actual = d.plusDays(offsetKey.dayOffset());
                                if (actual.getDayOfWeek().getValue() - 1 == wd) {
                                    cellDates.add(actual);
                                }
                            }
                        }
                        gridDays[wd][h] = cellDates.size();
                        int denom = Math.max(1, variantWeekdayTotals[wd]);
                        gridAvg[wd][h] = (double) totalTrips / denom;
                    }
                }
            }

            // Compute average interval across up to 14 representative active dates (bounded memory, overnight-aware).
            Map<LocalDate, List<Integer>> sampleDepsByDate = new LinkedHashMap<>();
            List<LocalDate> sortedDates = variantDates.get(i).stream().sorted().limit(14).collect(Collectors.toList());
            Map<ServiceOffset, List<Integer>> bySvcOffset = variantDepsByServiceSec.get(i);
            for (LocalDate d : sortedDates) {
                List<Integer> dayDeps = new ArrayList<>();
                for (Map.Entry<ServiceOffset, List<Integer>> e : bySvcOffset.entrySet()) {
                    ServiceOffset offsetKey = e.getKey();
                    Set<LocalDate> svcDates = datesByService.get(offsetKey.serviceId());
                    if (svcDates != null && svcDates.contains(d.minusDays(offsetKey.dayOffset()))) {
                        dayDeps.addAll(e.getValue());
                    }
                }
                if (!dayDeps.isEmpty()) {
                    sampleDepsByDate.put(d, dayDeps);
                }
            }

            String oh = GtfsScheduleAnalyzer.formatOpeningHours(minutesByServiceDay.get(i));
            String interval = GtfsScheduleAnalyzer.computeAverageInterval(sampleDepsByDate);
            String duration = GtfsScheduleAnalyzer.computeMedianDuration(variantDurationsSec.get(i));
            double distanceKm = GtfsScheduleAnalyzer.shapeDistanceKm(shapesById.get(variants.get(i).getShapeId()));
            GtfsScheduleAnalyzer.Classification cls =
                GtfsScheduleAnalyzer.classify(activeWeekdays, variantDates.get(i), feedWeekdayCounts);
            List<String> notes = GtfsScheduleAnalyzer.buildNotes(
                activeWeekdays, minutesByDay.get(i), rawMinutes.get(i), cls);
            List<Integer> sortedDepMins = rawMinutes.get(i).stream().sorted().collect(Collectors.toList());
            LocalDate firstDate = variantDates.get(i).stream().min(Comparator.naturalOrder()).orElse(null);
            LocalDate lastDate = variantDates.get(i).stream().max(Comparator.naturalOrder()).orElse(null);
            schedules.add(new GtfsVariantSchedule(
                i, variantTrips[i], variantDates.get(i).size(), cls.getCategory(),
                cls.getExactDates(), oh, interval, duration, distanceKm, notes, gridAvg, gridDays, sortedDepMins,
                firstDate, lastDate, feedRange[0], feedRange[1]
            ));
        }
        return schedules;
    }

    /**
     * Returns the first and the last date that the feed's calendar and calendar_dates cover, whatever routes are.
     *         asked for; null for either if the feed gives no dates
     */
    private LocalDate[] loadFeedDateRange(Connection conn) throws SQLException {
        LocalDate first = null;
        LocalDate last = null;
        List<String[]> sources = new ArrayList<>();
        if (hasTable("calendar") && tableColumns(conn, "calendar").containsAll(List.of("start_date", "end_date"))) {
            sources.add(new String[] {"calendar", "start_date", "end_date"});
        }
        if (hasTable("calendar_dates") && tableColumns(conn, "calendar_dates").contains("date")) {
            sources.add(new String[] {"calendar_dates", "date", "date"});
        }
        for (String[] s : sources) {
            // dates are written 20261207 or 2026-12-07: either sorts by date as text
            String sql = "SELECT MIN(CAST(" + s[1] + " AS VARCHAR)), MAX(CAST(" + s[2] + " AS VARCHAR)) FROM "
                + tableExpr(s[0]);
            try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                if (rs.next()) {
                    LocalDate a = GtfsScheduleAnalyzer.parseGtfsDate(rs.getString(1));
                    LocalDate b = GtfsScheduleAnalyzer.parseGtfsDate(rs.getString(2));
                    if (a != null && (first == null || a.isBefore(first))) {
                        first = a;
                    }
                    if (b != null && (last == null || b.isAfter(last))) {
                        last = b;
                    }
                }
            }
        }
        return new LocalDate[] {first, last};
    }

    private Map<String, Set<LocalDate>> loadServiceDates(Connection conn, Set<String> wantedServices)
        throws SQLException {
        Map<String, Set<LocalDate>> map = new HashMap<>();
        String inClause = sqlStringInClause(wantedServices);

        if (hasTable("calendar")) {
            Set<String> cols = tableColumns(conn, "calendar");
            if (cols.containsAll(List.of("service_id", "monday", "tuesday", "wednesday",
                "thursday", "friday", "saturday", "sunday", "start_date", "end_date"))) {
                String sql = "SELECT CAST(service_id AS VARCHAR), "
                    + "CAST(monday AS VARCHAR), CAST(tuesday AS VARCHAR), CAST(wednesday AS VARCHAR), "
                    + "CAST(thursday AS VARCHAR), CAST(friday AS VARCHAR), CAST(saturday AS VARCHAR), "
                    + "CAST(sunday AS VARCHAR), CAST(start_date AS VARCHAR), CAST(end_date AS VARCHAR) "
                    + "FROM " + tableExpr("calendar")
                    + " WHERE CAST(service_id AS VARCHAR) IN (" + inClause + ")";
                try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                    while (rs.next()) {
                        String sid = GtfsModels.safe(rs.getString(1));
                        LocalDate start = GtfsScheduleAnalyzer.parseGtfsDate(rs.getString(9));
                        LocalDate end = GtfsScheduleAnalyzer.parseGtfsDate(rs.getString(10));
                        if (start == null || end == null || end.isBefore(start)) {
                            continue;
                        }
                        boolean[] flags = new boolean[7];
                        boolean any = false;
                        for (int d = 0; d < 7; d++) {
                            flags[d] = isTruthy(rs.getString(2 + d));
                            any |= flags[d];
                        }
                        if (!any) {
                            continue;
                        }
                        LocalDate cappedEnd = start.plusDays(730);
                        LocalDate effectiveEnd = end.isAfter(cappedEnd) ? cappedEnd : end;
                        Set<LocalDate> dates = map.computeIfAbsent(sid, k -> new HashSet<>());
                        for (LocalDate cur = start; !cur.isAfter(effectiveEnd); cur = cur.plusDays(1)) {
                            if (flags[cur.getDayOfWeek().getValue() - 1]) {
                                dates.add(cur);
                            }
                        }
                    }
                }
            }
        }

        if (hasTable("calendar_dates")) {
            Set<String> cols = tableColumns(conn, "calendar_dates");
            if (cols.containsAll(List.of("service_id", "date", "exception_type"))) {
                String sql = "SELECT CAST(service_id AS VARCHAR), CAST(date AS VARCHAR), "
                    + "TRY_CAST(exception_type AS INTEGER) "
                    + "FROM " + tableExpr("calendar_dates")
                    + " WHERE CAST(service_id AS VARCHAR) IN (" + inClause + ")";
                try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                    while (rs.next()) {
                        String sid = GtfsModels.safe(rs.getString(1));
                        LocalDate d = GtfsScheduleAnalyzer.parseGtfsDate(rs.getString(2));
                        int exc = rs.getInt(3);
                        if (d == null || rs.wasNull()) {
                            continue;
                        }
                        if (exc == 1) {
                            map.computeIfAbsent(sid, k -> new HashSet<>()).add(d);
                        } else if (exc == 2) {
                            Set<LocalDate> dates = map.get(sid);
                            if (dates != null) {
                                dates.remove(d);
                            }
                        }
                    }
                }
            }
        }
        return map;
    }

    private static boolean isTruthy(String val) {
        if (val == null) {
            return false;
        }
        String s = val.trim().toLowerCase(Locale.ROOT);
        return "1".equals(s) || "true".equals(s);
    }

    public static final class RawTableResult {
        private final List<String> columns;
        private final List<List<String>> rows;

        public RawTableResult(List<String> columns, List<List<String>> rows) {
            this.columns = Collections.unmodifiableList(columns);
            this.rows = Collections.unmodifiableList(rows);
        }

        public List<String> getColumns() {
            return columns;
        }

        public List<List<String>> getRows() {
            return rows;
        }
    }

    public List<String> listAvailableTables() {
        List<String> candidates = List.of(
            "routes", "stops", "trips", "stop_times",
            "calendar", "calendar_dates", "frequencies", "shapes"
        );
        List<String> available = new ArrayList<>();
        for (String t : candidates) {
            if (hasTable(t)) {
                available.add(t);
            }
        }
        return available;
    }

    /**
     * Queries a raw GTFS table with an optional exact-column filter (e.g. {@code route_id}, {@code trip_id},
     * {@code stop_id}) and an optional case-insensitive substring search across all columns.
     */
    public RawTableResult queryRawTable(
        String tableName,
        String filterColumn,
        String filterValue,
        String searchQuery,
        int limit
    ) throws SQLException {
        return queryRawTable(tableName, filterColumn, filterValue, searchQuery, limit, null);
    }

    public RawTableResult queryRawTable(
        String tableName,
        String filterColumn,
        String filterValue,
        String searchQuery,
        int limit,
        GtfsOperatorProfile profile
    ) throws SQLException {
        return queryRawTable(tableName, filterColumn, filterValue, searchQuery, limit, profile, false);
    }

    /**
     * Returns rows of a table of the feed as they are, for {@code stops} with a {@code route_ref} column added.
     *
     * @param tableName the table
     * @param filterColumn the column that has to have {@code filterValue}, or null
     * @param filterValue the value of {@code filterColumn}, or null
     * @param searchQuery text that has to be in one of the columns, or null
     * @param limit the most rows to return
     * @param profile the profile that says which route references don't count, or null
     * @param onlyWithRouteRef whether to leave out stops without {@code route_ref}; they don't count for the limit.
     *     Does nothing for other tables
     * @return the rows
     * @throws SQLException if the feed can't be read
     */
    RawTableResult queryRawTable(
        String tableName,
        String filterColumn,
        String filterValue,
        String searchQuery,
        int limit,
        GtfsOperatorProfile profile,
        boolean onlyWithRouteRef
    ) throws SQLException {
        if (tableName == null || !hasTable(tableName)) {
            return new RawTableResult(List.of(), List.of());
        }
        int safeLimit = Math.max(1, Math.min(limit, 5000));
        try (Connection conn = DuckDbBridge.openConnection()) {
            Set<String> cols = tableColumns(conn, tableName);
            if (cols.isEmpty()) {
                return new RawTableResult(List.of(), List.of());
            }
            List<String> whereParts = new ArrayList<>();
            if (filterColumn != null && !filterColumn.isBlank()
                && filterValue != null && !filterValue.isBlank()) {
                String normalizedFilterCol = filterColumn.trim().toLowerCase(Locale.ROOT);
                if (cols.contains(normalizedFilterCol)) {
                    whereParts.add("CAST(\"" + normalizedFilterCol.replace("\"", "\"\"") + "\" AS VARCHAR) = '"
                        + DuckDbBridge.escapeSqlString(filterValue.trim()) + "'");
                }
            }
            if (searchQuery != null && !searchQuery.isBlank()) {
                String escapedQ = DuckDbBridge.escapeSqlString(
                    DuckDbBridge.escapeLikePattern(searchQuery.trim().toLowerCase(Locale.ROOT)));
                List<String> orParts = new ArrayList<>(cols.size());
                for (String c : cols) {
                    orParts.add("LOWER(COALESCE(CAST(\"" + c.replace("\"", "\"\"") + "\" AS VARCHAR), '')) LIKE '%"
                        + escapedQ + "%' ESCAPE '\\'");
                }
                whereParts.add("(" + String.join(" OR ", orParts) + ")");
            }
            boolean withRouteRefs = "stops".equals(tableName) && cols.contains("stop_id");
            boolean dropWithoutRef = withRouteRefs && onlyWithRouteRef;
            if (dropWithoutRef && hasTable("stop_times")) {
                // most stops without route_ref are not in stop_times: this saves looking up their references
                whereParts.add("CAST(stop_id AS VARCHAR) IN (SELECT CAST(stop_id AS VARCHAR) FROM "
                    + tableExpr("stop_times") + ")");
            }
            String whereSql = whereParts.isEmpty() ? "" : " WHERE " + String.join(" AND ", whereParts);
            String orderSql = "";
            if ("stop_times".equals(tableName) && cols.contains("stop_sequence")) {
                orderSql = " ORDER BY TRY_CAST(stop_sequence AS BIGINT)";
            } else if ("shapes".equals(tableName) && cols.contains("shape_pt_sequence")) {
                orderSql = " ORDER BY TRY_CAST(shape_pt_sequence AS BIGINT)";
            }
            String sql = "SELECT * FROM " + tableExpr(tableName) + whereSql + orderSql
                + (dropWithoutRef ? "" : " LIMIT " + safeLimit);
            try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
                java.sql.ResultSetMetaData meta = rs.getMetaData();
                int colCount = meta.getColumnCount();
                List<String> colNames = new ArrayList<>(colCount);
                for (int c = 1; c <= colCount; c++) {
                    colNames.add(meta.getColumnName(c));
                }
                List<List<String>> rows = new ArrayList<>();
                int stopIdColIdx = colNames.indexOf("stop_id");
                // without the stops that have no route_ref, more than one batch may be needed to fill the table
                int batchSize = safeLimit;
                List<List<String>> batch;
                do {
                    batch = readRows(rs, colCount, batchSize);
                    if (withRouteRefs) {
                        addRouteRefs(conn, batch, stopIdColIdx, profile);
                    }
                    for (List<String> row : batch) {
                        if (rows.size() < safeLimit && !(dropWithoutRef && row.get(colCount).isEmpty())) {
                            rows.add(row);
                        }
                    }
                    batchSize *= 2;
                } while (dropWithoutRef && !batch.isEmpty() && rows.size() < safeLimit);
                if (withRouteRefs) {
                    colNames.add("route_ref");
                }
                return new RawTableResult(colNames, rows);
            }
        }
    }

    /** Returns the next rows of a result, at most {@code max}. */
    private static List<List<String>> readRows(ResultSet rs, int colCount, int max) throws SQLException {
        List<List<String>> rows = new ArrayList<>();
        while (rows.size() < max && rs.next()) {
            List<String> row = new ArrayList<>(colCount + 1);
            for (int c = 1; c <= colCount; c++) {
                String val = rs.getString(c);
                row.add(val == null ? "" : val);
            }
            rows.add(row);
        }
        return rows;
    }

    /** Adds the {@code route_ref} of each stop to the end of its row. */
    private void addRouteRefs(Connection conn, List<List<String>> stops, int stopIdColIdx, GtfsOperatorProfile profile)
        throws SQLException {
        List<String> stopIds = new ArrayList<>(stops.size());
        for (List<String> row : stops) {
            if (!row.get(stopIdColIdx).isEmpty()) {
                stopIds.add(row.get(stopIdColIdx));
            }
        }
        Map<String, String> routeRefs = loadStopRouteRefs(conn, stopIds, profile);
        for (List<String> row : stops) {
            row.add(routeRefs.getOrDefault(row.get(stopIdColIdx), ""));
        }
    }

    public Map<String, String> loadStopRouteRefs(Collection<String> stopIds) throws SQLException {
        return loadStopRouteRefs(stopIds, null);
    }

    /**
     * Computes semicolon-separated {@code route_ref} values (from {@code routes.route_short_name})
     * for each stop ID in {@code stopIds}, excluding any refs matched by {@code profile.isRouteRefExcluded}. The lines
     * of operators with an abbreviation come as {@link RouteRefs} takes them.
     */
    public Map<String, String> loadStopRouteRefs(Collection<String> stopIds, GtfsOperatorProfile profile)
        throws SQLException {
        if (stopIds == null || stopIds.isEmpty()
            || !hasTable("stop_times") || !hasTable("trips") || !hasTable("routes")) {
            return new LinkedHashMap<>();
        }
        try (Connection conn = DuckDbBridge.openConnection()) {
            return loadStopRouteRefs(conn, stopIds, profile);
        }
    }

    private Map<String, String> loadStopRouteRefs(
        Connection conn, Collection<String> stopIds, GtfsOperatorProfile profile
    ) throws SQLException {
        Map<String, String> result = new LinkedHashMap<>();
        if (stopIds == null || stopIds.isEmpty()
            || !hasTable("stop_times") || !hasTable("trips") || !hasTable("routes")) {
            return result;
        }
        String inClause = sqlStringInClause(stopIds);
        if (!tableColumns(conn, "routes").contains("route_short_name")) {
            return result;
        }
        boolean hasServiceId = tableColumns(conn, "trips").contains("service_id");
        String serviceExpr = hasServiceId ? "COALESCE(CAST(t.service_id AS VARCHAR), '')" : "''";
        boolean prefixes = profile != null && !profile.getLineAbbreviations().isEmpty();
        String agencyExpr = prefixes && tableColumns(conn, "routes").contains("agency_id")
            ? "COALESCE(CAST(r.agency_id AS VARCHAR), '')" : "''";
        String sql = "SELECT DISTINCT CAST(st.stop_id AS VARCHAR) AS sid, "
            + "COALESCE(CAST(r.route_short_name AS VARCHAR), '') AS rref, "
            + serviceExpr + " AS svc_id, " + agencyExpr + " AS agency "
            + "FROM " + tableExpr("stop_times") + " st "
            + "INNER JOIN " + tableExpr("trips") + " t ON CAST(st.trip_id AS VARCHAR) = CAST(t.trip_id AS VARCHAR) "
            + "INNER JOIN " + tableExpr("routes") + " r ON CAST(t.route_id AS VARCHAR) = CAST(r.route_id AS VARCHAR) "
            + "WHERE CAST(st.stop_id AS VARCHAR) IN (" + inClause + ") "
            + "AND r.route_short_name IS NOT NULL AND TRIM(CAST(r.route_short_name AS VARCHAR)) <> ''";

        record StopRefRow(String stopId, String routeRef, String serviceId) {
        }
        List<StopRefRow> rawRows = new ArrayList<>();
        Set<String> serviceIds = new HashSet<>();
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String sid = GtfsModels.safe(rs.getString(1));
                String rref = GtfsModels.safe(rs.getString(2));
                String svc = GtfsModels.safe(rs.getString(3));
                if (!sid.isEmpty() && !rref.isEmpty()
                    && (profile == null || !profile.isRouteRefExcluded(rref))) {
                    rawRows.add(new StopRefRow(sid, prefixes
                        ? RouteRefs.encode(profile.linePrefixesOf(rs.getString(4)).abbreviation(), rref) : rref, svc));
                    if (hasServiceId && !svc.isEmpty()) {
                        serviceIds.add(svc);
                    }
                }
            }
        }

        // Whether the feed says on which dates its services run decides how every stop is treated, so a stop gets the
        // same references whatever other stops are asked for with it: a service without dates counts as no dates.
        boolean calendarKnown = hasServiceId && (hasTable("calendar") || hasTable("calendar_dates"));
        Map<String, Set<LocalDate>> datesByService = calendarKnown && !serviceIds.isEmpty()
            ? loadServiceDates(conn, serviceIds) : Map.of();

        // a route reference counts at a stop if its services run on at least five dates together: a feed may list
        // one date per service, and a route then has many services with one date each
        record StopRef(String stopId, String routeRef) {
        }
        Map<StopRef, Set<LocalDate>> datesByRef = new LinkedHashMap<>();
        Set<StopRef> withoutCalendar = new HashSet<>();
        for (StopRefRow row : rawRows) {
            StopRef ref = new StopRef(row.stopId(), row.routeRef());
            Set<LocalDate> dates = datesByRef.computeIfAbsent(ref, k -> new HashSet<>());
            if (!calendarKnown || row.serviceId().isEmpty()) {
                withoutCalendar.add(ref);
            } else {
                dates.addAll(datesByService.getOrDefault(row.serviceId(), Set.of()));
            }
        }
        Map<String, Set<String>> refsByStop = new HashMap<>();
        datesByRef.forEach((ref, dates) -> {
            if (withoutCalendar.contains(ref) || dates.size() >= 5) {
                refsByStop.computeIfAbsent(ref.stopId(), k -> new HashSet<>()).add(ref.routeRef());
            }
        });
        for (Map.Entry<String, Set<String>> e : refsByStop.entrySet()) {
            List<String> sorted = new ArrayList<>(e.getValue());
            sorted.sort(Comparator
                .comparingInt((String line) -> {
                    String s = line.substring(line.indexOf('|') + 1);
                    int end = 0;
                    while (end < s.length() && Character.isDigit(s.charAt(end))) {
                        end++;
                    }
                    if (end == 0) {
                        return Integer.MAX_VALUE;
                    }
                    try {
                        return Integer.parseInt(s.substring(0, end));
                    } catch (NumberFormatException ignored) {
                        return Integer.MAX_VALUE;
                    }
                })
                .thenComparing(String.CASE_INSENSITIVE_ORDER));
            result.put(e.getKey(), String.join(";", sorted));
        }
        return result;
    }

    /**
     * Computes profile-dependent stop metadata ({@code normalized_name}, {@code route_ref}, {@code trip_count},
     * representative travel {@code bearing_deg}, and immediate predecessor/successor stop refs) for {@code stopIds}.
     */
    public List<OsmCacheDb.GtfsStopMetaRow> loadStopEnrichment(
        Collection<String> stopIds, GtfsOperatorProfile profile
    ) throws SQLException {
        return loadStopEnrichment(stopIds, profile, StepProgress.NONE);
    }

    /**
     * As {@link #loadStopEnrichment(Collection, GtfsOperatorProfile)}, reporting its progress to {@code progress}
     * with {@link StepProgress#detail}.
     *
     * @param stopIds the GTFS stop_ids
     * @param profile the operator profile, or null for the generic one
     * @param progress where to report the progress
     * @return the metadata of the stops that are in the feed
     * @throws SQLException if the feed cannot be read
     */
    public List<OsmCacheDb.GtfsStopMetaRow> loadStopEnrichment(
        Collection<String> stopIds, GtfsOperatorProfile profile, StepProgress progress
    ) throws SQLException {
        if (stopIds == null || stopIds.isEmpty() || !hasTable("stops")) {
            return List.of();
        }
        GtfsOperatorProfile activeProfile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        Map<String, GtfsStop> stops = loadStops(stopIds);
        if (stops.isEmpty()) {
            return List.of();
        }
        Map<String, String> routeRefs = new HashMap<>();
        Map<String, Integer> tripCounts = new HashMap<>();
        Map<String, Double> bearings = new HashMap<>();
        Map<String, String> prevRefs = new HashMap<>();
        Map<String, String> nextRefs = new HashMap<>();
        Set<String> notStops = new HashSet<>();
        boolean tripsKnown = hasTable("stop_times");

        try (Connection conn = DuckDbBridge.openConnection()) {
            List<String> allIds = new ArrayList<>(stops.keySet());
            int chunkSize = 2000;
            int chunks = (allIds.size() + chunkSize - 1) / chunkSize;
            for (int i = 0; i < allIds.size(); i += chunkSize) {
                progress.detail(tr("Lines serving each stop"), i / chunkSize, chunks);
                List<String> chunk = allIds.subList(i, Math.min(allIds.size(), i + chunkSize));
                routeRefs.putAll(loadStopRouteRefs(conn, chunk, activeProfile));
            }

            if (tableColumns(conn, "stops").contains("location_type")) {
                // stations, entrances and generic nodes are never served by a trip: no stop to compare
                try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(
                        "SELECT CAST(stop_id AS VARCHAR) FROM " + tableExpr("stops")
                            + " WHERE COALESCE(TRY_CAST(location_type AS INTEGER), 0) NOT IN (0, 4)")) {
                    while (rs.next()) {
                        notStops.add(rs.getString(1));
                    }
                }
            }

            if (tripsKnown) {
                // one query over all stop_times: how long it takes is not known in advance
                progress.detail(tr("Trips, directions and neighbouring stops"), 0, 0);
                boolean hasCode = tableColumns(conn, "stops").contains("stop_code");
                String digits = "NULLIF(regexp_extract(CAST(stop_id AS VARCHAR), '([0-9]+)$', 1), '')";
                String refExpr = hasCode
                    ? "COALESCE(NULLIF(trim(CAST(stop_code AS VARCHAR)), ''), " + digits + ")"
                    : digits;
                try (Statement st = conn.createStatement()) {
                    st.execute("CREATE OR REPLACE TEMP TABLE wanted_stops (stop_id VARCHAR)");
                }
                try (java.sql.PreparedStatement ps = conn.prepareStatement("INSERT INTO wanted_stops VALUES (?)")) {
                    for (String sid : allIds) {
                        ps.setString(1, sid);
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                String sql = "WITH s AS ("
                    + "  SELECT CAST(stop_id AS VARCHAR) AS sid, TRY_CAST(stop_lat AS DOUBLE) AS lat, "
                    + "         TRY_CAST(stop_lon AS DOUBLE) AS lon, " + refExpr + " AS sref "
                    + "  FROM " + tableExpr("stops")
                    + "), relevant_trips AS ("
                    + "  SELECT DISTINCT CAST(st.trip_id AS VARCHAR) AS tid "
                    + "  FROM " + tableExpr("stop_times") + " st "
                    + "  JOIN wanted_stops w ON w.stop_id = CAST(st.stop_id AS VARCHAR)"
                    + "), seq AS ("
                    + "  SELECT CAST(st.trip_id AS VARCHAR) AS tid, "
                    + "         TRY_CAST(st.stop_sequence AS INTEGER) AS seq_no, "
                    + "         CAST(st.stop_id AS VARCHAR) AS sid, s.lat, s.lon, s.sref "
                    + "  FROM " + tableExpr("stop_times") + " st "
                    + "  JOIN relevant_trips rt ON rt.tid = CAST(st.trip_id AS VARCHAR) "
                    + "  JOIN s ON s.sid = CAST(st.stop_id AS VARCHAR)"
                    + "), win AS ("
                    + "  SELECT tid, sid, lat, lon, "
                    + "         lag(lat) OVER (PARTITION BY tid ORDER BY seq_no) AS plat, "
                    + "         lag(lon) OVER (PARTITION BY tid ORDER BY seq_no) AS plon, "
                    + "         lead(lat) OVER (PARTITION BY tid ORDER BY seq_no) AS nlat, "
                    + "         lead(lon) OVER (PARTITION BY tid ORDER BY seq_no) AS nlon, "
                    + "         lag(sref) OVER (PARTITION BY tid ORDER BY seq_no) AS pref, "
                    + "         lead(sref) OVER (PARTITION BY tid ORDER BY seq_no) AS nref "
                    + "  FROM seq"
                    + "), filtered AS ("
                    + "  SELECT w2.* FROM win w2 JOIN wanted_stops ws ON ws.stop_id = w2.sid"
                    + ") SELECT sid, count(DISTINCT tid) AS trips, "
                    + "  string_agg(DISTINCT pref, ';') FILTER (WHERE pref IS NOT NULL AND pref <> '') AS prefs, "
                    + "  string_agg(DISTINCT nref, ';') FILTER (WHERE nref IS NOT NULL AND nref <> '') AS nrefs, "
                    + "  avg(CASE WHEN plat IS NOT NULL AND nlat IS NOT NULL THEN sin(atan2(sin(radians(nlon - plon)) * cos(radians(nlat)), cos(radians(plat)) * sin(radians(nlat)) - sin(radians(plat)) * cos(radians(nlat)) * cos(radians(nlon - plon)))) "
                    + "           WHEN plat IS NOT NULL THEN sin(atan2(sin(radians(lon - plon)) * cos(radians(lat)), cos(radians(plat)) * sin(radians(lat)) - sin(radians(plat)) * cos(radians(lat)) * cos(radians(lon - plon)))) "
                    + "           WHEN nlat IS NOT NULL THEN sin(atan2(sin(radians(nlon - lon)) * cos(radians(nlat)), cos(radians(lat)) * sin(radians(nlat)) - sin(radians(lat)) * cos(radians(nlat)) * cos(radians(nlon - lon)))) END) AS mean_sin, "
                    + "  avg(CASE WHEN plat IS NOT NULL AND nlat IS NOT NULL THEN cos(atan2(sin(radians(nlon - plon)) * cos(radians(nlat)), cos(radians(plat)) * sin(radians(nlat)) - sin(radians(plat)) * cos(radians(nlat)) * cos(radians(nlon - plon)))) "
                    + "           WHEN plat IS NOT NULL THEN cos(atan2(sin(radians(lon - plon)) * cos(radians(lat)), cos(radians(plat)) * sin(radians(lat)) - sin(radians(plat)) * cos(radians(lat)) * cos(radians(lon - plon)))) "
                    + "           WHEN nlat IS NOT NULL THEN cos(atan2(sin(radians(nlon - lon)) * cos(radians(nlat)), cos(radians(lat)) * sin(radians(nlat)) - sin(radians(lat)) * cos(radians(nlat)) * cos(radians(nlon - lon)))) END) AS mean_cos "
                    + "FROM filtered GROUP BY sid";
                try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) {
                    while (rs.next()) {
                        String sid = rs.getString(1);
                        tripCounts.put(sid, rs.getInt(2));
                        String p = rs.getString(3);
                        String n = rs.getString(4);
                        prevRefs.put(sid, p == null ? "" : p);
                        nextRefs.put(sid, n == null ? "" : n);
                        double meanSin = rs.getDouble(5);
                        boolean sinNull = rs.wasNull();
                        double meanCos = rs.getDouble(6);
                        boolean cosNull = rs.wasNull();
                        if (!sinNull && !cosNull && Math.hypot(meanSin, meanCos) > 1e-4) {
                            double deg = (Math.toDegrees(Math.atan2(meanSin, meanCos)) + 360.0) % 360.0;
                            bearings.put(sid, deg);
                        }
                    }
                }
            }
        }

        List<OsmCacheDb.GtfsStopMetaRow> out = new ArrayList<>(stops.size());
        for (GtfsStop stop : stops.values()) {
            String sid = stop.getStopId();
            out.add(new OsmCacheDb.GtfsStopMetaRow(
                sid,
                activeProfile.normalizeStopName(stop),
                routeRefs.getOrDefault(sid, ""),
                notStops.contains(sid) ? OsmCacheDb.TRIPS_NOT_A_STOP
                    : tripsKnown ? tripCounts.getOrDefault(sid, 0) : OsmCacheDb.TRIPS_UNKNOWN,
                bearings.getOrDefault(sid, Double.NaN),
                prevRefs.getOrDefault(sid, ""),
                nextRefs.getOrDefault(sid, "")
            ));
        }
        return out;
    }

    /**
     * Returns all GTFS {@code route_id} values that have at least one trip calling at a stop inside {@code bbox}.
     */
    public Set<String> loadRouteIdsInBbox(OsmCacheDb.BBox bbox) throws SQLException {
        if (bbox == null || !hasTable("stops") || !hasTable("stop_times") || !hasTable("trips")) {
            return Set.of();
        }
        String sql = "SELECT DISTINCT CAST(t.route_id AS VARCHAR) "
            + "FROM " + tableExpr("stops") + " s "
            + "JOIN " + tableExpr("stop_times") + " st ON CAST(st.stop_id AS VARCHAR) = CAST(s.stop_id AS VARCHAR) "
            + "JOIN " + tableExpr("trips") + " t ON CAST(t.trip_id AS VARCHAR) = CAST(st.trip_id AS VARCHAR) "
            + "WHERE TRY_CAST(s.stop_lat AS DOUBLE) BETWEEN ? AND ? "
            + "AND TRY_CAST(s.stop_lon AS DOUBLE) BETWEEN ? AND ?";
        Set<String> out = new java.util.LinkedHashSet<>();
        try (Connection conn = DuckDbBridge.openConnection();
             java.sql.PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setDouble(1, bbox.minLat());
            ps.setDouble(2, bbox.maxLat());
            ps.setDouble(3, bbox.minLon());
            ps.setDouble(4, bbox.maxLon());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String rid = GtfsModels.safe(rs.getString(1));
                    if (!rid.isEmpty()) {
                        out.add(rid);
                    }
                }
            }
        }
        return out;
    }

    private static String sqlStringInClause(Collection<String> values) {
        return values.stream()
            .filter(Objects::nonNull)
            .distinct()
            .map(v -> "'" + DuckDbBridge.escapeSqlString(v) + "'")
            .collect(Collectors.joining(", "));
    }

    static boolean isContiguousPart(List<String> shortSeq, List<String> longSeq) {
        int n = shortSeq.size();
        if (n >= longSeq.size()) {
            return false;
        }
        for (int i = 0; i <= longSeq.size() - n; i++) {
            if (longSeq.subList(i, i + n).equals(shortSeq)) {
                return true;
            }
        }
        return false;
    }

    private static String representative(Map<String, Integer> counts) {
        if (counts.isEmpty()) {
            return "";
        }
        return counts.entrySet().stream()
            .sorted(Comparator.<Map.Entry<String, Integer>>comparingInt(e -> -e.getValue())
                .thenComparing(Map.Entry::getKey))
            .map(Map.Entry::getKey)
            .findFirst()
            .orElse("");
    }

    private static final class VariantKey {
        final String routeId;
        final List<String> stops;

        VariantKey(String routeId, List<String> stops) {
            this.routeId = routeId;
            this.stops = stops;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof VariantKey other)) {
                return false;
            }
            return routeId.equals(other.routeId) && stops.equals(other.stops);
        }

        @Override
        public int hashCode() {
            return Objects.hash(routeId, stops);
        }
    }

    private static final class VariantAccumulator {
        final List<String> tripIds = new ArrayList<>();
        final Map<String, Integer> shapeCounts = new HashMap<>();
        final Map<String, Integer> headsignCounts = new HashMap<>();
    }

    private Map<String, List<FrequencyWindow>> loadFrequencies(Connection conn, Set<String> tripIds)
        throws SQLException {
        Map<String, List<FrequencyWindow>> map = new HashMap<>();
        if (tripIds.isEmpty() || !hasTable("frequencies")) {
            return map;
        }
        Set<String> cols = tableColumns(conn, "frequencies");
        if (!cols.containsAll(List.of("trip_id", "start_time", "end_time", "headway_secs"))) {
            return map;
        }
        String inClause = sqlStringInClause(tripIds);
        String sql = "SELECT CAST(trip_id AS VARCHAR), CAST(start_time AS VARCHAR), "
            + "CAST(end_time AS VARCHAR), TRY_CAST(headway_secs AS INTEGER) "
            + "FROM " + tableExpr("frequencies")
            + " WHERE CAST(trip_id AS VARCHAR) IN (" + inClause + ")";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                String tid = GtfsModels.safe(rs.getString(1));
                Integer startSec = GtfsScheduleAnalyzer.parseGtfsSeconds(rs.getString(2));
                Integer endSec = GtfsScheduleAnalyzer.parseGtfsSeconds(rs.getString(3));
                int headway = rs.getInt(4);
                if (tid.isEmpty() || startSec == null || endSec == null || rs.wasNull() || headway <= 0 || endSec <= startSec) {
                    continue;
                }
                map.computeIfAbsent(tid, k -> new ArrayList<>()).add(new FrequencyWindow(startSec, endSec, headway));
            }
        }
        return map;
    }

    private static final class FrequencyWindow {
        final int startSec;
        final int endSec;
        final int headwaySec;

        FrequencyWindow(int startSec, int endSec, int headwaySec) {
            this.startSec = startSec;
            this.endSec = endSec;
            this.headwaySec = headwaySec;
        }
    }

    private static int findNearFullVariantForDuration(
        String routeId,
        List<String> tripStops,
        int timedSpanStops,
        List<GtfsVariant> variants,
        Map<String, List<Integer>> variantIndicesByRoute
    ) {
        List<Integer> candidates = variantIndicesByRoute.get(routeId);
        if (candidates == null || candidates.isEmpty() || tripStops.isEmpty()) {
            return -1;
        }
        int bestIdx = -1;
        int bestOverlap = -1;
        for (int idx : candidates) {
            List<String> fullStops = variants.get(idx).getStopIds();
            int fullLen = fullStops.size();
            if (fullLen < 2) {
                continue;
            }
            int minRequired = (int) Math.ceil(0.90 * fullLen);
            if (tripStops.size() < minRequired || timedSpanStops < minRequired) {
                continue;
            }
            int overlap = GtfsRouteMatcher.orderedOverlap(tripStops, fullStops);
            if (overlap >= minRequired && overlap > bestOverlap) {
                bestOverlap = overlap;
                bestIdx = idx;
            }
        }
        return bestIdx;
    }

    private static final class TripScheduleRow {
        final String tripId;
        final int variantIdx;
        final String serviceId;
        final Integer depSec;
        final Integer arrSec;
        final boolean fullOrNearFullTimed;

        TripScheduleRow(
            String tripId,
            int variantIdx,
            String serviceId,
            Integer depSec,
            Integer arrSec,
            boolean fullOrNearFullTimed
        ) {
            this.tripId = tripId;
            this.variantIdx = variantIdx;
            this.serviceId = serviceId;
            this.depSec = depSec;
            this.arrSec = arrSec;
            this.fullOrNearFullTimed = fullOrNearFullTimed;
        }
    }
}
