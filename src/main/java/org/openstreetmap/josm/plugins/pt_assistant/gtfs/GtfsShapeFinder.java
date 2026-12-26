// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.tools.Logging;

/**
 * Finds the line of a GTFS shape in the feeds that are loaded, or were opened before, for a route that names the shape
 * while neither its GPX track nor a GTFS reference layer with it is loaded.
 */
final class GtfsShapeFinder {

    /** How far the stops of the route may be from the shape: another feed can have another shape with the same id. */
    private static final double STOP_METRES = 200;

    private GtfsShapeFinder() {
    }

    /**
     * The line of a shape.
     *
     * @param feed the feed it is in
     * @param line the line
     * @param shapeId the id of the shape in the feed
     * @param variants the variants of the line, that of the shape first
     */
    record Found(GtfsRelationMatcher.Feed feed, GtfsLine line, String shapeId, List<GtfsVariant> variants) {

        /** Returns how many GPX tracks the line can have. */
        int shapes() {
            return (int) variants.stream().map(GtfsVariant::getShapeId).filter(id -> !id.isEmpty()).distinct().count();
        }

        /**
         * Reads what goes in the GTFS reference layer.
         *
         * @param wholeLine whether to take all variants of the line, or only that of the shape
         * @param relationId the id of the route in OSM; 0 for a new one
         * @return the contents of the layer
         * @throws SQLException if the feed cannot be read
         */
        GtfsReferenceSnapshot capture(boolean wholeLine, long relationId) throws SQLException {
            Map<String, GtfsRoute> routes = new java.util.HashMap<>();
            feed.data().loadRoutes().forEach(route -> routes.put(route.getRouteId(), route));
            List<GtfsReferenceCapture.Selection> selections = new ArrayList<>();
            for (GtfsVariant variant : wholeLine ? variants : variants.subList(0, 1)) {
                GtfsRoute route = routes.get(variant.getRouteId());
                if (route != null) {
                    selections.add(new GtfsReferenceCapture.Selection(route, variant, null,
                        selections.isEmpty() ? Math.max(0, relationId) : 0));
                }
            }
            return GtfsReferenceCapture.capture(feed.data(), feed.id(), feed.source(), feed.profile(), line, selections);
        }
    }

    /** Returns the ids a feed may have for the shape: as it is tagged, and without the prefix of the feed. */
    static List<String> idsOf(String shapeId) {
        String id = shapeId.trim();
        String tail = id.substring(id.lastIndexOf(':') + 1);
        return tail.isEmpty() || tail.equals(id) ? List.of(id) : List.of(id, tail);
    }

    /**
     * Looks for the shape. This reads the feeds, so do not call it on the event dispatch thread.
     *
     * @param shapeId the {@code gtfs:shape_id} of the route
     * @param stops where the stops of the route are
     * @param loaded the feeds that are loaded in the GTFS browser, which come first
     * @param cacheRoot where the copies of the feeds are
     * @return the line of the shape, or null if none of the feeds has a shape with this id that passes the stops
     */
    static Found find(String shapeId, Collection<LatLon> stops, List<GtfsRelationMatcher.Feed> loaded, Path cacheRoot) {
        List<String> ids = idsOf(shapeId);
        Set<Path> done = new LinkedHashSet<>();
        for (GtfsRelationMatcher.Feed feed : loaded) {
            done.add(feed.data().getDirectory().toAbsolutePath().normalize());
            try {
                String own = shapeIn(feed.data(), ids, stops);
                Found found = own == null ? null : lineOf(feed, own);
                if (found != null) {
                    return found;
                }
            } catch (SQLException | RuntimeException e) {
                Logging.warn(e);
            }
        }
        for (GtfsRecentFeeds.Entry entry : GtfsRecentFeeds.list(cacheRoot)) {
            // only what is converted already: this must not take minutes
            if (Thread.currentThread().isInterrupted() || !Files.isDirectory(entry.data())
                    || !done.add(entry.data().toAbsolutePath().normalize())) {
                continue;
            }
            try {
                DuckDbGtfsFeed data = new DuckDbGtfsFeed(entry.data());
                String own = shapeIn(data, ids, stops);
                Found found = own == null ? null : lineOf(open(entry, data), own);
                if (found != null) {
                    return found;
                }
            } catch (IOException | SQLException | RuntimeException e) {
                Logging.warn(e);
            }
        }
        return null;
    }

    private static String shapeIn(DuckDbGtfsFeed data, List<String> ids, Collection<LatLon> stops) throws SQLException {
        Map<String, List<GtfsShapePoint>> shapes = data.loadShapes(ids);
        for (String id : ids) {
            List<GtfsShapePoint> points = shapes.get(id);
            if (points != null && points.size() >= 2 && passes(points, stops)) {
                return id;
            }
        }
        return null;
    }

    private static boolean passes(List<GtfsShapePoint> points, Collection<LatLon> stops) {
        TrackEntry track = new TrackEntry("", points.stream().map(p -> new LatLon(p.getLat(), p.getLon())).toList());
        long near = stops.stream().filter(stop -> track.distanceMetres(stop) <= STOP_METRES).count();
        return 2 * near >= stops.size();
    }

    /** Opens a feed as the GTFS browser does. */
    private static GtfsRelationMatcher.Feed open(GtfsRecentFeeds.Entry entry, DuckDbGtfsFeed data)
        throws IOException, SQLException {
        List<GtfsRoute> routes = data.loadRoutes();
        GtfsOperatorProfile profile = GtfsOperatorProfile.forFeed(GtfsOperatorProfile.loadAllProfiles(),
            data.loadAgencyNames(), routes);
        return new GtfsRelationMatcher.Feed(data, GtfsParquetCache.referenceFeedId(entry.source(), data.getDirectory()),
            entry.source().getFileName().toString(), profile, GtfsLine.groupRoutes(routes, profile));
    }

    private static Found lineOf(GtfsRelationMatcher.Feed feed, String shapeId) throws SQLException {
        Set<String> routeIds = feed.data().routesOfShape(shapeId);
        for (GtfsLine line : feed.lines()) {
            if (line.getRouteIds().stream().noneMatch(routeIds::contains)) {
                continue;
            }
            List<GtfsVariant> variants = new ArrayList<>(feed.data().loadRouteVariants(line.getRouteIds(), false));
            if (variants.stream().noneMatch(variant -> shapeId.equals(variant.getShapeId()))) {
                // it was taken together with one that only has another bay at a terminus
                feed.data().loadStopPatterns(line.getRouteIds(), false, 1).stream()
                    .filter(variant -> shapeId.equals(variant.getShapeId())).findFirst().ifPresent(variants::add);
            }
            // a stable sort: the others stay in their order
            variants.sort(java.util.Comparator.comparing(variant -> !shapeId.equals(variant.getShapeId())));
            if (!variants.isEmpty() && shapeId.equals(variants.get(0).getShapeId())) {
                return new Found(feed, line, shapeId, variants);
            }
        }
        return null;
    }
}
