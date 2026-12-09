// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.ComparisonResult;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.StopIssue;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.spi.preferences.Config;

/**
 * Validator check that compares a PTv2 route relation's itinerary against a loaded
 * GPX layer when the relation explicitly references that GPX track via tags
 * ({@code gtfs:shape_id} or {@code converted_by}).
 */
public final class GpxItineraryChecker {

    private static final String PREF_FALSE_POSITIVES = "pt_assistant.gpx.false_positives";

    private GpxItineraryChecker() {
    }

    public static boolean isFalsePositive(String trackName, Way way) {
        if (trackName == null || trackName.isBlank() || way == null || way.getUniqueId() <= 0) {
            return false;
        }
        String key = trackName.trim() + "|" + way.getUniqueId();
        return new HashSet<>(Config.getPref().getList(PREF_FALSE_POSITIVES, List.of())).contains(key);
    }

    public static void markFalsePositives(String trackName, Collection<Way> ways) {
        if (trackName == null || trackName.isBlank() || ways == null || ways.isEmpty()) {
            return;
        }
        List<String> current = new ArrayList<>(Config.getPref().getList(PREF_FALSE_POSITIVES, List.of()));
        Set<String> existing = new HashSet<>(current);
        String prefix = trackName.trim() + "|";
        for (Way w : ways) {
            if (w != null && w.getUniqueId() > 0) {
                String key = prefix + w.getUniqueId();
                if (existing.add(key)) {
                    current.add(key);
                }
            }
        }
        Config.getPref().putList(PREF_FALSE_POSITIVES, current);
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
        List<TestError> errors = new ArrayList<>();
        if (relation == null || loadedTracks == null || loadedTracks.isEmpty()) {
            return errors;
        }
        TrackEntry matchedTrack = GpxRouteComparison.findTagMatchedTrack(relation, loadedTracks);
        if (matchedTrack == null) {
            return errors;
        }

        List<ComparisonResult> results = GpxRouteComparison.compare(
            ComposedBusRoutes.buildAllPtRoutes(List.of(relation)),
            List.of(matchedTrack),
            GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES,
            GpxRouteComparison.DEFAULT_STOP_THRESHOLD_METRES
        );
        if (results.isEmpty()) {
            return errors;
        }

        ComparisonResult res = results.get(0);
        if (res.reversed()) {
            errors.add(TestError.builder(test, Severity.WARNING,
                    PTAssistantValidatorTest.ERROR_CODE_GPX_ITINERARY_REVERSED)
                .message(tr("PT: Route itinerary is reversed compared to GPX track ''{0}''", matchedTrack.name()))
                .primitives(relation)
                .build());
        }

        List<Way> activeDiverging = new ArrayList<>();
        for (Way w : res.divergingWays()) {
            if (!isFalsePositive(matchedTrack.name(), w)) {
                activeDiverging.add(w);
            }
        }

        if (!activeDiverging.isEmpty()) {
            List<OsmPrimitive> primitives = new ArrayList<>(1 + activeDiverging.size());
            primitives.add(relation);
            primitives.addAll(activeDiverging);
            final String trackName = matchedTrack.name();
            final List<Way> waysToMark = List.copyOf(activeDiverging);
            errors.add(TestError.builder(test, Severity.WARNING,
                    PTAssistantValidatorTest.ERROR_CODE_GPX_ITINERARY_DIVERGENCE)
                .message(tr("PT: Route itinerary diverges from GPX track ''{0}'' (max {1} m, {2} way(s))",
                    matchedTrack.name(),
                    String.format(Locale.ROOT, "%.0f", res.maxDeviationMetres()),
                    activeDiverging.size()))
                .primitives(primitives)
                .highlight(activeDiverging)
                .fix(() -> new MarkGpxFalsePositiveCommand(trackName, waysToMark))
                .build());
        }

        if (!res.stopIssues().isEmpty()) {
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
                .message(tr("PT: {0} stop(s) deviate from or are out of order along GPX track ''{1}''",
                    res.stopIssues().size(), matchedTrack.name()))
                .primitives(primitives)
                .highlight(badStops)
                .build());
        }
        return errors;
    }

    private static final class MarkGpxFalsePositiveCommand extends Command {
        private final String trackName;
        private final List<Way> ways;

        MarkGpxFalsePositiveCommand(String trackName, List<Way> ways) {
            super(ways.isEmpty() ? null : ways.get(0).getDataSet());
            this.trackName = trackName;
            this.ways = ways;
        }

        @Override
        public boolean executeCommand() {
            markFalsePositives(trackName, ways);
            return true;
        }

        @Override
        public void undoCommand() {
            List<String> current = new ArrayList<>(Config.getPref().getList(PREF_FALSE_POSITIVES, List.of()));
            String prefix = trackName.trim() + "|";
            for (Way w : ways) {
                current.remove(prefix + w.getUniqueId());
            }
            Config.getPref().putList(PREF_FALSE_POSITIVES, current);
        }

        @Override
        public String getDescriptionText() {
            return tr("Mark {0} way(s) on GPX track ''{1}'' as false positive", ways.size(), trackName);
        }

        @Override
        public void fillModifiedData(Collection<OsmPrimitive> modified, Collection<OsmPrimitive> deleted,
                Collection<OsmPrimitive> added) {
            // Preference-only command; no OSM data modified.
        }
    }
}
