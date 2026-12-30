// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxImpreciseAreas;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.ComparisonResult;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.StopIssue;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.validation.GpxDivergenceFix.Place;

/**
 * Validator check that compares a PTv2 route relation's itinerary against a loaded
 * GPX layer when the relation explicitly references that GPX track via tags
 * ({@code gtfs:shape_id} or {@code converted_by}).
 */
public final class GpxItineraryChecker {

    private GpxItineraryChecker() {
    }

    public static List<TrackEntry> collectLoadedGpxTracks() {
        List<TrackEntry> tracks = new ArrayList<>();
        try {
            if (MainApplication.getLayerManager() == null) {
                return tracks;
            }
            for (GpxLayer layer : MainApplication.getLayerManager().getLayersOfType(GpxLayer.class)) {
                tracks.addAll(GpxRouteComparison.extractTracks(layer.data, layer.getName()));
            }
        } catch (Throwable ignored) {
            // Headless unit test environments may not have a LayerManager.
        }
        return tracks;
    }

    public static List<TestError> checkRelation(Test test, Relation relation, List<TrackEntry> loadedTracks) {
        TrackEntry matchedTrack = GpxRouteComparison.findTagMatchedTrack(relation, loadedTracks);
        return matchedTrack == null ? List.of() : checkTrack(test, relation, matchedTrack, true);
    }

    static List<TestError> checkReferenceTrack(Test test, Relation relation, TrackEntry track) {
        return checkTrack(test, relation, track, false);
    }

    /**
     * Compares a route with the track that is its reference: that of its GTFS reference, or else the loaded GPX track
     * that its tags name.
     */
    static List<TestError> checkGeometry(Test test, Relation relation, List<GtfsReferenceChecker.Reference> references,
            List<TrackEntry> loadedTracks) {
        List<TestError> errors = new ArrayList<>();
        if (!GtfsReferenceChecker.checkRelation(test, relation, references, errors)) {
            errors.addAll(checkRelation(test, relation, loadedTracks));
        }
        return errors;
    }

    /** Finds the places where a route runs beside the track now. */
    static List<Place> places(Relation relation, TrackEntry track) {
        ComparisonResult result = compare(relation, track);
        return result == null ? List.of() : GpxDivergenceFix.places(result, GpxImpreciseAreas.list());
    }

    private static ComparisonResult compare(Relation relation, TrackEntry track) {
        return GpxRouteComparison.compareToTrack(
            ComposedBusRoutes.buildAllPtRoutes(List.of(relation)),
            track,
            GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES,
            GpxRouteComparison.DEFAULT_STOP_THRESHOLD_METRES
        );
    }

    private static List<TestError> checkTrack(Test test, Relation relation, TrackEntry matchedTrack, boolean checkStops) {
        ComparisonResult res = compare(relation, matchedTrack);
        if (res == null) {
            return List.of();
        }

        List<TestError> errors = new ArrayList<>();
        if (res.reversed()) {
            errors.add(TestError.builder(test, Severity.WARNING,
                    PTAssistantValidatorTest.ERROR_CODE_GPX_ITINERARY_REVERSED)
                .message(tr("PT: Route itinerary is reversed compared to GPX track ''{0}''", matchedTrack.name()))
                .primitives(relation)
                .build());
        }

        List<Place> places = GpxDivergenceFix.places(res, GpxImpreciseAreas.list());
        if (!places.isEmpty()) {
            List<Way> diverging = places.stream().flatMap(place -> place.ways().stream()).toList();
            List<OsmPrimitive> primitives = new ArrayList<>(1 + diverging.size());
            primitives.add(relation);
            primitives.addAll(diverging);
            errors.add(TestError.builder(test, Severity.WARNING,
                    PTAssistantValidatorTest.ERROR_CODE_GPX_ITINERARY_DIVERGENCE)
                .message(trn("PT: Route itinerary diverges from GPX track ''{0}'' (max {1} m, {2} way)",
                    "PT: Route itinerary diverges from GPX track ''{0}'' (max {1} m, {2} ways)",
                    diverging.size(),
                    matchedTrack.name(),
                    String.format(Locale.ROOT, "%.0f", places.stream().mapToDouble(Place::metres).max().orElse(0)),
                    diverging.size()))
                .primitives(primitives)
                .highlight(diverging)
                .fix(() -> {
                    GpxDivergenceFix.ask(relation, matchedTrack);
                    return null;
                })
                .build());
        }

        if (checkStops && !res.stopIssues().isEmpty()) {
            List<OsmPrimitive> primitives = new ArrayList<>(1 + res.stopIssues().size());
            List<OsmPrimitive> badStops = new ArrayList<>(res.stopIssues().size());
            primitives.add(relation);
            for (StopIssue issue : res.stopIssues()) {
                if (issue.stop() != null) {
                    primitives.add(issue.stop());
                    badStops.add(issue.stop());
                }
            }
            errors.add(TestError.builder(test, Severity.OTHER,
                    PTAssistantValidatorTest.ERROR_CODE_GPX_STOP_MISMATCH)
                .message(trn("PT: {0} stop deviates from or is out of order along GPX track ''{1}''",
                    "PT: {0} stops deviate from or are out of order along GPX track ''{1}''",
                    res.stopIssues().size(), res.stopIssues().size(), matchedTrack.name()))
                .primitives(primitives)
                .highlight(badStops)
                .build());
        }
        return errors;
    }
}
