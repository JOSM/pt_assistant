// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.Window;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/**
 * Window icons made of a few letters on a rounded square, such as "GTFS" or "PT", so the plugin's windows can be
 * told apart in the task bar and window switcher.
 */
public final class LetterIcons {

    /** Colour of the GTFS browser's icon. */
    public static final Color GTFS = new Color(0x2E7D32);
    /** Colour of the PT editors' icons. */
    public static final Color PT = new Color(0x1565C0);

    private static final int[] SIZES = {16, 20, 24, 32, 48, 64, 128};
    /** Below this size, four or more letters are stacked in two lines to stay readable. */
    private static final int TWO_LINES_BELOW = 40;

    private LetterIcons() {
        // static only
    }

    /** Sets the window's icon to {@code letters} in white on a square of {@code background}. */
    public static void apply(Window window, String letters, Color background) {
        window.setIconImages(images(letters, background));
    }

    /** Returns the icon in the sizes window managers ask for, smallest first. */
    public static List<Image> images(String letters, Color background) {
        List<Image> out = new ArrayList<>(SIZES.length);
        for (int size : SIZES) {
            out.add(image(letters, background, size));
        }
        return out;
    }

    /** Returns one square icon of {@code size} pixels. */
    public static BufferedImage image(String letters, Color background, int size) {
        BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
            int arc = Math.max(3, size / 4);
            g.setColor(background);
            g.fillRoundRect(0, 0, size, size, arc, arc);

            String[] lines = letters.length() >= 4 && size < TWO_LINES_BELOW
                ? new String[] {letters.substring(0, (letters.length() + 1) / 2),
                    letters.substring((letters.length() + 1) / 2)}
                : new String[] {letters};
            // the largest bold font whose lines fit in the square, leaving a small margin; capitals are about 0.72
            // of the ascent high, and stacked lines get a gap of a fifth of that
            int margin = Math.max(1, size / 12);
            int room = size - 2 * margin;
            float fontSize = size;
            Font font = new Font(Font.SANS_SERIF, Font.BOLD, size);
            FontMetrics fm = g.getFontMetrics(font);
            while (fontSize > 4 && (widest(fm, lines) > room || blockHeight(fm, lines.length) > room)) {
                fontSize -= 0.5f;
                font = font.deriveFont(fontSize);
                fm = g.getFontMetrics(font);
            }
            g.setFont(font);
            g.setColor(Color.WHITE);
            float capHeight = fm.getAscent() * 0.72f;
            float top = (size - blockHeight(fm, lines.length)) / 2;
            for (int i = 0; i < lines.length; i++) {
                int x = (size - fm.stringWidth(lines[i])) / 2;
                int y = Math.round(top + capHeight * (1 + i * 1.2f));
                g.drawString(lines[i], x, y);
            }
        } finally {
            g.dispose();
        }
        return img;
    }

    private static int widest(FontMetrics fm, String[] lines) {
        int w = 0;
        for (String line : lines) {
            w = Math.max(w, fm.stringWidth(line));
        }
        return w;
    }

    /** Returns the height of the capitals of {@code count} lines with their gaps. */
    private static float blockHeight(FontMetrics fm, int count) {
        float capHeight = fm.getAscent() * 0.72f;
        return capHeight * (count + 0.2f * (count - 1));
    }
}
