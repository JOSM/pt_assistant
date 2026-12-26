package org.openstreetmap.josm.plugins.pt_assistant.utils;

import java.awt.Color;
import java.util.List;

public final class ColorPalette {
    private ColorPalette() {
        // Private constructor to avoid instantiation
    }

    public static final Color GREEN = new Color(0, 255, 0, 180);
    public static final Color RED = new Color(255, 0, 0, 180);
    public static final Color BLUE = new Color(0, 0, 255, 180);
    public static final Color YELLOW = new Color(255, 255, 0, 180);
    public static final Color CYAN = new Color(0, 255, 255, 180);

    public static final Color ORANGE = new Color(255, 200, 0, 180);
    public static final Color PINK = new Color(255, 175, 175, 180);
    /** The ways that the routing helper proposes to remove; no way to go on has this colour. */
    public static final Color BROWN = new Color(139, 69, 19, 180);
    public static final Color WHITE = new Color(255, 255, 255, 180);

    public static final Color REF_LABEL_COLOR = new Color(0x80FFFFFF, true);
    public static final Color ROUTING_HELPER_BACKGROUND = new Color(0xFF9966);
    public static final Color ROUTING_HELPER_STOP_WAY_BACKGROUND = new Color(0xB3D9FF);

    public static final List<Color> FIVE_COLORS = List.of(GREEN, RED, BLUE, YELLOW, CYAN);
}
