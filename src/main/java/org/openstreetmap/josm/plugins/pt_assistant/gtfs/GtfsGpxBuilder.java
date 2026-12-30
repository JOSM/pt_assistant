// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.GpxConstants;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.gpx.GpxTrack;
import org.openstreetmap.josm.data.gpx.IGpxTrack;
import org.openstreetmap.josm.data.gpx.WayPoint;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/**
 * Builds in-memory JOSM {@link GpxData} and {@link GpxLayer} objects directly from GTFS shapes and stops.
 */
public final class GtfsGpxBuilder {

    private static final String FEED_PREFIX = "pt_assistant:gtfs-profile:";

    private GtfsGpxBuilder() {
    }

    /** Remembers in the tracks which feed they are from; the source of a track is kept when it is saved. */
    static void setFeed(GpxData gpx, GtfsOperatorProfile profile) {
        gpx.getTracks().forEach(track -> track.put(GpxConstants.GPX_SRC, FEED_PREFIX + profile.getId()));
    }

    /** Returns the id of the operator profile of the feed that the track is from, or null if it is not known. */
    public static String feedOf(IGpxTrack track) {
        String source = track.getString(GpxConstants.GPX_SRC);
        return source != null && source.length() > FEED_PREFIX.length() && source.startsWith(FEED_PREFIX)
            ? source.substring(FEED_PREFIX.length()) : null;
    }

    public static GpxData buildGpxData(
        GtfsRoute route,
        GtfsVariant variant,
        List<GtfsShapePoint> shapePoints,
        Map<String, GtfsStop> stops,
        String comment
    ) {
        GpxData gpx = new GpxData();
        String trackName = buildLayerName(route, variant, stops);

        if (shapePoints != null && shapePoints.size() >= 2) {
            List<WayPoint> segPoints = new ArrayList<>(shapePoints.size());
            for (GtfsShapePoint pt : shapePoints) {
                if (Double.isFinite(pt.getLat()) && Double.isFinite(pt.getLon())) {
                    segPoints.add(new WayPoint(new LatLon(pt.getLat(), pt.getLon())));
                }
            }
            if (segPoints.size() >= 2) {
                Collection<Collection<WayPoint>> segments = Collections.singletonList(segPoints);
                Map<String, Object> attrs = Collections.singletonMap(GpxConstants.GPX_NAME, trackName);
                gpx.addTrack(new GpxTrack(segments, attrs));
            }
        }

        if (variant != null && !variant.getStopIds().isEmpty() && stops != null) {
            String firstId = variant.getStopIds().get(0);
            String lastId = variant.getStopIds().get(variant.getStopIds().size() - 1);
            GtfsStop first = stops.get(firstId);
            if (first != null && first.hasValidCoords()) {
                WayPoint wpt = new WayPoint(new LatLon(first.getLat(), first.getLon()));
                wpt.put(GpxConstants.GPX_NAME, "START: " + first.getStopName());
                if (comment != null && !comment.isBlank()) {
                    wpt.put(GpxConstants.GPX_CMT, comment);
                }
                gpx.addWaypoint(wpt);
            }
            if (!lastId.equals(firstId)) {
                GtfsStop last = stops.get(lastId);
                if (last != null && last.hasValidCoords()) {
                    WayPoint wpt = new WayPoint(new LatLon(last.getLat(), last.getLon()));
                    wpt.put(GpxConstants.GPX_NAME, "END: " + last.getStopName());
                    gpx.addWaypoint(wpt);
                }
            }
        }
        return gpx;
    }

    public static GpxLayer buildGpxLayer(
        GtfsRoute route,
        GtfsVariant variant,
        List<GtfsShapePoint> shapePoints,
        Map<String, GtfsStop> stops,
        String comment
    ) {
        GpxData gpx = buildGpxData(route, variant, shapePoints, stops, comment);
        return new GpxLayer(gpx, buildLayerName(route, variant, stops));
    }

    public static String buildLayerName(GtfsRoute route, GtfsVariant variant, Map<String, GtfsStop> stops) {
        String mode = route != null ? GtfsModels.capitalize(route.getOsmRouteType()) : "Route";
        String ref = route != null && !route.getShortName().isEmpty() ? route.getShortName()
            : (variant != null ? variant.getRouteId() : "");
        String fromName = "";
        String toName = "";
        if (variant != null && !variant.getStopIds().isEmpty() && stops != null) {
            GtfsStop first = stops.get(variant.getStopIds().get(0));
            GtfsStop last = stops.get(variant.getStopIds().get(variant.getStopIds().size() - 1));
            if (first != null) {
                fromName = first.getStopName();
            }
            if (last != null) {
                toName = last.getStopName();
            }
        }
        if (toName.isEmpty() && variant != null) {
            toName = variant.getHeadsign();
        }
        String shapeSuffix = variant != null && !variant.getShapeId().isEmpty()
            ? " (" + variant.getShapeId() + ")" : "";
        if (!fromName.isEmpty() && !toName.isEmpty()) {
            return "GTFS " + mode + " " + ref + ": " + fromName + " -> " + toName + shapeSuffix;
        }
        return "GTFS " + mode + " " + ref + shapeSuffix;
    }
}
