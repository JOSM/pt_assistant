// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.data.preferences.JosmUrls;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsShapePoint;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSnapshot.Entry;
import org.openstreetmap.josm.plugins.pt_assistant.validation.GtfsReferenceChecker.Reference;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsReferenceCheckerTest {
    private static final long RELATION_ID = 101;
    private static final GtfsRoute ROUTE = new GtfsRoute("route", "1", "", 3, "");
    private static final GtfsLine LINE = new GtfsLine("line", "", "1", "", "bus", List.of(ROUTE));

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
        Config.setUrlsProvider(JosmUrls.getInstance());
    }

    @Test
    void reportsMembershipAndOrderWithoutShape() {
        Relation route = route();
        platform(route, "C", 4.353);
        platform(route, "A", 4.350);
        platform(route, "extra", 4.354);
        List<TestError> errors = new ArrayList<>();
        Reference reference = reference(List.of());

        assertFalse(validate(route, List.of(reference), errors));
        assertEquals(List.of(
            PTAssistantValidatorTest.ERROR_CODE_GTFS_MISSING_STOPS,
            PTAssistantValidatorTest.ERROR_CODE_GTFS_EXTRA_STOPS,
            PTAssistantValidatorTest.ERROR_CODE_GTFS_STOP_ORDER
        ), codes(errors));
    }

    @Test
    void extraStopFixTargetsBothMembersOfTheExtraVisit() {
        Relation route = route();
        platform(route, "A", 4.350).put("name", "First visit");
        Node position = node(route, 50.85, 4.3502);
        position.put("public_transport", "stop_position");
        position.put("gtfs:stop_id", "A");
        position.put("name", "Extra visit");
        route.addMember(new RelationMember("stop", position));
        Node extra = platform(route, "A", 4.3502);
        extra.put("name", "Extra visit");
        platform(route, "B", 4.351);
        platform(route, "A", 4.350);
        List<TestError> errors = new ArrayList<>();

        validate(route, List.of(reference(List.of(), RELATION_ID, List.of("A", "B", "A", "C"))), errors);

        assertEquals(List.of(PTAssistantValidatorTest.ERROR_CODE_GTFS_MISSING_STOPS,
                PTAssistantValidatorTest.ERROR_CODE_GTFS_EXTRA_STOPS), codes(errors));
        assertTrue(errors.get(0).isFixable());
        assertTrue(errors.get(1).isFixable());
        assertEquals(List.of(route, position, extra), List.copyOf(errors.get(1).getPrimitives()));
    }

    @Test
    void addsDonorWaysForMissingStopAndFindsBypassForExtraStop() {
        Relation direct = route();
        Relation detour = new Relation();
        detour.setKeys(direct.getKeys());
        direct.getDataSet().addPrimitive(detour);
        Node start = node(direct, 50.85, 4.349);
        Node a = position(direct, "A", 4.350);
        Node junction = node(direct, 50.85, 4.351);
        Node b = position(direct, "B", 4.352);
        Node merge = node(direct, 50.85, 4.353);
        Node c = position(direct, "C", 4.354);
        Node end = node(direct, 50.85, 4.355);
        RelationMember incoming = road(direct, start, a, junction);
        RelationMember straight = road(direct, junction, merge);
        RelationMember viaStop = road(direct, junction, b, merge);
        RelationMember outgoing = road(direct, merge, c, end);
        RelationMember startStop = new RelationMember("stop", a);
        RelationMember missingStop = new RelationMember("stop", b);
        RelationMember endStop = new RelationMember("stop", c);
        direct.setMembers(List.of(startStop, endStop, incoming, straight, outgoing));
        detour.setMembers(List.of(startStop, missingStop, endStop, incoming, viaStop, outgoing));

        var directCalls = GtfsStopRepair.calls(direct, stop -> stop.getMember().get("gtfs:stop_id"));
        var add = new GtfsStopRepair(direct, reference(List.of()), directCalls, List.of(),
                stop -> stop.getMember().get("gtfs:stop_id"));
        var addition = add.findReplacement(GtfsStopRepair.path(direct),
                new GtfsStopRepair.Gap(directCalls.get(0), directCalls.get(1), List.of("B"), List.of()));
        assertEquals(List.of(incoming, viaStop, outgoing), addition.ways());
        assertEquals(List.of(missingStop), addition.stops());

        var detourCalls = GtfsStopRepair.calls(detour, stop -> stop.getMember().get("gtfs:stop_id"));
        var remove = new GtfsStopRepair(detour, reference(List.of()), detourCalls, List.of(detourCalls.get(1)),
                stop -> stop.getMember().get("gtfs:stop_id"));
        var bypass = remove.findReplacement(GtfsStopRepair.path(detour),
                new GtfsStopRepair.Gap(detourCalls.get(0), detourCalls.get(2), List.of(), List.of(detourCalls.get(1))));
        assertEquals(List.of(incoming, straight, outgoing), bypass.ways());
        assertEquals(1, bypass.removed());
    }

    private static Node position(Relation route, String id, double lon) {
        Node node = node(route, 50.85, lon);
        node.put("public_transport", "stop_position");
        node.put("gtfs:stop_id", id);
        return node;
    }

    private static RelationMember road(Relation route, Node... nodes) {
        Way way = new Way();
        way.put("highway", "residential");
        way.setNodes(List.of(nodes));
        route.getDataSet().addPrimitive(way);
        return new RelationMember("", way);
    }

    @Test
    void ambiguousStopCannotCauseMissingWarningButKnownStopsCanBeOutOfOrder() {
        Relation route = route();
        platform(route, "C", 4.353);
        Node unresolved = platform(route, "A;B", 4.351);
        unresolved.remove("gtfs:stop_id");
        unresolved.put("ref", "A;B");
        platform(route, "A", 4.350);
        List<TestError> errors = new ArrayList<>();

        assertFalse(validate(route, List.of(reference(List.of())), errors));
        assertEquals(List.of(PTAssistantValidatorTest.ERROR_CODE_GTFS_STOP_ORDER), codes(errors));
    }

    @Test
    void comparesBoundSnapshotShapeEvenWithoutTagsOrNearbyGpxLayer() {
        Relation route = route();
        platform(route, "A", 4.350);
        platform(route, "B", 4.351);
        platform(route, "C", 4.353);
        Way way = new Way();
        way.setNodes(List.of(node(route, 50.85, 4.350), node(route, 50.85, 4.353)));
        route.getDataSet().addPrimitive(way);
        route.addMember(new RelationMember("", way));
        Reference reference = reference(List.of(new GtfsShapePoint(50.95, 4.350, 1),
            new GtfsShapePoint(50.95, 4.353, 2)));
        List<TestError> errors = new ArrayList<>();

        assertTrue(validate(route, List.of(reference), errors));
        assertEquals(List.of(PTAssistantValidatorTest.ERROR_CODE_GPX_ITINERARY_DIVERGENCE), codes(errors));

        errors.clear();
        assertFalse(validate(route, List.of(reference, reference(List.of())), errors));
        assertTrue(errors.isEmpty());
    }

    @Test
    void localRouteUsesOnlyUnambiguousExactUnboundVariant() {
        Relation route = route(0);
        route.put("gtfs:route_id", "route");
        route.put("gtfs:shape_id", "shape");
        platform(route, "A", 4.350);
        List<TestError> errors = new ArrayList<>();
        Reference unbound = reference(List.of(), 0);

        validate(route, List.of(unbound, reference(List.of())), errors);
        assertEquals(List.of(PTAssistantValidatorTest.ERROR_CODE_GTFS_MISSING_STOPS), codes(errors));

        errors.clear();
        validate(route, List.of(unbound, reference(List.of(), 0)), errors);
        assertTrue(errors.isEmpty());

        route.remove("gtfs:shape_id");
        validate(route, List.of(unbound), errors);
        assertTrue(errors.isEmpty());
    }

    private static boolean validate(Relation route, List<Reference> references, List<TestError> errors) {
        return GtfsReferenceChecker.checkRelation(new PTAssistantValidatorTest(), route, references, errors);
    }

    private static List<Integer> codes(List<TestError> errors) {
        return errors.stream().map(TestError::getCode).toList();
    }

    private static Reference reference(List<GtfsShapePoint> shape) {
        return reference(shape, RELATION_ID);
    }

    private static Reference reference(List<GtfsShapePoint> shape, long relationId) {
        return reference(shape, relationId, List.of("A", "B", "C"));
    }

    private static Reference reference(List<GtfsShapePoint> shape, long relationId, List<String> stops) {
        GtfsVariant variant = new GtfsVariant("route", stops, 1, "shape", "");
        Entry entry = new Entry(ROUTE, variant, List.of("trip"), shape, "", relationId);
        GtfsReferenceSnapshot snapshot = new GtfsReferenceSnapshot("feed-id", "feed.zip", GtfsOperatorProfile.GENERIC, LINE,
            Map.of("A", new GtfsStop("A", "", "A", 50.85, 4.350),
                "B", new GtfsStop("B", "", "B", 50.85, 4.351),
                "C", new GtfsStop("C", "", "C", 50.85, 4.353)), List.of(entry));
        return new Reference(snapshot, entry);
    }

    private static Relation route() {
        return route(RELATION_ID);
    }

    private static Relation route(long relationId) {
        Relation route = new Relation();
        if (relationId > 0) {
            route.setOsmId(relationId, 1);
        }
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        new DataSet().addPrimitive(route);
        return route;
    }

    private static Node platform(Relation route, String id, double lon) {
        Node node = node(route, 50.85, lon);
        node.put("public_transport", "platform");
        node.put("gtfs:stop_id", id);
        route.addMember(new RelationMember("platform", node));
        return node;
    }

    private static Node node(Relation route, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        route.getDataSet().addPrimitive(node);
        return node;
    }
}
