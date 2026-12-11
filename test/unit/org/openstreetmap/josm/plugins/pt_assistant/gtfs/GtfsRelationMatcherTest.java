// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Query;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Route;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Stop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRelationMatcher.Variant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsRouteMatcher.PlatformKey;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsRelationMatcherTest {
    private static final GtfsOperatorProfile PROFILE = GtfsOperatorProfile.GENERIC;
    private static final GtfsRoute ROUTE = new GtfsRoute("r1", "3", "Line 3", 3, "");
    private static final GtfsLine LINE = line("North", ROUTE);
    private static final Map<String, GtfsStop> STOPS = Map.of(
        "a", stop("a"), "b", stop("b"), "c", stop("c"), "d", stop("d"));

    @BeforeAll
    static void initJosm() {
        Config.setPreferencesInstance(new Preferences());
    }

    @Test
    void matchesAnUntaggedRouteByOrderedStops() {
        Route relation = relation(Map.of("route", "bus", "network", "North", "ref", "3"), "a", "b", "c");
        GtfsVariant outward = pattern("outward", "a", "b", "c");
        GtfsVariant reverse = pattern("reverse", "c", "b", "a");
        Query query = new Query(null, List.of(relation));

        assertEquals(List.of(relation), GtfsRelationMatcher.candidateRelations(query, LINE, PROFILE, Map.of()));
        assertEquals(List.of(outward), matches(relation, reverse, outward));
    }

    @Test
    void prefersTheResolvedStopOrderWhenTheRouteIdMatchesSeveralVariants() {
        Route relation = relation(Map.of("route", "bus", "gtfs:route_id", "r1"), "a", "b", "c");
        GtfsVariant noOverlap = pattern("other", "x", "y");
        GtfsVariant partial = pattern("partial", "a", "b");
        GtfsVariant complete = pattern("full", "a", "b", "c");
        assertEquals(List.of(complete), matches(relation, noOverlap, partial, complete));
    }

    @Test
    void keepsEqualExplicitMatchesForMapperConfirmation() {
        Route relation = relation(Map.of("route", "bus", "gtfs:route_id", "r1", "gtfs:shape_id", "shape"));
        GtfsVariant first = pattern("shape", "a", "b", "c");
        GtfsVariant second = pattern("shape", "a", "d", "c");
        GtfsVariant anotherShape = pattern("other", "c", "d");
        assertEquals(List.of(first, second), matches(relation, first, second, anotherShape));
    }

    @Test
    void narrowsAChildRouteUsingItsMastersNetworkAndRef() {
        Route relation = relation(Map.of("route", "bus"), "a", "b", "c");
        Route master = relation(Map.of("route_master", "bus", "network", "North", "ref", "3"));
        Query query = new Query(master, List.of(relation));

        assertEquals(List.of(relation), GtfsRelationMatcher.candidateRelations(query, LINE, PROFILE, Map.of()));
        assertTrue(GtfsRelationMatcher.candidateRelations(query, line("South", ROUTE), PROFILE, Map.of()).isEmpty());
    }

    @Test
    void findsTheLineOfAnExactShapeWithoutARefOrRouteId() {
        Route relation = relation(Map.of("route", "bus", "gtfs:shape_id", "outward"));
        Query query = new Query(null, List.of(relation));
        GtfsVariant outward = pattern("outward", "a", "b", "c");
        GtfsVariant reverse = pattern("reverse", "c", "b", "a");

        assertEquals(List.of(relation),
            GtfsRelationMatcher.candidateRelations(query, LINE, PROFILE, Map.of("outward", Set.of("r1"))));
        assertTrue(GtfsRelationMatcher.candidateRelations(query, LINE, PROFILE, Map.of("outward", Set.of("r2"))).isEmpty());
        assertEquals(List.of(outward), matches(relation, reverse, outward));
    }

    @Test
    void aLineRefAloneCannotEstablishAPattern() {
        Route relation = relation(Map.of("route", "bus", "ref", "3"), "d");
        assertTrue(matches(relation, pattern("shape", "a", "b", "c")).isEmpty());
    }

    @Test
    void combinedGtfsLineCanMatchAMemberPublicRef() {
        GtfsRoute branch = new GtfsRoute("branch", "3b", "Branch of line 3", 3, "");
        GtfsLine combined = new GtfsLine("line", "North", "3 / 3b", "", "bus", List.of(ROUTE, branch));
        Route relation = relation(Map.of("route", "bus", "ref", "13; 3b"), "a", "b", "c");
        Query query = new Query(null, List.of(relation));
        GtfsVariant branchPattern = new GtfsVariant("branch", List.of("a", "b", "c"), 1, "branch-shape", "");

        assertEquals(List.of(relation), GtfsRelationMatcher.candidateRelations(query, combined, PROFILE, Map.of()));
        assertEquals(List.of(branchPattern),
            matches(relation, combined, STOPS, Map.of(), pattern("r1-shape", "a", "b", "c"), branchPattern));
    }

    @Test
    void matchesNearbyStopsByNormalizedNameInMemberOrder() {
        List<Stop> osmStops = List.of(
            namedStop(1, "Église", new LatLon(51.0014, 4)),
            namedStop(2, "LA GARE", new LatLon(51.0114, 4)),
            namedStop(3, "Rue - du Marché", new LatLon(51.0214, 4)));
        Route relation = new Route(1, Map.of("route", "bus", "ref", "3"), osmStops, List.of());
        Map<String, GtfsStop> gtfsStops = Map.of(
            "a", new GtfsStop("a", "", "eglise", 51, 4),
            "b", new GtfsStop("b", "", "La Gare", 51.01, 4),
            "c", new GtfsStop("c", "", "Rue du Marche", 51.02, 4));
        GtfsVariant forward = pattern("forward", "a", "b", "c");
        GtfsVariant reverse = pattern("reverse", "c", "b", "a");

        assertEquals(List.of(forward), matches(relation, LINE, gtfsStops, Map.of(), reverse, forward));
    }

    @Test
    void canUseThreeOrderedNamesWithoutLocations() {
        Route relation = new Route(1, Map.of("route", "bus", "ref", "3"), List.of(
            namedStop(1, "a", null), namedStop(2, "b", null), namedStop(3, "c", null)), List.of());
        GtfsVariant forward = pattern("forward", "a", "b", "c");
        GtfsVariant reverse = pattern("reverse", "c", "b", "a");
        assertEquals(List.of(forward), matches(relation, reverse, forward));
    }

    @Test
    void rejectsIdenticallyNamedStopsInADifferentRegion() {
        Route relation = new Route(1, Map.of("route", "bus", "ref", "3"), List.of(
            namedStop(1, "a", new LatLon(51, 4)),
            namedStop(2, "b", new LatLon(51.01, 4)), namedStop(3, "c", new LatLon(51.02, 4))), List.of());
        Map<String, GtfsStop> distantStops = Map.of(
            "a", new GtfsStop("a", "", "a", 48, 2),
            "b", new GtfsStop("b", "", "b", 48.01, 2),
            "c", new GtfsStop("c", "", "c", 48.02, 2));
        assertTrue(matches(relation, LINE, distantStops, Map.of(), pattern("distant", "a", "b", "c")).isEmpty());
    }

    @Test
    void samplesTheItineraryAndKeepsBothDirectionsWhenOnlyGeometryIsKnown() {
        var local = List.of(new LatLon(51, 4), new LatLon(51.01, 4), new LatLon(51.02, 4));
        var reverse = List.of(local.get(2), local.get(1), local.get(0));
        var distant = List.of(new LatLon(48, 2), new LatLon(48.01, 2));
        var shapes = Map.of("forward", GtfsLookupGeometry.segments(local),
            "reverse", GtfsLookupGeometry.segments(reverse), "distant", GtfsLookupGeometry.segments(distant));
        var itinerary = GtfsLookupGeometry.segments(List.of(local.get(0), local.get(2)));
        Route relation = new Route(1, Map.of("route", "bus", "ref", "3"), List.of(), itinerary);
        GtfsVariant forward = pattern("forward", "a", "b", "c");
        GtfsVariant backward = pattern("reverse", "c", "b", "a");
        GtfsVariant sameRefElsewhere = pattern("distant", "a", "b", "c");

        assertEquals(List.of(forward, backward), matches(relation, LINE, STOPS, shapes, forward, backward, sameRefElsewhere));
        Route missingRef = new Route(1, Map.of("route", "bus"), List.of(), itinerary);
        assertTrue(matches(missingRef, LINE, STOPS, shapes, forward).isEmpty());
    }

    @Test
    void canMatchLocatedGtfsStopsAlongTheItineraryWithoutAShape() {
        var itinerary = GtfsLookupGeometry.segments(List.of(new LatLon(51, 4), new LatLon(51.02, 4)));
        Route relation = new Route(1, Map.of("route", "bus", "ref", "3"), List.of(), itinerary);
        Map<String, GtfsStop> gtfsStops = Map.of(
            "a", new GtfsStop("a", "", "a", 51, 4),
            "b", new GtfsStop("b", "", "b", 51.01, 4),
            "c", new GtfsStop("c", "", "c", 51.02, 4));
        GtfsVariant forward = pattern("", "a", "b", "c");
        assertEquals(List.of(forward), matches(relation, LINE, gtfsStops, Map.of(), forward));
    }

    private static List<GtfsVariant> matches(Route relation, GtfsVariant... patterns) {
        return matches(relation, LINE, STOPS, Map.of(), patterns);
    }

    private static List<GtfsVariant> matches(Route relation, GtfsLine line, Map<String, GtfsStop> stops,
        Map<String, List<GtfsLookupGeometry.Segment>> shapes, GtfsVariant... patterns) {
        return GtfsRelationMatcher.matchingVariants(relation, line, List.of(patterns), stops, shapes, PROFILE, relation.tag("ref"))
            .stream().map(Variant::pattern).toList();
    }

    private static GtfsVariant pattern(String shape, String... ids) {
        return new GtfsVariant("r1", List.of(ids), 1, shape, "");
    }

    private static GtfsStop stop(String id) {
        return new GtfsStop(id, id, id, Double.NaN, Double.NaN);
    }

    private static GtfsLine line(String network, GtfsRoute route) {
        return new GtfsLine("line", network, "3", "", "bus", List.of(route));
    }

    private static Route relation(Map<String, String> tags, String... ids) {
        List<Stop> stops = new ArrayList<>();
        for (String id : ids) {
            stops.add(new Stop(new PlatformKey(OsmPrimitiveType.NODE, stops.size() + 1), Map.of("ref", id), null));
        }
        return new Route(1, tags, stops, List.of());
    }

    private static Stop namedStop(int id, String name, LatLon location) {
        return new Stop(new PlatformKey(OsmPrimitiveType.NODE, id), Map.of("name", name), location);
    }
}

