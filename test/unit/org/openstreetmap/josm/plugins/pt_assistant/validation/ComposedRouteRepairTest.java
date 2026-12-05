// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTWay;
import org.openstreetmap.josm.testutils.annotations.Projection;

@Projection
class ComposedRouteRepairTest {
    @Test
    void canUseNewlyRepairedRouteAndPreservesTargetMembers() {
        Fixture fixture = new Fixture();
        Relation target = fixture.broken();
        Relation donor = fixture.broken();

        PTRouteSegment broken = fixture.segment(target);
        assertTrue(fixture.repair().findDonors(broken).isEmpty());

        donor.addMember(4, new RelationMember("", fixture.connector));
        ComposedRouteRepair repair = fixture.repair();
        List<ComposedRouteRepair.Donor> choices = repair.findDonors(broken);
        assertEquals(1, choices.size());
        assertEquals(Set.of(donor), choices.get(0).relations);

        List<PTWay> ways = repair.target(broken).replacementWays(choices.get(0).path);
        List<RelationMember> expected = new ArrayList<>(target.getMembers());
        expected.add(4, new RelationMember("", fixture.connector));
        assertEquals(expected, SegmentChecker.getModifiedRelationMembers(target, broken.getPTWays(), ways).orElseThrow());
    }

    @Test
    void onlySharesRepairWithTargetsTravelingTheSameDirection() {
        Fixture fixture = new Fixture();
        Relation target = fixture.broken();
        Relation donor = fixture.broken();
        donor.addMember(4, new RelationMember("", fixture.connector));

        Relation reverse = fixture.route(fixture.departure, fixture.last, fixture.first, fixture.approach);
        List<RelationMember> reverseMembers = new ArrayList<>(reverse.getMembers());
        Collections.swap(reverseMembers, 0, 1);
        reverse.setMembers(reverseMembers);
        PTRouteSegment reversedSegment = new PTRouteSegment(new PTStop(fixture.lastCall), new PTStop(fixture.firstCall),
                List.of(new PTWay(reverse.getMember(3)), new PTWay(reverse.getMember(4))), reverse);
        ComposedRouteRepair repair = fixture.repair();
        ComposedRouteRepair.Donor choice = repair.findDonors(fixture.segment(target)).get(0);
        assertTrue(repair.findDonors(reversedSegment).isEmpty());
        assertFalse(repair.target(reversedSegment).accepts(choice.path));

        fixture.connector.put("oneway", "-1");
        assertTrue(fixture.repair().findDonors(fixture.segment(target)).isEmpty());
    }

    @Test
    void appliesAndUndoesBothRoutesAndRejectsStalePreview() {
        Fixture fixture = new Fixture();
        Relation a = fixture.broken();
        Relation b = fixture.broken();
        Relation donor = fixture.broken();
        RelationMember connector = new RelationMember("", fixture.connector);
        donor.addMember(4, connector);

        ComposedRouteRepair repair = fixture.repair();
        PTRouteSegment brokenA = fixture.segment(a);
        ComposedRouteRepair.Donor choice = repair.findDonors(brokenA).get(0);
        List<ComposedRouteRepair.Target> selected = List.of(repair.target(brokenA), repair.target(fixture.segment(b)));
        List<RelationMember> original = a.getMembers();
        List<RelationMember> expected = new ArrayList<>(original);
        expected.add(4, connector);

        Command command = ComposedRouteRepair.createCommand(selected, choice).orElseThrow();
        assertTrue(command.executeCommand());
        assertEquals(expected, a.getMembers());
        assertEquals(expected, b.getMembers());
        command.undoCommand();
        assertEquals(original, a.getMembers());
        assertEquals(original, b.getMembers());
        assertEquals(expected, donor.getMembers());

        b.addMember(new RelationMember("", fixture.approach));
        assertTrue(ComposedRouteRepair.createCommand(selected, choice).isEmpty());
        assertEquals(original, a.getMembers());
    }

    @Test
    void refusesDonorThatSkipsAnUnresolvedStopPositionBetweenTheEndpoints() {
        Fixture fixture = new Fixture();
        Relation target = fixture.broken();
        Relation donor = fixture.broken();
        donor.addMember(4, new RelationMember("", fixture.connector));

        Node missingStop = new Node(new LatLon(0.001, 0.003));
        missingStop.put("public_transport", "stop_position");
        fixture.data.addPrimitive(missingStop);
        target.addMember(1, new RelationMember("stop", missingStop));
        PTRouteSegment broken = new PTRouteSegment(new PTStop(fixture.firstCall), new PTStop(fixture.lastCall),
                List.of(new PTWay(target.getMember(4)), new PTWay(target.getMember(5))), target);
        assertTrue(fixture.repair().findDonors(broken).isEmpty());
    }

    @Test
    void canUseAOneWayRoundaboutFromAnInteriorEntry() {
        Fixture fixture = new Fixture();
        Relation target = fixture.broken();
        Relation donor = fixture.broken();
        Node west = new Node(new LatLon(-0.001, 0.0025));
        Node east = new Node(new LatLon(0.001, 0.0025));
        fixture.data.addPrimitive(west);
        fixture.data.addPrimitive(east);
        Way ring = fixture.way(west, east);
        ring.setNodes(List.of(west, fixture.connector.firstNode(), east, fixture.connector.lastNode(), west));
        ring.put("junction", "roundabout");
        donor.addMember(4, new RelationMember("", ring));

        List<ComposedRouteRepair.Donor> choices = fixture.repair().findDonors(fixture.segment(target));
        assertEquals(1, choices.size());
        assertEquals(List.of(fixture.connector.firstNode(), east, fixture.connector.lastNode()),
                choices.get(0).path.get(1).nodes());
    }

    @Test
    void deduplicatesAndPreservesOrderAcrossMultipleDonorRoutes() {
        Fixture fixture = new Fixture();
        Relation target = fixture.broken();

        Relation donorA = fixture.broken();
        donorA.addMember(4, new RelationMember("", fixture.connector));

        Relation donorB = fixture.broken();
        donorB.addMember(4, new RelationMember("", fixture.connector));

        Node detourNode = new Node(new LatLon(0.001, 0.0025));
        fixture.data.addPrimitive(detourNode);
        Way detour1 = fixture.way(fixture.first.lastNode(), detourNode);
        Way detour2 = fixture.way(detourNode, fixture.last.firstNode());
        Relation donorAlt = fixture.broken();
        donorAlt.addMember(4, new RelationMember("", detour1));
        donorAlt.addMember(5, new RelationMember("", detour2));

        Node other1 = new Node(new LatLon(0.01, 0.01));
        Node other2 = new Node(new LatLon(0.01, 0.02));
        fixture.data.addPrimitive(other1);
        fixture.data.addPrimitive(other2);
        Way unrelatedWay = fixture.way(other1, other2);
        Relation unrelated = new Relation();
        unrelated.put("type", "route");
        unrelated.put("route", "bus");
        unrelated.put("public_transport:version", "2");
        unrelated.addMember(new RelationMember("", unrelatedWay));
        fixture.data.addPrimitive(unrelated);

        List<ComposedRouteRepair.Donor> choices = new ArrayList<>(fixture.repair().findDonors(fixture.segment(target)));
        choices.sort(java.util.Comparator.comparingInt(c -> c.path.size()));
        assertEquals(2, choices.size());
        assertEquals(List.of(fixture.first, fixture.connector, fixture.last),
                choices.get(0).path.stream().map(w -> w.way()).collect(Collectors.toList()));
        assertEquals(Set.of(donorA, donorB), choices.get(0).relations);
        assertEquals(List.of(fixture.first, detour1, detour2, fixture.last),
                choices.get(1).path.stream().map(w -> w.way()).collect(Collectors.toList()));
        assertEquals(Set.of(donorAlt), choices.get(1).relations);
    }

    private static final class Fixture {
        private final DataSet data = new DataSet();
        private final Way approach;
        private final Way first;
        private final Way connector;
        private final Way last;
        private final Way departure;
        private final RelationMember firstCall;
        private final RelationMember lastCall;

        Fixture() {
            List<Node> nodes = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                Node node = new Node(new LatLon(0, i * 0.001));
                data.addPrimitive(node);
                nodes.add(node);
            }
            approach = way(nodes.get(0), nodes.get(1));
            first = way(nodes.get(1), nodes.get(2));
            connector = way(nodes.get(2), nodes.get(3));
            last = way(nodes.get(3), nodes.get(4));
            departure = way(nodes.get(4), nodes.get(5));
            nodes.get(1).put("public_transport", "stop_position");
            nodes.get(4).put("public_transport", "stop_position");
            firstCall = new RelationMember("stop_entry_only", nodes.get(1));
            lastCall = new RelationMember("stop_exit_only", nodes.get(4));
        }

        Way way(Node first, Node last) {
            Way way = new Way();
            way.setNodes(List.of(first, last));
            way.put("highway", "residential");
            data.addPrimitive(way);
            return way;
        }

        Relation broken() {
            return route(approach, first, last, departure);
        }

        Relation route(Way approach, Way first, Way last, Way departure) {
            Relation route = new Relation();
            route.put("type", "route");
            route.put("route", "bus");
            route.put("public_transport:version", "2");
            route.setMembers(List.of(firstCall, lastCall, new RelationMember("", approach),
                    new RelationMember("", first), new RelationMember("", last), new RelationMember("", departure)));
            data.addPrimitive(route);
            return route;
        }

        PTRouteSegment segment(Relation route) {
            return new PTRouteSegment(new PTStop(firstCall), new PTStop(lastCall),
                    List.of(new PTWay(route.getMember(3)), new PTWay(route.getMember(4))), route);
        }

        ComposedRouteRepair repair() {
            return new ComposedRouteRepair(ComposedBusRoutes.build(data.getRelations()));
        }
    }
}
