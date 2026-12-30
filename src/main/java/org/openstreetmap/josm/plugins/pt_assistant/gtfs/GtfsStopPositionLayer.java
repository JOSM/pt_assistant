// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.gpx.GpxConstants;
import org.openstreetmap.josm.data.gpx.GpxData;
import org.openstreetmap.josm.data.gpx.WayPoint;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.gui.layer.markerlayer.MarkerLayer;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopChangeAnalyzer.StopChangeRow;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheDb.GtfsStopRow;

/**
 * A marker layer with the positions that the GTFS feed gives for the stops of the stop changes, to compare with the
 * OSM stops, the aerial imagery and the street-level photos. It is never uploaded. Applying more rows adds their stops
 * to the same layer, as long as it is open.
 */
public final class GtfsStopPositionLayer {

    private static MarkerLayer current;
    private static final Map<String, WayPoint> SHOWN = new LinkedHashMap<>();

    private GtfsStopPositionLayer() {
        // utility class
    }

    /**
     * Shows the GTFS positions of the stops of {@code rows}, together with the ones shown before if that layer is
     * still open. Call on the event dispatch thread; the active layer stays as it is.
     *
     * @param rows the stop change rows
     */
    public static void show(Collection<StopChangeRow> rows) {
        List<WayPoint> points = waypoints(rows);
        if (points.isEmpty()) {
            return;
        }
        MainLayerManager layers = MainApplication.getLayerManager();
        if (current == null || !layers.containsLayer(current)) {
            SHOWN.clear();
        }
        for (WayPoint p : points) {
            SHOWN.put(p.getString(GpxConstants.GPX_SRC), p);
        }
        GpxData gpx = new GpxData();
        SHOWN.values().forEach(gpx::addWaypoint);
        Layer active = layers.getActiveLayer();
        MarkerLayer old = current;
        current = new MarkerLayer(gpx, tr("GTFS stop positions"), null, null);
        layers.addLayer(current);
        if (old != null && layers.containsLayer(old)) {
            layers.removeLayer(old);
        }
        if (active != null && layers.containsLayer(active)) {
            layers.setActiveLayer(active);
        }
    }

    /**
     * Returns one waypoint for each GTFS stop of {@code rows}, at the GTFS position, named after its ref and name.
     * {@link GpxConstants#GPX_SRC} holds the stop_id.
     */
    static List<WayPoint> waypoints(Collection<StopChangeRow> rows) {
        Map<String, WayPoint> out = new LinkedHashMap<>();
        for (StopChangeRow row : rows) {
            GtfsStopRow g = row.gtfsStop();
            if (g == null || g.stopId() == null || out.containsKey(g.stopId())
                || !Double.isFinite(g.lat()) || !Double.isFinite(g.lon())) {
                continue;
            }
            WayPoint wpt = new WayPoint(new LatLon(g.lat(), g.lon()));
            String ref = g.stopRef() == null ? "" : g.stopRef().trim();
            String name = g.normalizedName() == null ? "" : g.normalizedName().trim();
            wpt.put(GpxConstants.GPX_NAME, (ref + " " + name).trim());
            List<String> desc = new ArrayList<>();
            desc.add(tr("GTFS stop_id {0}", g.stopId()));
            if (g.routeRef() != null && !g.routeRef().isBlank()) {
                desc.add(tr("lines {0}", String.join(";", RouteRefs.numbers(g.routeRef()))));
            }
            if (Double.isFinite(row.distanceMeters())) {
                desc.add(tr("{0} m from OSM stop {1}", Math.round(row.distanceMeters()),
                    row.osmStop() == null ? "?" : row.osmStop().osmType() + row.osmStop().osmId()));
            }
            wpt.put(GpxConstants.GPX_DESC, String.join("; ", desc));
            wpt.put(GpxConstants.GPX_SRC, g.stopId());
            out.put(g.stopId(), wpt);
        }
        return new ArrayList<>(out.values());
    }
}
