// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;

class BusRouteChoiceRankingTest {
    @Test
    void ranksAConnectedRouteAheadOfACloserDeadEnd() {
        DataSet data = new DataSet();
        Node junction = node(data, 50.0000, 4.0000);
        Node nearTarget = node(data, 50.0000, 4.0019);
        Node detour = node(data, 50.0010, 4.0005);
        Node targetStart = node(data, 50.0000, 4.0020);
        Node targetEnd = node(data, 50.0000, 4.0030);
        Way deadEnd = way(data, junction, nearTarget);
        Way connected = way(data, junction, detour);
        Way connector = way(data, detour, targetStart);
        Way target = way(data, targetStart, targetEnd);

        assertEquals(List.of(connected, deadEnd), BusRouteChoiceRanking.rank(List.of(deadEnd, connected),
                Map.of(deadEnd, junction, connected, junction), Map.of(), target, way -> true,
                (from, to, via) -> true));

        assertEquals(List.of(deadEnd, connected), BusRouteChoiceRanking.rank(List.of(connected, deadEnd),
                Map.of(deadEnd, junction, connected, junction), Map.of(), target, way -> true,
                (from, to, via) -> to != connector));
    }

    @Test
    void prefersTheChoiceThatFollowsTheGpxTrackAmongEquallyReachableOnes() {
        DataSet data = new DataSet();
        Node junction = node(data, 50.0000, 4.0000);
        Node shortVia = node(data, 50.0000, 4.0010);
        Node longVia = node(data, 50.0020, 4.0010);
        Node targetStart = node(data, 50.0000, 4.0020);
        Node targetEnd = node(data, 50.0000, 4.0030);
        Way shorter = way(data, junction, shortVia);
        Way longer = way(data, junction, longVia);
        way(data, shortVia, targetStart);
        way(data, longVia, targetStart);
        Way target = way(data, targetStart, targetEnd);
        Map<Way, Node> entries = Map.of(shorter, junction, longer, junction);

        assertEquals(List.of(shorter, longer), BusRouteChoiceRanking.rank(List.of(longer, shorter), entries, Map.of(),
                target, way -> true, (from, to, via) -> true));
        assertEquals(List.of(longer, shorter), BusRouteChoiceRanking.rank(List.of(shorter, longer), entries, Map.of(),
                target, way -> true, (from, to, via) -> true, way -> way == longer ? 3.0 : 400.0));
        // without any information about the track the order is unchanged
        assertEquals(List.of(shorter, longer), BusRouteChoiceRanking.rank(List.of(longer, shorter), entries, Map.of(),
                target, way -> true, (from, to, via) -> true, way -> Double.NaN));
    }

    @Test
    void prefersTheChoiceAlongTheGpxTrackOverAProvenOneThatLeavesIt() {
        DataSet data = new DataSet();
        Node junction = node(data, 50.0000, 4.0000);
        Node viaTrack = node(data, 50.0010, 4.0005);
        Node viaOther = node(data, 50.0000, 4.0010);
        Node targetStart = node(data, 50.0000, 4.0020);
        Node targetEnd = node(data, 50.0000, 4.0030);
        Way onTrack = way(data, junction, viaTrack);
        Way proven = way(data, junction, viaOther);
        way(data, viaOther, targetStart);
        Way target = way(data, targetStart, targetEnd);
        Map<Way, Node> entries = Map.of(onTrack, junction, proven, junction);

        // only the second choice is known to reach the target, the GPX track runs along the first
        assertEquals(List.of(onTrack, proven), BusRouteChoiceRanking.rank(List.of(proven, onTrack), entries, Map.of(),
                target, way -> true, (from, to, via) -> true,
                way -> way == onTrack ? 2.0 : 300.0));
    }

    @Test
    void putsChoicesGoingAgainstTheGpxTrackLast() {
        DataSet data = new DataSet();
        Node junction = node(data, 50.0000, 4.0000);
        Node east = node(data, 50.0000, 4.0010);
        Node west = node(data, 50.0000, 3.9990);
        Node targetStart = node(data, 50.0000, 4.0020);
        Node targetEnd = node(data, 50.0000, 4.0030);
        Way along = way(data, junction, east);
        Way against = way(data, junction, west);
        way(data, east, targetStart);
        way(data, west, targetStart);
        Way target = way(data, targetStart, targetEnd);
        Map<Way, Node> entries = Map.of(along, junction, against, junction);

        // both follow the track, but one of them goes against its direction of travel
        assertEquals(List.of(along, against), BusRouteChoiceRanking.rank(List.of(against, along), entries, Map.of(),
                target, way -> true, (from, to, via) -> true, way -> 1.0, way -> way == against ? -1 : 1));
        // being on the track against its direction is worse than not knowing about the track
        assertEquals(List.of(along, against), BusRouteChoiceRanking.rank(List.of(against, along), entries, Map.of(),
                target, way -> true, (from, to, via) -> true, way -> way == against ? 1.0 : 400.0,
                way -> way == against ? -1 : 0));
    }

    private static Node node(DataSet data, double lat, double lon) {
        Node node = new Node(new LatLon(lat, lon));
        data.addPrimitive(node);
        return node;
    }

    private static Way way(DataSet data, Node from, Node to) {
        Way way = new Way();
        way.setNodes(List.of(from, to));
        way.put("oneway", "yes");
        data.addPrimitive(way);
        return way;
    }
}
