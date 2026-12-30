// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.sql.SQLException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

import org.openstreetmap.josm.data.coor.ILatLon;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsLookupGeometry.Segment;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;

/** Matches a snapshot of the relation editor against the feeds currently open in JOSM. */
final class GtfsRelationMatcher {
    private static final Comparator<Evidence> BEST_FIRST = Comparator.comparing(Evidence::shape)
        .thenComparing(Evidence::route).thenComparingInt(e -> -e.mismatch()).thenComparingInt(Evidence::shared)
        .thenComparing(Evidence::anchored).reversed();
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern WORD_SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final int SAME_REF_METRES = 150;
    private static final int SAME_NAME_METRES = 350;

    private GtfsRelationMatcher() {
    }

    record Feed(DuckDbGtfsFeed data, String id, String source, GtfsOperatorProfile profile, List<GtfsLine> lines) {
        Feed {
            lines = List.copyOf(lines);
        }
    }

    record Stop(PlatformKey key, Map<String, String> tags, LatLon location) {
    }

    record Route(long relationId, Map<String, String> tags, List<Stop> stops, List<Segment> itinerary) {
        String tag(String key) {
            return tags.getOrDefault(key, "").trim();
        }

        /** Returns a GTFS id, as far as it is of the feed of the profile. */
        String gtfsId(String key, GtfsOperatorProfile profile) {
            return profile.getFeedTags().get(tags, key);
        }
    }

    record Query(Route line, List<Route> routes) {
    }

    record Variant(GtfsRoute route, GtfsVariant pattern, String destination, Evidence evidence) {
    }

    record RouteChoices(Route relation, List<Variant> variants) {
    }

    record LineMatch(Feed feed, GtfsLine line, List<RouteChoices> choices) {
        boolean isUnambiguous() {
            return choices.stream().allMatch(choice -> choice.variants().size() == 1);
        }

        String label() {
            return line.getDisplayLabel() + " (" + feed.source() + ")";
        }
    }

    record Evidence(boolean shape, boolean route, int mismatch, int shared, boolean anchored) {
    }

    private record StopMatch(PlatformKey key, boolean reliable, boolean geolocated) {
    }

    static List<LineMatch> match(Query query, List<Feed> feeds) throws SQLException {
        List<LineMatch> matches = new ArrayList<>();
        String masterRef = query.line() == null ? "" : query.line().tag("ref");
        for (Feed feed : feeds) {
            List<String> shapeIds = query.routes().stream()
                .filter(route -> route.gtfsId(GtfsFeedTags.ROUTE_ID, feed.profile()).isEmpty())
                .map(route -> route.gtfsId(GtfsFeedTags.SHAPE_ID, feed.profile()))
                .filter(shape -> !shape.isEmpty()).distinct().toList();
            Map<String, Set<String>> routesByShape = feed.data().loadRouteIdsForShapes(shapeIds);
            for (GtfsLine line : feed.lines()) {
                if (Thread.currentThread().isInterrupted()) {
                    return List.of();
                }
                List<Route> candidates = candidateRelations(query, line, feed.profile(), routesByShape);
                if (candidates.isEmpty()) {
                    continue;
                }
                List<GtfsVariant> patterns = feed.data().loadStopPatterns(line.getRouteIds(), false, 1);
                Set<String> stopIds = new LinkedHashSet<>();
                patterns.forEach(pattern -> stopIds.addAll(pattern.getStopIds()));
                if (stopIds.isEmpty()) {
                    continue;
                }
                Map<String, GtfsStop> stops = feed.data().loadStops(stopIds);
                Map<String, List<Segment>> shapes = Map.of();
                if (candidates.stream().anyMatch(relation -> !relation.itinerary().isEmpty())) {
                    List<String> patternShapes = patterns.stream().map(GtfsVariant::getShapeId)
                        .filter(id -> !id.isEmpty()).distinct().toList();
                    shapes = new HashMap<>();
                    for (var entry : feed.data().loadShapes(patternShapes).entrySet()) {
                        shapes.put(entry.getKey(), GtfsLookupGeometry.segments(entry.getValue().stream()
                            .map(point -> location(point.getLat(), point.getLon())).toList()));
                    }
                }
                List<RouteChoices> choices = new ArrayList<>();
                for (Route relation : candidates) {
                    String publicRef = relation.tag("ref").isEmpty() ? masterRef : relation.tag("ref");
                    List<Variant> variants = matchingVariants(relation, line, patterns, stops, shapes, feed.profile(), publicRef);
                    if (!variants.isEmpty()) {
                        choices.add(new RouteChoices(relation, variants));
                    }
                }
                if (!choices.isEmpty()) {
                    matches.add(new LineMatch(feed, line, List.copyOf(choices)));
                }
            }
        }
        // A feed-scoped explicit shape or route match takes precedence over an inferred line.
        int strongest = matches.stream().mapToInt(GtfsRelationMatcher::explicitEvidence).max().orElse(0);
        if (strongest > 0) {
            return matches.stream().filter(match -> explicitEvidence(match) == strongest).toList();
        }
        // A proven local match outranks a name-only suggestion of unknown whereabouts. Keep local alternatives.
        boolean localMatch = matches.stream().anyMatch(GtfsRelationMatcher::hasGeographicEvidence);
        return localMatch ? matches.stream().filter(GtfsRelationMatcher::hasGeographicEvidence).toList() : matches;
    }

    private static int explicitEvidence(LineMatch match) {
        return match.choices().stream().flatMap(choice -> choice.variants().stream())
            .mapToInt(variant -> (variant.evidence().shape() ? 2 : 0) + (variant.evidence().route() ? 1 : 0))
            .max().orElse(0);
    }

    private static boolean hasGeographicEvidence(LineMatch match) {
        return match.choices().stream().flatMap(choice -> choice.variants().stream())
            .anyMatch(variant -> variant.evidence().anchored());
    }

    static List<Route> candidateRelations(Query query, GtfsLine line, GtfsOperatorProfile feedProfile,
        Map<String, Set<String>> routesByShape) {
        GtfsOperatorProfile profile = feedProfile.forLine(line);
        if (query.line() != null && !compatibleLine(query.line(), line, profile)) {
            return List.of();
        }
        List<Route> candidates = new ArrayList<>();
        for (Route relation : query.routes()) {
            if (!compatibleLine(relation, line, profile)) {
                continue;
            }
            Set<String> shapeRoutes = routesByShape.getOrDefault(relation.gtfsId(GtfsFeedTags.SHAPE_ID, profile), Set.of());
            boolean knownShape = line.getRouteIds().stream().anyMatch(shapeRoutes::contains);
            boolean inheritsLine = relation.tag("ref").isEmpty() && query.line() != null
                && identifiesLine(query.line(), line, profile);
            if (knownShape || inheritsLine || identifiesLine(relation, line, profile)) {
                candidates.add(relation);
            }
        }
        return candidates;
    }

    private static boolean identifiesLine(Route relation, GtfsLine line, GtfsOperatorProfile profile) {
        String operatorRef = operatorRef(relation, profile);
        return (!operatorRef.isEmpty() && operatorRef.equals(profile.operatorLineId(line)))
            || matchesLinePublicRef(relation.tag("ref"), line, profile)
            || Arrays.stream(relation.gtfsId(GtfsFeedTags.ROUTE_ID, profile).split(";")).map(String::trim)
                .anyMatch(line.getRouteIds()::contains);
    }

    private static boolean matchesLinePublicRef(String publicRef, GtfsLine line, GtfsOperatorProfile profile) {
        return matchesPublicRef(publicRef, line.getShortName(), profile)
            || line.getRoutes().stream().anyMatch(route -> matchesPublicRef(publicRef, route.getShortName(), profile));
    }

    private static boolean matchesPublicRef(String osmRef, String shortName, GtfsOperatorProfile profile) {
        return RouteRefs.contains(osmRef, profile.getLinePrefixes(), shortName);
    }

    private static boolean compatibleLine(Route relation, GtfsLine line, GtfsOperatorProfile profile) {
        String mode = relation.tag("route");
        if (mode.isEmpty()) {
            mode = relation.tag("route_master");
        }
        return compatible(mode, line.getOsmRouteType())
            && compatible(relation.tag("operator"), profile.getOperatorTag())
            && compatibleNetwork(relation.tag("network"), line.getNetwork(), profile)
            && compatible(operatorRef(relation, profile), profile.operatorLineId(line));
    }

    private static boolean compatibleNetwork(String network, String lineNetwork, GtfsOperatorProfile profile) {
        return compatible(network, lineNetwork)
            || network.equalsIgnoreCase(profile.getOperatorTag())
            || network.equalsIgnoreCase(profile.getNetworkDisplayNames().getOrDefault(lineNetwork, ""))
            || network.equalsIgnoreCase(profile.resolveNetworkDisplayName(lineNetwork));
    }

    private static boolean compatible(String actual, String expected) {
        return actual.isEmpty() || expected.isEmpty() || actual.equalsIgnoreCase(expected);
    }

    private static String operatorRef(Route relation, GtfsOperatorProfile profile) {
        String key = profile.getOperatorRefKey();
        return key.isEmpty() ? "" : relation.tag(key);
    }

    static List<Variant> matchingVariants(Route relation, GtfsLine line, List<GtfsVariant> patterns,
        Map<String, GtfsStop> stops, Map<String, List<Segment>> shapes, GtfsOperatorProfile profile, String publicRef) {
        Map<String, GtfsRoute> routesById = new HashMap<>();
        line.getRoutes().forEach(route -> routesById.put(route.getRouteId(), route));
        Map<String, StopMatch> platformByStopId = new HashMap<>();
        Map<PlatformKey, Set<String>> platformNames = new HashMap<>();
        for (Stop platform : relation.stops()) {
            String name = platform.tags().getOrDefault("name", "");
            platformNames.put(platform.key(), nameForms(name, profile.normalizeStopName(name)));
        }
        List<PlatformKey> osmSequence = relation.stops().stream().map(Stop::key).toList();
        String routeId = relation.gtfsId(GtfsFeedTags.ROUTE_ID, profile);
        String shapeId = relation.gtfsId(GtfsFeedTags.SHAPE_ID, profile);
        GtfsOperatorProfile ofLine = profile.forLine(line);
        boolean hasMatchingRef = line.getRoutes().stream()
            .anyMatch(route -> matchesPublicRef(publicRef, route.getShortName(), ofLine));
        boolean mayInferFromGeometry = hasMatchingRef || matchesPublicRef(publicRef, line.getShortName(), ofLine);
        GtfsLookupGeometry geometry = new GtfsLookupGeometry(relation.itinerary());
        List<Variant> matches = new ArrayList<>();
        for (GtfsVariant pattern : patterns) {
            GtfsRoute route = routesById.get(pattern.getRouteId());
            boolean exactRoute = routeId.equals(pattern.getRouteId());
            if (route == null || (routesById.containsKey(routeId) && !exactRoute)) {
                continue;
            }
            boolean exactShape = !shapeId.isEmpty() && shapeId.equals(pattern.getShapeId())
                && (routeId.isEmpty() || exactRoute);
            if (!exactShape && !exactRoute && hasMatchingRef && !matchesPublicRef(publicRef, route.getShortName(), ofLine)) {
                continue;
            }
            List<PlatformKey> gtfsSequence = new ArrayList<>();
            List<PlatformKey> reliableSequence = new ArrayList<>();
            List<PlatformKey> geolocatedSequence = new ArrayList<>();
            List<LatLon> gtfsLocations = new ArrayList<>();
            for (String stopId : pattern.getStopIds()) {
                GtfsStop stop = stops.get(stopId);
                LatLon position = stop == null ? null : location(stop.getLat(), stop.getLon());
                if (position != null) {
                    gtfsLocations.add(position);
                }
                if (!platformByStopId.containsKey(stopId)) {
                    platformByStopId.put(stopId, correspondingPlatform(stop, position, relation.stops(), platformNames, profile));
                }
                StopMatch match = platformByStopId.get(stopId);
                // Null entries cannot match an OSM platform and still count towards the total GTFS stops.
                gtfsSequence.add(match == null ? null : match.key());
                reliableSequence.add(match != null && match.reliable() ? match.key() : null);
                geolocatedSequence.add(match != null && match.geolocated() ? match.key() : null);
            }
            int shared = GtfsRouteMatcher.orderedOverlap(osmSequence, gtfsSequence);
            int reliableShared = GtfsRouteMatcher.orderedOverlap(osmSequence, reliableSequence);
            int geolocatedShared = GtfsRouteMatcher.orderedOverlap(osmSequence, geolocatedSequence);
            int smallerStopCount = Math.min(osmSequence.size(), gtfsSequence.size());
            boolean distinctStops = gtfsSequence.stream().filter(Objects::nonNull).distinct().limit(3).count() >= 3;
            boolean orderedStopsMatch = 2 * shared >= smallerStopCount && (reliableShared >= 2 || (shared >= 3 && distinctStops));
            var geography = geolocatedShared >= 2 ? GtfsLookupGeometry.Evidence.NEARBY
                : geometry.compare(shapes.getOrDefault(pattern.getShapeId(), List.of()), gtfsLocations);
            boolean geometryMatches = mayInferFromGeometry && geography == GtfsLookupGeometry.Evidence.MATCHES;
            boolean areaCompatible = geography != GtfsLookupGeometry.Evidence.DISTANT || geolocatedShared >= 2;
            if (exactShape || exactRoute || (areaCompatible && (orderedStopsMatch || geometryMatches))) {
                int mismatch = orderedStopsMatch ? osmSequence.size() + gtfsSequence.size() - 2 * shared : Integer.MAX_VALUE;
                boolean anchored = geolocatedShared >= 2 || geometryMatches;
                matches.add(new Variant(route, pattern, destination(pattern, stops),
                    new Evidence(exactShape, exactRoute, mismatch, orderedStopsMatch ? shared : 0, anchored)));
            }
        }
        matches.sort(Comparator.comparing(Variant::evidence, BEST_FIRST));
        return matches.isEmpty() ? List.of() : matches.stream()
            .takeWhile(candidate -> candidate.evidence().equals(matches.get(0).evidence())).toList();
    }

    private static String destination(GtfsVariant pattern, Map<String, GtfsStop> stops) {
        if (!pattern.getHeadsign().isBlank()) {
            return pattern.getHeadsign();
        }
        List<String> ids = pattern.getStopIds();
        GtfsStop last = ids.isEmpty() ? null : stops.get(ids.get(ids.size() - 1));
        return last == null ? "" : last.getStopName();
    }

    private static StopMatch correspondingPlatform(GtfsStop gtfsStop, LatLon location, List<Stop> platforms,
        Map<PlatformKey, Set<String>> platformNames, GtfsOperatorProfile profile) {
        if (gtfsStop == null) {
            return null;
        }
        Set<PlatformKey> matchingRefs = new LinkedHashSet<>();
        Set<PlatformKey> matchingNames = new LinkedHashSet<>();
        Map<PlatformKey, Double> distances = new HashMap<>();
        Set<String> names = nameForms(gtfsStop.getStopName(), profile.normalizeStopName(gtfsStop));
        for (Stop platform : platforms) {
            boolean sameRef = profile.getStopRefKeys().stream()
                .map(platform.tags()::get)
                .anyMatch(ref -> ref != null && !ref.isBlank()
                    && (ref.trim().equals(gtfsStop.getStopId()) || ref.trim().equals(profile.stopRef(gtfsStop))));
            ILatLon platformLocation = platform.location();
            double distance = location != null && platformLocation != null
                ? location.greatCircleDistance(platformLocation) : Double.NaN;
            if (Double.isFinite(distance)) {
                distances.put(platform.key(), distance);
            }
            if (sameRef && (!Double.isFinite(distance) || distance <= SAME_REF_METRES)) {
                matchingRefs.add(platform.key());
            }
            if ((!Double.isFinite(distance) || distance <= SAME_NAME_METRES)
                && names.stream().anyMatch(platformNames.get(platform.key())::contains)) {
                matchingNames.add(platform.key());
            }
        }
        PlatformKey ref = chooseNamedOrReferenced(matchingRefs, distances, SAME_REF_METRES);
        if (ref != null) {
            return new StopMatch(ref, true, distances.containsKey(ref));
        }
        PlatformKey name = chooseNamedOrReferenced(matchingNames, distances, SAME_NAME_METRES);
        if (name != null) {
            boolean nearby = distances.containsKey(name);
            return new StopMatch(name, nearby, nearby);
        }
        PlatformKey nearest = nearestUnambiguous(distances.keySet(), distances, profile.getStopMatchDistanceMeters());
        return nearest == null ? null : new StopMatch(nearest, true, true);
    }

    private static PlatformKey chooseNamedOrReferenced(Set<PlatformKey> candidates,
        Map<PlatformKey, Double> distances, double limit) {
        return candidates.size() == 1 ? candidates.iterator().next() : nearestUnambiguous(candidates, distances, limit);
    }

    private static LatLon location(double lat, double lon) {
        LatLon result = new LatLon(lat, lon);
        return result.isValid() ? result : null;
    }

    private static Set<String> nameForms(String raw, String converted) {
        Set<String> forms = new HashSet<>();
        forms.add(normalizedName(raw));
        forms.add(normalizedName(converted));
        forms.remove("");
        return forms;
    }

    private static String normalizedName(String name) {
        String decomposed = Normalizer.normalize(name.toLowerCase(Locale.ROOT), Normalizer.Form.NFKD);
        return WORD_SEPARATORS.matcher(MARKS.matcher(decomposed).replaceAll("")).replaceAll(" ").trim();
    }

    private static PlatformKey nearestUnambiguous(Set<PlatformKey> candidates,
        Map<PlatformKey, Double> distances, double limit) {
        PlatformKey nearest = null;
        double minimum = Double.POSITIVE_INFINITY;
        double second = Double.POSITIVE_INFINITY;
        for (PlatformKey candidate : candidates) {
            double distance = distances.getOrDefault(candidate, Double.POSITIVE_INFINITY);
            if (distance < minimum) {
                second = minimum;
                minimum = distance;
                nearest = candidate;
            } else if (distance < second) {
                second = distance;
            }
        }
        return minimum <= limit && second - minimum >= 5 ? nearest : null;
    }
}

