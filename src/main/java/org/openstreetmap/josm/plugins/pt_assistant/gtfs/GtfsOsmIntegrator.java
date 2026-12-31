// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.BBox;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.EndStopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.StopAdjacency;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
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
    /** How far a stop of an OSM line may be from a stop of a GTFS line for them to be in the same place. */
    private static final double SAME_PLACE_METERS = 500.0;

    /** The key of the tags that note the shorter variants of a route, before their number: gtfs:shape_id:1, gtfs:shape_id:2. */
    public static final String SUB_VARIANT_KEY = "gtfs:shape_id:";
    /** The longest value the OSM API takes. */
    static final int MAX_TAG_VALUE_LENGTH = 255;

    /**
     * A shorter variant of a route, which runs over a part of its stops and gets no route relation of its own.
     *
     * @param variant the GTFS variant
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
        private final List<String> via;

        public VariantApplySpec(
            GtfsRoute route,
            GtfsVariant variant,
            GtfsVariantSchedule schedule,
            Relation existingMatch
        ) {
            this(route, variant, schedule, existingMatch, List.of());
        }

        /**
         * Creates a spec that also lists the shorter variants the route stands for.
         *
         * @param subVariants the shorter variants the route stands for, each to be noted in a tag of its own
         */
        public VariantApplySpec(
            GtfsRoute route,
            GtfsVariant variant,
            GtfsVariantSchedule schedule,
            Relation existingMatch,
            List<SubVariant> subVariants
        ) {
            this(route, variant, schedule, existingMatch, subVariants, List.of());
        }

        /**
         * Creates a spec that also has the via stops.
         *
         * @param subVariants the shorter variants the route stands for, each to be noted in a tag of its own
         * @param via the names of the stops that tell the variant from others with the same termini
         */
        public VariantApplySpec(
            GtfsRoute route,
            GtfsVariant variant,
            GtfsVariantSchedule schedule,
            Relation existingMatch,
            List<SubVariant> subVariants,
            List<String> via
        ) {
            this.via = List.copyOf(via);
            this.route = route;
            this.variant = variant;
            this.schedule = schedule;
            this.existingMatch = existingMatch;
            this.subVariants = List.copyOf(subVariants);
        }

        public List<SubVariant> getSubVariants() {
            return subVariants;
        }

        public List<String> getVia() {
            return via;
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
        Map<String, List<OsmPrimitive>> index = new PlatformIndex();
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
        return findMatchingPlatform(stop, platformsByRef, dataSet, profile, Map.of());
    }

    /**
     * Returns the OSM platform of a GTFS stop: the one with its reference, else the nearest one.
     *
     * @param stop the GTFS stop
     * @param platformsByRef the platforms by their references, from {@link #indexPlatformsByRef}
     * @param dataSet the data to look in for the nearest platform
     * @param profile the operator profile; null for the generic one
     * @param stops the stops of the feed by stop_id: a platform that is clearly the one of another stop with the same
     *        name, the one across the street for instance, is not taken for being near
     * @return the platform, or null if there is none
     */
    public static OsmPrimitive findMatchingPlatform(
        GtfsStop stop,
        Map<String, List<OsmPrimitive>> platformsByRef,
        DataSet dataSet,
        GtfsOperatorProfile profile,
        Map<String, GtfsStop> stops
    ) {
        if (stop == null) {
            return null;
        }
        if (platformsByRef instanceof PlatformIndex index) {
            return index.assigned(withStop(stops, stop), dataSet, profile).get(stop.getStopId());
        }
        return PlatformAssignment.of(withStop(stops, stop).values(), platformsByRef, dataSet, profile)
            .get(stop.getStopId());
    }

    private static Map<String, GtfsStop> withStop(Map<String, GtfsStop> stops, GtfsStop stop) {
        return stops.containsKey(stop.getStopId()) ? stops : Map.of(stop.getStopId(), stop);
    }

    /** The platforms by reference, which also remembers which of them it gave to the stops that were asked about. */
    private static final class PlatformIndex extends HashMap<String, List<OsmPrimitive>> {
        private static final long serialVersionUID = 1L;
        private transient Map<String, GtfsStop> stops;
        private transient Map<String, OsmPrimitive> assigned;

        synchronized Map<String, OsmPrimitive> assigned(Map<String, GtfsStop> ofStops, DataSet dataSet,
            GtfsOperatorProfile profile) {
            if (ofStops.size() == 1) {
                // a stop on its own, between others maybe: what is known of those stays
                return PlatformAssignment.of(ofStops.values(), this, dataSet, profile);
            }
            if (stops != ofStops) {
                assigned = PlatformAssignment.of(ofStops.values(), this, dataSet, profile);
                stops = ofStops;
            }
            return assigned;
        }
    }

    /**
     * Returns the platform that has a reference of the stop, or null. A platform number does not count, as that is only
     * unique within a station.
     *
     * @param uniqueRef whether no other stop of the feed has the same reference; otherwise only the stop_id counts
     */
    static OsmPrimitive platformWithReference(GtfsStop stop, Map<String, List<OsmPrimitive>> platformsByRef,
        GtfsOperatorProfile profile, boolean uniqueRef) {
        List<OsmPrimitive> candidates = new ArrayList<>();
        if (!stop.getStopId().isEmpty()) {
            candidates.addAll(platformsByRef.getOrDefault(stop.getStopId(), List.of()));
        }
        String ref = profile != null ? profile.stopRef(stop) : stop.getEffectiveRef();
        if (uniqueRef && !ref.isEmpty()) {
            platformsByRef.getOrDefault(ref, List.of()).stream().filter(p -> !isOnlyPlatformNumber(p, ref, profile))
                .forEach(candidates::add);
        }
        if (candidates.isEmpty()) {
            return null;
        }
        // a platform mapped as a node goes before one mapped as a way, as the node is what a route's stop is
        List<OsmPrimitive> nodes = candidates.stream().filter(Node.class::isInstance).toList();
        OsmPrimitive node = nodes.isEmpty() ? null : closestPrimitive(stop, nodes, MAX_REF_MATCH_METERS);
        return node != null ? node : closestPrimitive(stop, candidates, MAX_REF_MATCH_METERS);
    }

    /**
     * Returns the platforms around the stop with their distance in metres, without those that are much nearer to
     * another one of the stops.
     *
     * @param sameName the stops of the feed with the same name
     */
    static Map<OsmPrimitive, Double> platformsAround(GtfsStop stop, DataSet dataSet, double maxDistance,
        Map<String, GtfsStop> sameName) {
        LatLon target = new LatLon(stop.getLat(), stop.getLon());
        BBox searchBox = GeometryUtils.bboxAround(target, maxDistance + 20.0);
        List<OsmPrimitive> nearby = new ArrayList<>();
        nearby.addAll(dataSet.searchNodes(searchBox));
        nearby.addAll(dataSet.searchWays(searchBox));
        Map<OsmPrimitive, Double> out = new LinkedHashMap<>();
        for (OsmPrimitive p : nearby) {
            LatLon center = isOsmPlatform(p) ? primitiveCenter(p) : null;
            double metres = center == null ? Double.POSITIVE_INFINITY : target.greatCircleDistance(center);
            if (metres < maxDistance && !isOfSameNamedStop(center, metres, stop, sameName)) {
                out.put(p, metres);
            }
        }
        return out;
    }

    /** Returns whether {@code local_ref}, the number of a platform in its station, is the only tag with this reference. */
    private static boolean isOnlyPlatformNumber(OsmPrimitive platform, String ref, GtfsOperatorProfile profile) {
        List<String> keys = profile != null ? profile.getStopRefKeys() : List.of(STOP_REF_KEYS);
        return keys.stream().filter(key -> !"local_ref".equals(key)).map(platform::get).filter(Objects::nonNull)
            .flatMap(value -> Arrays.stream(value.split(";"))).noneMatch(part -> ref.equals(part.trim()));
    }

    /** Returns how far the platform is from the stop; 0 if the feed does not say where the stop is. */
    static double distanceMetres(GtfsStop stop, OsmPrimitive platform) {
        LatLon center = primitiveCenter(platform);
        return !stop.hasValidCoords() ? 0 : center == null ? Double.POSITIVE_INFINITY
            : new LatLon(stop.getLat(), stop.getLon()).greatCircleDistance(center);
    }

    /** Within this distance of a stop, the platform with its number is the one, however near another one is. */
    static final double OTHER_NUMBERING_METRES = 10;

    /** How far a platform must be from a stop to be left to another stop of that name, which is much nearer to it. */
    private static final double OWN_PLATFORM_METRES = 15;

    /** Returns whether the feed has another stop with the same name, less than half as far from the platform. */
    private static boolean isOfSameNamedStop(LatLon platform, double metres, GtfsStop stop, Map<String, GtfsStop> stops) {
        return metres > OWN_PLATFORM_METRES && !stop.getStopName().isEmpty() && stops.values().stream()
            .anyMatch(other -> other.getStopName().equals(stop.getStopName()) && other.hasValidCoords()
                && !other.getStopId().equals(stop.getStopId())
                && platform.greatCircleDistance(new LatLon(other.getLat(), other.getLon())) < metres / 2);
    }

    /**
     * Returns whether the platform has a stop reference, and none of them is the one of {@code stop}.
     *
     * @param uniqueRef whether no other stop of the feed has the same reference; otherwise that says nothing
     */
    static boolean refersToOtherStop(OsmPrimitive platform, GtfsStop stop, GtfsOperatorProfile profile,
        boolean uniqueRef) {
        List<String> keys = profile != null ? profile.getStopRefKeys() : List.of(STOP_REF_KEYS);
        String own = profile != null ? profile.stopRef(stop) : stop.getEffectiveRef();
        boolean any = false;
        for (String key : keys) {
            String raw = platform.get(key);
            // the number of a platform does not tell which stop it is: OSM and the feed may number them differently
            if (raw == null || raw.isBlank() || "local_ref".equals(key)) {
                continue;
            }
            for (String part : raw.split(";")) {
                String ref = part.trim();
                if (ref.isEmpty() || (!uniqueRef && ref.equals(own) && !ref.equals(stop.getStopId()))) {
                    continue;
                }
                any = true;
                if (ref.equals(stop.getStopId()) || ref.equals(own)) {
                    return false;
                }
            }
        }
        return any;
    }

    /**
     * Creates a new platform node for a GTFS stop, with the tags of the profile.
     *
     * @param stop a GTFS stop with usable coordinates
     * @param mode the OSM route type of the line that calls there, {@code bus} for instance
     * @param profile the operator profile that says how its stops are tagged
     * @param routeRef the lines that call there, separated by semicolons; may be empty
     * @return a new platform node for that stop, with the tags of the profile; it is in no data set yet
     */
    public static Node newStopNode(GtfsStop stop, String mode, GtfsOperatorProfile profile, String routeRef) {
        return newStopNode(stop, mode, profile, routeRef, "");
    }

    /**
     * As {@link #newStopNode(GtfsStop, String, GtfsOperatorProfile, String)}, for a stop on a route of an agency. A
     * stop where several operators call gets the reference of each.
     *
     * @param stop a GTFS stop with usable coordinates
     * @param mode the OSM route type of the line that calls there
     * @param profile the operator profile that says how its stops are tagged
     * @param routeRef the lines that call there, separated by semicolons; may be empty
     * @param agencyId the agency_id of that route, for when it is not known who else calls there; may be empty
     * @return a new platform node for that stop
     */
    public static Node newStopNode(GtfsStop stop, String mode, GtfsOperatorProfile profile, String routeRef,
            String agencyId) {
        GtfsOperatorProfile activeProfile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        List<GtfsOperatorProfile> operators = activeProfile.forStop(stop.getStopId(), agencyId, Map.of());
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
        if (bus && activeProfile.hasBusStopTagOnly()) {
            n.remove("public_transport");
            n.remove("bus");
            n.put("highway", "bus_stop");
        }
        String operator = operators.stream().map(GtfsOperatorProfile::getOperatorTag).filter(t -> !t.isEmpty())
            .distinct().collect(java.util.stream.Collectors.joining(";"));
        if (!operator.isEmpty() && !n.hasKey("operator")) {
            n.put("operator", operator);
        }
        String normalizedName = activeProfile.normalizeStopName(stop);
        PlatformInName.Split platform = activeProfile.getPlatformInName().toLocalRef()
            ? activeProfile.getPlatformInName().split(normalizedName) : null;
        if (platform != null) {
            // the platform number goes to local_ref; the operator's own name keeps it
            n.put("name", platform.name());
            n.put("local_ref", platform.platform());
            for (GtfsOperatorProfile p : operators) {
                if (!p.getStopOperatorNameKey().isEmpty()) {
                    n.put(p.getStopOperatorNameKey(), normalizedName);
                }
            }
        } else if (!normalizedName.isEmpty()) {
            n.put("name", normalizedName);
        }
        if (!activeProfile.stopRef(stop).isEmpty()) {
            for (GtfsOperatorProfile p : operators) {
                n.put(p.getOperatorRefKey().isEmpty() ? "ref" : p.getOperatorRefKey(), activeProfile.stopRef(stop));
            }
        }
        if (routeRef != null && !routeRef.isBlank()) {
            n.put(activeProfile.getStopRouteRefKey(), RouteRefs.of("", routeRef, activeProfile).value());
        }
        n.put("gtfs:stop_id", stop.getStopId());
        if (GtfsOperatorProfile.isStopIdRedundant(n.getKeys())) {
            n.remove("gtfs:stop_id");
        }
        // a tag that the profile takes off the stops it updates is not put on a new one either
        activeProfile.stopTagsToRemoveAmong(n.keySet()).forEach(n::remove);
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
     * Returns {@code variant} at the bay where one of {@code routes} starts and ends, if it stands for variants that
     * differ only in that: the route that shares most platforms decides, and keeps its bay. Without such a bay the
     * variant is at the busiest one.
     */
    static GtfsVariant atBayOfRoute(GtfsVariant variant, List<Relation> routes, Map<String, GtfsStop> stops,
        Map<String, List<OsmPrimitive>> platformsByRef, DataSet dataSet, GtfsOperatorProfile profile) {
        if (routes.isEmpty() || variant.getBayVariants().isEmpty()) {
            return variant;
        }
        List<Set<PlatformKey>> platformsOfRoutes = new ArrayList<>(routes.size());
        for (Relation route : routes) {
            platformsOfRoutes.add(new HashSet<>(GtfsRouteMatcher.platformSequence(route)));
        }
        GtfsVariant best = variant;
        long most = -1;
        for (GtfsVariant bay : variant.getBayVariants()) {
            List<PlatformKey> platforms = resolveVariantPlatformKeys(bay, stops, platformsByRef, dataSet, profile);
            long shared = platformsOfRoutes.stream()
                .mapToLong(ofRoute -> platforms.stream().filter(ofRoute::contains).count()).max().orElse(0);
            if (shared > most) {
                most = shared;
                best = bay;
            }
        }
        return variant.atBay(best);
    }

    /**
     * Returns what the tag of a shorter variant says: its GTFS reference (the shape, else its first trip), the OSM
     * id of its first and of its last stop (type and number, {@code n123}; empty if the stop is not on the server),
     * the names of those two stops and when it runs, separated by semicolons without spaces, cut to the longest
     * value OSM takes.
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
            OsmPrimitive platform = findMatchingPlatform(stop, platformsByRef, dataSet, profile, stops);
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

    /** Returns the lines among {@code specs} that call at the stop, for its route_ref. */
    private static String appliedRouteRefs(List<VariantApplySpec> specs, String stopId, GtfsOperatorProfile profile) {
        Set<String> refs = new LinkedHashSet<>();
        for (VariantApplySpec spec : specs) {
            String ref = profile.lineForRouteRef(spec.getRoute());
            if (!ref.isEmpty() && spec.getVariant().getStopIds().contains(stopId)) {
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
        return resolveVariantPlatformKeys(variant, stops, platformsByRef, dataSet, GtfsOperatorProfile.GENERIC);
    }

    public static List<PlatformKey> resolveVariantPlatformKeys(
        GtfsVariant variant,
        Map<String, GtfsStop> stops,
        Map<String, List<OsmPrimitive>> platformsByRef,
        DataSet dataSet,
        GtfsOperatorProfile profile
    ) {
        List<PlatformKey> keys = new ArrayList<>();
        String prevStopId = null;
        for (String stopId : variant.getStopIds()) {
            if (stopId.equals(prevStopId)) {
                continue;
            }
            prevStopId = stopId;
            OsmPrimitive matched = findMatchingPlatform(stops.get(stopId), platformsByRef, dataSet, profile, stops);
            if (matched != null && matched.getUniqueId() != 0) {
                keys.add(new PlatformKey(matched.getType(), matched.getUniqueId()));
            }
        }
        return keys;
    }

    /**
     * Returns the platforms each stop of a variant can be at, without the stops that have none.
     *
     * @param route the GTFS route of the variant, or null if it is not known
     */
    static List<Set<PlatformKey>> resolveVariantCalls(GtfsVariant variant, GtfsRoute route, Map<String, GtfsStop> stops,
        Map<String, List<OsmPrimitive>> platformsByRef, DataSet dataSet, GtfsOperatorProfile profile) {
        return VariantCalls.of(variant, route, stops, platformsByRef, dataSet, profile).stream()
            .map(VariantCalls.Call::keys).filter(keys -> !keys.isEmpty()).toList();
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
        String fallbackRouteRef = activeProfile.lineForRouteRef(route);

        applyVariantToRelation(
            dataSet, route, variant, schedule, null, List.of(), stops, existingMatch, createMissingStopNodes,
            activeProfile, platformsByRef, createdPlaceholders, Map.of(),
            stopId -> fallbackRouteRef, commands, null
        );

        String desc = existingMatch != null
            ? tr("Update route relation from GTFS ({0})", variant.getShapeId())
            : tr("Create route relation from GTFS ({0})", variant.getShapeId());
        return new SequenceCommand(dataSet, desc, commands, false); // no commands if the route is as in the feed
    }

    /**
     * Resolves platforms, builds tags and merged members, and appends Add/Change commands for a single GTFS variant.
     *
     * @return the target relation (newly created {@code Relation} or modified copy of {@code existingMatch})
     */
    private static Relation applyVariantToRelation(
        DataSet dataSet,
        GtfsRoute route,
        GtfsVariant variant,
        GtfsVariantSchedule schedule,
        List<SubVariant> subVariants,
        List<String> via,
        Map<String, GtfsStop> stops,
        Relation existingMatch,
        boolean createMissingStopNodes,
        GtfsOperatorProfile activeProfile,
        Map<String, List<OsmPrimitive>> platformsByRef,
        Map<String, Node> placeholders,
        Map<String, String> inheritedTags,
        java.util.function.Function<String, String> placeholderRouteRef,
        List<Command> commands,
        List<String> colorChangeNotes
    ) {
        List<RelationMember> platformMembers = new ArrayList<>();
        boolean hasUnresolvedStops = false;
        String mode = route.getOsmRouteType();
        for (VariantCalls.Call call : VariantCalls.asInRoute(
                VariantCalls.of(variant, route, stops, platformsByRef, dataSet, activeProfile), existingMatch)) {
            GtfsStop stop = call.stop();
            OsmPrimitive platform = call.platform();
            if (platform == null && createMissingStopNodes && stop != null && stop.hasValidCoords()) {
                String stopId = stop.getStopId();
                Node placeholder = placeholders.computeIfAbsent(stopId, k -> {
                    Node n = newStopNode(stop, mode, activeProfile, placeholderRouteRef.apply(stopId),
                        route.getAgencyId());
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

        GtfsOperatorProfile routeProfile = activeProfile.forRoute(route);
        Relation target = existingMatch != null ? new Relation(existingMatch) : new Relation();
        removeTagsOfOtherOperator(target, routeProfile.getOperatorTag());
        for (Map.Entry<String, String> entry : inheritedTags.entrySet()) {
            if (target.get(entry.getKey()) == null || target.get(entry.getKey()).isBlank()) {
                target.put(entry.getKey(), entry.getValue());
            }
        }
        fromName = activeProfile.getPlatformInName().nameOnly(fromName);
        toName = activeProfile.getPlatformInName().nameOnly(toName);
        Map<String, String> before = target.getKeys();
        target.put("type", "route");
        target.put("route", mode);
        target.put("public_transport:version", "2");
        if (!routeProfile.getOperatorTag().isEmpty()) {
            target.put("operator", routeProfile.getOperatorTag());
        }
        String lineId = activeProfile.resolveLineId(variant.getRouteId());
        if (!lineId.isEmpty() && !routeProfile.getOperatorRefKey().isEmpty()) {
            target.put(routeProfile.getOperatorRefKey(), lineId);
        }
        String network = activeProfile.resolveNetwork(lineId);
        if (!network.isEmpty() && (target.get("network") == null || target.get("network").isBlank())) {
            target.put("network", network);
        }
        if (!route.getShortName().isEmpty()) {
            target.put("ref", routeProfile.getLinePrefixes().refOfRoute(target.get("ref"), route.getShortName()));
        }
        if (!fromName.isEmpty()) {
            target.put("from", fromName);
        }
        if (!toName.isEmpty()) {
            target.put("to", toName);
        }
        RouteNames names = activeProfile.getRouteNames();
        if (names.via() && !via.isEmpty() && !target.hasKey("via")) {
            target.put("via", String.join(";", via));
        }
        if (names.nameTag() == RouteNames.NameTag.WRITE) {
            if (!route.getShortName().isEmpty() && !fromName.isEmpty() && !toName.isEmpty()) {
                target.put("name", names.compose(target.getKeys()));
            }
        } else if (names.removesName()) {
            if (target.hasKey("name") && RouteNames.isComposed(target.get("name"), target.getKeys())) {
                target.remove("name");
            }
            String note = names.note(before, target.getKeys());
            if (note != null) {
                target.put("note", note);
            }
        }
        GtfsFeedTags.apply(target, activeProfile.getFeedTags().routeEdits(target.getKeys(), variant, true));
        // null: the caller does not note shorter variants; an empty list removes the tags left from before
        if (subVariants != null) {
            putSubVariantTags(target, subVariants, stops, platformsByRef, dataSet, activeProfile);
        }
        if (!route.getColor().isEmpty()) {
            String c = route.getColor();
            String gtfsColour = c.startsWith("#") ? c : "#" + c;
            if (colorChangeNotes != null) {
                String oldColour = existingMatch != null ? existingMatch.get("colour") : null;
                if (oldColour != null && !oldColour.isBlank() && !oldColour.equalsIgnoreCase(gtfsColour)) {
                    colorChangeNotes.add(tr("route {0}: colour {1} -> {2}",
                        existingMatch.getUniqueId() > 0 ? existingMatch.getUniqueId() : variant.getShapeId(),
                        oldColour, gtfsColour));
                }
            }
            target.put("colour", gtfsColour);
        }
        if (!route.getTextColor().isEmpty()) {
            String tc = route.getTextColor();
            String gtfsTextColour = tc.startsWith("#") ? tc : "#" + tc;
            if (colorChangeNotes != null) {
                String oldTextColour = existingMatch != null ? existingMatch.get("colour:text") : null;
                if (oldTextColour != null && !oldTextColour.isBlank()
                    && !oldTextColour.equalsIgnoreCase(gtfsTextColour)) {
                    colorChangeNotes.add(tr("route {0}: colour:text {1} -> {2}",
                        existingMatch.getUniqueId() > 0 ? existingMatch.getUniqueId() : variant.getShapeId(),
                        oldTextColour, gtfsTextColour));
                }
            }
            target.put("colour:text", gtfsTextColour);
        }
        if (schedule != null) {
            if (activeProfile.getScheduleOptions().openingHours() && !schedule.getOpeningHours().isEmpty()) {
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
        // a route the feed changes nothing about is not changed for the roles of its first and last stop either
        boolean changed = existingMatch == null || !target.getKeys().equals(existingMatch.getKeys())
            || !target.getMembers().equals(existingMatch.getMembers());
        if (changed && activeProfile.hasEndStopRoles()) {
            target.setMembers(EndStopRoles.assign(existingMatch == null ? List.of() : existingMatch.getMembers(),
                target.getMembers()));
        }

        if (existingMatch != null) {
            if (changed) {
                commands.add(new ChangeCommand(existingMatch, target));
            }
        } else {
            commands.add(new AddCommand(dataSet, target));
        }
        return target;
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
        return selectRouteMaster(dataSet, line, matchedRouteRelations, profile, List.of());
    }

    /**
     * As the other one, but a relation that has only the number of the line in common with it must be in the same
     * place too: many towns have a line 1.
     *
     * @param lineStops where the line stops; empty if that is not known
     */
    static Relation selectRouteMaster(
        DataSet dataSet,
        GtfsLine line,
        Set<Relation> matchedRouteRelations,
        GtfsOperatorProfile profile,
        Collection<LatLon> lineStops
    ) {
        if (dataSet == null || line == null) {
            return null;
        }
        GtfsOperatorProfile activeProfile = (profile != null ? profile : GtfsOperatorProfile.GENERIC).forLine(line);
        String opRefKey = activeProfile.getOperatorRefKey();
        String expectedLineId = activeProfile.operatorLineId(line);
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
            boolean refMatch = activeProfile.getLinePrefixes().isLine(r.get("ref"), expectedRef)
                && (expectedMode.isEmpty() || r.get("route_master") == null || expectedMode.equals(r.get("route_master")))
                && (expectedNet.isEmpty() || r.get("network") == null || expectedNet.equals(r.get("network")))
                && (expectedOp.isEmpty() || r.get("operator") == null || expectedOp.equals(r.get("operator")));
            if (exactLine || shared > 0 || (refMatch && isInSamePlace(r, lineStops, expectedOp, expectedNet))) {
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
            .thenComparing(r -> !activeProfile.getLinePrefixes().isLine(r.get("ref"), expectedRef))
            .thenComparingLong(Relation::getUniqueId));
        return candidates.get(0);
    }

    /**
     * Tells whether a route_master with the number of the line can be that line, judging by the stops of its routes.
     * If they are not loaded, its operator or network must be the one of the line, or it must have neither.
     */
    private static boolean isInSamePlace(Relation master, Collection<LatLon> lineStops, String operator, String network) {
        List<LatLon> stops = master.getMembers().stream().filter(RelationMember::isRelation)
            .flatMap(m -> m.getRelation().getMembers().stream()).filter(StopRoles::isStopLike)
            .map(m -> m.getMember().getBBox()).filter(BBox::isValid).map(BBox::getCenter).toList();
        if (!stops.isEmpty() && !lineStops.isEmpty()) {
            return stops.stream().anyMatch(s -> lineStops.stream()
                .anyMatch(l -> s.greatCircleDistance(l) <= SAME_PLACE_METERS));
        }
        return (master.get("operator") == null && master.get("network") == null)
            || (!operator.isEmpty() && operator.equals(master.get("operator")))
            || (!network.isEmpty() && network.equals(master.get("network")));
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
     * Builds the commands that apply a GTFS line to the data, creating or updating its routes and stops.
     *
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
        List<LatLon> lineStops = specs.stream().flatMap(s -> s.getVariant().getStopIds().stream()).distinct()
            .map(stops::get).filter(s -> s != null && s.hasValidCoords())
            .map(s -> new LatLon(s.getLat(), s.getLon())).toList();
        Relation existingMaster = selectRouteMaster(dataSet, line, existingMatchedRoutes, activeProfile, lineStops);

        // Collect inherited shared tags from existing route_master or matched route relations.
        String lineOperator = activeProfile.forLine(line).getOperatorTag();
        Map<String, String> inheritedTags = new LinkedHashMap<>();
        if (existingMaster != null) {
            copySharedTags(existingMaster, inheritedTags, lineOperator);
        }
        for (Relation matched : existingMatchedRoutes) {
            copySharedTags(matched, inheritedTags, lineOperator);
        }

        List<Relation> appliedRouteRelations = new ArrayList<>(specs.size());
        for (VariantApplySpec spec : specs) {
            Relation existingMatch = spec.getExistingMatch();
            Relation target = applyVariantToRelation(
                dataSet, spec.getRoute(), spec.getVariant(), spec.getSchedule(), spec.getSubVariants(),
                spec.getVia(), stops, existingMatch, createMissingStopNodes, activeProfile, platformsByRef, sharedPlaceholders,
                inheritedTags,
                stopId -> {
                    String routeRef = stopRouteRefs == null ? null : stopRouteRefs.get(stopId);
                    if (routeRef == null || routeRef.isBlank()) {
                        routeRef = appliedRouteRefs(specs, stopId, activeProfile);
                    }
                    return routeRef;
                },
                commands, colorChangeNotes
            );
            // Capture any newly populated shared tags for the route_master.
            copySharedTags(target, inheritedTags, lineOperator);
            appliedRouteRelations.add(existingMatch != null ? existingMatch : target);
        }

        // Create or update the parent type=route_master relation.
        if (!appliedRouteRelations.isEmpty()) {
            Relation masterTarget = existingMaster != null ? new Relation(existingMaster) : new Relation();
            removeTagsOfOtherOperator(masterTarget, lineOperator);
            for (Map.Entry<String, String> entry : inheritedTags.entrySet()) {
                if (masterTarget.get(entry.getKey()) == null || masterTarget.get(entry.getKey()).isBlank()) {
                    masterTarget.put(entry.getKey(), entry.getValue());
                }
            }
            String masterMode = line.getOsmRouteType().isEmpty()
                ? specs.get(0).getRoute().getOsmRouteType() : line.getOsmRouteType();
            masterTarget.put("type", "route_master");
            masterTarget.put("route_master", masterMode);
            GtfsOperatorProfile lineProfile = activeProfile.forLine(line);
            if (!lineProfile.getOperatorTag().isEmpty()) {
                masterTarget.put("operator", lineProfile.getOperatorTag());
            }
            if (!line.getNetwork().isEmpty()
                && (masterTarget.get("network") == null || masterTarget.get("network").isBlank())) {
                masterTarget.put("network", line.getNetwork());
            }
            if (!line.getShortName().isEmpty()) {
                masterTarget.put("ref", lineProfile.getLinePrefixes().refOfRoute(masterTarget.get("ref"),
                    line.getShortName()));
            }
            if (!lineProfile.getOperatorRefKey().isEmpty() && !lineProfile.operatorLineId(line).isEmpty()) {
                masterTarget.put(lineProfile.getOperatorRefKey(), lineProfile.operatorLineId(line));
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

            GtfsFeedTags.apply(masterTarget, activeProfile.getFeedTags().masterEdits(masterTarget.getKeys(),
                specs.stream().map(s -> s.getVariant().getRouteId()).toList(), line.getRouteIds()));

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
            ? trn("Update line {0} (route_master + {1} route) from GTFS",
                "Update line {0} (route_master + {1} routes) from GTFS",
                specs.size(), line.getShortName(), specs.size())
            : trn("Create line {0} (route_master + {1} route) from GTFS",
                "Create line {0} (route_master + {1} routes) from GTFS",
                specs.size(), line.getShortName(), specs.size());
        return new LineApplyResult(new SequenceCommand(desc, commands), colorChangeNotes);
    }

    private static void copySharedTags(Relation source, Map<String, String> dest, String operator) {
        boolean ofOther = isOfOtherOperator(source, operator);
        for (String key : SHARED_MASTER_TAG_KEYS) {
            String val = source.get(key);
            if (val != null && !val.isBlank() && !(ofOther && key.startsWith("operator"))) {
                dest.putIfAbsent(key, val);
            }
        }
    }

    /** Returns whether the relation has an operator tag that does not name the operator. */
    private static boolean isOfOtherOperator(Relation relation, String operator) {
        String own = relation.get("operator");
        return own != null && !own.isBlank() && !operator.isEmpty()
            && Arrays.stream(own.split(";")).noneMatch(o -> operator.equalsIgnoreCase(o.trim()));
    }

    /** Takes off the tags about the operator that a route or route_master no longer has, operator:wikidata for instance. */
    private static void removeTagsOfOtherOperator(Relation relation, String operator) {
        if (isOfOtherOperator(relation, operator)) {
            relation.keySet().stream().filter(k -> k.startsWith("operator:")).toList().forEach(relation::remove);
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

    /** Returns whether the stop is at least as near to {@code way} as to {@code other}. */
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
        for (int i = 0; i < existing.size(); i++) {
            RelationMember m = existing.get(i);
            String role = m.getRole() == null ? "" : m.getRole();
            if (!role.startsWith("platform") && GtfsRouteMatcher.isPlatformMember(existing, i)) {
                // a pole beside the road with the role of a stop position: stop_exit_only becomes platform_exit_only
                role = role.isEmpty() ? "platform" : role.replaceFirst("^stop", "platform");
                m = new RelationMember(role, m.getMember());
            }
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

    /** Returns the position of a node, or the middle of a way; null for a relation, which is never a match by place. */
    static LatLon primitiveCenter(OsmPrimitive p) {
        if (p instanceof Node n) {
            return n.getCoor();
        }
        if (p instanceof Way w && w.getNodesCount() > 0) {
            return w.getBBox().getCenter();
        }
        return null;
    }
}
