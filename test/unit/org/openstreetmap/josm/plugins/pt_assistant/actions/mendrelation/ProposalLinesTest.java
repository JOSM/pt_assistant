// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.gui.SpiderOffsetCalculator.OffsetPoint;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;

class ProposalLinesTest {

    private final DataSet ds = new DataSet();

    private Node node(int x) {
        Node n = new Node(new LatLon(0, x / 10_000.0));
        ds.addPrimitive(n);
        return n;
    }

    @Test
    void theLongestIsNextToTheRoadAndShorterOnesOutside() {
        Node a = node(0);
        Node b = node(10);
        Node c = node(20);
        Node d = node(30);
        assertEquals(List.of(2, 0, 1), ProposalLines.lanes(List.of(List.of(a, b), List.of(a, b, c, d), List.of(a, b, c))));
        assertEquals(List.of(0, 1), ProposalLines.lanes(List.of(List.of(a, b), List.of(a, b))), "the same path twice");
    }

    @Test
    void onlyProposalsThatShareARoadInTheSameDirectionNeedLanes() {
        Node a = node(0);
        Node b = node(10);
        Node c = node(20);
        assertEquals(List.of(0, 0), ProposalLines.lanes(List.of(List.of(a, b), List.of(b, c))));
        assertEquals(List.of(0, 0), ProposalLines.lanes(List.of(List.of(a, b, c), List.of(c, b, a))), "on either side");
        assertEquals(List.of(), ProposalLines.lanes(List.of()));
    }

    @Test
    void aLineEndsBeforeTheLinesThatTurnOffToItsSide() {
        List<OffsetPoint> road = List.of(new OffsetPoint(0, 0), new OffsetPoint(100, 0));
        OffsetPoint right = new OffsetPoint(100, 50);
        OffsetPoint left = new OffsetPoint(100, -50);
        assertEquals(new OffsetPoint(100, 20), end(ProposalLines.line(road, List.of(), 20)));
        assertEquals(new OffsetPoint(80, 20), end(ProposalLines.line(road, List.of(left, right), 20)));
        assertEquals(new OffsetPoint(100, 20), end(ProposalLines.line(road, List.of(left), 20)), "not beyond its end");
        assertEquals(new OffsetPoint(80, -20), end(ProposalLines.line(road, List.of(left), -20)), "driving on the left");
    }

    private static OffsetPoint end(List<OffsetPoint> line) {
        OffsetPoint p = line.get(line.size() - 1);
        return new OffsetPoint(Math.round(p.x()), Math.round(p.y()));
    }

    @Test
    void discsThatWouldCoverEachOtherGoFurtherFromTheRoad() {
        OffsetPoint road = new OffsetPoint(0, 0);
        List<OffsetPoint> discs = new ArrayList<>();
        for (int y : new int[] {8, 16, 24}) {
            OffsetPoint end = new OffsetPoint(0, y);
            OffsetPoint at = ProposalLines.discPlace(road, end, discs);
            assertTrue(at.y() >= end.y());
            assertTrue(discs.stream().allMatch(o -> at.y() - o.y() > 20));
            discs.add(at);
        }
        assertEquals(new OffsetPoint(0, 8), discs.get(0));
    }

    @Test
    void aWayToRemoveIsDrawnOnTheRoadWithItsKey() {
        List<List<Node>> ways = List.of(List.of(node(20), node(60)), List.of(node(60), node(200)));
        BufferedImage image = new BufferedImage(240, 200, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        ProposalLines.drawOnRoad(g, List.of(new ProposalLines.OnRoad('1', ColorPalette.BROWN, ways)),
            new Rectangle(0, 0, 240, 200), n -> new Point((int) Math.round(n.lon() * 10_000), 100));
        g.dispose();
        int brown = new Color(139, 69, 19).getRGB();
        assertEquals(brown, image.getRGB(40, 100), "the short way");
        assertEquals(brown, image.getRGB(80, 100), "the long way");
        assertEquals(Color.BLACK.getRGB(), image.getRGB(80, 110), "nothing beside the road");
        assertEquals(brown, image.getRGB(130, 108), "the disc in the middle of the long way");
    }

    @Test
    void aLineThatRunsOffTheMapHasItsDiscWhereItCanBeSeen() {
        BufferedImage image = new BufferedImage(240, 200, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        ProposalLines.draw(g, List.of(new ProposalLines.Proposal('1', Color.RED, List.of(node(0), node(900)))), false,
            new Rectangle(0, 0, 240, 200), n -> new Point((int) Math.round(n.lon() * 10_000), 100));
        g.dispose();
        int red = Color.RED.getRGB();
        assertEquals(Color.BLACK.getRGB(), image.getRGB(60, 113), "only the line there");
        assertTrue(java.util.stream.IntStream.range(105, 135).anyMatch(x -> image.getRGB(x, 113) == red), "the disc");
    }

    @Test
    void theDiscIsInTheMiddleOfWhatCanBeSeen() {
        List<OffsetPoint> line = List.of(new OffsetPoint(0, 50), new OffsetPoint(1000, 50));
        assertEquals(500, ProposalLines.middle(line, new Rectangle(0, 0, 1000, 100)).getX2(), 5);
        assertEquals(100, ProposalLines.middle(line, new Rectangle(0, 0, 200, 100)).getX2(), 5);
        assertEquals(500, ProposalLines.middle(line, new Rectangle(0, 200, 200, 100)).getX2(), 5, "out of sight");
        List<OffsetPoint> point = List.of(new OffsetPoint(7, 7), new OffsetPoint(7, 7));
        assertEquals(7, ProposalLines.middle(point, new Rectangle(0, 0, 200, 100)).getX2(), 0.1);
    }

    @Test
    void everyColourShowsOnShortStretches() {
        // stretches of 5 pixels: the stripes used before showed only the first colour there
        List<Node> path = new ArrayList<>();
        for (int x = 20; x <= 200; x += 5) {
            path.add(node(x));
        }
        List<ProposalLines.Proposal> proposals = List.of(
            new ProposalLines.Proposal('1', Color.GREEN, path.subList(0, 20)),
            new ProposalLines.Proposal('2', Color.RED, path),
            new ProposalLines.Proposal('3', Color.BLUE, path));
        for (boolean leftHand : new boolean[] {false, true}) {
            BufferedImage image = new BufferedImage(240, 200, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = image.createGraphics();
            ProposalLines.draw(g, proposals, leftHand, new Rectangle(0, 0, 240, 200), n -> new Point((int) Math.round(n.lon() * 10_000), 100));
            g.dispose();
            int side = leftHand ? -1 : 1;
            List<Integer> across = new ArrayList<>();
            for (int k = 0; k < 40; k++) {
                across.add(image.getRGB(60, 100 + side * k));
            }
            int red = across.indexOf(Color.RED.getRGB());
            int blue = across.indexOf(Color.BLUE.getRGB());
            int green = across.indexOf(Color.GREEN.getRGB());
            assertTrue(red > 0 && blue > red && green > blue, "red " + red + ", blue " + blue + ", green " + green);
            assertNotEquals(Color.GREEN.getRGB(), image.getRGB(150, 100 + side * green), "the green one is shorter");
        }
    }
}
