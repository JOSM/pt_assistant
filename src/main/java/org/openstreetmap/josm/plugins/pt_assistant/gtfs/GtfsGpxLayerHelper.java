// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.IGpxTrack;
import org.openstreetmap.josm.data.gpx.IGpxTrackSegment;
import org.openstreetmap.josm.data.gpx.WayPoint;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.gui.dialogs.LayerListDialog;
import org.openstreetmap.josm.gui.layer.GpxLayer;

/**
 * Helper for linking OSM PTv2 route relations to open JOSM {@link GpxLayer}s
 * via {@code gtfs:shape_id} or {@code converted_by}, controlling layer selection/visibility,
 * and painting the active relation's GPX track in a prominent fat style.
 */
public final class GtfsGpxLayerHelper {

    private static final Color HALO_COLOR = new Color(15, 23, 42, 130);
    private static final Color CORE_COLOR = new Color(6, 182, 212, 210);

    private GtfsGpxLayerHelper() {
    }

    /**
     * Finds the open {@link GpxLayer} linked to {@code relation} via {@code gtfs:shape_id}
     * or {@code converted_by}, or {@code null} if none is loaded.
     */
    public static GpxLayer findLinkedGpxLayer(Relation relation) {
        if (relation == null || MainApplication.getLayerManager() == null) {
            return null;
        }
        List<GpxLayer> gpxLayers = MainApplication.getLayerManager().getLayersOfType(GpxLayer.class);
        for (GpxLayer layer : gpxLayers) {
            List<String> trackNames = layer.data == null ? List.of()
                : layer.data.getTracks().stream()
                    .map(t -> t.getString("name"))
                    .filter(n -> n != null && !n.isBlank())
                    .toList();
            if (matchesLayer(relation, layer.getName(), trackNames)) {
                return layer;
            }
        }
        return null;
    }

    public static boolean matchesLayer(Relation relation, String layerName, Collection<String> trackNames) {
        if (relation == null) {
            return false;
        }
        String shapeId = relation.get("gtfs:shape_id");
        if (shapeId != null && !shapeId.isBlank()) {
            String trimmed = shapeId.trim();
            if (containsToken(layerName, trimmed)) {
                return true;
            }
            if (trackNames != null) {
                for (String tn : trackNames) {
                    if (containsToken(tn, trimmed)) {
                        return true;
                    }
                }
            }
        }
        String convertedBy = relation.get("converted_by");
        // a date value is the OSM cache's "check me" marker (OsmCacheProvisioner), not a GPX file name
        if (convertedBy != null && !convertedBy.isBlank()
            && !org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.isCacheDateMarker(convertedBy)) {
            String trimmed = convertedBy.trim().toLowerCase(Locale.ROOT);
            String base = trimmed.endsWith(".gpx") ? trimmed.substring(0, trimmed.length() - 4) : trimmed;
            if (matchesConvertedBy(layerName, trimmed, base)) {
                return true;
            }
            if (trackNames != null) {
                for (String tn : trackNames) {
                    if (matchesConvertedBy(tn, trimmed, base)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean containsToken(String text, String token) {
        return org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.matchesExactToken(text, token);
    }

    private static boolean matchesConvertedBy(String candidate, String fullLower, String baseLower) {
        return org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison
            .matchesConvertedByName(candidate, fullLower, baseLower);
    }

    /**
     * Selects {@code gpxLayer} in JOSM's Layer List without changing the active OSM edit layer.
     */
    public static void selectGpxLayer(GpxLayer gpxLayer) {
        if (gpxLayer == null) {
            return;
        }
        LayerListDialog dialog = LayerListDialog.getInstance();
        if (dialog != null) {
            dialog.getModel().setSelectedLayer(gpxLayer);
        }
    }

    /**
     * Makes only {@code target} visible among all open {@link GpxLayer}s (hiding all other GPX layers)
     * and selects it in the Layer List.
     */
    public static void showOnlyGpxLayer(GpxLayer target) {
        if (target == null || MainApplication.getLayerManager() == null) {
            return;
        }
        for (GpxLayer layer : MainApplication.getLayerManager().getLayersOfType(GpxLayer.class)) {
            layer.setVisible(layer == target);
        }
        selectGpxLayer(target);
        if (MainApplication.isDisplayingMapView() && MainApplication.getMap() != null) {
            MainApplication.getMap().mapView.repaint();
        }
    }

    /**
     * Paints the GPX track(s) linked to the currently highlighted/focused relation(s) in a
     * bold, wide double-stroke style so they stand out clearly on the map.
     */
    public static void paintHighlightedGpx(Graphics2D g, MapView mv, Collection<OsmPrimitive> highlightedPrimitives) {
        if (g == null || mv == null || highlightedPrimitives == null || highlightedPrimitives.isEmpty()) {
            return;
        }
        Set<IGpxTrack> tracksToHighlight = new LinkedHashSet<>();
        for (OsmPrimitive p : highlightedPrimitives) {
            if (p instanceof Relation rel) {
                GpxLayer linked = findLinkedGpxLayer(rel);
                if (linked != null && linked.isVisible() && linked.data != null) {
                    List<IGpxTrack> matchedTracks = new java.util.ArrayList<>();
                    for (IGpxTrack track : linked.data.getTracks()) {
                        String tn = track.getString("name");
                        if (tn != null && !tn.isBlank() && matchesLayer(rel, null, List.of(tn))) {
                            matchedTracks.add(track);
                        }
                    }
                    if (!matchedTracks.isEmpty()) {
                        tracksToHighlight.addAll(matchedTracks);
                    } else {
                        tracksToHighlight.addAll(linked.data.getTracks());
                    }
                }
            }
        }
        if (tracksToHighlight.isEmpty()) {
            return;
        }

        Graphics2D g2 = (Graphics2D) g.create();
        try {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            BasicStroke haloStroke = new BasicStroke(11.0f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);
            BasicStroke coreStroke = new BasicStroke(6.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND);

            for (IGpxTrack track : tracksToHighlight) {
                for (IGpxTrackSegment segment : track.getSegments()) {
                    Path2D path = new Path2D.Double();
                    boolean first = true;
                    int count = 0;
                    for (WayPoint wp : segment.getWayPoints()) {
                        LatLon coor = wp.getCoor();
                        if (coor == null || !coor.isValid()) {
                            continue;
                        }
                        Point2D pt = mv.getPoint2D(coor);
                        if (first) {
                            path.moveTo(pt.getX(), pt.getY());
                            first = false;
                        } else {
                            path.lineTo(pt.getX(), pt.getY());
                        }
                        count++;
                    }
                    if (count >= 2) {
                        g2.setColor(HALO_COLOR);
                        g2.setStroke(haloStroke);
                        g2.draw(path);
                        g2.setColor(CORE_COLOR);
                        g2.setStroke(coreStroke);
                        g2.draw(path);
                    }
                }
            }
        } finally {
            g2.dispose();
        }
    }
}
