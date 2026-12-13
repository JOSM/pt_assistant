// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Image;
import java.awt.image.BufferedImage;
import java.util.List;

import org.junit.jupiter.api.Test;

class LetterIconsTest {

    @Test
    void theIconComesInEverySizeAWindowManagerAsksFor() {
        List<Image> images = LetterIcons.images("GTFS", LetterIcons.GTFS);
        assertEquals(List.of(16, 20, 24, 32, 48, 64, 128),
            images.stream().map(i -> i.getWidth(null)).toList());
        images.forEach(i -> assertEquals(i.getWidth(null), i.getHeight(null)));
    }

    @Test
    void whiteLettersOnTheColouredSquareWithRoundedCorners() {
        for (int size : new int[] {16, 32, 128}) {
            for (String letters : new String[] {"GTFS", "PT"}) {
                BufferedImage img = LetterIcons.image(letters, LetterIcons.PT, size);
                // anti-aliasing covers a little of the corner pixel
                assertTrue((img.getRGB(0, 0) >>> 24) < 128, letters + " " + size + ": the corner is rounded off");
                int white = 0;
                int background = 0;
                for (int y = 0; y < size; y++) {
                    for (int x = 0; x < size; x++) {
                        Color c = new Color(img.getRGB(x, y), true);
                        if (c.getAlpha() == 255 && c.getRed() > 150 && c.getGreen() > 150 && c.getBlue() > 150) {
                            white++;
                        } else if (c.getRGB() == LetterIcons.PT.getRGB()) {
                            background++;
                        }
                    }
                }
                int area = size * size;
                assertTrue(white > area / 20, letters + " " + size + ": the letters cover enough of the icon");
                assertTrue(background > area / 3, letters + " " + size + ": most of the icon is the colour");
            }
        }
    }
}
