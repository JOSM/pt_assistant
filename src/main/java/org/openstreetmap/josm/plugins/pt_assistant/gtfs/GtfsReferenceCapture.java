// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.layer.Layer;
import org.openstreetmap.josm.gui.layer.MainLayerManager;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot.Entry;

/** Captures the selected feed rows and adds the reference to the current session. */
final class GtfsReferenceCapture {
    record Selection(GtfsRoute route, GtfsVariant variant, GtfsVariantSchedule schedule, long relationId) {
    }

    private GtfsReferenceCapture() {
    }

    static GtfsReferenceSnapshot capture(DuckDbGtfsFeed feed, String feedId, String feedSource,
        GtfsOperatorProfile profile, GtfsLine line, List<Selection> selections) throws SQLException {
        Set<String> stopIds = new LinkedHashSet<>();
        Set<String> shapeIds = new LinkedHashSet<>();
        for (Selection selection : selections) {
            GtfsVariant variant = selection.variant();
            stopIds.addAll(variant.getStopIds());
            if (!variant.getShapeId().isEmpty()) {
                shapeIds.add(variant.getShapeId());
            }
        }
        Map<String, GtfsStop> stops = feed.loadStops(stopIds);
        Map<String, List<GtfsShapePoint>> shapes = feed.loadShapes(shapeIds);
        Map<GtfsVariant, GtfsVariantSchedule> schedules = new LinkedHashMap<>();
        if (selections.stream().anyMatch(selection -> selection.schedule() == null)) {
            List<GtfsVariant> variants = selections.stream().map(Selection::variant).distinct().toList();
            List<GtfsVariantSchedule> calculated = feed.loadSchedules(line.getRouteIds(), variants);
            for (GtfsVariantSchedule schedule : calculated) {
                schedules.put(variants.get(schedule.getVariantIndex()), schedule);
            }
        }
        List<Entry> entries = new ArrayList<>();
        for (Selection selection : selections) {
            GtfsVariant variant = selection.variant();
            GtfsVariantSchedule schedule = selection.schedule();
            if (schedule == null) {
                schedule = schedules.get(variant);
            }
            entries.add(new Entry(selection.route(), variant, variant.getTripIds(),
                shapes.getOrDefault(variant.getShapeId(), List.of()), serviceSummary(schedule),
                Math.max(0, selection.relationId())));
        }
        return new GtfsReferenceSnapshot(feedId, feedSource, profile, line, stops, entries);
    }

    private static String serviceSummary(GtfsVariantSchedule schedule) {
        if (schedule == null) {
            return "";
        }
        List<String> details = new ArrayList<>();
        int dates = schedule.getActiveDates();
        details.add(trn("{0} active date", "{0} active dates", dates, dates));
        if (!schedule.getExactDates().isEmpty()) {
            details.add(String.join(", ", schedule.getExactDates().stream().map(Object::toString).toList()));
        }
        if (!schedule.getOpeningHours().isBlank()) {
            details.add(tr("Opening hours: {0}", schedule.getOpeningHours()));
        }
        if (!schedule.getInterval().isBlank()) {
            details.add(tr("Interval: {0}", schedule.getInterval()));
        }
        if (!schedule.getDuration().isBlank()) {
            details.add(tr("Typical trip duration: {0}", schedule.getDuration()));
        }
        return String.join("\n", details);
    }

    static GtfsReferenceLayer addLayer(GtfsReferenceSnapshot captured) {
        MainLayerManager layers = MainApplication.getLayerManager();
        for (GtfsReferenceLayer layer : layers.getLayersOfType(GtfsReferenceLayer.class)) {
            GtfsReferenceSnapshot current = layer.snapshot();
            if (current.feedId().equals(captured.feedId())
                && current.line().getLineId().equals(captured.line().getLineId())
                && current.line().getNetwork().equals(captured.line().getNetwork())
                && current.line().getOsmRouteType().equals(captured.line().getOsmRouteType())
                && sameProfile(current.profile(), captured.profile())) {
                layer.replaceSnapshot(merge(current, captured));
                return layer;
            }
        }
        Layer active = layers.getActiveLayer();
        GtfsReferenceLayer layer = new GtfsReferenceLayer(captured);
        layers.addLayer(layer);
        if (active != null && layers.getActiveLayer() == layer) {
            layers.setActiveLayer(active);
        }
        return layer;
    }

    /** Writing a profile out takes long, so this comes after what is quick to compare. */
    private static boolean sameProfile(GtfsOperatorProfile first, GtfsOperatorProfile second) {
        return first == second || first.toJsonString().equals(second.toJsonString());
    }

    private static GtfsReferenceSnapshot merge(GtfsReferenceSnapshot current, GtfsReferenceSnapshot captured) {
        List<Entry> entries = new ArrayList<>(current.entries());
        Set<Long> rebound = new LinkedHashSet<>();
        for (Entry entry : captured.entries()) {
            if (entry.relationId() > 0) {
                rebound.add(entry.relationId());
            }
        }
        entries.replaceAll(entry -> rebound.contains(entry.relationId())
            ? new Entry(entry.route(), entry.variant(), entry.tripIds(), entry.shape(), entry.serviceSummary(), 0)
            : entry);
        for (Entry entry : captured.entries()) {
            boolean alreadyBound = entries.stream().anyMatch(existing ->
                sameVariant(existing, entry) && existing.relationId() > 0);
            if (entry.relationId() == 0 && alreadyBound) {
                continue;
            }
            entries.removeIf(existing -> sameVariant(existing, entry)
                && (existing.relationId() == 0 || existing.relationId() == entry.relationId()));
            entries.add(entry);
        }
        Map<String, GtfsStop> stops = new LinkedHashMap<>(current.stops());
        stops.putAll(captured.stops());
        return new GtfsReferenceSnapshot(current.feedId(), current.feedSource(), current.profile(), current.line(),
            stops, entries);
    }

    private static boolean sameVariant(Entry first, Entry second) {
        GtfsVariant left = first.variant();
        GtfsVariant right = second.variant();
        return left.getRouteId().equals(right.getRouteId())
            && left.getStopIds().equals(right.getStopIds()) && left.getShapeId().equals(right.getShapeId());
    }
}
