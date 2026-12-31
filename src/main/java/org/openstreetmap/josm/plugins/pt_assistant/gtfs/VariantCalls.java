// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.StopWayFinder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.TrafficSide;

/**
 * Finds the platforms one variant of a line calls at.
 *
 * <p>Some feeds have one stop for both sides of the street, somewhere between the poles. The platform nearest to it is
 * then the right one in one direction at most. For such a stop, the platforms around it with its name are compared: the
 * one that lists the line in its tags, on the side of the road the vehicles drive on, is taken. An OSM route that is matched to the variant knows better:
 * {@link #asInRoute}.
 */
final class VariantCalls {

    /** How far from the stop of the feed a platform with its name may be. */
    private static final double SAME_NAME_METRES = 150;
    /** Other stops with the same name this far away belong to the same place. */
    static final double SAME_PLACE_METRES = 300;
    /** Two stops of the feed this close together are one stop, listed twice. */
    private static final double SAME_SPOT_METRES = 5;
    /** A platform this near to the stop is the one, whatever its name. */
    private static final double SURE_METRES = 10;
    /** How far from a platform its road may be. */
    private static final double ROAD_METRES = 25;
    /** A road at a larger angle than this (its cosine) to the way to the next stop does not tell the direction. */
    private static final double MIN_ALONG = 0.3;
    /** A shorter name is too common to be found at the end of a longer one. */
    private static final int MIN_NAME_LENGTH = 4;

    private static final Set<String> ROAD_MODES = Set.of("bus", "trolleybus", "coach", "share_taxi", "minibus");
    private static final Set<String> TRACK_MODES = Set.of("train", "subway", "light_rail", "monorail");

    /**
     * A stop of a variant.
     *
     * @param stop the GTFS stop, or null if the feed does not have it
     * @param platform its platform, or null if there is none
     * @param others the other platforms it can be, because the feed does not say on which side of the street the stop is
     */
    record Call(GtfsStop stop, OsmPrimitive platform, List<OsmPrimitive> others) {
        /** Returns the platform and the others. */
        Set<PlatformKey> keys() {
            Set<PlatformKey> keys = new LinkedHashSet<>();
            if (platform != null) {
                keys.add(key(platform));
            }
            others.forEach(p -> keys.add(key(p)));
            return keys;
        }
    }

    private final String mode;
    private final String line;
    private final LinePrefixes prefixes;
    private final Map<String, GtfsStop> stops;
    private final Map<String, List<OsmPrimitive>> platformsByRef;
    private final DataSet dataSet;
    private final GtfsOperatorProfile profile;
    /** What the references of the feed look like; null until that is needed. */
    private Set<String> feedNumbers;
    /** Whether a platform has the reference of a stop of the feed. */
    private boolean numbersOnPlatforms;

    private VariantCalls(GtfsRoute route, Map<String, GtfsStop> stops, Map<String, List<OsmPrimitive>> platformsByRef,
        DataSet dataSet, GtfsOperatorProfile profile) {
        this.mode = route == null ? "" : route.getOsmRouteType().toLowerCase(Locale.ROOT);
        this.line = route == null ? "" : route.getShortName();
        this.stops = stops;
        this.platformsByRef = platformsByRef;
        this.dataSet = dataSet;
        this.profile = profile != null ? profile : GtfsOperatorProfile.GENERIC;
        this.prefixes = route == null ? LinePrefixes.NONE : this.profile.linePrefixesOf(route.getAgencyId());
    }

    /**
     * Finds the platforms of a variant.
     *
     * @param variant the GTFS variant
     * @param route the GTFS route of the variant, or null if it is not known
     * @param stops the stops of the feed, by stop_id
     * @param platformsByRef the platforms by their references, from {@link GtfsOsmIntegrator#indexPlatformsByRef}
     * @param dataSet the OSM data
     * @param profile the operator profile; null for the generic one
     * @return one call for each stop of the variant; the same stop twice in a row is one call
     */
    static List<Call> of(GtfsVariant variant, GtfsRoute route, Map<String, GtfsStop> stops,
        Map<String, List<OsmPrimitive>> platformsByRef, DataSet dataSet, GtfsOperatorProfile profile) {
        List<GtfsStop> sequence = new ArrayList<>();
        String previous = null;
        for (String stopId : variant.getStopIds()) {
            if (!stopId.equals(previous)) {
                sequence.add(stops.get(stopId));
            }
            previous = stopId;
        }
        VariantCalls finder = new VariantCalls(route, stops, platformsByRef, dataSet, profile);
        List<Call> calls = new ArrayList<>(sequence.size());
        for (int i = 0; i < sequence.size(); i++) {
            calls.add(finder.call(sequence.get(i), i == 0 ? null : sequence.get(i - 1),
                i + 1 == sequence.size() ? null : sequence.get(i + 1)));
        }
        return calls;
    }

    /**
     * Returns the calls with the platforms of an OSM route, where that has one of those a stop can be.
     *
     * @param route the OSM route the variant is matched to, or null
     */
    static List<Call> asInRoute(List<Call> calls, Relation route) {
        if (route == null) {
            return calls;
        }
        List<PlatformKey> ofRoute = new ArrayList<>(GtfsRouteMatcher.platformSequence(route));
        List<Call> out = new ArrayList<>(calls.size());
        for (Call call : calls) {
            List<OsmPrimitive> options = new ArrayList<>(call.others());
            if (call.platform() != null) {
                options.add(0, call.platform());
            }
            // a route that calls at a stop twice can do so on both sides of the street: each platform goes to one call
            OsmPrimitive own = options.stream().filter(p -> ofRoute.contains(key(p)))
                .min(Comparator.comparingInt(p -> ofRoute.indexOf(key(p)))).orElse(null);
            if (own == null) {
                out.add(call);
            } else {
                ofRoute.remove(key(own));
                options.remove(own);
                out.add(new Call(call.stop(), own, options));
            }
        }
        return out;
    }

    private static PlatformKey key(OsmPrimitive platform) {
        return new PlatformKey(platform.getType(), platform.getUniqueId());
    }

    private Call call(GtfsStop stop, GtfsStop previous, GtfsStop next) {
        OsmPrimitive nearest = GtfsOsmIntegrator.findMatchingPlatform(stop, platformsByRef, dataSet, profile, stops);
        if (stop == null || dataSet == null || !stop.hasValidCoords()
            || (nearest != null && refersTo(nearest, stop))) {
            return new Call(stop, nearest, List.of());
        }
        List<OsmPrimitive> around = platformsAround(stop);
        if (nearest != null && !servesMode(nearest, mode)) {
            Set<OsmPrimitive> ofOthers = platformsOfOtherStops(stop);
            nearest = around.stream().filter(p -> !ofOthers.contains(p)
                && metres(stop, p) < profile.getStopMatchDistanceMeters()).findFirst().orElse(null);
        }
        if (hasOtherStopOfThatName(stop)) {
            // the feed has a stop for each side of the street
            return new Call(stop, nearest, List.of());
        }
        List<OsmPrimitive> sameName = new ArrayList<>(around.stream().filter(p -> hasNameOf(p, stop)).toList());
        if (sameName.isEmpty()) {
            return new Call(stop, nearest, List.of());
        }
        OsmPrimitive chosen = nearest;
        if (chosen != null && !sameName.contains(chosen)) {
            if (!chosen.hasKey("name") || metres(stop, chosen) <= SURE_METRES) {
                sameName.add(0, chosen);
            } else {
                chosen = sameName.get(0);
            }
        }
        // the platforms that say the line calls there go before the others, if one of them can be right
        List<OsmPrimitive> ofLine = sameName.stream().filter(this::namesLine).toList();
        List<OsmPrimitive> pool = ofLine.stream().anyMatch(p -> side(p, previous, stop, next) >= 0) ? ofLine : sameName;
        if (chosen == null || !pool.contains(chosen)) {
            chosen = pool.get(0);
        }
        if (side(chosen, previous, stop, next) < 0) {
            chosen = pool.stream().filter(p -> side(p, previous, stop, next) > 0).findFirst().orElse(chosen);
        }
        sameName.remove(chosen);
        return new Call(stop, chosen, List.copyOf(sameName));
    }

    /** Returns whether the lines on the platform's tags include the one of the variant. */
    private boolean namesLine(OsmPrimitive platform) {
        return !line.isEmpty() && Stream.of(profile.getStopRouteRefKey(), "route_ref").map(platform::get)
            .anyMatch(value -> RouteRefs.contains(value, prefixes, line));
    }

    /** Returns whether a tag of the platform says that it is the one of the stop. */
    private boolean refersTo(OsmPrimitive platform, GtfsStop stop) {
        String ref = profile.stopRef(stop);
        boolean uniqueRef = ref.isEmpty() || stops.values().stream().filter(s -> ref.equals(profile.stopRef(s))).limit(2)
            .count() < 2;
        return GtfsOsmIntegrator.platformWithReference(stop, platformsByRef, profile, uniqueRef) == platform;
    }

    /** Returns the platforms for the mode around the stop that no tag gives to another one: nodes first, nearest first. */
    private List<OsmPrimitive> platformsAround(GtfsStop stop) {
        Map<OsmPrimitive, Double> metres = new LinkedHashMap<>();
        GtfsOsmIntegrator.platformsAround(stop, dataSet, SAME_NAME_METRES, Map.of()).forEach((p, distance) -> {
            if (servesMode(p, mode) && (!GtfsOsmIntegrator.refersToOtherStop(p, stop, profile, true)
                || hasNumberOfOtherKind(p))) {
                metres.put(p, distance);
            }
        });
        return metres.keySet().stream().sorted(Comparator.comparing((OsmPrimitive p) -> !(p instanceof Node))
            .thenComparing(metres::get)).toList();
    }

    /**
     * Returns whether the numbers of the platform cannot be those of a stop of the feed: they look different from all of
     * them (five digits instead of nine, for instance), and no stop of the feed has its number on a platform.
     */
    private boolean hasNumberOfOtherKind(OsmPrimitive platform) {
        if (feedNumbers == null) {
            feedNumbers = new HashSet<>();
            boolean onPlatforms = false;
            for (GtfsStop stop : stops.values()) {
                feedNumbers.add(kindOf(stop.getStopId()));
                feedNumbers.add(kindOf(profile.stopRef(stop)));
                onPlatforms |= GtfsOsmIntegrator.platformWithReference(stop, platformsByRef, profile, true) != null;
            }
            numbersOnPlatforms = onPlatforms;
        }
        return !numbersOnPlatforms && profile.getStopRefKeys().stream().filter(key -> !"local_ref".equals(key))
            .map(platform::get).filter(Objects::nonNull).flatMap(value -> Arrays.stream(value.split(";")))
            .noneMatch(ref -> feedNumbers.contains(kindOf(ref)));
    }

    /** Returns the reference with every digit replaced by 0 and every letter by a. */
    private static String kindOf(String ref) {
        return ref.trim().replaceAll("\\p{L}", "a").replaceAll("\\d", "0");
    }

    private Set<OsmPrimitive> platformsOfOtherStops(GtfsStop stop) {
        Set<OsmPrimitive> out = Collections.newSetFromMap(new IdentityHashMap<>());
        for (GtfsStop other : stops.values()) {
            if (!other.getStopId().equals(stop.getStopId()) && metres(stop, other) <= SAME_PLACE_METRES) {
                OsmPrimitive platform = GtfsOsmIntegrator.findMatchingPlatform(other, platformsByRef, dataSet, profile,
                    stops);
                if (platform != null) {
                    out.add(platform);
                }
            }
        }
        return out;
    }

    private boolean hasOtherStopOfThatName(GtfsStop stop) {
        return stops.values().stream().anyMatch(other -> other.getStopName().equals(stop.getStopName())
            && !other.getStopId().equals(stop.getStopId()) && metres(stop, other) > SAME_SPOT_METRES
            && metres(stop, other) <= SAME_PLACE_METRES);
    }

    private static double metres(GtfsStop stop, GtfsStop other) {
        return !other.hasValidCoords() ? Double.POSITIVE_INFINITY : at(stop).greatCircleDistance(at(other));
    }

    private static double metres(GtfsStop stop, OsmPrimitive platform) {
        return GtfsOsmIntegrator.distanceMetres(stop, platform);
    }

    private static LatLon at(GtfsStop stop) {
        return new LatLon(stop.getLat(), stop.getLon());
    }

    /** Returns whether the platform is named as the stop is; one of the two may have the town before it. */
    private boolean hasNameOf(OsmPrimitive platform, GtfsStop stop) {
        String osm = GtfsModels.safe(platform.get("name")).toLowerCase(Locale.ROOT);
        if (osm.isEmpty()) {
            return false;
        }
        for (String name : new HashSet<>(List.of(GtfsModels.safe(stop.getStopName()),
            GtfsModels.safe(profile.normalizeStopName(stop))))) {
            String ofFeed = name.toLowerCase(Locale.ROOT);
            if (osm.equals(ofFeed) || endsWithName(osm, ofFeed) || endsWithName(ofFeed, osm)) {
                return true;
            }
        }
        return false;
    }

    private static boolean endsWithName(String longer, String name) {
        return name.length() >= MIN_NAME_LENGTH && longer.endsWith(" " + name);
    }

    /**
     * Returns whether vehicles of the mode can stop at the platform, by its tags. A platform that does not say what it is
     * for serves any mode.
     */
    static boolean servesMode(OsmPrimitive platform, String mode) {
        boolean road = platform.hasTag("highway", "bus_stop", "platform")
            || ROAD_MODES.stream().anyMatch(platform::isKeyTrue);
        boolean track = platform.hasTag("railway", "platform", "tram_stop", "station", "halt")
            || platform.isKeyTrue("tram") || TRACK_MODES.stream().anyMatch(platform::isKeyTrue);
        if (ROAD_MODES.contains(mode)) {
            return road || !track;
        }
        return !TRACK_MODES.contains(mode) || track || !road;
    }

    /**
     * Returns on which side of its road the platform is, for a vehicle that calls at the stop between two others.
     *
     * @return 1 for the side the vehicles stop at, -1 for the other one, 0 if that cannot be told
     */
    private int side(OsmPrimitive platform, GtfsStop previous, GtfsStop stop, GtfsStop next) {
        LatLon at = GtfsOsmIntegrator.primitiveCenter(platform);
        if (at == null) {
            return 0;
        }
        LatLon[] road = roadAt(at);
        if (road == null) {
            return 0;
        }
        double in = previous == null || !previous.hasValidCoords() ? 0 : along(road, at(previous), at(stop));
        double out = next == null || !next.hasValidCoords() ? 0 : along(road, at(stop), at(next));
        boolean forward = in > MIN_ALONG || out > MIN_ALONG;
        boolean backward = in < -MIN_ALONG || out < -MIN_ALONG;
        if (forward == backward) {
            // the road is not on the way to either of them, or the vehicle turns here
            return 0;
        }
        return TrafficSide.of(road[forward ? 0 : 1], road[forward ? 1 : 0], at, !profile.isLeftHandTraffic());
    }

    /** Returns the cosine of the angle between the road and the line from one place to another. */
    private static double along(LatLon[] road, LatLon from, LatLon to) {
        double[] r = GeometryUtils.eastNorthMetres(road[0], road[1]);
        double[] d = GeometryUtils.eastNorthMetres(from, to);
        double length = Math.hypot(r[0], r[1]) * Math.hypot(d[0], d[1]);
        return length == 0 ? 0 : (r[0] * d[0] + r[1] * d[1]) / length;
    }

    /** Returns the ends of the stretch of road nearest to the platform, or null if there is no road near it. */
    private LatLon[] roadAt(LatLon platform) {
        LatLon[] best = null;
        double bestMetres = ROAD_METRES;
        for (Way way : dataSet.searchWays(GeometryUtils.bboxAround(platform, ROAD_METRES))) {
            if (!way.isUsable() || !way.hasKey("highway", "railway") || GtfsOsmIntegrator.isOsmPlatform(way)
                || (!mode.isEmpty() && !StopWayFinder.isWaySuitableForMode(mode, way))) {
                continue;
            }
            for (int i = 1; i < way.getNodesCount(); i++) {
                Node a = way.getNode(i - 1);
                Node b = way.getNode(i);
                if (!a.isLatLonKnown() || !b.isLatLonKnown() || a == b) {
                    continue;
                }
                double metres = metres(platform, a.getCoor(), b.getCoor());
                if (metres < bestMetres) {
                    bestMetres = metres;
                    best = new LatLon[] {a.getCoor(), b.getCoor()};
                }
            }
        }
        return best;
    }

    private static double metres(LatLon point, LatLon from, LatLon to) {
        double[] s = GeometryUtils.eastNorthMetres(from, to);
        double[] p = GeometryUtils.eastNorthMetres(from, point);
        double length = s[0] * s[0] + s[1] * s[1];
        double t = length == 0 ? 0 : Math.max(0, Math.min(1, (p[0] * s[0] + p[1] * s[1]) / length));
        return Math.hypot(p[0] - t * s[0], p[1] - t * s[1]);
    }
}
