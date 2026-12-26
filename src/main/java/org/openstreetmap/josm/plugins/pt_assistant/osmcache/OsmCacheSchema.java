// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

/**
 * DuckDB DDL tables, macros, and views for {@link OsmCacheDb}.
 */
final class OsmCacheSchema {

    private OsmCacheSchema() {
    }

    static final String HAVERSINE = "2 * 6371000 * asin(sqrt(pow(sin(radians((lat2 - lat1) / 2)), 2) "
        + "+ cos(radians(lat1)) * cos(radians(lat2)) * pow(sin(radians((lon2 - lon1) / 2)), 2)))";

    /** SQL condition: stop {@code s} lies in the (grown) box of feed {@code f}. */
    static final String IN_FEED = " s.lat BETWEEN f.min_lat - " + OsmCacheDb.BBOX_MARGIN_DEG + " AND f.max_lat + "
        + OsmCacheDb.BBOX_MARGIN_DEG + " AND s.lon BETWEEN f.min_lon - " + OsmCacheDb.BBOX_MARGIN_DEG + " AND f.max_lon + "
        + OsmCacheDb.BBOX_MARGIN_DEG + " ";

    static final String VARIANT_JOIN = "gv.feed_id = rv.feed_id AND gv.route_id = rv.route_id "
        + "AND gv.shape_id = rv.shape_id";

    static final String[] STATEMENTS = {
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
        // route relations that were edited and saved to a file, not uploaded (SavedRoutes); version: the server
        // version they were edited from, 0 for a new one (then osm_id is an id of that file only)
        "CREATE TABLE IF NOT EXISTS saved_route (file VARCHAR, saved_at TIMESTAMP, osm_id BIGINT, version INTEGER, "
            + "tags_json VARCHAR, master_id BIGINT, master_tags_json VARCHAR, stops_json VARCHAR)",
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
        // whether these ways are driven in their own direction; null if not known, or for stops looked at before
        "ALTER TABLE osm_stop_link ADD COLUMN IF NOT EXISTS arrive_forward BOOLEAN",
        "ALTER TABLE osm_stop_link ADD COLUMN IF NOT EXISTS depart_forward BOOLEAN",
        // whether routes also use the stop in the other direction
        "ALTER TABLE osm_stop_link ADD COLUMN IF NOT EXISTS both_directions BOOLEAN",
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
        // complete Overpass stop snapshots downloaded for a bounding box (used by stop-change checks and trip reuse)
        "CREATE TABLE IF NOT EXISTS osm_stop_bbox_fetch (min_lat DOUBLE, min_lon DOUBLE, max_lat DOUBLE, "
            + "max_lon DOUBLE, fetched_at TIMESTAMP, stop_count INTEGER)",
        // complete Overpass route snapshots downloaded for a bounding box (used by trip-change checks)
        "CREATE TABLE IF NOT EXISTS osm_route_bbox_fetch (min_lat DOUBLE, min_lon DOUBLE, max_lat DOUBLE, "
            + "max_lon DOUBLE, fetched_at TIMESTAMP, route_count INTEGER)",
        // complete downloads of the area of a feed (OsmCacheSeeder); modes: the OSM route values, joined with ;
        "CREATE TABLE IF NOT EXISTS osm_area_fetch (feed_id VARCHAR, min_lat DOUBLE, min_lon DOUBLE, max_lat DOUBLE, "
            + "max_lon DOUBLE, modes VARCHAR, fetched_at TIMESTAMP, route_count INTEGER)",
        "ALTER TABLE osm_area_fetch ADD COLUMN IF NOT EXISTS route_count INTEGER",
        // profile-dependent GTFS stop metadata: normalized name, route_ref, trip count, travel bearing, neighbors
        "CREATE TABLE IF NOT EXISTS gtfs_stop_meta (feed_id VARCHAR, profile_id VARCHAR, stop_id VARCHAR, "
            + "normalized_name VARCHAR, route_ref VARCHAR, trip_count INTEGER, bearing_deg DOUBLE, "
            + "prev_refs VARCHAR, next_refs VARCHAR)",
        // the distinct (route, stop) pairs of a feed's trips: which GTFS routes call at a stop inside a box
        "CREATE TABLE IF NOT EXISTS gtfs_route_stop (feed_id VARCHAR, route_id VARCHAR, stop_id VARCHAR)",
        // feeds whose gtfs_route_stop rows are stored (a feed without trips has none)
        "CREATE TABLE IF NOT EXISTS gtfs_route_stop_feed (feed_id VARCHAR, synced_at TIMESTAMP)",
        // the stop patterns of a GTFS route with the schedule facts the trip-change check uses; they do not depend
        // on the operator profile. stop_ids is joined with chr(31), dates are ISO text, null when the feed has none
        "CREATE TABLE IF NOT EXISTS gtfs_trip_variant (feed_id VARCHAR, route_id VARCHAR, idx INTEGER, "
            + "stop_ids VARCHAR, trip_count INTEGER, shape_id VARCHAR, headsign VARCHAR, first_trip_id VARCHAR, "
            + "opening_hours VARCHAR, first_date VARCHAR, last_date VARCHAR, feed_first_date VARCHAR, "
            + "feed_last_date VARCHAR)",
        // routes whose variants are stored in gtfs_trip_variant (a route without trips has none)
        "CREATE TABLE IF NOT EXISTS gtfs_trip_variant_route (feed_id VARCHAR, route_id VARCHAR, "
            + "computed_at TIMESTAMP)",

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
            + "WHERE distance_m > " + OsmCacheDb.FAR_STOP_METRES + " ORDER BY distance_m DESC",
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
            + "COALESCE(NULLIF(json_extract_string(rm.tags_json, '$.colour'), ''), "
            + "NULLIF(json_extract_string(rt.tags_json, '$.colour'), '')) AS colour "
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
            + "l.arrive_way_id, l.arrive_forward, l.depart_way_id, l.depart_forward, l.both_directions, l.ways_from, "
            + "l.stop_position_id, l.stop_position_distance_m, l.in_stop_area, l.checked_at "
            + "FROM osm_stop s JOIN osm_stop_link l ON l.stop_type = s.osm_type AND l.stop_id = s.osm_id "
            + "LEFT JOIN osm_stop_way w ON w.stop_type = s.osm_type AND w.stop_id = s.osm_id "
            + "GROUP BY s.osm_type, s.osm_id, s.kind, s.name, s.ref, l.arrive_way_id, l.arrive_forward, "
            + "l.depart_way_id, l.depart_forward, l.both_directions, l.ways_from, "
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
