// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.image.BufferedImage;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Tests of {@link StripedSegment}. */
class StripedSegmentTest {
    private static final List<Color> RED_BLUE = Arrays.asList(Color.RED, Color.BLUE);

    private static BufferedImage draw(Point from, Point to, List<Color> colors) {
        BufferedImage image = new BufferedImage(300, 300, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            StripedSegment.draw(g, from, to, colors);
        } finally {
            g.dispose();
        }
        return image;
    }

    private static void assertColor(Color expected, BufferedImage image, int x, int y) {
        assertEquals(expected, new Color(image.getRGB(x, y), true), "at " + x + "," + y);
    }

    /** JOSM hung on a segment going straight up near the left edge of the map. */
    @Test
    void verticalSegmentAtTheLeftEdgeEnds() {
        assertTimeoutPreemptively(Duration.ofSeconds(20), () -> {
            for (int x = -20; x <= 20; x++) {
                draw(new Point(x, 250), new Point(x, 50), RED_BLUE);
                draw(new Point(x, 50), new Point(x, 250), RED_BLUE);
                draw(new Point(x, 50), new Point(x, 50), RED_BLUE);
            }
        });
    }

    @Test
    void stripesTakeTurnsAlongTheWholeSegment() {
        BufferedImage up = draw(new Point(10, 250), new Point(10, 50), RED_BLUE);
        BufferedImage right = draw(new Point(50, 100), new Point(250, 100), RED_BLUE);
        for (int i = 2; i < 20; i++) {
            Color expected = RED_BLUE.get(i % 2);
            assertColor(expected, up, 10, 250 - i * 9 - 4);
            assertColor(expected, right, 50 + i * 9 + 4, 100);
        }
    }

    @Test
    void oneColourFillsTheWholeSegment() {
        BufferedImage image = draw(new Point(50, 50), new Point(250, 250), Collections.singletonList(Color.GREEN));
        for (int i = 50; i <= 250; i++) {
            assertColor(Color.GREEN, image, i, i);
        }
    }
}
