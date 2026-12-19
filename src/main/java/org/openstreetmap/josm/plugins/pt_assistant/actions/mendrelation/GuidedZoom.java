// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import java.util.Collection;

import javax.swing.Timer;

import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.coor.EastNorth;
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
        start(green, PTAssistantPluginPreferences.ZOOM_OUT_STEPS.get());
    }

    /**
     * Zooms to {@code green} and then out at most {@code maxSteps} steps (never more than the settings allow), so
     * that the zooming out always ends. 0 only zooms in.
     */
    static void start(Collection<? extends OsmPrimitive> green, int maxSteps) {
        cancel();
        AutoScaleAction.zoomTo(green);
        int steps = Math.min(maxSteps, PTAssistantPluginPreferences.ZOOM_OUT_STEPS.get());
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
            scale[0] = view.getScale();
            centre[0] = view.getCenter();
            if (left[0] == 0) {
                cancel();
            }
        });
        timer.start();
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
