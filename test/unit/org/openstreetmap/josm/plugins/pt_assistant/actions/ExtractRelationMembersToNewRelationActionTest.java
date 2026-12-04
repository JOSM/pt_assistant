// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;

class ExtractRelationMembersToNewRelationActionTest {
    @Test
    void extractsSelectedMembersAndReusesMatchingExistingSubrelation() {
        DataSet data = new DataSet();
        Node a = node(data, 50.85, 4.35);
        Node b = node(data, 50.85, 4.36);
        Node c = node(data, 50.85, 4.37);
        Way ab = way(data, a, b);
        Way bc = way(data, b, c);

        Relation route1 = new Relation();
        route1.put("type", "route");
        route1.put("route", "bicycle");
        route1.put("ref", "F74");
        route1.addMember(new RelationMember("", ab));
        route1.addMember(new RelationMember("", bc));
        data.addPrimitive(route1);

        Relation clone1 = new Relation(route1);
        List<Command> commands = new ArrayList<>();
        Relation extracted = ExtractRelationMembersToNewRelationAction.extractSelectedMembers(
                route1,
                clone1,
                List.of(0),
                List.of("type", "route", "ref"),
                Map.of("name", "F74 segment"),
                true,
                commands);

        assertNotNull(extracted);
        assertEquals(List.of(new RelationMember("", ab)), extracted.getMembers());
        assertEquals("F74 segment", extracted.get("name"));
        assertEquals("F74", extracted.get("ref"));
        assertEquals(List.of(new RelationMember("", extracted), new RelationMember("", bc)), clone1.getMembers());
        assertEquals(1, commands.size());

        commands.forEach(Command::executeCommand);
        assertTrue(data.getRelations().contains(extracted));

        Relation route2 = new Relation();
        route2.put("type", "route");
        route2.put("route", "bicycle");
        route2.addMember(new RelationMember("", ab));
        data.addPrimitive(route2);

        Relation clone2 = new Relation(route2);
        List<Command> reuseCommands = new ArrayList<>();
        Relation reused = ExtractRelationMembersToNewRelationAction.extractSelectedMembers(
                route2,
                clone2,
                List.of(0),
                List.of("type", "route"),
                Collections.emptyMap(),
                true,
                reuseCommands);

        assertSame(extracted, reused);
        assertTrue(reuseCommands.isEmpty());
        assertEquals(List.of(new RelationMember("", extracted)), clone2.getMembers());
    }

    @Test
    void splitsSharedBusSubroutesIntoSuperrouteMembers() {
        DataSet data = new DataSet();
        Node z = node(data, 50.85, 4.34);
        Node a = node(data, 50.85, 4.35);
        Node b = node(data, 50.85, 4.36);
        Node c = node(data, 50.85, 4.37);
        Node d = node(data, 50.85, 4.38);
        Way za = way(data, z, a);
        Way ab = way(data, a, b);
        Way bc = way(data, b, c);
        Way cd = way(data, c, d);

        Relation r1 = new Relation();
        r1.put("type", "route");
        r1.put("route", "bus");
        r1.addMember(new RelationMember("", za));
        r1.addMember(new RelationMember("", ab));
        r1.addMember(new RelationMember("", bc));
        data.addPrimitive(r1);

        Relation r2 = new Relation();
        r2.put("type", "route");
        r2.put("route", "bus");
        r2.addMember(new RelationMember("", ab));
        r2.addMember(new RelationMember("", bc));
        r2.addMember(new RelationMember("", cd));
        data.addPrimitive(r2);

        Relation cloned = new Relation(r2);
        List<Command> commands = new ArrayList<>();
        ExtractRelationMembersToNewRelationAction.splitInSegments(r2, cloned, true, commands);

        assertEquals("superroute", cloned.get("type"));
        assertEquals(2, cloned.getMembersCount());
        assertTrue(cloned.getMember(0).isRelation());
        assertEquals(List.of(new RelationMember("", ab), new RelationMember("", bc)),
                cloned.getMember(0).getRelation().getMembers());
        assertEquals(new RelationMember("", cd), cloned.getMember(1));
        assertEquals(1, commands.size());
    }

    private static Node node(DataSet data, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        data.addPrimitive(node);
        return node;
    }

    private static Way way(DataSet data, Node a, Node b) {
        Way way = new Way();
        way.setNodes(List.of(a, b));
        data.addPrimitive(way);
        return way;
    }
}
