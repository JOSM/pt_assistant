// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/** The part of one GTFS line that a mapper saved as a reference. */
public record GtfsReferenceSnapshot(String feedId, String feedSource, GtfsOperatorProfile profile,
    GtfsLine line, Map<String, GtfsStop> stops, List<Entry> entries) {

    public GtfsReferenceSnapshot {
        Objects.requireNonNull(feedId);
        Objects.requireNonNull(feedSource);
        Objects.requireNonNull(profile);
        Objects.requireNonNull(line);
        entries = List.copyOf(entries);
        Map<String, GtfsStop> usedStops = new LinkedHashMap<>();
        for (Entry entry : entries) {
            for (String id : entry.variant().getStopIds()) {
                GtfsStop stop = stops.get(id);
                if (stop != null) {
                    usedStops.putIfAbsent(id, stop);
                }
            }
        }
        stops = Map.copyOf(usedStops);
    }

    /** The selected variant and its optional binding to an existing OSM route. */
    public record Entry(GtfsRoute route, GtfsVariant variant, List<String> tripIds, List<GtfsShapePoint> shape,
        String serviceSummary, long relationId) {

        public Entry {
            Objects.requireNonNull(route);
            Objects.requireNonNull(variant);
            tripIds = List.copyOf(tripIds);
            shape = shape.stream()
                .filter(point -> LatLon.isValidLat(point.getLat()) && LatLon.isValidLon(point.getLon()))
                .toList();
            serviceSummary = GtfsModels.safe(serviceSummary);
        }
    }
}
