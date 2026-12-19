// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopAdjacency;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;

/**
 * Links GTFS stops and route variants to OSM primitives in a JOSM {@link DataSet}
 * and builds undoable JOSM {@link Command}s to create or update PTv2 route relations.
 */
public final class GtfsOsmIntegrator {

    private static final String[] STOP_REF_KEYS = {"gtfs:stop_id", "ref:De_Lijn", "ref:IFOPT", "local_ref", "ref"};
    private static final String[] SHARED_MASTER_TAG_KEYS = {
        "operator", "network", "operator:wikidata", "network:wikidata", "network:short", "network:guid",
        "colour", "colour:text"
    };
    private static final double MAX_REF_MATCH_METERS = 500.0;

    /** The key of the tags that note the shorter variants of a route, before their number: gtfs:shape_id:1, gtfs:shape_id:2. */
    public static final String SUB_VARIANT_KEY = "gtfs:shape_id:";
    /** The longest value the OSM API takes. */
    static final int MAX_TAG_VALUE_LENGTH = 255;

    /**
     * A shorter variant of a route, which runs over a part of its stops and gets no route relation of its own.
     *
     * @param openingHours when it runs, as for the opening_hours tag; may be empty
     */
    public record SubVariant(GtfsVariant variant, String openingHours) {
    }

    public static final class VariantApplySpec {
        private final GtfsRoute route;
        private final GtfsVariant variant;
        private final GtfsVariantSchedule schedule;
        private final Relation existingMatch;
        private final List<SubVariant> subVariants;

        public VariantApplySpec(
            GtfsRoute route,
            GtfsVariant variant,
            GtfsVariantSchedule schedule,
            Relation existingMatch
        ) {
            this(route, variant, schedule, existingMatch, List.of());
        }

        /** @param subVariants the shorter variants the route stands for, each to be noted in a tag of its own */
        public VariantApplySpec(
            GtfsRoute route,
            GtfsVariant variant,
            GtfsVariantSchedule schedule,
            Relation existingMatch,
            List<SubVariant> subVariants
        ) {
            this.route = route;
            this.variant = variant;
            this.schedule = schedule;
            this.existingMatch = existingMatch;
            this.subVariants = List.copyOf(subVariants);
        }

        public List<SubVariant> getSubVariants() {
            return subVariants;
        }

        public GtfsRoute getRoute() {
            return route;
        }

        public GtfsVariant getVariant() {
            return variant;
        }

        public GtfsVariantSchedule getSchedule() {
            return schedule;
        }

        public Relation getExistingMatch() {
            return existingMatch;
        }
    }

    public static final class LineApplyResult {
        private final Command command;
        private final List<String> colorChangeNotes;

        public LineApplyResult(Command command, List<String> colorChangeNotes) {
            this.command = command;
            this.colorChangeNotes = List.copyOf(colorChangeNotes);
        }

        public Command getCommand() {
            return command;
        }

        public List<String> getColourChangeNotes() {
            return colorChangeNotes;
        }
    }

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
        return findMatchingPlatform(stop, platformsByRef, dataSet, GtfsOperatorProfile.GENERIC);
    }

    public static OsmPrimitive findMatchingPlatform(
        GtfsStop stop,
        Map<String, List<OsmPrimitive>> platformsByRef,
        DataSet dataSet,
        GtfsOperatorProfile profile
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
            // a platform mapped as a node goes before one mapped as a way, as the node is what a route's stop is
            List<OsmPrimitive> nodes = candidates.stream().filter(Node.class::isInstance).toList();
            OsmPrimitive byRef = nodes.isEmpty() ? null : closestPrimitive(stop, nodes, MAX_REF_MATCH_METERS);
            if (byRef == null) {
                byRef = closestPrimitive(stop, candidates, MAX_REF_MATCH_METERS);
            }
            if (byRef != null) {
                return byRef;
            }
        }

        // Spatial fallback uses the operator's configured matching radius.
        if (dataSet != null && stop.hasValidCoords()) {
            LatLon target = new LatLon(stop.getLat(), stop.getLon());
            double maxDistance = profile != null
                ? profile.getStopMatchDistanceMeters() : GtfsOperatorProfile.GENERIC.getStopMatchDistanceMeters();
            OsmPrimitive best = null;
            double bestDist = maxDistance;
            OsmPrimitive bestNode = null;
            double bestNodeDist = maxDistance;
            double padMetres = maxDistance + 20.0;
            double dLat = padMetres / 111_320.0;
            double dLon = padMetres / (111_320.0 * Math.max(0.01, Math.cos(Math.toRadians(target.lat()))));
            org.openstreetmap.josm.data.osm.BBox searchBox = new org.openstreetmap.josm.data.osm.BBox(
                target.lon() - dLon, target.lat() - dLat, target.lon() + dLon, target.lat() + dLat);
            List<OsmPrimitive> nearby = new ArrayList<>();
            nearby.addAll(dataSet.searchNodes(searchBox));
            nearby.addAll(dataSet.searchWays(searchBox));
            nearby.addAll(dataSet.searchRelations(searchBox));
            for (OsmPrimitive p : nearby) {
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
                if (p instanceof Node && dist < bestNodeDist && !refersToOtherStop(p, stop, profile)) {
                    bestNodeDist = dist;
                    bestNode = p;
                }
            }
            // a platform node within the radius goes before a nearer platform way
            return bestNode != null ? bestNode : best;
        }
        return null;
    }

    /** @return whether the platform has a stop reference, and none of them is the one of {@code stop} */
    private static boolean refersToOtherStop(OsmPrimitive platform, GtfsStop stop, GtfsOperatorProfile profile) {
        List<String> keys = profile != null ? profile.getStopRefKeys() : List.of(STOP_REF_KEYS);
        boolean any = false;
        for (String key : keys) {
            String raw = platform.get(key);
            if (raw == null || raw.isBlank()) {
                continue;
            }
            for (String part : raw.split(";")) {
                String ref = part.trim();
                if (ref.isEmpty()) {
                    continue;
                }
                any = true;
                if (ref.equals(stop.getStopId()) || ref.equals(stop.getEffectiveRef())) {
                    return false;
                }
            }
        }
        return any;
    }

    /**
     * @param stop a GTFS stop with usable coordinates
     * @param mode the OSM route type of the line that calls there, {@code bus} for instance
     * @param profile the operator profile that says how its stops are tagged
     * @param routeRef the lines that call there, separated by semicolons; may be empty
     * @return a new platform node for that stop, with the tags of the profile; it is in no data set yet
     */
    public static Node newStopNode(GtfsStop stop, String mode, GtfsOperatorProfile profile, String routeRef) {
        GtfsOperatorProfile activeProfile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        boolean bus = mode == null || mode.isBlank() || "bus".equals(mode);
        Node n = new Node(new LatLon(stop.getLat(), stop.getLon()));
        n.put("public_transport", "platform");
        for (Map.Entry<String, String> tag : activeProfile.getStopDefaultTags().entrySet()) {
            String key = tag.getKey();
            // what the profile says of a bus stop does not hold at a tram or ferry stop
            boolean busOnly = "bus".equals(key) || ("highway".equals(key) && "bus_stop".equals(tag.getValue()));
            if (!key.isBlank() && !tag.getValue().isBlank() && (bus || !busOnly)) {
                n.put(key, tag.getValue());
            }
        }
        if (mode != null && !mode.isBlank()) {
            n.put(mode, "yes");
        }
        if (!activeProfile.getOperatorTag().isEmpty() && !n.hasKey("operator")) {
            n.put("operator", activeProfile.getOperatorTag());
        }
        String normalizedName = activeProfile.normalizeStopName(stop);
        if (!normalizedName.isEmpty()) {
            n.put("name", normalizedName);
        }
        if (!stop.getEffectiveRef().isEmpty()) {
            n.put(activeProfile.getOperatorRefKey().isEmpty() ? "ref" : activeProfile.getOperatorRefKey(),
                stop.getEffectiveRef());
        }
        if (routeRef != null && !routeRef.isBlank()) {
            n.put(activeProfile.getStopRouteRefKey(), routeRef.trim());
        }
        n.put("gtfs:stop_id", stop.getStopId());
        // a tag that the profile takes off the stops it updates is not put on a new one either
        activeProfile.getStopTagsToRemove().forEach(n::remove);
        return n;
    }

    /**
     * Notes the shorter variants a route stands for, one in each tag gtfs:shape_id:1, gtfs:shape_id:2 and so on, and removes such
     * tags that are left from before.
     */
    static void putSubVariantTags(Relation target, List<SubVariant> subVariants, Map<String, GtfsStop> stops,
        Map<String, List<OsmPrimitive>> platformsByRef, DataSet dataSet, GtfsOperatorProfile profile) {
        for (String key : new ArrayList<>(target.getKeys().keySet())) {
            // also the tags of the earlier spelling, gtfs:shape_id_1
            if (key.matches("gtfs:shape_id[:_]\\d+")) {
                target.remove(key);
            }
        }
        for (int i = 0; i < subVariants.size(); i++) {
            target.put(SUB_VARIANT_KEY + (i + 1),
                subVariantValue(subVariants.get(i), stops, platformsByRef, dataSet, profile));
        }
    }

    /**
     * @return what the tag of a shorter variant says: its GTFS reference (the shape, else its first trip), the OSM
     * id of its first and of its last stop (type and number, {@code n123}; empty if the stop is not on the server),
     * the names of those two stops and when it runs, separated by semicolons without spaces, cut to the longest
     * value OSM takes
     */
    static String subVariantValue(SubVariant sub, Map<String, GtfsStop> stops,
        Map<String, List<OsmPrimitive>> platformsByRef, DataSet dataSet, GtfsOperatorProfile profile) {
        GtfsVariant variant = sub.variant();
        String ref = !variant.getShapeId().isEmpty() ? variant.getShapeId()
            : variant.getTripIds().isEmpty() ? "" : variant.getTripIds().get(0);
        String[] ids = {"", ""};
        String[] names = {"", ""};
        List<String> stopIds = variant.getStopIds();
        for (int end = 0; end < 2 && !stopIds.isEmpty(); end++) {
            GtfsStop stop = stops.get(stopIds.get(end == 0 ? 0 : stopIds.size() - 1));
            OsmPrimitive platform = findMatchingPlatform(stop, platformsByRef, dataSet, profile);
            if (platform != null && !platform.isNew()) {
                ids[end] = platform.getType().getAPIName().charAt(0) + Long.toString(platform.getUniqueId());
            }
            String name = platform == null ? null : platform.get("name");
            if ((name == null || name.isBlank()) && stop != null) {
                name = profile.normalizeStopName(stop);
            }
            names[end] = name == null ? "" : name;
        }
        List<String> fields = new ArrayList<>();
        for (String field : new String[] {ref, ids[0], ids[1], names[0], names[1]}) {
            // a semicolon inside a field would shift the ones after it
            fields.add(field.replace(';', ',').trim());
        }
        fields.add(sub.openingHours() == null ? "" : sub.openingHours().trim().replaceAll("\\s*;\\s*", ";"));
        String value = String.join(";", fields);
        if (value.codePointCount(0, value.length()) > MAX_TAG_VALUE_LENGTH) {
            value = value.substring(0, value.offsetByCodePoints(0, MAX_TAG_VALUE_LENGTH)).trim();
        }
        return value;
    }

    /** @return the lines among {@code specs} that call at the stop, for its route_ref */
    private static String appliedRouteRefs(List<VariantApplySpec> specs, String stopId, GtfsOperatorProfile profile) {
        Set<String> refs = new LinkedHashSet<>();
        for (VariantApplySpec spec : specs) {
            String ref = spec.getRoute().getShortName();
            if (!ref.isEmpty() && !profile.isRouteRefExcluded(ref) && spec.getVariant().getStopIds().contains(stopId)) {
                refs.add(ref);
            }
        }
        return String.join(";", refs);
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

        boolean hasUnresolvedStops = false;
        String mode = route.getOsmRouteType();
        String prevStopId = null;
        for (String stopId : variant.getStopIds()) {
            if (stopId.equals(prevStopId)) {
                continue;
            }
            prevStopId = stopId;
            GtfsStop stop = stops.get(stopId);
            OsmPrimitive platform = findMatchingPlatform(stop, platformsByRef, dataSet, activeProfile);
            if (platform == null && createMissingStopNodes && stop != null && stop.hasValidCoords()) {
                Node placeholder = createdPlaceholders.computeIfAbsent(stopId, k -> {
                    Node n = newStopNode(stop, mode, activeProfile,
                        activeProfile.isRouteRefExcluded(route.getShortName()) ? "" : route.getShortName());
                    n.put("fixme", GtfsFixmeTodo.FIXME_POSITION);
                    commands.add(new AddCommand(dataSet, n));
                    return n;
                });
                platform = placeholder;
            }
            if (platform != null) {
                platformMembers.add(new RelationMember("platform", platform));
            } else {
                hasUnresolvedStops = true;
            }
        }

        String fromName = "";
        String toName = "";
        if (!variant.getStopIds().isEmpty()) {
            GtfsStop first = stops.get(variant.getStopIds().get(0));
            GtfsStop last = stops.get(variant.getStopIds().get(variant.getStopIds().size() - 1));
            if (first != null) {
                fromName = activeProfile.normalizeStopName(first);
            }
            if (last != null) {
                toName = activeProfile.normalizeStopName(last);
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
        } else {
            target.remove("gtfs:shape_id");
        }
        if (!route.getColor().isEmpty()) {
            String c = route.getColor();
            target.put("colour", c.startsWith("#") ? c : "#" + c);
        }
        if (!route.getTextColor().isEmpty()) {
            String tc = route.getTextColor();
            target.put("colour:text", tc.startsWith("#") ? tc : "#" + tc);
        }
        if (schedule != null) {
            if (!schedule.getOpeningHours().isEmpty()) {
                target.put("opening_hours", schedule.getOpeningHours());
            }
            if (!schedule.getInterval().isEmpty()) {
                target.put("interval", schedule.getInterval());
            }
            if (!schedule.getDuration().isEmpty()) {
                target.put("duration", schedule.getDuration());
            }
            if (!schedule.getFormattedDistanceKm().isEmpty()) {
                target.put("distance", schedule.getFormattedDistanceKm());
            }
        }

        List<RelationMember> newMembers = mergeRouteMembers(existingMatch,
            existingMatch == null ? withStopStyle(platformMembers, activeProfile) : platformMembers,
            hasUnresolvedStops);
        target.setMembers(withLearnedWays(newMembers, dataSet, existingMatch == null ? 0 : existingMatch.getUniqueId()));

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

    /**
     * Selects the best matching existing {@code type=route_master} relation in {@code dataSet}
     * for {@code line}, or {@code null} if none matches.
     */
    public static Relation selectRouteMaster(
        DataSet dataSet,
        GtfsLine line,
        Set<Relation> matchedRouteRelations,
        GtfsOperatorProfile profile
    ) {
        if (dataSet == null || line == null) {
            return null;
        }
        GtfsOperatorProfile activeProfile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        String opRefKey = activeProfile.getOperatorRefKey();
        String expectedLineId = line.getLineId();
        String expectedRef = line.getShortName();
        String expectedNet = line.getNetwork();
        String expectedOp = activeProfile.getOperatorTag();
        String expectedMode = line.getOsmRouteType();

        List<Relation> candidates = new ArrayList<>();
        for (Relation r : dataSet.getRelations()) {
            if (r.isDeleted() || r.isIncomplete() || !"route_master".equals(r.get("type"))) {
                continue;
            }
            String existingOpRef = opRefKey.isEmpty() ? null : r.get(opRefKey);
            if (existingOpRef != null && !existingOpRef.isBlank()
                && !expectedLineId.isEmpty() && !expectedLineId.equals(existingOpRef.trim())) {
                // Never merge into a route_master carrying a conflicting operator-specific line ID.
                continue;
            }
            boolean exactLine = !opRefKey.isEmpty() && !expectedLineId.isEmpty()
                && expectedLineId.equals(existingOpRef);
            int shared = countSharedRouteMembers(r, matchedRouteRelations);
            boolean refMatch = !expectedRef.isEmpty() && expectedRef.equals(r.get("ref"))
                && (expectedMode.isEmpty() || r.get("route_master") == null || expectedMode.equals(r.get("route_master")))
                && (expectedNet.isEmpty() || r.get("network") == null || expectedNet.equals(r.get("network")))
                && (expectedOp.isEmpty() || r.get("operator") == null || expectedOp.equals(r.get("operator")));
            if (exactLine || shared > 0 || refMatch) {
                candidates.add(r);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort(Comparator
            .comparing((Relation r) -> !(!opRefKey.isEmpty() && !expectedLineId.isEmpty()
                && expectedLineId.equals(r.get(opRefKey))))
            .thenComparingInt(r -> -countSharedRouteMembers(r, matchedRouteRelations))
            .thenComparing(r -> !(!expectedRef.isEmpty() && expectedRef.equals(r.get("ref"))))
            .thenComparingLong(Relation::getUniqueId));
        return candidates.get(0);
    }

    private static int countSharedRouteMembers(Relation master, Set<Relation> routeRelations) {
        if (routeRelations == null || routeRelations.isEmpty()) {
            return 0;
        }
        int count = 0;
        for (RelationMember m : master.getMembers()) {
            if (m.isRelation() && routeRelations.contains(m.getRelation())) {
                count++;
            }
        }
        return count;
    }

    /**
     * Builds a single undoable {@link Command} that creates/updates all specified GTFS route
     * variants AND creates/updates their parent {@code type=route_master} relation, copying
     * shared tags such as {@code network}, {@code operator}, and {@code colour}.
     */
    public static Command buildApplyLineCommand(
        DataSet dataSet,
        GtfsLine line,
        List<VariantApplySpec> specs,
        Map<String, GtfsStop> stops,
        boolean createMissingStopNodes,
        GtfsOperatorProfile profile
    ) {
        return buildApplyLine(dataSet, line, specs, stops, createMissingStopNodes, profile).getCommand();
    }

    public static LineApplyResult buildApplyLine(
        DataSet dataSet,
        GtfsLine line,
        List<VariantApplySpec> specs,
        Map<String, GtfsStop> stops,
        boolean createMissingStopNodes,
        GtfsOperatorProfile profile
    ) {
        return buildApplyLine(dataSet, line, specs, stops, createMissingStopNodes, profile, Map.of());
    }

    /**
     * @param stopRouteRefs the lines that call at each stop, by stop_id, as the feed has them; a new stop
     * that is not in it gets the lines that are applied here
     */
    public static LineApplyResult buildApplyLine(
        DataSet dataSet,
        GtfsLine line,
        List<VariantApplySpec> specs,
        Map<String, GtfsStop> stops,
        boolean createMissingStopNodes,
        GtfsOperatorProfile profile,
        Map<String, String> stopRouteRefs
    ) {
        GtfsOperatorProfile activeProfile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        Map<String, List<OsmPrimitive>> platformsByRef = indexPlatformsByRef(dataSet, activeProfile);
        Map<String, Node> sharedPlaceholders = new LinkedHashMap<>();
        List<Command> commands = new ArrayList<>();
        List<String> colorChangeNotes = new ArrayList<>();

        Set<Relation> existingMatchedRoutes = new HashSet<>();
        for (VariantApplySpec spec : specs) {
            if (spec.getExistingMatch() != null) {
                existingMatchedRoutes.add(spec.getExistingMatch());
            }
        }
        Relation existingMaster = selectRouteMaster(dataSet, line, existingMatchedRoutes, activeProfile);

        // Collect inherited shared tags from existing route_master or matched route relations.
        Map<String, String> inheritedTags = new LinkedHashMap<>();
        if (existingMaster != null) {
            copySharedTags(existingMaster, inheritedTags);
        }
        for (Relation matched : existingMatchedRoutes) {
            copySharedTags(matched, inheritedTags);
        }

        List<Relation> appliedRouteRelations = new ArrayList<>(specs.size());
        for (VariantApplySpec spec : specs) {
            GtfsRoute route = spec.getRoute();
            GtfsVariant variant = spec.getVariant();
            Relation existingMatch = spec.getExistingMatch();
            String mode = route.getOsmRouteType();

            List<RelationMember> platformMembers = new ArrayList<>();
            boolean hasUnresolvedLineStops = false;
            String prevStopId = null;
            for (String stopId : variant.getStopIds()) {
                if (stopId.equals(prevStopId)) {
                    continue;
                }
                prevStopId = stopId;
                GtfsStop stop = stops.get(stopId);
                OsmPrimitive platform = findMatchingPlatform(stop, platformsByRef, dataSet, activeProfile);
                if (platform == null && createMissingStopNodes && stop != null && stop.hasValidCoords()) {
                    Node placeholder = sharedPlaceholders.computeIfAbsent(stopId, k -> {
                        String routeRef = stopRouteRefs == null ? null : stopRouteRefs.get(stopId);
                        if (routeRef == null || routeRef.isBlank()) {
                            routeRef = appliedRouteRefs(specs, stopId, activeProfile);
                        }
                        Node n = newStopNode(stop, mode, activeProfile, routeRef);
                        n.put("fixme", GtfsFixmeTodo.FIXME_POSITION);
                        commands.add(new AddCommand(dataSet, n));
                        return n;
                    });
                    platform = placeholder;
                }
                if (platform != null) {
                    platformMembers.add(new RelationMember("platform", platform));
                } else {
                    hasUnresolvedLineStops = true;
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
            for (Map.Entry<String, String> entry : inheritedTags.entrySet()) {
                if (target.get(entry.getKey()) == null || target.get(entry.getKey()).isBlank()) {
                    target.put(entry.getKey(), entry.getValue());
                }
            }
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
                target.put("name", GtfsModels.capitalize(mode) + " " + route.getShortName()
                    + ": " + fromName + " => " + toName);
            }
            target.put("gtfs:route_id", variant.getRouteId());
            if (!variant.getShapeId().isEmpty()) {
                target.put("gtfs:shape_id", variant.getShapeId());
            } else {
                target.remove("gtfs:shape_id");
            }
            putSubVariantTags(target, spec.getSubVariants(), stops, platformsByRef, dataSet, activeProfile);
            if (!route.getColor().isEmpty()) {
                String c = route.getColor();
                String gtfsColour = c.startsWith("#") ? c : "#" + c;
                String oldColour = existingMatch != null ? existingMatch.get("colour") : null;
                if (oldColour != null && !oldColour.isBlank() && !oldColour.equalsIgnoreCase(gtfsColour)) {
                    colorChangeNotes.add(tr("route {0}: colour {1} -> {2}",
                        existingMatch.getUniqueId() > 0 ? existingMatch.getUniqueId() : variant.getShapeId(),
                        oldColour, gtfsColour));
                }
                target.put("colour", gtfsColour);
            }
            if (!route.getTextColor().isEmpty()) {
                String tc = route.getTextColor();
                String gtfsTextColour = tc.startsWith("#") ? tc : "#" + tc;
                String oldTextColour = existingMatch != null ? existingMatch.get("colour:text") : null;
                if (oldTextColour != null && !oldTextColour.isBlank()
                    && !oldTextColour.equalsIgnoreCase(gtfsTextColour)) {
                    colorChangeNotes.add(tr("route {0}: colour:text {1} -> {2}",
                        existingMatch.getUniqueId() > 0 ? existingMatch.getUniqueId() : variant.getShapeId(),
                        oldTextColour, gtfsTextColour));
                }
                target.put("colour:text", gtfsTextColour);
            }
            if (spec.getSchedule() != null) {
                if (!spec.getSchedule().getOpeningHours().isEmpty()) {
                    target.put("opening_hours", spec.getSchedule().getOpeningHours());
                }
                if (!spec.getSchedule().getInterval().isEmpty()) {
                    target.put("interval", spec.getSchedule().getInterval());
                }
                if (!spec.getSchedule().getDuration().isEmpty()) {
                    target.put("duration", spec.getSchedule().getDuration());
                }
                if (!spec.getSchedule().getFormattedDistanceKm().isEmpty()) {
                    target.put("distance", spec.getSchedule().getFormattedDistanceKm());
                }
            }

            List<RelationMember> newMembers = mergeRouteMembers(existingMatch,
                existingMatch == null ? withStopStyle(platformMembers, activeProfile) : platformMembers,
                hasUnresolvedLineStops);
            target.setMembers(withLearnedWays(newMembers, dataSet,
                existingMatch == null ? 0 : existingMatch.getUniqueId()));

            // Capture any newly populated shared tags for the route_master.
            copySharedTags(target, inheritedTags);

            if (existingMatch != null) {
                commands.add(new ChangeCommand(existingMatch, target));
                appliedRouteRelations.add(existingMatch);
            } else {
                commands.add(new AddCommand(dataSet, target));
                appliedRouteRelations.add(target);
            }
        }

        // Create or update the parent type=route_master relation.
        if (!appliedRouteRelations.isEmpty()) {
            Relation masterTarget = existingMaster != null ? new Relation(existingMaster) : new Relation();
            for (Map.Entry<String, String> entry : inheritedTags.entrySet()) {
                if (masterTarget.get(entry.getKey()) == null || masterTarget.get(entry.getKey()).isBlank()) {
                    masterTarget.put(entry.getKey(), entry.getValue());
                }
            }
            String masterMode = line.getOsmRouteType().isEmpty()
                ? specs.get(0).getRoute().getOsmRouteType() : line.getOsmRouteType();
            masterTarget.put("type", "route_master");
            masterTarget.put("route_master", masterMode);
            if (!activeProfile.getOperatorTag().isEmpty()) {
                masterTarget.put("operator", activeProfile.getOperatorTag());
            }
            if (!line.getNetwork().isEmpty()
                && (masterTarget.get("network") == null || masterTarget.get("network").isBlank())) {
                masterTarget.put("network", line.getNetwork());
            }
            if (!line.getShortName().isEmpty()) {
                masterTarget.put("ref", line.getShortName());
            }
            if (!activeProfile.getOperatorRefKey().isEmpty() && !line.getLineId().isEmpty()) {
                masterTarget.put(activeProfile.getOperatorRefKey(), line.getLineId());
            }
            String refLabel = !line.getShortName().isEmpty() ? line.getShortName() : line.getLineId();
            String masterName = line.getLongName().isEmpty()
                ? GtfsModels.capitalize(masterMode) + " " + refLabel
                : GtfsModels.capitalize(masterMode) + " " + refLabel + " " + line.getLongName();
            if (!refLabel.isEmpty()) {
                masterTarget.put("name", masterName);
            }

            String masterGtfsColour = specs.stream()
                .map(s -> s.getRoute().getColor())
                .filter(c -> c != null && !c.isBlank())
                .map(c -> c.startsWith("#") ? c : "#" + c)
                .findFirst()
                .orElse("");
            if (!masterGtfsColour.isEmpty()) {
                String oldMasterColour = existingMaster != null ? existingMaster.get("colour") : null;
                if (oldMasterColour != null && !oldMasterColour.isBlank()
                    && !oldMasterColour.equalsIgnoreCase(masterGtfsColour)) {
                    colorChangeNotes.add(tr("route_master {0}: colour {1} -> {2}",
                        line.getShortName().isEmpty() ? line.getLineId() : line.getShortName(),
                        oldMasterColour, masterGtfsColour));
                }
                masterTarget.put("colour", masterGtfsColour);
            }
            String masterGtfsTextColour = specs.stream()
                .map(s -> s.getRoute().getTextColor())
                .filter(c -> c != null && !c.isBlank())
                .map(c -> c.startsWith("#") ? c : "#" + c)
                .findFirst()
                .orElse("");
            if (!masterGtfsTextColour.isEmpty()) {
                String oldMasterTextColour = existingMaster != null ? existingMaster.get("colour:text") : null;
                if (oldMasterTextColour != null && !oldMasterTextColour.isBlank()
                    && !oldMasterTextColour.equalsIgnoreCase(masterGtfsTextColour)) {
                    colorChangeNotes.add(tr("route_master {0}: colour:text {1} -> {2}",
                        line.getShortName().isEmpty() ? line.getLineId() : line.getShortName(),
                        oldMasterTextColour, masterGtfsTextColour));
                }
                masterTarget.put("colour:text", masterGtfsTextColour);
            }

            Set<Relation> addedSet = new LinkedHashSet<>(appliedRouteRelations);
            List<RelationMember> masterMembers = new ArrayList<>();
            for (Relation r : appliedRouteRelations) {
                masterMembers.add(new RelationMember("", r));
            }
            if (existingMaster != null) {
                for (RelationMember m : existingMaster.getMembers()) {
                    if (!m.isRelation() || !addedSet.contains(m.getRelation())) {
                        masterMembers.add(m);
                    }
                }
            }
            masterTarget.setMembers(masterMembers);

            if (existingMaster != null) {
                commands.add(new ChangeCommand(existingMaster, masterTarget));
            } else {
                commands.add(new AddCommand(dataSet, masterTarget));
            }
        }

        String desc = existingMaster != null
            ? tr("Update line {0} (route_master + {1} route(s)) from GTFS", line.getShortName(), specs.size())
            : tr("Create line {0} (route_master + {1} route(s)) from GTFS", line.getShortName(), specs.size());
        return new LineApplyResult(new SequenceCommand(desc, commands), colorChangeNotes);
    }

    private static void copySharedTags(Relation source, Map<String, String> dest) {
        for (String key : SHARED_MASTER_TAG_KEYS) {
            String val = source.get(key);
            if (val != null && !val.isBlank()) {
                dest.putIfAbsent(key, val);
            }
        }
    }

    /**
     * Gives a route that has stops but no ways yet the ways that routes created or fixed earlier take between the
     * same stops ({@link LearnedHops}). Stretches nothing is known about stay open, for the routing helper.
     *
     * @param relationId the id of the route itself, whose own hops do not count
     * @return the members with those ways after them; the members themselves if the route has ways or nothing is
     * known
     */
    static List<RelationMember> withLearnedWays(List<RelationMember> members, DataSet dataSet, long relationId) {
        List<OsmPrimitive> stops = new ArrayList<>();
        for (RelationMember m : members) {
            if (m.isWay() && !m.getRole().startsWith("platform")) {
                return members;
            }
            if (m.getRole().startsWith("platform") || m.getRole().startsWith("stop")) {
                stops.add(m.getMember());
            }
        }
        List<Way> chain = new ArrayList<>();
        for (int i = 1; i < stops.size(); i++) {
            List<Way> hop = LearnedHops.ways(stops.get(i - 1), stops.get(i), dataSet, relationId);
            if (hop == null) {
                continue;
            }
            hop = new ArrayList<>(hop);
            // a way before the stop the hop starts at, or after the one it ends at, is the next hop's to bring
            if (hop.size() > 1 && nearer(stops.get(i - 1), hop.get(1), hop.get(0))) {
                hop.remove(0);
            }
            if (hop.size() > 1 && nearer(stops.get(i), hop.get(hop.size() - 2), hop.get(hop.size() - 1))) {
                hop.remove(hop.size() - 1);
            }
            // the way a stop lies on ends one hop and starts the next
            int from = chain.isEmpty() ? -1 : hop.lastIndexOf(chain.get(chain.size() - 1));
            chain.addAll(hop.subList(from + 1, hop.size()));
        }
        if (chain.isEmpty()) {
            return members;
        }
        List<RelationMember> out = new ArrayList<>(members);
        chain.forEach(w -> out.add(new RelationMember("", w)));
        return out;
    }

    /** @return whether the stop is at least as near to {@code way} as to {@code other} */
    private static boolean nearer(OsmPrimitive stop, Way way, Way other) {
        LatLon at = primitiveCenter(stop);
        return at != null && StopWayFinder.distanceMetres(at, way) <= StopWayFinder.distanceMetres(at, other);
    }

    /**
     * Gives the stops of a new route the members the profile asks for: the platforms as they are, each platform
     * with the stop_position of its stop before it, or the stop_positions instead. A stop without a stop_position
     * (or that is not in the data yet) keeps its platform.
     *
     * @param platforms the stops of the route, as members with the role platform
     */
    static List<RelationMember> withStopStyle(List<RelationMember> platforms, GtfsOperatorProfile profile) {
        if (profile.getStopMembers() == GtfsOperatorProfile.StopMembers.PLATFORMS) {
            return platforms;
        }
        List<RelationMember> out = new ArrayList<>();
        for (RelationMember platform : platforms) {
            StopAdjacency.Result found = platform.getMember().getDataSet() == null ? null
                : StopAdjacency.of(platform.getMember());
            Node position = found == null ? null : found.stopPosition();
            if (position == null) {
                out.add(platform);
                continue;
            }
            out.add(new RelationMember("stop", position));
            if (profile.getStopMembers() == GtfsOperatorProfile.StopMembers.BOTH) {
                out.add(platform);
            }
        }
        return out;
    }

    private static List<RelationMember> mergeRouteMembers(
        Relation existingMatch,
        List<RelationMember> incomingPlatforms,
        boolean hasUnresolvedStops
    ) {
        if (existingMatch == null) {
            return new ArrayList<>(incomingPlatforms);
        }
        List<RelationMember> existing = existingMatch.getMembers();
        Map<OsmPrimitive, String> existingPlatformRole = new LinkedHashMap<>();
        Map<OsmPrimitive, RelationMember> pairedStopBeforePlatform = new LinkedHashMap<>();
        List<RelationMember> allExistingStops = new ArrayList<>();
        List<RelationMember> allExistingPlatforms = new ArrayList<>();
        List<RelationMember> nonStopMembers = new ArrayList<>();

        RelationMember pendingStop = null;
        for (RelationMember m : existing) {
            String role = m.getRole() == null ? "" : m.getRole();
            if (role.startsWith("stop")) {
                allExistingStops.add(m);
                pendingStop = m;
            } else if (role.startsWith("platform")) {
                allExistingPlatforms.add(m);
                existingPlatformRole.putIfAbsent(m.getMember(), role);
                if (pendingStop != null) {
                    pairedStopBeforePlatform.putIfAbsent(m.getMember(), pendingStop);
                    pendingStop = null;
                }
            } else {
                pendingStop = null;
                nonStopMembers.add(m);
            }
        }

        List<RelationMember> merged = new ArrayList<>();
        Set<OsmPrimitive> emittedStops = new LinkedHashSet<>();
        Set<OsmPrimitive> emittedPlatforms = new LinkedHashSet<>();

        for (RelationMember pm : incomingPlatforms) {
            OsmPrimitive prim = pm.getMember();
            RelationMember pairedStop = pairedStopBeforePlatform.get(prim);
            if (pairedStop != null && emittedStops.add(pairedStop.getMember())) {
                merged.add(pairedStop);
            }
            String preservedRole = existingPlatformRole.getOrDefault(prim, pm.getRole());
            merged.add(new RelationMember(preservedRole, prim));
            emittedPlatforms.add(prim);
        }

        // Preserve any existing stop positions that were not paired with a matched platform.
        for (RelationMember sm : allExistingStops) {
            if (emittedStops.add(sm.getMember())) {
                merged.add(sm);
            }
        }

        // If some GTFS stops could not be resolved to OSM platforms, preserve existing unreplaced platforms
        // rather than silently dropping mapped stops from the relation.
        if (hasUnresolvedStops) {
            for (RelationMember pm : allExistingPlatforms) {
                if (emittedPlatforms.add(pm.getMember())) {
                    merged.add(pm);
                }
            }
        }

        merged.addAll(nonStopMembers);
        return merged;
    }

    private static OsmPrimitive closestPrimitive(GtfsStop stop, List<OsmPrimitive> candidates, double maxMeters) {
        if (!stop.hasValidCoords()) {
            return candidates.get(0);
        }
        LatLon target = new LatLon(stop.getLat(), stop.getLon());
        OsmPrimitive best = null;
        double bestDist = maxMeters;
        for (OsmPrimitive p : candidates) {
            LatLon center = primitiveCenter(p);
            if (center == null) {
                continue;
            }
            double dist = target.greatCircleDistance(center);
            if (dist <= bestDist) {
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
