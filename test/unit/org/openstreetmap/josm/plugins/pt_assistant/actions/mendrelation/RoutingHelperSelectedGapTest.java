// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PublicTransportMendRelationAction.SelectedGap;

/**
 * The mapper selects two ways of the route with a gap between them: the helper tells which stop lies before them and
 * which comes next, and fixes only that part if the mapper wants that. Tremelo: line 25 serves Gemeentehuis, Vinneweg
 * (on a loop off the main road) and Baalsebaan.
 */
class RoutingHelperSelectedGapTest {
    private static final Path FILE = Path.of("test/data/routing-helper-tremelo-vinneweg.osm");
    /** 25 Mechelen → Aarschot: Gemeentehuis, Vinneweg, Baalsebaan. */
    private static final long LINE_25 = 18483279;
    private static final long BEFORE_GEMEENTEHUIS = 244077928;
    private static final long AFTER_GEMEENTEHUIS = 348402887;
    private static final long SCHRIEKSEBAAN = 116911330;
    private static final long ASTRIDSTRAAT = 20402695;
    private static final long ASTRIDSTRAAT_2 = 26614159;
    private static final long BAY = 255018557;
    private static final long SCHRIEKSEBAAN_PAST = 348245731;
    private static final long TOWARDS_BAALSEBAAN = 20402530;

    private DataSet ds;
    private Relation route;

    @BeforeEach
    void load() throws Exception {
        ds = RoutingHelperHarness.load(FILE);
        // the file is a cut-out: the routes go on beyond it
        for (Relation r : ds.getRelations()) {
            if (r.hasTag("type", "route") && r.hasTag("route", "bus")) {
                r.setMembers(r.getMembers().stream().filter(m -> !m.getMember().isIncomplete()).toList());
            }
        }
        route = (Relation) ds.getPrimitiveById(LINE_25, OsmPrimitiveType.RELATION);
    }

    private Way way(long id) {
        return (Way) ds.getPrimitiveById(id, OsmPrimitiveType.WAY);
    }

    private void remove(long... wayIds) {
        List<RelationMember> ms = new ArrayList<>(route.getMembers());
        for (long id : wayIds) {
            ms.removeIf(m -> m.refersTo(way(id)));
        }
        route.setMembers(ms);
    }

    private SelectedGap gap(long from, long to) {
        return PublicTransportMendRelationAction.selectedGap(route, route.getMembers(), List.of(way(from), way(to)),
            null);
    }

    private static List<Long> ways(List<RelationMember> members) {
        return members.stream().filter(RelationMember::isWay).map(m -> m.getWay().getUniqueId()).toList();
    }

    @Test
    void twoWaysWithAGapAreFoundWithTheStopBeforeAndTheNextStop() {
        remove(SCHRIEKSEBAAN, ASTRIDSTRAAT, ASTRIDSTRAAT_2);

        // whichever of the two was selected first
        SelectedGap gap = gap(BAY, AFTER_GEMEENTEHUIS);

        assertNotNull(gap);
        assertEquals(way(AFTER_GEMEENTEHUIS), route.getMember(gap.from()).getWay());
        assertEquals(way(BAY), route.getMember(gap.to()).getWay());
        assertEquals("Tremelo Gemeentehuis", gap.stopBefore().name());
        assertEquals("Tremelo Vinneweg", gap.nextStop().name());
    }

    @Test
    void waysThatJoinUpOrAreNotBothInTheRouteAreNoGap() {
        assertNull(gap(AFTER_GEMEENTEHUIS, SCHRIEKSEBAAN), "neighbours");
        assertNull(gap(AFTER_GEMEENTEHUIS, ASTRIDSTRAAT), "joined by the way between them");
        remove(SCHRIEKSEBAAN);
        assertNull(gap(AFTER_GEMEENTEHUIS, SCHRIEKSEBAAN), "one of them is not in the route");
        assertNull(PublicTransportMendRelationAction.selectedGap(route, route.getMembers(),
            List.of(way(AFTER_GEMEENTEHUIS)), null), "one way");
        assertNotNull(gap(AFTER_GEMEENTEHUIS, ASTRIDSTRAAT));
    }

    @Test
    void onlyThePartIsFixedAndTheRestIsLeftAsItIs() throws Exception {
        // two gaps: one before Vinneweg, one on the way to Baalsebaan
        remove(SCHRIEKSEBAAN, ASTRIDSTRAAT, SCHRIEKSEBAAN_PAST);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.legAnswers = leg -> PublicTransportMendRelationAction.LegAnswer.ADD;

        h.fixOnlyPart(way(AFTER_GEMEENTEHUIS), way(ASTRIDSTRAAT_2));
        h.startMending();
        // whatever the walk still asks: take the first proposal until it is done
        for (int i = 0; i < 10 && h.ended == 0; i++) {
            List<Way> choice = !h.multiWayProposals.isEmpty() ? h.multiWayProposals.get(0) : h.proposals.get(0);
            h.multiWayProposals.clear();
            h.proposals.clear();
            h.getNextWayAfterSelection(choice);
        }

        assertEquals(1, h.ended, h.journal().text());
        List<Long> after = ways(h.members);
        int from = after.indexOf(AFTER_GEMEENTEHUIS);
        assertEquals(List.of(AFTER_GEMEENTEHUIS, SCHRIEKSEBAAN, ASTRIDSTRAAT, ASTRIDSTRAAT_2, BAY),
            after.subList(from, from + 5), "the part is whole again");
        assertEquals(1, h.askedLegs.size(), "only the leg from the stop before the gap to the next stop");
        assertEquals("Tremelo Gemeentehuis", h.askedLegs.get(0).from().name());
        assertEquals("Tremelo Vinneweg", h.askedLegs.get(0).to().name());
        assertFalse(after.contains(SCHRIEKSEBAAN_PAST), "the gap further on is not touched: " + after);
        assertEquals(List.of(), h.offeredRemovals, "no ways of the rest of the route are offered for removal");
    }

    @Test
    void theWalkFillsThePartWhenTheLegBetweenTheStopsIsNotTaken() throws Exception {
        remove(SCHRIEKSEBAAN, ASTRIDSTRAAT, SCHRIEKSEBAAN_PAST);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);
        h.legAnswers = leg -> PublicTransportMendRelationAction.LegAnswer.SKIP;

        h.fixOnlyPart(way(AFTER_GEMEENTEHUIS), way(ASTRIDSTRAAT_2));
        h.startMending();
        for (int i = 0; i < 10 && h.ended == 0; i++) {
            assertFalse(h.multiWayProposals.isEmpty() && h.proposals.isEmpty(), "the walk asks: " + h.journal().text());
            List<Way> choice = !h.multiWayProposals.isEmpty() ? h.multiWayProposals.get(0) : h.proposals.get(0);
            h.multiWayProposals.clear();
            h.proposals.clear();
            h.getNextWayAfterSelection(choice);
        }

        assertEquals(1, h.ended, h.journal().text());
        List<Long> after = ways(h.members);
        int from = after.indexOf(AFTER_GEMEENTEHUIS);
        assertEquals(List.of(AFTER_GEMEENTEHUIS, SCHRIEKSEBAAN, ASTRIDSTRAAT, ASTRIDSTRAAT_2),
            after.subList(from, from + 4));
        assertFalse(after.contains(SCHRIEKSEBAAN_PAST), "the gap further on is not touched: " + after);
    }

    @Test
    void aWholeRunStillFixesEverything() throws Exception {
        remove(SCHRIEKSEBAAN, ASTRIDSTRAAT, SCHRIEKSEBAAN_PAST);
        RoutingHelperHarness h = RoutingHelperHarness.on(route);

        assertFalse(h.fixesOnlyPart());
        h.startMending();

        assertTrue(h.askedLegs.size() >= 1);
        assertTrue(ways(h.members).contains(SCHRIEKSEBAAN_PAST), "all legs are connected: " + ways(h.members));
    }
}
