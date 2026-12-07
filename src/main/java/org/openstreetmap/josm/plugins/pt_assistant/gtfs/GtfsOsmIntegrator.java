// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;

/**
 * Links GTFS stops and route variants to OSM primitives in a JOSM {@link DataSet}
 * and builds undoable JOSM {@link Command}s to create or update PTv2 route relations.
 */
public final class GtfsOsmIntegrator {

    private static final String[] STOP_REF_KEYS = {"gtfs:stop_id", "ref:De_Lijn", "ref:IFOPT", "local_ref", "ref"};
    private static final double MAX_SPATIAL_MATCH_METERS = 35.0;

    private GtfsOsmIntegrator() {
    }

    public static boolean isOsmPlatform(OsmPrimitive p) {
        if (p == null || p.isDeleted() || p.isIncomplete()) {
            return false;
        }
        String pt = p.get("public_transport");
        if ("stop_position".equals(pt)) {
            return false;
        }
        if ("platform".equals(pt) || "bus_stop".equals(p.get("highway"))) {
            return true;
        }
        String railway = p.get("railway");
        return "tram_stop".equals(railway) || "platform".equals(railway);
    }

    public static Map<String, List<OsmPrimitive>> indexPlatformsByRef(DataSet dataSet) {
        return indexPlatformsByRef(dataSet, GtfsOperatorProfile.GENERIC);
    }

    public static Map<String, List<OsmPrimitive>> indexPlatformsByRef(DataSet dataSet, GtfsOperatorProfile profile) {
        Map<String, List<OsmPrimitive>> index = new HashMap<>();
        if (dataSet == null) {
            return index;
        }
        List<String> refKeys = profile != null ? profile.getStopRefKeys() : List.of(STOP_REF_KEYS);
        for (OsmPrimitive p : dataSet.allNonDeletedPrimitives()) {
            if (!isOsmPlatform(p)) {
                continue;
            }
            for (String key : refKeys) {
                String raw = p.get(key);
                if (raw == null || raw.isBlank()) {
                    continue;
                }
                for (String part : raw.split(";")) {
                    String trimmed = part.trim();
                    if (!trimmed.isEmpty()) {
                        index.computeIfAbsent(trimmed, k -> new ArrayList<>()).add(p);
                    }
                }
            }
        }
        return index;
    }

    public static OsmPrimitive findMatchingPlatform(
        GtfsStop stop,
        Map<String, List<OsmPrimitive>> platformsByRef,
        DataSet dataSet
    ) {
        if (stop == null) {
            return null;
        }
        List<OsmPrimitive> candidates = new ArrayList<>();
        if (!stop.getStopId().isEmpty()) {
            List<OsmPrimitive> byId = platformsByRef.get(stop.getStopId());
            if (byId != null) {
                candidates.addAll(byId);
            }
        }
        String ref = stop.getEffectiveRef();
        if (!ref.isEmpty()) {
            List<OsmPrimitive> byRef = platformsByRef.get(ref);
            if (byRef != null) {
                candidates.addAll(byRef);
            }
        }
        if (!candidates.isEmpty()) {
            return closestPrimitive(stop, candidates);
        }

        // Spatial fallback within 35 meters if no ref tag matched.
        if (dataSet != null && stop.hasValidCoords()) {
            LatLon target = new LatLon(stop.getLat(), stop.getLon());
            OsmPrimitive best = null;
            double bestDist = MAX_SPATIAL_MATCH_METERS;
            for (OsmPrimitive p : dataSet.allNonDeletedPrimitives()) {
                if (!isOsmPlatform(p)) {
                    continue;
                }
                LatLon center = primitiveCenter(p);
                if (center == null) {
                    continue;
                }
                double dist = target.greatCircleDistance(center);
                if (dist < bestDist) {
                    bestDist = dist;
                    best = p;
                }
            }
            return best;
        }
        return null;
    }

    public static List<PlatformKey> resolveVariantPlatformKeys(
        GtfsVariant variant,
        Map<String, GtfsStop> stops,
        Map<String, List<OsmPrimitive>> platformsByRef,
        DataSet dataSet
    ) {
        List<PlatformKey> keys = new ArrayList<>();
        String prevStopId = null;
        for (String stopId : variant.getStopIds()) {
            if (stopId.equals(prevStopId)) {
                continue;
            }
            prevStopId = stopId;
            OsmPrimitive matched = findMatchingPlatform(stops.get(stopId), platformsByRef, dataSet);
            if (matched != null && matched.getUniqueId() != 0) {
                keys.add(new PlatformKey(matched.getType(), matched.getUniqueId()));
            }
        }
        return keys;
    }

    public static List<Relation> findCandidateRouteRelations(DataSet dataSet) {
        List<Relation> relations = new ArrayList<>();
        if (dataSet == null) {
            return relations;
        }
        for (Relation r : dataSet.getRelations()) {
            if (!r.isDeleted() && !r.isIncomplete() && "route".equals(r.get("type"))) {
                relations.add(r);
            }
        }
        return relations;
    }

    /**
     * Builds an undoable {@link Command} that creates or updates an OSM route relation for the given GTFS variant.
     */
    public static Command buildApplyVariantCommand(
        DataSet dataSet,
        GtfsRoute route,
        GtfsVariant variant,
        GtfsVariantSchedule schedule,
        Map<String, GtfsStop> stops,
        Relation existingMatch,
        boolean createMissingStopNodes
    ) {
        return buildApplyVariantCommand(
            dataSet, route, variant, schedule, stops, existingMatch, createMissingStopNodes,
            GtfsOperatorProfile.GENERIC
        );
    }

    public static Command buildApplyVariantCommand(
        DataSet dataSet,
        GtfsRoute route,
        GtfsVariant variant,
        GtfsVariantSchedule schedule,
        Map<String, GtfsStop> stops,
        Relation existingMatch,
        boolean createMissingStopNodes,
        GtfsOperatorProfile profile
    ) {
        GtfsOperatorProfile activeProfile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        Map<String, List<OsmPrimitive>> platformsByRef = indexPlatformsByRef(dataSet, activeProfile);
        Map<String, Node> createdPlaceholders = new LinkedHashMap<>();
        List<Command> commands = new ArrayList<>();
        List<RelationMember> platformMembers = new ArrayList<>();

        String mode = route.getOsmRouteType();
        String prevStopId = null;
        for (String stopId : variant.getStopIds()) {
            if (stopId.equals(prevStopId)) {
                continue;
            }
            prevStopId = stopId;
            GtfsStop stop = stops.get(stopId);
            OsmPrimitive platform = findMatchingPlatform(stop, platformsByRef, dataSet);
            if (platform == null && createMissingStopNodes && stop != null && stop.hasValidCoords()) {
                Node placeholder = createdPlaceholders.computeIfAbsent(stopId, k -> {
                    Node n = new Node(new LatLon(stop.getLat(), stop.getLon()));
                    n.put("public_transport", "platform");
                    n.put(mode, "yes");
                    String normalizedName = activeProfile.normalizeStopName(stop.getStopName());
                    if (!normalizedName.isEmpty()) {
                        n.put("name", normalizedName);
                    }
                    if (!stop.getEffectiveRef().isEmpty()) {
                        if (!activeProfile.getOperatorRefKey().isEmpty()) {
                            n.put(activeProfile.getOperatorRefKey(), stop.getEffectiveRef());
                        } else {
                            n.put("ref", stop.getEffectiveRef());
                        }
                    }
                    n.put("gtfs:stop_id", stop.getStopId());
                    n.put("fixme", "Position from GTFS; verify in OpenStreetMap");
                    commands.add(new AddCommand(dataSet, n));
                    return n;
                });
                platform = placeholder;
            }
            if (platform != null) {
                platformMembers.add(new RelationMember("platform", platform));
            }
        }

        String fromName = "";
        String toName = "";
        if (!variant.getStopIds().isEmpty()) {
            GtfsStop first = stops.get(variant.getStopIds().get(0));
            GtfsStop last = stops.get(variant.getStopIds().get(variant.getStopIds().size() - 1));
            if (first != null) {
                fromName = activeProfile.normalizeStopName(first.getStopName());
            }
            if (last != null) {
                toName = activeProfile.normalizeStopName(last.getStopName());
            }
        }
        if (toName.isEmpty()) {
            toName = activeProfile.normalizeStopName(variant.getHeadsign());
        }

        Relation target = existingMatch != null ? new Relation(existingMatch) : new Relation();
        target.put("type", "route");
        target.put("route", mode);
        target.put("public_transport:version", "2");
        if (!activeProfile.getOperatorTag().isEmpty()) {
            target.put("operator", activeProfile.getOperatorTag());
        }
        String lineId = activeProfile.resolveLineId(variant.getRouteId());
        if (!lineId.isEmpty() && !activeProfile.getOperatorRefKey().isEmpty()) {
            target.put(activeProfile.getOperatorRefKey(), lineId);
        }
        String network = activeProfile.resolveNetwork(lineId);
        if (!network.isEmpty() && (target.get("network") == null || target.get("network").isBlank())) {
            target.put("network", network);
        }
        if (!route.getShortName().isEmpty()) {
            target.put("ref", route.getShortName());
        }
        if (!fromName.isEmpty()) {
            target.put("from", fromName);
        }
        if (!toName.isEmpty()) {
            target.put("to", toName);
        }
        if (!route.getShortName().isEmpty() && !fromName.isEmpty() && !toName.isEmpty()) {
            target.put("name", GtfsModels.capitalize(mode) + " " + route.getShortName() + ": " + fromName + " => " + toName);
        }
        target.put("gtfs:route_id", variant.getRouteId());
        if (!variant.getShapeId().isEmpty()) {
            target.put("gtfs:shape_id", variant.getShapeId());
        }
        if (!route.getColor().isEmpty()) {
            String c = route.getColor();
            target.put("colour", c.startsWith("#") ? c : "#" + c);
        }
        if (schedule != null && !schedule.getOpeningHours().isEmpty()) {
            target.put("opening_hours", schedule.getOpeningHours());
        }

        List<RelationMember> newMembers = new ArrayList<>(platformMembers);
        if (existingMatch != null) {
            for (RelationMember m : existingMatch.getMembers()) {
                String role = m.getRole() == null ? "" : m.getRole();
                if (m.isWay() && !role.startsWith("platform") && !role.startsWith("stop")) {
                    newMembers.add(m);
                }
            }
        }
        target.setMembers(newMembers);

        if (existingMatch != null) {
            commands.add(new ChangeCommand(existingMatch, target));
        } else {
            commands.add(new AddCommand(dataSet, target));
        }

        String desc = existingMatch != null
            ? tr("Update route relation from GTFS ({0})", variant.getShapeId())
            : tr("Create route relation from GTFS ({0})", variant.getShapeId());
        return new SequenceCommand(desc, commands);
    }

    private static OsmPrimitive closestPrimitive(GtfsStop stop, List<OsmPrimitive> candidates) {
        if (!stop.hasValidCoords()) {
            return candidates.get(0);
        }
        LatLon target = new LatLon(stop.getLat(), stop.getLon());
        OsmPrimitive best = candidates.get(0);
        double bestDist = Double.MAX_VALUE;
        for (OsmPrimitive p : candidates) {
            LatLon center = primitiveCenter(p);
            if (center == null) {
                continue;
            }
            double dist = target.greatCircleDistance(center);
            if (dist < bestDist) {
                bestDist = dist;
                best = p;
            }
        }
        return best;
    }

    private static LatLon primitiveCenter(OsmPrimitive p) {
        if (p instanceof Node n) {
            return n.getCoor();
        }
        if (p instanceof Way w && w.getNodesCount() > 0) {
            return w.getBBox().getCenter();
        }
        return null;
    }
}
