// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.util.Collection;

import javax.swing.Timer;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.EastNorth;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;

/**
 * Where the routing helper offers choices: shows the green one (1 or A) close up, so that the mapper sees it, and then
 * zooms out step by step, so that the others and their surroundings come into view. How many steps and how fast is
 * set in the plugin's settings. Stops as soon as the mapper moves or zooms the map themselves, and when the helper
 * goes on to something else.
 */
final class GuidedZoom {

    private static Timer timer;

    private GuidedZoom() {
    }

    /** Returns whether the helper zooms in on the green choice, as the settings say. */
    static boolean enabled() {
        return PTAssistantPluginPreferences.ZOOM_ON_GREEN.get() && MainApplication.isDisplayingMapView()
            && MainApplication.getMap() != null;
    }

    /**
     * Zooms to the green choice, and then out, one step each interval, as many times as the settings say. Call on the
     * event dispatch thread.
     */
    static void start(Collection<? extends OsmPrimitive> green) {
        start(green, PTAssistantPluginPreferences.zoomOutSteps());
    }

    /**
     * Zooms to {@code green} and then out at most {@code maxSteps} steps (never more than the settings allow), so
     * that the zooming out always ends. 0 only zooms in.
     */
    static void start(Collection<? extends OsmPrimitive> green, int maxSteps) {
        cancel();
        AutoScaleAction.zoomTo(green);
        zoomOut(green, maxSteps);
    }

    /**
     * Zooms to the place where the green choice differs from another one, and then out like {@link #start(Collection)}.
     * The last step shows all of the green choice.
     */
    static void start(Bounds difference, Collection<? extends OsmPrimitive> green) {
        cancel();
        MainApplication.getMap().mapView.zoomTo(difference);
        zoomOut(green, PTAssistantPluginPreferences.zoomOutSteps());
    }

    private static void zoomOut(Collection<? extends OsmPrimitive> green, int maxSteps) {
        int steps = Math.min(maxSteps, PTAssistantPluginPreferences.zoomOutSteps());
        int interval = (int) Math.round(1000 * PTAssistantPluginPreferences.ZOOM_OUT_SECONDS.get());
        var map = MainApplication.getMap();
        if (steps <= 0 || interval <= 0 || map == null || map.mapView == null) {
            return;
        }
        MapView view = map.mapView;
        double[] scale = {view.getScale()};
        EastNorth[] centre = {view.getCenter()};
        int[] left = {steps};
        timer = new Timer(interval, null);
        timer.addActionListener(e -> {
            var currentMap = MainApplication.getMap();
            if (currentMap == null || currentMap.mapView != view
                || !unchanged(scale[0], centre[0], view.getScale(), view.getCenter()) || left[0]-- <= 0) {
                cancel();
                return;
            }
            view.zoomOut();
            if (left[0] == 0 && !isInView(view.getRealBounds(), green)) {
                AutoScaleAction.zoomTo(green);
            }
            scale[0] = view.getScale();
            centre[0] = view.getCenter();
            if (left[0] == 0) {
                cancel();
            }
        });
        timer.start();
    }

    /** Returns whether all of the ways can be seen. */
    static boolean isInView(Bounds view, Collection<? extends OsmPrimitive> ways) {
        return ways.stream().map(OsmPrimitive::getBBox).filter(BBox::isValid)
            .allMatch(box -> view.contains(box.getTopLeft()) && view.contains(box.getBottomRight()));
    }

    /** Stops zooming out; the map stays where it is. */
    static void cancel() {
        if (timer != null) {
            timer.stop();
            timer = null;
        }
    }

    /** Returns whether the map is where the zoom left it, give or take a pixel or two: the mapper has not moved it. */
    static boolean unchanged(double scaleBefore, EastNorth centreBefore, double scaleNow, EastNorth centreNow) {
        return Math.abs(scaleNow - scaleBefore) <= scaleBefore * 1e-6
            && centreBefore.distance(centreNow) <= 2 * scaleBefore;
    }
}
