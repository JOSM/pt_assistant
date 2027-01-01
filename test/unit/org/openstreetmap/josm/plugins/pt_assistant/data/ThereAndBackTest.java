// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Problem;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Split;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Step;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Use;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Tests of {@link ThereAndBack}, with cycle highway F18 before and after it was repaired. */
@BasicPreferences
@Projection
class ThereAndBackTest {
    private static final long F18 = 13030631;

    private DataSet afterData;
    private Relation after;
    private Relation before;

    @BeforeEach
    void load() {
        afterData = TestFiles.importOsmFile(TestFiles.F18_AFTER(), "after");
        after = f18(afterData);
        before = f18(TestFiles.importOsmFile(TestFiles.F18_BEFORE(), "before"));
    }

    private static Relation f18(DataSet ds) {
        return (Relation) ds.getPrimitiveById(F18, OsmPrimitiveType.RELATION);
    }

    /** The members of the route as it was, all of them downloaded. */
    private List<RelationMember> beforeComplete() {
        return before.getMembers().stream().map(m -> new RelationMember(m.getRole(),
            afterData.getPrimitiveById(m.getUniqueId(), OsmPrimitiveType.WAY))).toList();
    }

    private static Map<Integer, List<Problem>> problems(ThereAndBack read) {
        Map<Integer, List<Problem>> all = new TreeMap<>();
        IntStream.range(0, read.members().size()).filter(i -> !read.problems(i).isEmpty())
            .forEach(i -> all.put(i, read.problems(i)));
        return all;
    }

    private static List<Integer> range(int from, int to) {
        return IntStream.rangeClosed(from, to).boxed().toList();
    }

    @Test
    void theDirectionsPartAtFourPlaces() {
        ThereAndBack read = ThereAndBack.of(after, after.getMembers());

        assertEquals(List.of(range(25, 27), range(41, 43), range(55, 58), range(85, 90)),
            read.splits().stream().map(Split::there).toList());
        assertEquals(List.of(List.of(28), range(44, 47), range(59, 60), range(91, 95)),
            read.splits().stream().map(Split::back).toList());
        assertTrue(read.splits().stream().allMatch(s -> s.part() != null && s.join() != null));
        assertEquals(Use.BOTH, read.use(84));
        assertEquals(Use.THERE, read.use(85));
        assertEquals(Use.BACK, read.use(91));
        assertEquals(Use.BOTH, read.use(96));
        // a cycleway with oneway=yes that the route takes both ways
        assertEquals(Map.of(65, List.of(Problem.ROLE_MISSING)), problems(read));
    }

    @Test
    void theProblemsBeforeTheRepairAreFound() {
        ThereAndBack read = ThereAndBack.of(before, beforeComplete());
        Map<Integer, List<Problem>> problems = problems(read);
        List<Problem> role = List.of(Problem.ROLE_MISSING);
        List<Problem> loose = List.of(Problem.NOT_CONNECTED);

        assertEquals(new TreeMap<>(Map.ofEntries(
            // the crossing: no roles, and the way there is somewhere else
            Map.entry(43, role), Map.entry(44, role), Map.entry(57, List.of(Problem.ROLE_MISSING, Problem.NOT_CONNECTED)),
            Map.entry(58, role), Map.entry(59, role), Map.entry(60, loose),
            // Merkenveld: its way back is at the very end
            Map.entry(52, List.of(Problem.NO_WAY_BACK)), Map.entry(89, loose),
            Map.entry(63, role),
            // the station: two ways are missing before it, and there are only oneway streets, without roles
            Map.entry(80, loose), Map.entry(83, role), Map.entry(84, role), Map.entry(85, role), Map.entry(86, role),
            Map.entry(87, role), Map.entry(88, role))), problems);
    }

    @Test
    void nothingIsClaimedAboutWaysThatAreNotDownloaded() {
        ThereAndBack read = ThereAndBack.of(before, before.getMembers());

        assertEquals(List.of(Problem.NOT_DOWNLOADED), read.problems(25));
        assertEquals(List.of(), read.problems(80), "it follows a way that is not downloaded");
        assertEquals(List.of(), read.splits());
    }

    /** A way as it is taken; the ways of the route are found again from their members. */
    private static Step step(RelationMember m) {
        return new Step(m.getWay(), m.hasRole("forward") ? m.getWay().firstNode() : m.getWay().lastNode());
    }

    @Test
    void theRolesAndTheOrderFollowFromTheWaysTaken() {
        for (Split split : ThereAndBack.of(after, after.getMembers()).splits()) {
            List<Step> there = split.there().stream().map(i -> step(after.getMember(i))).toList();
            List<Step> back = new ArrayList<>(split.back().stream().map(i -> step(after.getMember(i))).toList());
            Collections.reverse(back);

            assertEquals(after.getMembers().subList(split.there().get(0), split.back().get(split.back().size() - 1) + 1),
                ThereAndBack.arrange(there, back));
        }
    }

    private final DataSet ds = new DataSet();

    private Node node(double lon, double lat) {
        Node n = new Node(new LatLon(lat, lon));
        ds.addPrimitive(n);
        return n;
    }

    private Way way(Node... nodes) {
        Way w = new Way();
        w.setNodes(List.of(nodes));
        w.put("highway", "residential");
        ds.addPrimitive(w);
        return w;
    }

    private static Relation bicycleRoute() {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bicycle");
        return route;
    }

    @Test
    void aWayBackThatSharesAWayGivesTwoSplits() {
        Node a = node(0, 0);
        Node b = node(1, 0);
        Node c = node(2, 0);
        Node d = node(3, 0);
        Node x = node(0.5, 1);
        Node y = node(2.5, 1);
        Way ab = way(a, b);
        Way cb = way(c, b);
        Way cd = way(c, d);
        Way dyc = way(d, y, c);
        Way axb = way(a, x, b);

        List<RelationMember> members = ThereAndBack.arrange(List.of(new Step(ab, a), new Step(cb, b), new Step(cd, c)),
            List.of(new Step(dyc, d), new Step(cb, c), new Step(axb, b)));

        assertEquals(List.of(new RelationMember("forward", ab), new RelationMember("backward", axb), new RelationMember("", cb),
            new RelationMember("forward", cd), new RelationMember("forward", dyc)), members);
        ThereAndBack read = ThereAndBack.of(bicycleRoute(), members);
        assertEquals(2, read.splits().size());
        assertEquals(Map.of(), problems(read));
        assertNull(read.splits().get(0).part(), "the route starts there");
    }

    @Test
    void whatIsMissingIsNamed() {
        Node a = node(0, 0);
        Node b = node(1, 0);
        Node c = node(2, 0);
        Node d = node(3, 0);
        Node x = node(1.5, 1);
        Way ab = way(a, b);
        Way bc = way(b, c);
        Way cd = way(c, d);
        Way xb = way(x, b);
        Way cb = way(c, b);
        cb.put("oneway", "yes");
        Relation route = bicycleRoute();

        assertEquals(Map.of(1, List.of(Problem.NO_WAY_BACK)), problems(ThereAndBack.of(route, List.of(
            new RelationMember("", ab), new RelationMember("forward", bc), new RelationMember("", cd)))));
        assertEquals(Map.of(2, List.of(Problem.NOT_JOINED)), problems(ThereAndBack.of(route, List.of(
            new RelationMember("", ab), new RelationMember("forward", bc), new RelationMember("forward", xb),
            new RelationMember("", cd)))));
        assertEquals(Map.of(1, List.of(Problem.AGAINST_ONEWAY)), problems(ThereAndBack.of(route, List.of(
            new RelationMember("", ab), new RelationMember("backward", cb)))));
        assertEquals(Map.of(1, List.of(Problem.NOT_CONNECTED)), problems(ThereAndBack.of(route, List.of(
            new RelationMember("", ab), new RelationMember("", cd)))));
    }

    private static List<RelationMember> members(Object... roleAndWay) {
        return IntStream.range(0, roleAndWay.length / 2)
            .mapToObj(i -> new RelationMember((String) roleAndWay[2 * i], (Way) roleAndWay[2 * i + 1])).toList();
    }

    @Test
    void theDirectionsPartAndJoinOnARoundabout() {
        // two streets with separate carriageways, between a street, a ring in the middle and another street
        Node a = node(0, 0);
        Node b = node(1, 0);
        Node west1 = node(2, 0.1);
        Node west2 = node(2, -0.1);
        Node east1 = node(3, 0.1);
        Node east2 = node(3, -0.1);
        Node c = node(4, 0);
        Node d = node(5, 0);
        Way ab = way(a, b);
        Way in = way(b, west1);
        Way backOut = way(west2, b);
        Way ring = way(west1, west2, east2, east1, west1);
        ring.put("junction", "roundabout");
        Way out = way(east1, c);
        Way backIn = way(c, east2);
        Way cd = way(c, d);
        ThereAndBack read = ThereAndBack.of(bicycleRoute(), members("", ab, "forward", in, "forward", backOut, "", ring,
            "forward", out, "forward", backIn, "", cd));

        assertEquals(Map.of(), problems(read));
        assertEquals(List.of(List.of(1), List.of(4)), read.splits().stream().map(Split::there).toList());
        assertEquals(List.of(List.of(2), List.of(5)), read.splits().stream().map(Split::back).toList());

        // only the way there goes over the ring
        Way around = way(c, node(2.5, -2), b);
        assertEquals(Map.of(), problems(ThereAndBack.of(bicycleRoute(), members("", ab, "forward", in, "forward", ring,
            "forward", out, "forward", around, "", cd))));
    }

    @Test
    void aWayThatIsTakenBothWaysNeedsNoRole() {
        Node a = node(0, 0);
        Node b = node(1, 0);
        Node c = node(2, 0);
        Node d = node(3, 0);
        Way bc = way(b, c);

        assertEquals(Map.of(1, List.of(Problem.ROLE_NOT_NEEDED), 2, List.of(Problem.ROLE_NOT_NEEDED)),
            problems(ThereAndBack.of(bicycleRoute(), members("", way(a, b), "forward", bc, "backward", bc, "", way(c, d)))));
    }

    private static List<Use> uses(ThereAndBack read) {
        return IntStream.range(0, read.members().size()).mapToObj(read::use).toList();
    }

    private final Node a = node(0, 0);
    private final Node b = node(1, 0);
    private final Node c = node(2, 0);
    private final Node d = node(3, 0);
    private final Node x = node(1.5, 1);
    private final Node y = node(1.8, 1);

    @Test
    void aHiddenWayDoesNotTurnTheWayBackAround() {
        Way hidden = new Way(12345);
        List<RelationMember> members = members("", way(a, b), "forward", way(b, c), "forward", way(x, b), "forward", hidden,
            "forward", way(c, y), "", way(c, d));
        ThereAndBack read = ThereAndBack.of(bicycleRoute(), members);
        assertEquals(List.of(Use.BOTH, Use.THERE, Use.BACK, Use.BACK, Use.BACK, Use.BOTH), uses(read));
        assertEquals(Map.of(3, List.of(Problem.NOT_DOWNLOADED)), problems(read));

        // the last way of the way back is hidden: where they join is not known
        read = ThereAndBack.of(bicycleRoute(), List.of(members.get(0), members.get(1), members.get(2), members.get(3), members.get(5)));
        assertEquals(Map.of(3, List.of(Problem.NOT_DOWNLOADED)), problems(read));
        assertTrue(read.isJoinHidden(read.splits().get(0)));

        // hidden in the way there: whether the ones after it go there or back is not known
        read = ThereAndBack.of(bicycleRoute(), List.of(members.get(0), members.get(1), members.get(3), members.get(4), members.get(5)));
        assertEquals(List.of(Use.BOTH, Use.THERE, Use.UNKNOWN, Use.UNKNOWN, Use.BOTH), uses(read));
        assertEquals(Map.of(2, List.of(Problem.NOT_DOWNLOADED)), problems(read));
        assertTrue(read.isJoinHidden(read.splits().get(0)));
    }

    @Test
    void aGapInTheWayThereIsOneProblem() {
        Node e = node(4, 0);
        Node f = node(5, 0);
        ThereAndBack read = ThereAndBack.of(bicycleRoute(), members("", way(a, b), "forward", way(b, c), "forward", way(d, e),
            "forward", way(e, f), "forward", way(x, b), "forward", way(f, x), "", way(f, node(6, 0))));
        assertEquals(List.of(Use.BOTH, Use.THERE, Use.THERE, Use.THERE, Use.BACK, Use.BACK, Use.BOTH), uses(read));
        assertEquals(Map.of(2, List.of(Problem.NOT_CONNECTED)), problems(read));
    }

    @Test
    void aWayBackInTheOrderInWhichItIsTakenIsRecognised() {
        ThereAndBack read = ThereAndBack.of(bicycleRoute(), members("", way(a, b), "forward", way(b, c), "forward", way(c, d),
            "forward", way(d, x), "forward", way(x, b), "", way(d, node(4, 0))));
        assertEquals(List.of(Use.BOTH, Use.THERE, Use.THERE, Use.BACK, Use.BACK, Use.BOTH), uses(read));
        assertEquals(Map.of(3, List.of(Problem.WRONG_ORDER), 4, List.of(Problem.WRONG_ORDER)), problems(read));
        assertEquals(d, read.splits().get(0).join());
    }

    @Test
    void aRouteCanEndInTwoPlaces() {
        ThereAndBack read = ThereAndBack.of(bicycleRoute(), members("", way(a, b), "forward", way(b, c), "forward", way(x, b),
            "forward", way(y, x)));
        assertEquals(List.of(Use.BOTH, Use.THERE, Use.BACK, Use.BACK), uses(read));
        assertTrue(read.isComplete(read.splits().get(0)));
    }

    /** The ends of a route at one junction of a cycle network do not have to be the same node. */
    @Test
    void aRouteEndsAtTwoNodesOfOneJunction() {
        List<RelationMember> members = members("", way(a, b), "forward", way(b, x), "forward", way(node(1.501, 1), b));
        Node end = members.get(2).getWay().firstNode();
        x.put("rcn_ref", "60");
        end.put("rcn_ref", "60");
        ThereAndBack read = ThereAndBack.of(bicycleRoute(), members);
        assertEquals(Map.of(), problems(read));
        assertTrue(read.endsInTwoPlaces(read.splits().get(0)));
        assertEquals(List.of(end), ThereAndBack.otherNodesOfJunction(x));

        end.put("rcn_ref", "61");
        read = ThereAndBack.of(bicycleRoute(), members);
        assertEquals(Map.of(2, List.of(Problem.NOT_JOINED)), problems(read));
        assertFalse(read.endsInTwoPlaces(read.splits().get(0)));
        assertEquals(List.of(), ThereAndBack.otherNodesOfJunction(x));
    }

    /** As on cycle route 4167: one way of the way there is listed among those of the way back. */
    @Test
    void waysThatAreNotInTheirPlaceAreNamedAndSorted() {
        Node z = node(1.2, 1);
        List<RelationMember> right = members("", way(a, b), "forward", way(b, c), "forward", way(c, d), "forward", way(x, b),
            "forward", way(y, x), "forward", way(z, y), "forward", way(d, z), "", way(d, node(4, 0)));
        assertEquals(Map.of(), problems(ThereAndBack.of(bicycleRoute(), right)));
        for (int from = 1; from < 7; from++) {
            for (int to = 1; to < 7; to++) {
                List<RelationMember> members = new ArrayList<>(right);
                members.add(to, members.remove(from));
                ThereAndBack read = ThereAndBack.of(bicycleRoute(), members);
                assertEquals(right, read.inOrder());
                assertEquals(from == to ? 0 : 1, problems(read).size());
                assertTrue(problems(read).values().stream().allMatch(List.of(Problem.WRONG_ORDER)::equals));
                assertEquals(from != to, read.isWrongOrder(read.splits().get(0)));
                assertEquals(from == to ? List.of() : List.of(right),
                    DirectionSorter.repairs(bicycleRoute(), members).stream().map(r -> {
                        List<RelationMember> repaired = new ArrayList<>(members);
                        repaired.subList(r.first(), r.first() + r.count()).clear();
                        repaired.addAll(r.first(), r.members());
                        return repaired;
                    }).toList());
            }
        }

        // the way back can also be listed first
        List<RelationMember> backFirst = new ArrayList<>(right.subList(3, 7));
        backFirst.add(0, right.get(0));
        backFirst.addAll(List.of(right.get(1), right.get(2), right.get(7)));
        assertEquals(Map.of(), problems(ThereAndBack.of(bicycleRoute(), backFirst)));
    }
}
