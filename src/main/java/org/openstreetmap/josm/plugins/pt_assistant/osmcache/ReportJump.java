// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.osmcache;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.PrimitiveId;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;

/**
 * What a row of a cache report points at in JOSM, read from its column names: the OSM objects to load (a relation
 * with all its members), those to select, or else a GTFS stop to look at.
 */
public final class ReportJump {

    /**
     * Holds what a row of a report points at in JOSM.
     *
     * @param load objects to have in the data layer; relations with their members
     * @param select objects to select and zoom to
     * @param point a place to zoom to when there is no OSM object, else null
     * @param feedId with {@code stopId}: the GTFS stop whose position is to be looked up, when the row has none
     * @param stopId see {@code feedId}
     */
    public record Target(List<PrimitiveId> load, List<PrimitiveId> select, LatLon point, String feedId,
        String stopId) {

        public boolean isEmpty() {
            return load.isEmpty() && point == null && stopId == null;
        }
    }

    private ReportJump() {
        // static only
    }

    /**
     * Finds what a row of a report points at.
     *
     * @param columns the report's column names
     * @param row the row's values, in the same order
     * @return the target of the row; empty when the row names nothing that can be shown
     */
    public static Target of(List<String> columns, List<?> row) {
        List<PrimitiveId> load = new ArrayList<>();
        List<PrimitiveId> select = new ArrayList<>();

        PrimitiveId relation = id(OsmPrimitiveType.RELATION, value(columns, row, "relation_id"));
        PrimitiveId member = id(type(value(columns, row, "member_type")), value(columns, row, "member_id"));
        PrimitiveId object = id(type(value(columns, row, "osm_type")), value(columns, row, "osm_id"));
        if (relation != null) {
            // a route: load it whole, and select the member the row is about if there is one
            load.add(relation);
            select.add(member != null ? member : relation);
        } else if (object != null) {
            load.add(object);
            select.add(object);
        } else {
            for (String c : List.of("first_way_id", "last_way_id", "way_id")) {
                PrimitiveId way = id(OsmPrimitiveType.WAY, value(columns, row, c));
                if (way != null && !load.contains(way)) {
                    load.add(way);
                    select.add(way);
                }
            }
            String lineKey = value(columns, row, "line_key");
            if (load.isEmpty() && lineKey != null && lineKey.startsWith("m")) {
                PrimitiveId master = id(OsmPrimitiveType.RELATION, lineKey.substring(1));
                if (master != null) {
                    load.add(master);
                    select.add(master);
                }
            }
        }
        if (!load.isEmpty()) {
            return new Target(load, select, null, null, null);
        }

        // no OSM object: a GTFS stop, at the position the row gives or else to be looked up
        LatLon point = latLon(value(columns, row, "gtfs_lat"), value(columns, row, "gtfs_lon"));
        if (point == null) {
            point = latLon(value(columns, row, "lat"), value(columns, row, "lon"));
        }
        if (point != null) {
            return new Target(load, select, point, null, null);
        }
        for (String c : List.of("gtfs_stop_id", "stop_id", "from_stop_id")) {
            String stop = value(columns, row, c);
            if (stop != null) {
                return new Target(load, select, null, value(columns, row, "feed_id"), stop);
            }
        }
        return new Target(load, select, null, null, null);
    }

    private static String value(List<String> columns, List<?> row, String column) {
        int i = columns.indexOf(column);
        if (i < 0 || i >= row.size() || row.get(i) == null) {
            return null;
        }
        String s = row.get(i).toString().trim();
        return s.isEmpty() || "null".equalsIgnoreCase(s) ? null : s;
    }

    private static OsmPrimitiveType type(String code) {
        if (code == null) {
            return null;
        }
        switch (code.toLowerCase(Locale.ROOT)) {
            case "n", "node":
                return OsmPrimitiveType.NODE;
            case "w", "way":
                return OsmPrimitiveType.WAY;
            case "r", "relation":
                return OsmPrimitiveType.RELATION;
            default:
                return null;
        }
    }

    private static PrimitiveId id(OsmPrimitiveType type, String value) {
        if (type == null || value == null) {
            return null;
        }
        try {
            long id = Long.parseLong(value);
            return id > 0 ? new SimplePrimitiveId(id, type) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static LatLon latLon(String lat, String lon) {
        if (lat == null || lon == null) {
            return null;
        }
        try {
            LatLon ll = new LatLon(Double.parseDouble(lat), Double.parseDouble(lon));
            return ll.isValid() ? ll : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
