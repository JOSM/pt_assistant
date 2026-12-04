// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.ptl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;

class BusRoutePainterTest {
    @Test
    void paintsParallelGeographicPathsAndMarksOnlyTheRoutesThatStop() {
        Node start = node(5, 40);
        Node stop = node(25, 40);
        stop.put("public_transport", "stop_position");
        Node join = node(45, 40);
        Node next = node(65, 40);
        Node end = node(85, 40);
        Way first = way(start, stop);
        Way second = way(stop, node(35, 54), join);
        Way third = way(join, next);
        Way fourth = way(next, end);

        Relation a = route(1, "#ff0000", stop, first, second, third, fourth);
        Relation b = route(2, "#0000ff", null, second, first);
        Relation c = route(3, "#00ff00", null, third, fourth);
        ComposedBusRoutes model = ComposedBusRoutes.build(Arrays.asList(c, b, a));

        BufferedImage image = new BufferedImage(100, 80, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            BusRoutePainter.paint(g, node -> new Point2D.Double(node.lon(), node.lat()),
                    new Rectangle(100, 80), model, false, false);
        } finally {
            g.dispose();
        }

        assertEquals(Color.RED.getRGB(), image.getRGB(15, 37));
        assertEquals(Color.BLUE.getRGB(), image.getRGB(15, 42));
        assertEquals(0, image.getRGB(35, 37), "Routes follow the bend away from the straight line");
        assertEquals(Color.RED.getRGB(), image.getRGB(55, 37));
        assertEquals(Color.GREEN.getRGB(), image.getRGB(55, 42));
        assertEquals(Color.WHITE.getRGB(), image.getRGB(25, 37));
        assertEquals(Color.BLUE.getRGB(), image.getRGB(25, 42), "B passes the stop without a stop marker");
    }

    @Test
    void publicTransportLayerCachesSelectedRoutesUntilSelectionOrDatasetChanges() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.85, 4.35));
        Node b = new Node(new LatLon(50.85, 4.36));
        Way ab = new Way();
        ab.setNodes(List.of(a, b));
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("", ab));
        data.addPrimitive(a);
        data.addPrimitive(b);
        data.addPrimitive(ab);
        data.addPrimitive(route);

        PublicTransportLayer layer = new PublicTransportLayer();
        ComposedBusRoutes first = layer.cachedRoutes(data, List.of(route));
        ComposedBusRoutes second = layer.cachedRoutes(data, List.of(route));
        assertSame(first, second);

        route.put("ref", "42");
        ComposedBusRoutes afterEdit = layer.cachedRoutes(data, List.of(route));
        assertNotSame(first, afterEdit);

        ComposedBusRoutes afterSelectionChange = layer.cachedRoutes(data, Collections.emptyList());
        assertNotSame(afterEdit, afterSelectionChange);
    }

    private static Node node(double x, double y) {
        return new Node(new LatLon(y, x));
    }

    private static Way way(Node... nodes) {
        Way way = new Way();
        way.setNodes(Arrays.asList(nodes));
        return way;
    }

    private static Relation route(long id, String color, Node stop, Way... ways) {
        Relation route = new Relation();
        route.setOsmId(id, 1);
        route.put("type", "route");
        route.put("route", "bus");
        route.put("colour", color);
        List<RelationMember> members = new ArrayList<>();
        if (stop != null) {
            members.add(new RelationMember("stop", stop));
        }
        for (Way way : ways) {
            members.add(new RelationMember("", way));
        }
        route.setMembers(members);
        return route;
    }
}
