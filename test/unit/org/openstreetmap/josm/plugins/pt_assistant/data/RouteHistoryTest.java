// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.RelationMemberData;
import org.openstreetmap.josm.data.osm.User;
import org.openstreetmap.josm.data.osm.history.History;
import org.openstreetmap.josm.data.osm.history.HistoryDataSet;
import org.openstreetmap.josm.data.osm.history.HistoryRelation;
import org.openstreetmap.josm.data.osm.history.HistoryWay;
import org.openstreetmap.josm.plugins.pt_assistant.data.RouteHistory.Shape;

/** Tests {@link RouteHistory}. The nodes lie on a line: node 7 is at longitude 4.007. */
class RouteHistoryTest {
    private final HistoryDataSet versions = new HistoryDataSet();
    private final List<String> asked = new ArrayList<>();
    private final RouteHistory history = new RouteHistory(new RouteHistory.Source() {
        @Override
        public History history(OsmPrimitiveType type, long id) {
            asked.add(type.getAPIName() + id);
            return versions.getHistory(id, type);
        }

        @Override
        public Map<Long, LatLon> nodes(Collection<Long> ids) {
            asked.add("nodes" + ids);
            return ids.stream().collect(Collectors.toMap(i -> i, RouteHistoryTest::place));
        }
    });

    private static LatLon place(long node) {
        return new LatLon(50, 4 + node / 1000.0);
    }

    private static Instant day(int day) {
        return Instant.parse("2026-11-01T00:00:00Z").plusSeconds(day * 86_400L);
    }

    private void route(int version, int day, long... ways) {
        HistoryRelation relation = new HistoryRelation(1, version, true, User.getAnonymous(), 1, day(day));
        LongStream.of(ways).forEach(w -> relation.addMember(new RelationMemberData("", OsmPrimitiveType.WAY, w)));
        versions.put(relation);
    }

    private void way(long id, int version, int day, boolean visible, Long... nodes) {
        versions.put(new HistoryWay(id, version, visible, User.getAnonymous(), 1, day(day), List.of(nodes)));
    }

    private List<Shape> shapes(List<Long> now, int before) throws Exception {
        return history.shapes(1, now, before, before + 1, Map.of(11L, List.of(1L, 2L), 13L, List.of(3L, 4L)),
            id -> id < 100 ? place(id) : null);
    }

    private static List<LatLon> line(long... nodes) {
        return LongStream.of(nodes).mapToObj(RouteHistoryTest::place).toList();
    }

    /** Way 12 was changed both before and after the route was saved, and was deleted in the end. */
    @Test
    void aWayHasTheLineThatItHadWhenTheRouteWasSaved() throws Exception {
        route(1, 5, 11, 12, 13);
        route(2, 20, 11, 13);
        way(11, 1, 0, true, 1L, 2L);
        way(12, 1, 0, true, 2L, 9L);
        way(12, 2, 4, true, 2L, 3L);
        way(12, 3, 10, true, 8L, 9L);
        way(12, 4, 20, false);
        way(13, 1, 0, true, 3L, 4L);

        List<Shape> shapes = shapes(List.of(11L, 13L), 0);
        assertEquals(List.of(1L), shapes.stream().map(Shape::version).toList());
        assertEquals(day(20), shapes.get(0).until());
        assertEquals(List.of(line(2, 3)), shapes.get(0).lines());
        assertFalse(shapes.get(0).isMoved());
    }

    /** The way was split, but the other part of it was not put in the route, which did not change. */
    @Test
    void aWayNextToTheGapCanHaveBeenLonger() throws Exception {
        route(1, 5, 11, 13);
        way(11, 1, 0, true, 1L, 2L, 3L);
        way(11, 2, 10, true, 1L, 2L);
        way(13, 1, 0, true, 3L, 4L);

        List<Shape> shapes = shapes(List.of(11L, 13L), 0);
        assertEquals(List.of(line(1, 2, 3)), shapes.get(0).lines());
        assertNull(shapes.get(0).until(), "the server has it like this");
    }

    @Test
    void versionsWithTheSameLinesCountOnce() throws Exception {
        route(1, 5, 11, 12, 13);
        route(2, 6, 11, 12, 13);
        route(3, 7, 11, 12, 13);
        way(11, 1, 0, true, 1L, 2L);
        way(12, 1, 0, true, 2L, 3L);
        way(13, 1, 0, true, 3L, 4L);

        assertEquals(List.of(3L), shapes(List.of(11L, 13L), 0).stream().map(Shape::version).toList());
    }

    /** What the server gave is not asked for again at the next gap. */
    @Test
    void onlyWhatIsNotKnownIsAskedFor() throws Exception {
        route(1, 5, 11, 12, 13);
        way(11, 1, 0, true, 1L, 2L);
        way(12, 1, 0, true, 2L, 103L, 3L);
        way(13, 1, 0, true, 3L, 4L);

        assertEquals(line(2, 103, 3), shapes(List.of(11L, 13L), 0).get(0).lines().get(0));
        assertEquals(List.of("relation1", "way12", "way11", "way13", "nodes[103]"), asked);
        asked.clear();
        shapes(List.of(11L, 13L), 0);
        assertEquals(List.of(), asked);
    }

    @Test
    void aRouteWithOtherNeighboursWasMoved() throws Exception {
        route(1, 5, 12, 21, 22);
        way(12, 1, 0, true, 2L, 3L);
        way(21, 1, 0, true, 5L, 6L);
        way(22, 1, 0, true, 6L, 7L);

        assertTrue(shapes(List.of(11L, 13L), 0).get(0).isMoved());
    }
}
