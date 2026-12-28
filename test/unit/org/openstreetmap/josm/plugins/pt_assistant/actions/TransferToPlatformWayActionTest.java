// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Tag;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.tagging.presets.TaggingPresetHandler;
import org.openstreetmap.josm.plugins.pt_assistant.actions.TransferToPlatformWayAction.Pair;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsFixmeTodo;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

@BasicPreferences
@Projection
class TransferToPlatformWayActionTest {
    private static final Map<String, String> STOP = Map.of("public_transport", "platform", "highway", "bus_stop", "bus", "yes",
        "name", "Filipa de Girarda", "gtfs:stop_id", "filipa-de-girarda-01", "ref:ZPA", "01", "route_ref", "0;1;10",
        "operator", "Żyrardowskie Przewozy", "fixme", GtfsFixmeTodo.FIXME_POSITION);

    private final DataSet ds = new DataSet();
    private final Node node = node(50.0001, STOP);
    private final Node other = node(50.01, Map.of("public_transport", "platform"));
    private final Node position = node(50, Map.of("public_transport", "stop_position", "bus", "yes"));
    private final Way platform = way(Map.of("public_transport", "platform", "highway", "platform", "area", "yes"));

    private Node node(double lat, Map<String, String> tags) {
        Node n = new Node(new LatLon(lat, 4));
        n.setKeys(tags);
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Map<String, String> tags) {
        Node a = node(50.0002, Map.of());
        Way w = new Way();
        w.setNodes(List.of(a, node(50.0003, Map.of()), node(50.0004, Map.of()), a));
        w.setKeys(tags);
        ds.addPrimitive(w);
        return w;
    }

    private Relation relation(Map<String, String> tags, RelationMember... members) {
        Relation r = new Relation();
        r.setKeys(tags);
        r.setMembers(List.of(members));
        ds.addPrimitive(r);
        return r;
    }

    private Relation route(RelationMember... members) {
        return relation(Map.of("type", "route", "route", "bus"), members);
    }

    private static RelationMember m(String role, OsmPrimitive p) {
        return new RelationMember(role, p);
    }

    private Command transfer(Map<String, String> chosen, OpenRelationEditors.Editor... editors) {
        Command c = TransferToPlatformWayAction.transferCommand(new Pair(node, platform), chosen, List.of(editors));
        assertTrue(c.executeCommand());
        return c;
    }

    @Test
    void movesTheTagsAndDeletesTheNewNode() {
        platform.put("route_ref", "2;1");
        Map<String, String> before = platform.getKeys();
        Command c = transfer(Map.of());
        assertTrue(node.isDeleted());
        assertEquals(Map.of("public_transport", "platform", "highway", "platform", "area", "yes", "bus", "yes",
            "name", "Filipa de Girarda", "gtfs:stop_id", "filipa-de-girarda-01", "ref:ZPA", "01", "route_ref", "0;1;2;10",
            "operator", "Żyrardowskie Przewozy"), platform.getKeys());
        assertEquals(Set.of(platform), Set.copyOf(ds.getSelected()));

        c.undoCommand();
        assertFalse(node.isDeleted());
        assertEquals(STOP, node.getKeys());
        assertEquals(before, platform.getKeys());
    }

    @Test
    void anotherFixmeIsKept() {
        node.put("fixme", "is there a shelter?");
        transfer(Map.of());
        assertEquals("is there a shelter?", platform.get("fixme"));
    }

    @Test
    void anotherNameIsForTheMapperToChoose() {
        platform.put("name", "F. de Girarda");
        Pair pair = new Pair(node, platform);
        assertEquals(Map.of("name", Set.of("F. de Girarda", "Filipa de Girarda")), TransferToPlatformWayAction.conflicts(pair));
        assertThrows(IllegalArgumentException.class,
            () -> TransferToPlatformWayAction.transferCommand(pair, Map.of(), List.of()));
        transfer(Map.of("name", "Filipa de Girarda"));
        assertEquals("Filipa de Girarda", platform.get("name"));
    }

    @Test
    void takesThePlaceInRoutesWithTheSameRole() {
        Relation route = route(m("platform_entry_only", node), m("stop", position), m("platform", other),
            m("platform_exit_only", node));
        List<RelationMember> before = route.getMembers();
        Command c = transfer(Map.of());
        assertEquals(List.of(m("platform_entry_only", platform), m("stop", position), m("platform", other),
            m("platform_exit_only", platform)), route.getMembers());
        c.undoCommand();
        assertEquals(before, route.getMembers());
    }

    @Test
    void isNotTwiceAtTheSameVisit() {
        Relation route = route(m("platform", other), m("stop", position), m("platform", platform),
            m("platform_exit_only", node));
        Relation reversed = route(m("platform_entry_only", node), m("stop", position), m("platform", platform),
            m("platform", other));
        transfer(Map.of());
        assertEquals(List.of(m("platform", other), m("stop", position), m("platform_exit_only", platform)), route.getMembers());
        assertEquals(List.of(m("platform_entry_only", platform), m("stop", position), m("platform", other)),
            reversed.getMembers());
    }

    @Test
    void isOnceInTheStopArea() {
        Map<String, String> area = Map.of("type", "public_transport", "public_transport", "stop_area");
        Relation with = relation(area, m("platform", platform), m("stop", position), m("platform", node));
        Relation without = relation(area, m("stop", position), m("platform", node));
        transfer(Map.of());
        assertEquals(List.of(m("platform", platform), m("stop", position)), with.getMembers());
        assertEquals(List.of(m("stop", position), m("platform", platform)), without.getMembers());
    }

    @Test
    void aNodeThatIsSomethingElseTooStays() {
        node.put("amenity", "waste_basket");
        transfer(Map.of());
        assertFalse(node.isDeleted());
        assertEquals(Map.of("amenity", "waste_basket"), node.getKeys());
        assertNull(platform.get("amenity"));
    }

    @Test
    void aNodeOfThePlatformItselfLosesItsTagsOnly() {
        List<Node> nodes = new ArrayList<>(platform.getNodes());
        nodes.add(1, node);
        platform.setNodes(nodes);
        transfer(Map.of());
        assertFalse(node.isDeleted());
        assertFalse(node.hasKeys());
        assertEquals("Filipa de Girarda", platform.get("name"));
    }

    @Test
    void aNodeOnTheRoadBecomesTheStopPosition() {
        Way road = new Way();
        road.setNodes(List.of(position, node));
        road.put("highway", "tertiary");
        ds.addPrimitive(road);
        Relation area = relation(Map.of("type", "public_transport", "public_transport", "stop_area"), m("platform", node));
        Relation route = route(m("platform", node), m("", road));
        transfer(Map.of());
        assertEquals(Map.of("public_transport", "stop_position", "bus", "yes"), node.getKeys());
        assertEquals(List.of(m("stop", node), m("platform", platform)), area.getMembers());
        assertEquals(List.of(m("platform", platform), m("", road)), route.getMembers());
    }

    @Test
    void theEditorGetsThePlatformToo() {
        Relation route = route(m("platform", other));
        MemberTableModel model = new MemberTableModel(route, null, new TaggingPresetHandler() {
            @Override
            public Collection<OsmPrimitive> getSelection() {
                return List.of(route);
            }

            @Override
            public void updateTags(List<Tag> tags) {
                // only the members matter here
            }
        });
        Relation shown = new Relation();
        shown.setMembers(List.of(m("platform", other), m("platform", node)));
        model.populate(shown);
        Command c = transfer(Map.of(), new OpenRelationEditors.Editor() {
            @Override
            public DataSet dataSet() {
                return ds;
            }

            @Override
            public Relation relation() {
                return route;
            }

            @Override
            public boolean isDirty() {
                return true;
            }

            @Override
            public MemberTableModel members() {
                return model;
            }
        });
        assertEquals(List.of(m("platform", other), m("platform", platform)), members(model));
        assertEquals(1, route.getMembersCount());
        c.undoCommand();
        assertEquals(List.of(m("platform", other), m("platform", node)), members(model));
    }

    private static List<RelationMember> members(MemberTableModel model) {
        return IntStream.range(0, model.getRowCount()).mapToObj(model::getValue).toList();
    }

    @Test
    void needsAPlatformNodeAndAPlatformWayOrArea() {
        assertEquals(new Pair(node, platform), TransferToPlatformWayAction.pair(List.of(platform, node)));
        Relation area = relation(Map.of("type", "multipolygon", "railway", "platform"));
        assertNotNull(TransferToPlatformWayAction.pair(List.of(node, area)));
        assertNull(TransferToPlatformWayAction.pair(List.of(node)));
        assertNull(TransferToPlatformWayAction.pair(List.of(node, other)));
        assertNull(TransferToPlatformWayAction.pair(List.of(position, platform)));
        platform.setKeys(Map.of("highway", "residential"));
        assertNull(TransferToPlatformWayAction.pair(List.of(node, platform)));
    }
}
