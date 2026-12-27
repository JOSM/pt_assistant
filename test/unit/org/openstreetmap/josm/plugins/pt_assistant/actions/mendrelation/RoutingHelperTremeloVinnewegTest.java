// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.osmcache.LearnedHops;

/**
 * Tremelo: Gemeentehuis (A) and Baalsebaan (C) lie on the main road, Vinneweg (B) on a loop off it. Lines 25, 36,
 * 75, 290 and 529 serve Vinneweg; 539 and 583 drive straight on. A route that does not serve Vinneweg must not be
 * sent round the loop because other routes between the same ways go there.
 */
class RoutingHelperTremeloVinnewegTest {
    static final Path FILE = Path.of("test/data/routing-helper-tremelo-vinneweg.osm");

    /** 539 Onze-Lieve-Vrouw-Waver → Baal: Gemeentehuis, then Baalsebaan. */
    private static final long LINE_539_A_C = 18588648;
    /** 539 Baal → Onze-Lieve-Vrouw-Waver: Baalsebaan, then Gemeentehuis. */
    private static final long LINE_539_C_A = 18588622;
    /** 25 Mechelen → Aarschot: Gemeentehuis, Vinneweg, Baalsebaan. */
    private static final long LINE_25_A_B_C = 18483279;
    /** 25 Aarschot → Mechelen: Baalsebaan, Vinneweg, Gemeentehuis. */
    private static final long LINE_25_C_B_A = 18483276;

    private static final long ASTRIDSTRAAT = 20402695;
    private static final long SCHRIEKSEBAAN_BEFORE = 116911330;
    private static final long SCHRIEKSEBAAN_PAST = 348245731;

    private DataSet ds;

    @BeforeEach
    void load() throws Exception {
        ds = RoutingHelperHarness.load(FILE);
        // the file is a cut-out: the routes go on beyond it
        for (Relation r : ds.getRelations()) {
            if (r.hasTag("type", "route") && r.hasTag("route", "bus")) {
                r.setMembers(r.getMembers().stream().filter(m -> !m.getMember().isIncomplete()).toList());
            }
        }
    }

    private Relation route(long id) {
        return (Relation) ds.getPrimitiveById(id, OsmPrimitiveType.RELATION);
    }

    private Way way(long id) {
        return (Way) ds.getPrimitiveById(id, OsmPrimitiveType.WAY);
    }

    private static int indexOf(Relation r, Way w) {
        List<RelationMember> ms = r.getMembers();
        for (int i = 0; i < ms.size(); i++) {
            if (ms.get(i).refersTo(w)) {
                return i;
            }
        }
        throw new AssertionError("not a member: " + w);
    }

    private void remove(Relation r, long... wayIds) {
        List<RelationMember> ms = new ArrayList<>(r.getMembers());
        for (long id : wayIds) {
            ms.removeIf(m -> m.refersTo(way(id)));
        }
        r.setMembers(ms);
    }

    private List<List<Way>> offered(RoutingHelperHarness h) {
        List<List<Way>> all = new ArrayList<>(h.multiWayProposals);
        all.addAll(h.proposals);
        return all;
    }

    private List<List<Long>> offeredIds(RoutingHelperHarness h) {
        return offered(h).stream().map(path -> path.stream().map(Way::getUniqueId).toList()).toList();
    }

    private boolean servesVinneweg(Relation r) {
        return r.getMembers().stream().anyMatch(m -> "Tremelo Vinneweg".equals(m.getMember().get("name")));
    }

    @Test
    void aRouteThatDoesNotServeVinnewegIsOfferedTheStraightRoad() throws Exception {
        Relation r = route(LINE_539_A_C);
        remove(r, SCHRIEKSEBAAN_BEFORE, SCHRIEKSEBAAN_PAST);
        RoutingHelperHarness h = RoutingHelperHarness.on(r);
        h.explain = HelperJournal.Verbosity.DETAILED;

        h.currentIndex = indexOf(r, way(348402887));
        h.callNextWay(h.currentIndex);

        // lines 539 and 583 go straight on here, 25 goes round by Vinneweg
        assertEquals(List.of(List.of(SCHRIEKSEBAAN_BEFORE, SCHRIEKSEBAAN_PAST)), offeredIds(h));
        assertTrue(h.journal().text().contains("The loop line 25 makes past Tremelo Vinneweg is left out"),
            h.journal().text());
    }

    @Test
    void theFirstRouteThatDoesNotServeVinnewegIsNotSentRoundTheLoopEither() throws Exception {
        // no other route goes straight on yet: only the lines by Vinneweg know these ways
        for (Relation other : ds.getRelations()) {
            if (other.hasTag("route", "bus") && !servesVinneweg(other)) {
                remove(other, SCHRIEKSEBAAN_BEFORE, SCHRIEKSEBAAN_PAST);
            }
        }
        Relation r = route(LINE_539_A_C);
        RoutingHelperHarness h = RoutingHelperHarness.on(r);

        h.currentIndex = indexOf(r, way(348402887));
        h.callNextWay(h.currentIndex);

        assertEquals(List.of(List.of(SCHRIEKSEBAAN_BEFORE, SCHRIEKSEBAAN_PAST)), offeredIds(h));
    }

    @Test
    void theOtherDirectionIsNotSentRoundTheLoop() throws Exception {
        Relation r = route(LINE_539_C_A);
        remove(r, SCHRIEKSEBAAN_PAST, SCHRIEKSEBAAN_BEFORE);
        RoutingHelperHarness h = RoutingHelperHarness.on(r);

        h.currentIndex = indexOf(r, way(20402530));
        h.callNextWay(h.currentIndex);

        assertEquals(List.of(List.of(SCHRIEKSEBAAN_PAST, SCHRIEKSEBAAN_BEFORE)), offeredIds(h));
    }

    @Test
    void aRouteThatServesVinnewegIsOfferedTheLoop() throws Exception {
        Relation r = route(LINE_25_A_B_C);
        remove(r, SCHRIEKSEBAAN_BEFORE, ASTRIDSTRAAT, 26614159);
        RoutingHelperHarness h = RoutingHelperHarness.on(r);

        h.currentIndex = indexOf(r, way(348402887));
        h.callNextWay(h.currentIndex);

        // the ways of the loop are gone on the way back too: first both gaps at once, then up to the next way, then
        // up to the next intersection
        assertEquals(List.of(List.of(SCHRIEKSEBAAN_BEFORE, ASTRIDSTRAAT, 26614159L, 255018557L, 520502050L, 255018553L,
            845727172L, 255018560L, 26614159L, ASTRIDSTRAAT), List.of(SCHRIEKSEBAAN_BEFORE, ASTRIDSTRAAT, 26614159L),
            List.of(SCHRIEKSEBAAN_BEFORE)), offeredIds(h));
    }

    @Test
    void aRouteThatServesVinnewegAndLostTheLoopGetsItBackBetweenItsStops() {
        Relation r = route(LINE_25_C_B_A);
        // without the loop the main road still joins up, so the walk finds no gap: the stops must tell
        remove(r, ASTRIDSTRAAT, 26614159, 255018557, 520502050, 255018553, 845727172, 255018560);

        StopLegConnector.Plan plan = StopLegConnector.plan(r, null);

        assertEquals(List.of(ASTRIDSTRAAT, 26614159L, 255018557L, 520502050L, 255018553L, 845727172L, 255018560L),
            plan.added().stream().map(Way::getUniqueId).toList());
    }


    @Test
    void noRouteIsOfferedTheWaysOfAnotherWhenAllAreRight() {
        // 25 reaches Vinneweg over the way before the stop, 36 and 290 start at the stop: the same way all the same
        for (Relation r : ds.getRelations()) {
            if (r.hasTag("type", "route") && r.hasTag("route", "bus")) {
                List<Way> ways = r.getMembers().stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
                assertEquals(List.of(), RelatedBusRouteChecks.findAlternatives(r, ways, List.of()).stream()
                    .map(Object::toString).toList(), "after a repair of line " + r.get("ref"));
            }
        }
    }

    @Test
    void aRouteByVinnewegIsNotOfferedToARouteThatGoesStraightOn() {
        Relation loop = route(LINE_25_A_B_C);
        List<Way> ways = loop.getMembers().stream().filter(RelationMember::isWay).map(RelationMember::getWay).toList();
        // also when the other route is wrong somewhere else between the same two stops
        remove(route(LINE_539_A_C), SCHRIEKSEBAAN_PAST);

        assertEquals(List.of(), RelatedBusRouteChecks.findAlternatives(loop, ways, List.of()).stream()
            .filter(issue -> !servesVinneweg(issue.route)).map(Object::toString).toList());
    }

    @Test
    void theRoutesTeachSixLegsBetweenTheThreeStops() {
        Map<String, Set<String>> legs = new LinkedHashMap<>();
        for (Relation r : ds.getRelations()) {
            if (r.hasTag("type", "route") && r.hasTag("route", "bus")) {
                for (LearnedHops.Hop hop : LearnedHops.hopsOf(r, Double.NaN)) {
                    String from = ds.getPrimitiveById(Long.parseLong(hop.fromPlatform().substring(1)),
                        OsmPrimitiveType.NODE).get("name").replace("Tremelo ", "");
                    String to = ds.getPrimitiveById(Long.parseLong(hop.toPlatform().substring(1)),
                        OsmPrimitiveType.NODE).get("name").replace("Tremelo ", "");
                    legs.computeIfAbsent(from + ">" + to, k -> new TreeSet<>())
                        .add(hop.wayIds().contains(ASTRIDSTRAAT) ? "loop" : "straight");
                }
            }
        }
        assertEquals(Set.of("Gemeentehuis>Baalsebaan", "Baalsebaan>Gemeentehuis", "Gemeentehuis>Vinneweg",
            "Vinneweg>Baalsebaan", "Baalsebaan>Vinneweg", "Vinneweg>Gemeentehuis"), legs.keySet());
        assertEquals(Set.of("straight"), legs.get("Gemeentehuis>Baalsebaan"));
        assertEquals(Set.of("straight"), legs.get("Baalsebaan>Gemeentehuis"));
    }
}
