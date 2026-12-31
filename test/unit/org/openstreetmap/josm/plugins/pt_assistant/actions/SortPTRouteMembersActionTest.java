// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.openstreetmap.josm.TestUtils;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.NodeData;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.SimplePrimitiveId;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.io.IllegalDataException;
import org.openstreetmap.josm.io.OsmReader;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.testutils.annotations.Projection;
import org.openstreetmap.josm.testutils.annotations.Territories;

/**
 * Unit tests for class {@link SortPTRouteMembersAction}.
 *
 * @author giack
 *
 */
@Projection
class SortPTRouteMembersActionTest {
    private DataSet ds;

    @BeforeEach
    public void init() throws IllegalDataException {
        ds = OsmReader.parseDataSet(TestFiles.SORT_PT_STOPS(), null);
    }

    @Test
    void test1() {
        Relation rel = (Relation) ds.getPrimitiveById(
                new SimplePrimitiveId(7367762L, OsmPrimitiveType.RELATION));
        SortPTRouteMembersAction.zooming=false;
        SortPTRouteMembersAction.sortPTRouteMembers(rel);

        assertEquals("Acitillo - Istituto Fortunato", rel.getMember(0).getNode().getName());
        assertEquals("Ribera - Gemito", rel.getMember(1).getNode().getName());
        assertEquals("Gemito - Stadio Collana", rel.getMember(2).getNode().getName());
        // assertEquals("Cilea 21", rel.getMember(3).getNode().getName());
        assertEquals("Cimarosa", rel.getMember(3).getNode().getName());
        assertEquals("Cimarosa Floridiana - Farmacia Orlando", rel.getMember(4).getNode().getName());
        assertEquals("Bernini - Fuga", rel.getMember(5).getNode().getName());
        assertEquals("Bernini - Solimene", rel.getMember(6).getNode().getName());
        assertEquals("Bernini-Fanzago - Centro Diagnostico Basile", rel.getMember(7).getNode().getName());
        assertEquals("Fiore-Santobono - Centro Diagnostico Basile", rel.getMember(8).getNode().getName());
        assertEquals("Niutta Medaglie d'Oro - Analisi Cliniche Pasteur",
            rel.getMember(9).getNode().getName());
        assertEquals("Niutta Muzii - Analisi Cliche Pasteur", rel.getMember(10).getNode().getName());
        assertEquals("Arenella Muzii - La Padella Rosticceria", rel.getMember(11).getNode().getName());
        assertEquals("Gigante - Orsi", rel.getMember(12).getNode().getName());
        assertEquals("Della Costituzione - Sottopasso", rel.getMember(13).getNode().getName());
        assertEquals("Della Costituzione - Isola B", rel.getMember(14).getNode().getName());
        assertEquals("Della Costituzione - Moro", rel.getMember(15).getNode().getName());
        assertEquals("Aulisio", rel.getMember(16).getNode().getName());
        assertEquals("Aulisio - Palazzo di Giustizia", rel.getMember(17).getNode().getName());
        assertEquals("Grimaldi - Procura", rel.getMember(18).getNode().getName());
        assertEquals("Biscradi", rel.getMember(19).getNode().getName());
        assertEquals("Nuova Poggioreale 160", rel.getMember(20).getNode().getName());
        assertEquals("Nuova Poggioreale Caramanico - Medicina Futura",
            rel.getMember(21).getNode().getName());
        assertEquals("Emiciclo Poggoreale", rel.getMember(22).getNode().getName());
    }

     @Test
     void test2() {
         Relation rel = (Relation) ds.getPrimitives(p -> p.getType() == OsmPrimitiveType.RELATION &&
                 "150 Piazza Garibaldi → Osp. Monaldi".equals(p.getName())).iterator().next();
         SortPTRouteMembersAction.sortPTRouteMembers(rel);

         assertNull(rel.getMember(0).getNode().getName());
         assertEquals("Alibus Airport Shuttle", rel.getMember(1).getNode().getName());
         assertEquals("Piazza Garibaldi - Poerio", rel.getMember(2).getNode().getName());
         assertEquals("Piazza Principe Umberto", rel.getMember(3).getNode().getName());
         assertEquals("Ponte Casanova - Ist. Sogliano", rel.getMember(4).getNode().getName());
         assertEquals("Ponte Casanova - Novara", rel.getMember(5).getNode().getName());
         assertEquals("Piazza Nazionale", rel.getMember(6).getNode().getName());
         assertEquals("Nuova Poggioreale - Corso Malta", rel.getMember(7).getNode().getName());
         assertEquals("Grimaldi - Procura", rel.getMember(8).getNode().getName());
         assertEquals("D'Aulisio 14 FR", rel.getMember(9).getNode().getName());
         assertEquals("Della Costituzione - Moro", rel.getMember(10).getNode().getName());
         assertEquals("Della Costituzione - Isola G", rel.getMember(11).getNode().getName());
         assertEquals("Malta - Zara", rel.getMember(12).getNode().getName());
         assertEquals("Arenella Muzzi - La Padella Rosticceria", rel.getMember(13).getNode().getName());
         assertEquals("Palermo - Arenella", rel.getMember(14).getNode().getName());
         assertEquals("Fontana 60", rel.getMember(15).getNode().getName());
         assertEquals("Fontana - Massari", rel.getMember(16).getNode().getName());
         assertEquals("Fontana - Presutti", rel.getMember(17).getNode().getName());
         assertEquals("Cavallino - Parco Ice Snei", rel.getMember(18).getNode().getName());
         assertEquals("Cavallino - Scuola Materna", rel.getMember(19).getNode().getName());
         assertEquals("Cavallino 77", rel.getMember(20).getNode().getName());
         assertEquals("Bernardo Cavallino - Pronto Soccorso Cardarelli",
             rel.getMember(21).getNode().getName());
         assertNull(rel.getMember(22).getNode().getName());
         assertEquals("Cardarelli - Ospedale", rel.getMember(23).getNode().getName());
         assertEquals("Pietravalle - Gatto", rel.getMember(24).getNode().getName());
         assertEquals("Pietravalle - De Amicis", rel.getMember(25).getNode().getName());
         assertEquals("Pansini - Policlinico", rel.getMember(26).getNode().getName());
         assertEquals("Montesano - Parcheggio M1", rel.getMember(27).getNode().getName());
         assertEquals("Montesano - Cangiani", rel.getMember(28).getNode().getName());
         assertEquals("L. Bianchi - Parco Angiola", rel.getMember(29).getNode().getName());
         assertEquals("Bianchi - Cangiani", rel.getMember(30).getNode().getName());
         assertEquals("Bianchi - Montelungo", rel.getMember(31).getNode().getName());
         assertNull(rel.getMember(32).getNode().getName());
     }
    @Test
    void test3() throws IllegalDataException{
        ds = OsmReader.parseDataSet(TestFiles.SORT_PT_STOPS_WITH_REPEATED_STOPS(), null);
        Relation rel = (Relation) ds.getPrimitiveById(
                new SimplePrimitiveId(18601L, OsmPrimitiveType.RELATION));
        SortPTRouteMembersAction.sortPTRouteMembers(rel);
        System.out.println(rel.getUniqueId());
        System.out.println(rel.getMember(1).getNode().getName());
        assertEquals("Franklin Rooseveltplaats Perron 45;Franklin Rooseveltplaats Perron 46",
            rel.getMember(0).getNode().getName());
        assertEquals("Centraal Station perron 11", rel.getMember(1).getNode().getName());
        assertEquals("Lange Kievitstraat", rel.getMember(2).getNode().getName());
        assertEquals("Mercatorstraat", rel.getMember(3).getNode().getName());
        assertEquals("Lamorinièrestraat", rel.getMember(4).getNode().getName());
        assertEquals("Zurenborgstraat", rel.getMember(5).getNode().getName());
        assertEquals("Antwerpen Cuperus", rel.getMember(6).getNode().getName());
        assertEquals("Berchem Station perron 24", rel.getMember(7).getNode().getName());
        assertEquals("Berchem Station Perron 22", rel.getMember(8).getNode().getName());
        assertEquals("Meibloemstraat", rel.getMember(9).getNode().getName());
        assertEquals("De Villegasstraat", rel.getMember(10).getNode().getName());
        assertEquals("Sint-Willibrordus", rel.getMember(11).getNode().getName());
        assertEquals("Elisabethlaan", rel.getMember(12).getNode().getName());
        assertEquals("Koninklijkelaan", rel.getMember(13).getNode().getName());
        assertEquals("Floraliënlaan", rel.getMember(14).getNode().getName());
        assertEquals("Hindenstraat", rel.getMember(15).getNode().getName());
        assertEquals("Oosterveldlaan", rel.getMember(16).getNode().getName());
        assertEquals("Frans van Dunlaan", rel.getMember(17).getNode().getName());
        assertEquals("De Burletlaan", rel.getMember(18).getNode().getName());
        assertEquals("Edegem Kerk", rel.getMember(19).getNode().getName());
        assertEquals("Edegem Ter Tommenstraat", rel.getMember(20).getNode().getName());
        assertEquals("Edegem Den Eeckhofstraat", rel.getMember(21).getNode().getName());
        assertEquals("Edegem Noulaertsplein", rel.getMember(22).getNode().getName());
        assertEquals("Edegem Baron De Celleslaan", rel.getMember(23).getNode().getName());
        assertEquals("Edegem Kladdenbergstraat", rel.getMember(24).getNode().getName());
        assertEquals("Edegem Hof Ter Linden", rel.getMember(25).getNode().getName());
        assertEquals("Edegem Gemeentehuis", rel.getMember(26).getNode().getName());
        assertEquals("Edegem Monseigneur Cardijnlaan", rel.getMember(27).getNode().getName());
        assertEquals("Edegem Posdijk", rel.getMember(28).getNode().getName());
        assertEquals("Edegem J. Notestraat", rel.getMember(29).getNode().getName());
        assertEquals("Edegem Elsbos", rel.getMember(30).getNode().getName());
        assertEquals("Edegem Sint-Goriksplein", rel.getMember(31).getNode().getName());
    }

    /** See #21084: the second time a route serves a stop was lost, and the last stop moved to the front. */
    @Test
    void testRouteInOrderIsNotChanged() throws IllegalDataException {
        Relation rel = roundtrip();
        List<RelationMember> before = rel.getMembers();
        SortPTRouteMembersAction.sortPTRouteMembers(rel);
        assertEquals(before, rel.getMembers());
    }

    /** See #21084 */
    @Test
    void testMisplacedStopOfRouteWithRepeatedStops() throws IllegalDataException {
        Relation rel = roundtrip();
        List<RelationMember> before = rel.getMembers();
        List<RelationMember> moved = new ArrayList<>(before);
        // stop_position and platform of the sixth stop, after the tenth one
        moved.add(18, moved.remove(10));
        moved.add(18, moved.remove(10));
        rel.setMembers(moved);
        SortPTRouteMembersAction.sortPTRouteMembers(rel);
        assertEquals(before, rel.getMembers());
    }

    @Test
    void testMembersThatAreNoStopOrWayAreKept() throws IllegalDataException {
        Relation rel = roundtrip();
        Relation nested = TestUtils.newRelation("type=route route=bus");
        rel.getDataSet().addPrimitive(nested);
        rel.addMember(new RelationMember("", nested));
        List<RelationMember> before = rel.getMembers();
        SortPTRouteMembersAction.sortPTRouteMembers(rel);
        assertEquals(before, rel.getMembers());

        // without the stops that are served twice, and in the wrong order
        List<RelationMember> once = before.stream().filter(m -> before.indexOf(m) == before.lastIndexOf(m)
            || m.isWay()).collect(Collectors.toCollection(ArrayList::new));
        once.add(8, once.remove(0));
        once.add(8, once.remove(0));
        rel.setMembers(once);
        SortPTRouteMembersAction.zooming = false;
        SortPTRouteMembersAction.sortPTRouteMembers(rel);
        assertTrue(rel.getMembers().contains(new RelationMember("", nested)));
    }

    @Test
    void testStopOnTheOtherSideOfTheRoadDoesNotChangeTheOthers() throws IllegalDataException {
        Relation rel = OsmReader.parseDataSet(TestFiles.DL286_AFTER(), null).getRelations().stream()
            .filter(r -> r.getUniqueId() == 5199887L).findFirst().orElseThrow();
        List<RelationMember> before = rel.getMembers();
        SortPTRouteMembersAction.zooming = false;
        SortPTRouteMembersAction.sortPTRouteMembers(rel);
        assertEquals(before.stream().map(RelationMember::getMember).toList(),
            rel.getMembers().stream().map(RelationMember::getMember).toList());
    }

    /** See #21084: JOSM's sorter breaks up the ways of these routes, which have no gap. */
    @ParameterizedTest
    @ValueSource(longs = {4021018, 4037900})
    void testConnectedWaysStayAsTheyAre(long id) throws IllegalDataException {
        Relation rel = OsmReader.parseDataSet(TestFiles.ROUNDABOUT1_AFTER(), null).getRelations().stream()
            .filter(r -> r.getUniqueId() == id).findFirst().orElseThrow();
        List<OsmPrimitive> before = rel.getMembers().stream().map(RelationMember::getMember).toList();
        SortPTRouteMembersAction.zooming = false;
        SortPTRouteMembersAction.sortPTRouteMembers(rel);
        List<OsmPrimitive> after = rel.getMembers().stream().map(RelationMember::getMember).toList();
        assertEquals(before.stream().filter(p -> p.hasKey("highway") && p instanceof Way).toList(),
            after.stream().filter(p -> p.hasKey("highway") && p instanceof Way).toList());
        assertEquals(before.size(), after.size());
    }

    private static Relation roundtrip() throws IllegalDataException {
        return OsmReader.parseDataSet(TestFiles.ROUNDTRIP_WITH_REPEATED_STOPS(), null).getRelations().iterator().next();
    }

    private static Relation createMalformedRelation() {
        DataSet ds = new DataSet();
        Node nodeStop1 = TestUtils.newNode("name=nodeStop1");
        Node nodeStop2 = TestUtils.newNode("name=nodeStop2");
        Way wayPlatform = TestUtils.newWay("name=wayPlatform1", nodeStop1, nodeStop2);
        ds.addPrimitiveRecursive(wayPlatform);
        Relation relation = TestUtils.newRelation("type=route public_transport:version=2 route=bus",
            new RelationMember("", nodeStop1),
            new RelationMember("stop", nodeStop2),
            new RelationMember("platform", wayPlatform));
        ds.addPrimitive(relation);
        return relation;
    }

    @Test
    void testSingleWayRelation() {
        Relation relation = createMalformedRelation();
        assertDoesNotThrow(() -> SortPTRouteMembersAction.sortPTRouteMembers(relation));
    }

    /**
     * See #19480: {@link ClassCastException}: {@link Node} cannot be cast to {@link Way}
     */
    @Test
    void testNonRegression19480() {
        Relation relation = createMalformedRelation();
        Way way2 = TestUtils.newWay("name=wayPlatform2", TestUtils.newNode(""), TestUtils.newNode(""));
        relation.getDataSet().addPrimitiveRecursive(way2);
        relation.addMember(new RelationMember("platform", way2));
        assertDoesNotThrow(() -> SortPTRouteMembersAction.sortPTRouteMembers(relation));
    }

    /**
     * See #19640: {@link ClassCastException}: {@link Way} cannot be cast to {@link Node}
     */
    @Test
    void testNonRegression19640() {
        Relation relation = createMalformedRelation();
        Way way2 = TestUtils.newWay("name=wayPlatform1 highway=platform",
            TestUtils.newNode("name=wayPlatform2 highway=platform"), TestUtils.newNode(""));
        Way way3 = new Way();
        way3.setNodes(way2.getNodes());
        relation.getDataSet().addPrimitiveRecursive(way2);
        relation.getDataSet().addPrimitive(way3);
        relation.addMember(new RelationMember("stop", way2));
        relation.addMember(new RelationMember("stop", way2.firstNode()));
        relation.addMember(new RelationMember("", way3));
        final List<RelationMember> membersList = relation.getMembers().stream()
            .map(member -> "".equals(member.getRole()) && member.getMember() instanceof Node
            ? new RelationMember("platform", member.getMember()) : member).collect(Collectors.toList());
        relation.setMembers(membersList);
        assertDoesNotThrow(() -> SortPTRouteMembersAction.sortPTRouteMembers(relation));
    }

    @Test
    void testCollectIncompletePrimitivesDetectsPlatformWaysAndMultipolygons() {
        DataSet testDs = new DataSet();
        Node completeNode = new Node(new LatLon(50.0, 4.0));
        Node incompleteNode = new Node(1001L);

        Way platformWayWithIncompleteNodes = new Way();
        platformWayWithIncompleteNodes.put("public_transport", "platform");
        platformWayWithIncompleteNodes.addNode(completeNode);
        platformWayWithIncompleteNodes.addNode(incompleteNode);

        Way incompleteOuterWay = new Way(2001L);
        Relation platformMultipolygon = new Relation();
        platformMultipolygon.put("type", "multipolygon");
        platformMultipolygon.put("public_transport", "platform");
        platformMultipolygon.addMember(new RelationMember("outer", incompleteOuterWay));

        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("platform", platformWayWithIncompleteNodes));
        route.addMember(new RelationMember("platform", platformMultipolygon));

        testDs.addPrimitive(completeNode);
        testDs.addPrimitive(incompleteNode);
        testDs.addPrimitive(platformWayWithIncompleteNodes);
        testDs.addPrimitive(incompleteOuterWay);
        testDs.addPrimitive(platformMultipolygon);
        testDs.addPrimitive(route);

        Set<OsmPrimitive> incomplete = SortPTRouteMembersAction.collectIncompletePrimitives(route);
        assertTrue(incomplete.contains(platformWayWithIncompleteNodes));
        assertTrue(incomplete.contains(incompleteOuterWay));
        assertEquals(2, incomplete.size());

        // Once nodes/ways are complete, nothing remains to download
        Way completeOuterWay = new Way();
        completeOuterWay.addNode(completeNode);
        testDs.addPrimitive(completeOuterWay);
        platformWayWithIncompleteNodes.setNodes(List.of(completeNode));
        platformMultipolygon.setMembers(List.of(new RelationMember("outer", completeOuterWay)));
        assertTrue(SortPTRouteMembersAction.collectIncompletePrimitives(route).isEmpty());
    }

    /** The download runs on the only thread of the worker: it must not wait for another task there. */
    @Test
    void testDownloadOfIncompleteMembersEnds() throws Exception {
        DataSet testDs = new DataSet();
        Node stop = new Node(1002L);
        testDs.addPrimitive(stop);
        Relation relation = TestUtils.newRelation("type=route route=bus", new RelationMember("platform", stop));
        testDs.addPrimitive(relation);
        var original = SortPTRouteMembersAction.memberDownload;
        try {
            SortPTRouteMembersAction.memberDownload = (parents, incomplete) -> () -> {
                NodeData data = new NodeData(1002L);
                data.setCoor(new LatLon(50.0, 4.0));
                stop.load(data);
            };
            CompletableFuture<Boolean> done = new CompletableFuture<>();
            SortPTRouteMembersAction.downloadIncompleteAndContinue(relation, () -> done.complete(true));
            assertTrue(done.get(20, TimeUnit.SECONDS));
        } finally {
            SortPTRouteMembersAction.memberDownload = original;
        }
    }

    @Test
    void testCancelledDownloadDoesNotStartAgain() throws Exception {
        DataSet testDs = new DataSet();
        Node stop = new Node(1003L);
        testDs.addPrimitive(stop);
        Relation relation = TestUtils.newRelation("type=route route=bus", new RelationMember("platform", stop));
        testDs.addPrimitive(relation);
        var original = SortPTRouteMembersAction.memberDownload;
        AtomicInteger downloads = new AtomicInteger();
        try {
            SortPTRouteMembersAction.memberDownload = (parents, incomplete) -> downloads::incrementAndGet;
            SortPTRouteMembersAction.downloadIncompleteAndContinue(relation, () -> fail("the stop is still missing"));
            MainApplication.worker.submit(() -> { }).get(20, TimeUnit.SECONDS);
            assertEquals(1, downloads.get());
        } finally {
            SortPTRouteMembersAction.memberDownload = original;
        }
    }

    /** In the United Kingdom the stops are on the left, whichever route was sorted before and from where. */
    @Test
    @Territories
    void testStopsOnTheLeftAreServedInLeftHandTraffic() {
        DataSet testDs = new DataSet();
        List<Node> nodes = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            nodes.add(new Node(new LatLon(52.5, -1.5 + i * 0.002)));
        }
        Relation route = TestUtils.newRelation("type=route route=bus public_transport:version=2 ref=1");
        for (int i : new int[] {2, 0, 1}) {
            Node stop = TestUtils.newNode("public_transport=platform highway=bus_stop name=Stop" + i);
            stop.setCoor(new LatLon(52.50005, -1.499 + i * 0.002)); // north of a road that goes east: on the left
            testDs.addPrimitive(stop);
            route.addMember(new RelationMember("platform", stop));
        }
        for (int i = 0; i < 3; i++) {
            Way way = TestUtils.newWay("highway=residential", nodes.get(i), nodes.get(i + 1));
            testDs.addPrimitiveRecursive(way);
            route.addMember(new RelationMember("", way));
        }
        testDs.addPrimitive(route);
        var question = SortPTRouteMembersAction.stopQuestion;
        boolean zooming = SortPTRouteMembersAction.zooming;
        List<String> asked = new ArrayList<>();
        try {
            SortPTRouteMembersAction.zooming = true;
            SortPTRouteMembersAction.stopQuestion = number -> {
                asked.add(number);
                return UnservedStops.Answer.REMOVE;
            };
            SortPTRouteMembersAction.sortPTRouteMembers(route);
        } finally {
            SortPTRouteMembersAction.stopQuestion = question;
            SortPTRouteMembersAction.zooming = zooming;
        }
        assertEquals(List.of(), asked);
        assertEquals(List.of("Stop0", "Stop1", "Stop2"), route.getMembers().stream().filter(RelationMember::isNode)
            .map(m -> m.getNode().getName()).collect(Collectors.toList()));
    }
}
