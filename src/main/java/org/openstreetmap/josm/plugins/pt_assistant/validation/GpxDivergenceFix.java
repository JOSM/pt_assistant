// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.swing.Timer;

import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.util.GuiHelper;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.GpxPlaceQuestion;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxImpreciseAreas;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxImpreciseAreas.Area;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.ComparisonResult;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.OffPoint;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantLayerManager;

/**
 * Shows the places where a route runs beside its GPX track one by one, and asks for each whether the track or the
 * route is wrong. Only used on the event dispatch thread, except for {@link #places} and {@link #ask}.
 */
final class GpxDivergenceFix {

    /** A stretch of connected roads where a route runs beside its track, and the points where it does. */
    record Place(List<Way> ways, List<OffPoint> points) {
        double metres() {
            return points.stream().mapToDouble(OffPoint::metres).max().orElse(0);
        }
    }

    /** The routes to ask about, with their tracks. */
    private static final Map<Relation, TrackEntry> WAITING = new LinkedHashMap<>();
    /** The roads of the current route for which the mapper said that the route is wrong. */
    private static final Set<Way> LEFT = new HashSet<>();
    private static int answered;
    /** Takes the open question off the map; null if there is none. */
    private static Runnable open;
    /** The validator takes the error off its list after the fix; the question comes when that is done. */
    private static final Timer TIMER = new Timer(FixDisplay.DELAY_MS, event -> start());

    static {
        TIMER.setRepeats(false);
    }

    private GpxDivergenceFix() {
    }

    /**
     * Finds the places where a route runs beside its track and that are in no area where the track is imprecise.
     *
     * @param result the comparison of the route with the track
     * @param areas the areas
     */
    static List<Place> places(ComparisonResult result, Collection<Area> areas) {
        Map<Way, List<OffPoint>> off = new LinkedHashMap<>();
        result.offPoints().forEach((way, points) -> {
            List<OffPoint> left = points.stream()
                .filter(point -> areas.stream().noneMatch(area -> area.covers(result.track(), point))).toList();
            if (!left.isEmpty()) {
                off.put(way, left);
            }
        });
        List<Place> places = new ArrayList<>();
        Set<Way> todo = new LinkedHashSet<>(off.keySet());
        while (!todo.isEmpty()) {
            Set<Way> stretch = new HashSet<>();
            Set<Node> nodes = new HashSet<>();
            Way next = todo.iterator().next();
            while (next != null) {
                todo.remove(next);
                stretch.add(next);
                nodes.addAll(next.getNodes());
                next = todo.stream().filter(way -> way.getNodes().stream().anyMatch(nodes::contains)).findFirst()
                    .orElse(null);
            }
            List<Way> ways = off.keySet().stream().filter(stretch::contains).toList();
            places.add(new Place(ways, ways.stream().flatMap(way -> off.get(way).stream()).toList()));
        }
        return places;
    }

    /** Asks about the places of a route, after those of the routes that are already waiting. */
    static void ask(Relation route, TrackEntry track) {
        GuiHelper.runInEDT(() -> {
            WAITING.put(route, track);
            TIMER.restart();
        });
    }

    private static void start() {
        // the warnings stay until the mapper has said what is wrong
        checkAgain();
        if (open == null) {
            SegmentChecker.closeChoice();
            BusAccessFix.close();
            next();
        }
    }

    /** Takes the open question off the map and forgets the routes that wait. */
    static void close() {
        Runnable close = open;
        forgetRoute();
        WAITING.clear();
        if (close != null && MainApplication.getMap() != null) {
            close.run();
        }
    }

    private static void forgetRoute() {
        open = null;
        LEFT.clear();
        answered = 0;
    }

    private static void next() {
        open = null;
        while (!WAITING.isEmpty() && MainApplication.isDisplayingMapView()) {
            Relation route = WAITING.keySet().iterator().next();
            TrackEntry track = WAITING.get(route);
            // the route can have been edited while the question about the place before was open
            List<Place> places = new ArrayList<>(FixDisplay.layerOf(route) == null || !route.isUsable() ? List.of()
                : GpxItineraryChecker.places(route, track));
            places.removeIf(place -> LEFT.containsAll(place.ways()));
            if (!places.isEmpty()) {
                show(route, track, places.get(0), places.size());
                return;
            }
            WAITING.remove(route);
            forgetRoute();
        }
        WAITING.clear();
        forgetRoute();
    }

    private static void show(Relation route, TrackEntry track, Place place, int left) {
        MainApplication.getLayerManager().setActiveLayer(FixDisplay.layerOf(route));
        PTAssistantLayerManager.PTLM.getLayer().repaint(route);
        route.getDataSet().setSelected(place.ways());
        open = GpxPlaceQuestion.show(track, place.ways(), place.points(), answered + 1, answered + left,
            new GpxPlaceQuestion.Answers(wholeFeed -> {
                answered++;
                GpxImpreciseAreas.add(track, wholeFeed, place.points());
                checkAgain();
                next();
            }, () -> {
                answered++;
                LEFT.addAll(place.ways());
                next();
            }, () -> {
                WAITING.clear();
                forgetRoute();
            }));
    }

    /**
     * Checks all routes again that have this warning, as an area can be for their tracks too, and those that wait, as
     * JOSM took their warnings off the list when the fix was done.
     */
    private static void checkAgain() {
        List<GtfsReferenceChecker.Reference> references = GtfsReferenceChecker.collectLoadedReferences();
        List<TrackEntry> tracks = GpxItineraryChecker.collectLoadedGpxTracks();
        for (OsmDataLayer layer : MainApplication.getLayerManager().getLayersOfType(OsmDataLayer.class)) {
            List<Relation> waiting = WAITING.keySet().stream().filter(route -> route.getDataSet() == layer.data).toList();
            if (checkAgain(layer.validationErrors, waiting, references, tracks)) {
                OnewayValidationReevaluator.refreshValidatorPane(layer);
            }
        }
    }

    /**
     * Replaces the warnings by what the check finds now.
     *
     * @param errors the errors of a layer
     * @param more routes to check even if they have no such warning in the list
     * @param references the loaded GTFS references
     * @param tracks the loaded GPX tracks
     * @return whether there was anything to check
     */
    static boolean checkAgain(List<TestError> errors, Collection<Relation> more,
            List<GtfsReferenceChecker.Reference> references, List<TrackEntry> tracks) {
        Set<Relation> routes = new LinkedHashSet<>(more);
        errors.stream().filter(GpxDivergenceFix::isDivergence)
            .forEach(error -> routes.add((Relation) error.getPrimitives().iterator().next()));
        if (routes.isEmpty()) {
            return false;
        }
        errors.removeIf(GpxDivergenceFix::isDivergence);
        PTAssistantValidatorTest test = new PTAssistantValidatorTest();
        for (Relation route : routes) {
            if (route.isUsable()) {
                GpxItineraryChecker.checkGeometry(test, route, references, tracks).stream()
                    .filter(GpxDivergenceFix::isDivergence).forEach(error -> {
                        error.updateIgnored();
                        errors.add(error);
                    });
            }
        }
        return true;
    }

    private static boolean isDivergence(TestError error) {
        return error.getCode() == PTAssistantValidatorTest.ERROR_CODE_GPX_ITINERARY_DIVERGENCE;
    }
}
