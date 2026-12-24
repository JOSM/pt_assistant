// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.network.GtfsVariantRef;
import org.openstreetmap.josm.plugins.pt_assistant.network.StopVisit;
import org.openstreetmap.josm.plugins.pt_assistant.network.Trip;
import org.openstreetmap.josm.plugins.pt_assistant.network.TripLinker;

/**
 * Links OSM trips with the variants of a GTFS feed: a variant runs along a trip when its stops are consecutive stops
 * of the trip. A stop matches by {@code gtfs:stop_id}, or by the operator's reference key holding the stop's
 * {@link GtfsOperatorProfile#stopRef reference}, as everywhere else in the plugin.
 */
public final class GtfsTripLinker implements TripLinker {

    private final List<GtfsVariant> variants;
    private final Map<String, String> refByStopId = new HashMap<>();
    private final List<String> operatorRefKeys;

    /**
     * Creates a linker for the variants of a feed, with the stops they call at.
     *
     * @param variants the variants
     * @param stops the feed's stops by stop_id (at least those of the variants)
     * @param profile the operator profile of the feed: its stop reference key and how the references are made
     */
    public GtfsTripLinker(Collection<GtfsVariant> variants, Map<String, GtfsStop> stops, GtfsOperatorProfile profile) {
        this.variants = List.copyOf(variants);
        stops.forEach((id, stop) -> refByStopId.put(id, profile.stopRef(stop)));
        this.operatorRefKeys = profile.getOperatorRefKeys();
    }

    @Override
    public List<GtfsVariantRef> link(Trip trip) {
        List<Set<String>> visitKeys = new ArrayList<>();
        for (StopVisit v : trip.visits()) {
            Set<String> keys = new HashSet<>();
            addKeys(keys, v.stop().platform());
            addKeys(keys, v.stop().stopPosition());
            visitKeys.add(keys);
        }
        List<GtfsVariantRef> out = new ArrayList<>();
        for (GtfsVariant variant : variants) {
            List<String> ids = variant.getStopIds();
            if (ids.isEmpty() || ids.size() > visitKeys.size()) {
                continue;
            }
            for (int start = 0; start + ids.size() <= visitKeys.size(); start++) {
                if (matchesFrom(visitKeys, start, ids)) {
                    out.add(new GtfsVariantRef(variant.getRouteId(), variant.getShapeId(), variant.getHeadsign(),
                        variant.getTripCount(), start, start + ids.size() - 1));
                    break;
                }
            }
        }
        out.sort(Comparator.comparingInt((GtfsVariantRef r) -> r.toVisit() - r.fromVisit()).reversed()
            .thenComparing(Comparator.comparingInt(GtfsVariantRef::tripCount).reversed()));
        return out;
    }

    private boolean matchesFrom(List<Set<String>> visitKeys, int start, List<String> ids) {
        for (int j = 0; j < ids.size(); j++) {
            Set<String> keys = visitKeys.get(start + j);
            String id = ids.get(j);
            String ref = refByStopId.get(id);
            if (!keys.contains("id:" + id) && (ref == null || ref.isEmpty() || !keys.contains("ref:" + ref))) {
                return false;
            }
        }
        return true;
    }

    private void addKeys(Set<String> keys, OsmPrimitive p) {
        if (p == null) {
            return;
        }
        addValues(keys, "id:", p.get("gtfs:stop_id"));
        for (String key : operatorRefKeys) {
            addValues(keys, "ref:", p.get(key));
        }
    }

    private static void addValues(Set<String> keys, String prefix, String value) {
        if (value != null) {
            for (String v : value.split(";")) {
                if (!v.isBlank()) {
                    keys.add(prefix + v.trim());
                }
            }
        }
    }
}
