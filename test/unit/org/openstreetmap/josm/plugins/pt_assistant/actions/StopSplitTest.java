// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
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
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/**
 * Which piece of a way that is split at a stop position stays in the route.
 *
 * <pre>
 *   n0 --- n1 --- n2 --- n3 --- n4 ======== n5     the long way n0-n4, and the next one, n4-n5
 * </pre>
 */
@BasicPreferences
@Projection
class StopSplitTest {
    private final DataSet ds = new DataSet();
    private final List<Node> n = new ArrayList<>();
    private final Way longWay;
    private final Way next;
    private final Relation route = new Relation();
    private boolean dirty = true;
    private MemberTableModel model;

    StopSplitTest() {
        for (int i = 0; i < 6; i++) {
            n.add(node(50.0, 4.0 + i * 0.002));
        }
        longWay = way(n.subList(0, 5));
        next = way(n.subList(4, 6));
        route.put("type", "route");
        route.put("route", "bus");
        ds.addPrimitive(route);
    }

    private Node node(double lat, double lon, String... tags) {
        Node node = new Node(new LatLon(lat, lon));
        for (int i = 0; i < tags.length; i += 2) {
            node.put(tags[i], tags[i + 1]);
        }
        ds.addPrimitive(node);
        return node;
    }

    private Way way(List<Node> nodes) {
        Way w = new Way();
        w.setNodes(nodes);
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private static RelationMember member(OsmPrimitive p) {
        return new RelationMember(p instanceof Node ? "platform" : "", p);
    }

    /** A platform next to one of the nodes. */
    private Node platformAt(int i) {
        return node(50.00005, n.get(i).lon(), "public_transport", "platform", "highway", "bus_stop");
    }

    private void saved(OsmPrimitive... members) {
        route.setMembers(java.util.Arrays.stream(members).map(StopSplitTest::member).toList());
    }

    /** An open editor in which the route has these members. */
    private OpenRelationEditors.Editor editor(OsmPrimitive... members) {
        model = new MemberTableModel(route, null, new TaggingPresetHandler() {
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
        shown.setMembers(java.util.Arrays.stream(members).map(StopSplitTest::member).toList());
        model.populate(shown);
        return new OpenRelationEditors.Editor() {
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
                return dirty;
            }

            @Override
            public MemberTableModel members() {
                return model;
            }
        };
    }

    private AddStopPositionAction.StopPositionEdit split(int at, OpenRelationEditors.Editor... editors) {
        return split(at, false, editors);
    }

    private AddStopPositionAction.StopPositionEdit split(int at, boolean always, OpenRelationEditors.Editor... editors) {
        AddStopPositionAction.StopPositionEdit edit = AddStopPositionAction.addStopPosition(ds, n.get(at), null,
            List.of(), true, always, List.of(editors));
        edit.command().executeCommand();
        return edit;
    }

    /** The ways as the numbers of their first and last node. */
    private String ways(List<RelationMember> members) {
        return String.join(" ", members.stream().filter(RelationMember::isWay).map(RelationMember::getWay)
            .map(w -> w.getDataSet() == null ? "gone" : n.indexOf(w.firstNode()) + "-" + n.indexOf(w.lastNode())).toList());
    }

    private String shown() {
        return ways(IntStream.range(0, model.getRowCount()).mapToObj(model::getValue).toList());
    }

    /** The way beside the first stop was only added in the editor: the longest piece kept its place, which was the wrong one. */
    @Test
    void aWayThatIsOnlyInTheEditorGetsTheDepartingPiece() {
        saved(platformAt(3), next);
        AddStopPositionAction.StopPositionEdit edit = split(3, editor(route.getMember(0).getMember(), longWay, next));
        assertEquals("3-4 4-5", shown());
        assertEquals("4-5", ways(route.getMembers()), "not applied yet");

        edit.command().undoCommand();
        assertEquals("0-4 4-5", shown());
        edit.command().executeCommand();
        assertEquals("3-4 4-5", shown());
    }

    @Test
    void theLastStopKeepsTheArrivingPiece() {
        // driven the other way: along the next way first, and then up to the stop
        saved(next, longWay);
        split(1, editor(next, longWay, platformAt(1)));
        assertEquals("4-5 1-4", shown());
        assertEquals("4-5 1-4", ways(route.getMembers()));
    }

    @Test
    void aRouteThatPassesTheStopGetsBothPiecesInOrder() {
        Way before = way(List.of(node(50.001, 4.0), n.get(0)));
        saved(before, longWay, next);
        split(3, true, editor(before, longWay, next));
        assertEquals("-1-0 0-3 3-4 4-5", shown());
        assertEquals("-1-0 0-3 3-4 4-5", ways(route.getMembers()));

        split(1, true, editor(next, route.getMember(2).getMember(), route.getMember(1).getMember(), before));
        assertEquals("4-5 3-4 1-3 0-1 -1-0", shown(), "and in the other direction");
    }

    @Test
    void theFirstStopKeepsItsPieceWhenTheSplitIsAtTheSecondStop() {
        saved(platformAt(0), platformAt(3), platformAt(5), longWay, next);
        split(3, true, editor(route.getMember(0).getMember(), route.getMember(1).getMember(),
            route.getMember(2).getMember(), longWay, next));
        assertEquals("0-3 3-4 4-5", shown());
        assertEquals("0-3 3-4 4-5", ways(route.getMembers()));
    }

    @Test
    void anEditorWithoutChangesIsLeftToJosm() {
        saved(longWay, next);
        dirty = false;
        OpenRelationEditors.Editor editor = editor(longWay, next);
        split(3, editor);
        assertEquals("3-4 4-5", ways(route.getMembers()));
        assertEquals("0-3 4-5", shown(), "JOSM reloads it");
    }

    private String modes(int at, OpenRelationEditors.Editor... editors) {
        return String.join(" ", split(at, editors).stopPosition().getKeys().keySet().stream()
            .filter(key -> !"public_transport".equals(key)).sorted().toList());
    }

    /** The road is not in the route yet, or only in its editor. */
    @Test
    void theModeIsThatOfTheRouteInAnOpenEditor() {
        route.put("route", "trolleybus");
        assertEquals("trolleybus", modes(1, editor(next)));
        assertEquals("trolleybus", modes(2, editor(longWay)));
    }

    @Test
    void anEditorOfARouteThatCannotUseTheRoadDoesNotCount() {
        route.put("route", "subway");
        assertEquals("bus", modes(2, editor(next)));
        route.put("route", "hiking");
        assertEquals("bus", modes(3, editor(next)));
    }

    /** Of two open editors, the one that has the road is meant. */
    @Test
    void theEditorWithTheRoadGoesFirst() {
        Relation other = new Relation();
        other.put("route", "coach");
        route.put("route", "trolleybus");
        OpenRelationEditors.Editor withRoad = editor(longWay);
        MemberTableModel road = model;
        OpenRelationEditors.Editor without = editor(next);
        MemberTableModel elsewhere = model;
        assertEquals("trolleybus", modes(2, editorOf(other, elsewhere), editorOf(withRoad.relation(), road)));
        assertEquals("coach trolleybus", modes(5, editorOf(other, elsewhere), editorOf(without.relation(), elsewhere)));
    }

    private OpenRelationEditors.Editor editorOf(Relation relation, MemberTableModel members) {
        return new OpenRelationEditors.Editor() {
            @Override
            public DataSet dataSet() {
                return ds;
            }

            @Override
            public Relation relation() {
                return relation;
            }

            @Override
            public boolean isDirty() {
                return false;
            }

            @Override
            public MemberTableModel members() {
                return members;
            }
        };
    }

    @Test
    void withoutARouteTheModeIsThatOfTheWay() {
        assertEquals("bus", modes(1));
        longWay.setKeys(java.util.Map.of("railway", "tram"));
        assertEquals("tram", modes(2));
        longWay.setKeys(java.util.Map.of("railway", "rail"));
        assertEquals("train", modes(3));
    }

    @Test
    void noModeWhereItIsNotClear() {
        longWay.put("highway", "footway");
        assertEquals("", modes(1));
        longWay.setKeys(java.util.Map.of("highway", "residential", "bus", "no"));
        assertEquals("", modes(2));
        longWay.setKeys(java.util.Map.of("highway", "residential", "railway", "tram"));
        assertEquals("", modes(3));
    }

    /** A road that is in a route, and a node that says what stops there, are not guessed about. */
    @Test
    void whatIsKnownGoesFirst() {
        n.get(1).put("trolleybus", "yes");
        assertEquals("trolleybus", modes(1));
        saved(longWay);
        route.put("route", "coach");
        assertEquals("coach", modes(2));
    }

    /** What was changed in the editor after the split stays when the split is undone. */
    @Test
    void undoKeepsLaterChangesInTheEditor() {
        saved(next);
        AddStopPositionAction.StopPositionEdit edit = split(3, editor(longWay, next));
        Way more = way(List.of(n.get(5), node(50.001, 4.01)));
        Relation shown = new Relation();
        shown.setMembers(List.of(model.getValue(0), model.getValue(1), member(more)));
        model.populate(shown);
        edit.command().undoCommand();
        assertEquals("0-4 4-5 5--1", shown());
    }

    /** At 41:01 of the recording of 2026-12-27 20:40 a short way followed the one that was split at the last stop. */
    @Test
    void theWaysAfterTheLastStopGoWithTheDepartingPiece() {
        Way before = way(List.of(node(50.001, 4.0), node(50.0005, 4.0), n.get(0)));
        OsmPrimitive first = platformAt(0);
        OsmPrimitive last = platformAt(3);
        saved(first, last, before, longWay, next);
        AddStopPositionAction.StopPositionEdit edit = split(3, editor(first, last, before, longWay, next));
        assertEquals("-1-0 0-3", ways(route.getMembers()));
        assertEquals("-1-0 0-3", shown());

        edit.command().undoCommand();
        assertEquals("-1-0 0-4 4-5", ways(route.getMembers()));
        assertEquals("-1-0 0-4 4-5", shown());
    }

    @Test
    void theWaysBeforeTheFirstStopGoWithTheArrivingPiece() {
        Way after = way(List.of(n.get(0), node(50.001, 4.0)));
        // driven from n5 to n0
        saved(platformAt(3), platformAt(0), next, longWay, after);
        split(3);
        assertEquals("0-3 0--1", ways(route.getMembers()));
    }

    /** A long way on after the last stop: more likely the other stops were not added to the route yet. */
    @Test
    void aLongStretchAfterTheLastStopStays() {
        Way before = way(List.of(node(50.001, 4.0), n.get(0)));
        Way longer = way(List.of(n.get(5), node(50.0, 4.03)));
        saved(platformAt(0), platformAt(3), before, longWay, next, longer);
        split(3);
        assertEquals("-1-0 0-4 4-5 5--1", ways(route.getMembers()));
    }

    @Test
    void theWaysAfterAnotherStopStay() {
        Way before = way(List.of(node(50.001, 4.0), n.get(0)));
        saved(platformAt(0), platformAt(3), platformAt(5), before, longWay, next);
        split(3);
        assertEquals("-1-0 0-4 4-5", ways(route.getMembers()));

        // the only stop that was added says nothing about where the route ends
        saved(platformAt(1), before, longWay, next);
        split(1);
        assertEquals("-1-0 0-4 4-5", ways(route.getMembers()));
    }

    /** At 31:17 of the recording of 2026-12-28 11:28 the way was split at stop 19 of 22. */
    @Test
    void aStopOnTheWayDoesNotSplitTheWay() {
        Way before = way(List.of(node(50.001, 4.0), n.get(0)));
        saved(platformAt(0), platformAt(3), platformAt(5), before, longWay, next);
        List<Node> nodes = longWay.getNodes();
        AddStopPositionAction.StopPositionEdit edit = split(3);
        assertEquals(nodes, longWay.getNodes());
        assertEquals("stop_position", n.get(3).get("public_transport"));
        assertEquals("yes", n.get(3).get("bus"));
        edit.command().undoCommand();
        assertEquals(nodes, longWay.getNodes());
        assertEquals(0, n.get(3).getNumKeys());

        split(3, true);
        assertEquals("-1-0 0-3 3-4 4-5", ways(route.getMembers()), "unless that is what the mapper wants");
    }

    @Test
    void anotherRouteThatEndsAtTheStopIsEnoughToSplitTheWay() {
        Way before = way(List.of(node(50.001, 4.0), n.get(0)));
        saved(platformAt(0), platformAt(3), platformAt(5), before, longWay, next);
        Relation other = new Relation();
        other.put("type", "route");
        other.put("route", "bus");
        other.setMembers(List.of(route.getMember(0), route.getMember(1), member(before), member(longWay)));
        ds.addPrimitive(other);
        split(3);
        assertEquals("-1-0 0-3 3-4 4-5", ways(route.getMembers()));
        assertEquals("-1-0 0-3", ways(other.getMembers()));
    }

    /** The saved route still ends at the way; in the editor it goes on. */
    @Test
    void theMembersInTheEditorTellWhereTheRouteEnds() {
        Way before = way(List.of(node(50.001, 4.0), n.get(0)));
        OsmPrimitive first = platformAt(0);
        OsmPrimitive middle = platformAt(3);
        saved(first, middle, before, longWay);
        split(3, editor(first, middle, platformAt(5), before, longWay, next));
        assertEquals("-1-0 0-4 4-5", shown());
        assertEquals("-1-0 0-4", ways(route.getMembers()));
    }

    @Test
    void aWayWithoutARouteIsNotSplit() {
        split(3);
        assertEquals(5, longWay.getNodesCount());
        split(2, true);
        assertEquals(3, longWay.getNodesCount());
    }
}
