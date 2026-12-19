// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.osm.BBox;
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

    private static final String PREF_FALSE_POSITIVE_BBOXES = "pt_assistant.gpx.false_positive_bboxes";

    private GpxItineraryChecker() {
    }

    public static boolean isFalsePositive(String trackName, Way way) {
        if (trackName == null || trackName.isBlank() || way == null) {
            return false;
        }
        BBox wayBox = way.getBBox();
        if (!wayBox.isValid()) {
            return false;
        }
        String prefix = trackName.trim() + "|";
        for (String entry : Config.getPref().getList(PREF_FALSE_POSITIVE_BBOXES, new ArrayList<>())) {
            if (!entry.startsWith(prefix)) {
                continue;
            }
            BBox fpBox = parseBBox(entry.substring(prefix.length()));
            if (fpBox != null && fpBox.intersects(wayBox)) {
                return true;
            }
        }
        return false;
    }

    public static void markFalsePositives(String trackName, Collection<Way> ways) {
        String key = buildFalsePositiveEntry(trackName, ways);
        if (key == null) {
            return;
        }
        List<String> current = new ArrayList<>(Config.getPref().getList(PREF_FALSE_POSITIVE_BBOXES, new ArrayList<>()));
        if (!current.contains(key)) {
            current.add(key);
            Config.getPref().putList(PREF_FALSE_POSITIVE_BBOXES, current);
        }
    }

    private static String buildFalsePositiveEntry(String trackName, Collection<Way> ways) {
        if (trackName == null || trackName.isBlank() || ways == null || ways.isEmpty()) {
            return null;
        }
        BBox combined = new BBox();
        for (Way w : ways) {
            if (w != null && w.getBBox().isValid()) {
                combined.add(w.getBBox());
            }
        }
        if (!combined.isValid()) {
            return null;
        }
        double pad = 0.0001; // ~10 m padding so split/redrawn ways stay covered
        return trackName.trim() + "|" + String.format(Locale.ROOT, "%.6f,%.6f,%.6f,%.6f",
            combined.getBottomRightLat() - pad,
            combined.getTopLeftLon() - pad,
            combined.getTopLeftLat() + pad,
            combined.getBottomRightLon() + pad);
    }

    private static BBox parseBBox(String raw) {
        String[] parts = raw.split(",");
        if (parts.length != 4) {
            return null;
        }
        try {
            double minLat = Double.parseDouble(parts[0]);
            double minLon = Double.parseDouble(parts[1]);
            double maxLat = Double.parseDouble(parts[2]);
            double maxLon = Double.parseDouble(parts[3]);
            return new BBox(minLon, minLat, maxLon, maxLat);
        } catch (NumberFormatException ignored) {
            return null;
        }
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

    private static List<TestError> checkTrack(Test test, Relation relation, TrackEntry matchedTrack, boolean checkStops) {
        ComparisonResult res = GpxRouteComparison.compareToTrack(
            ComposedBusRoutes.buildAllPtRoutes(List.of(relation)),
            matchedTrack,
            GpxRouteComparison.DEFAULT_WAY_THRESHOLD_METRES,
            GpxRouteComparison.DEFAULT_STOP_THRESHOLD_METRES
        );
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
                .message(trn("PT: Route itinerary diverges from GPX track ''{0}'' (max {1} m, {2} way)",
                    "PT: Route itinerary diverges from GPX track ''{0}'' (max {1} m, {2} ways)",
                    activeDiverging.size(),
                    matchedTrack.name(),
                    String.format(Locale.ROOT, "%.0f", res.maxDeviationMetres()),
                    activeDiverging.size()))
                .primitives(primitives)
                .highlight(activeDiverging)
                .fix(() -> new MarkGpxFalsePositiveCommand(trackName, waysToMark))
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
            String key = buildFalsePositiveEntry(trackName, ways);
            if (key == null) {
                return;
            }
            List<String> current = new ArrayList<>(Config.getPref().getList(PREF_FALSE_POSITIVE_BBOXES, new ArrayList<>()));
            current.remove(key);
            Config.getPref().putList(PREF_FALSE_POSITIVE_BBOXES, current);
        }

        @Override
        public String getDescriptionText() {
            return tr("Mark GPX divergence area on track ''{0}'' as false positive", trackName);
        }

        @Override
        public void fillModifiedData(Collection<OsmPrimitive> modified, Collection<OsmPrimitive> deleted,
                Collection<OsmPrimitive> added) {
            // Preference-only command; no OSM data modified.
        }
    }
}
