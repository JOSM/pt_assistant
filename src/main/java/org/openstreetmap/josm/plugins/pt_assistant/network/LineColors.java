// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.network;

import java.awt.Color;
import java.util.Locale;
import java.util.Map;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;

/** Colours of PT lines, as tagged on the route or its route_master. */
public final class LineColors {

    private static final Map<String, Color> NAMED_COLORS = Map.ofEntries(
        Map.entry("red", new Color(0xE53935)),
        Map.entry("blue", new Color(0x1E88E5)),
        Map.entry("green", new Color(0x43A047)),
        Map.entry("yellow", new Color(0xFDD835)),
        Map.entry("orange", new Color(0xFB8C00)),
        Map.entry("purple", new Color(0x8E24AA)),
        Map.entry("magenta", new Color(0xD81B60)),
        Map.entry("cyan", new Color(0x00ACC1)),
        Map.entry("brown", new Color(0x6D4C41)),
        Map.entry("black", new Color(0x212121)),
        Map.entry("grey", new Color(0x757575)),
        Map.entry("gray", new Color(0x757575))
    );

    private LineColors() {
    }

    /** Returns the {@code colour} of the route, else of a route_master containing it; null if neither has one. */
    public static Color explicitColor(Relation route) {
        return explicit(route, "colour");
    }

    /** Returns the {@code colour:text} of the route, else of a route_master containing it; or null. */
    public static Color explicitTextColor(Relation route) {
        return explicit(route, "colour:text");
    }

    private static Color explicit(Relation route, String key) {
        if (route == null) {
            return null;
        }
        Color own = parseColor(route.get(key));
        if (own != null || route.getDataSet() == null) {
            return own;
        }
        for (OsmPrimitive referrer : route.getReferrers()) {
            if (referrer instanceof Relation master && !master.isDeleted() && master.hasTag("type", "route_master")) {
                Color parsed = parseColor(master.get(key));
                if (parsed != null) {
                    return parsed;
                }
            }
        }
        return null;
    }

    /** Returns a route_master containing this route, or null. */
    public static Relation routeMaster(Relation route) {
        if (route.getDataSet() == null) {
            return null;
        }
        if (route == null) {
            return null;
        }
        for (OsmPrimitive referrer : route.getReferrers()) {
            if (referrer instanceof Relation master && !master.isDeleted() && master.hasTag("type", "route_master")) {
                return master;
            }
        }
        return null;
    }

    /** Returns a colour from a CSS name or #rgb / #rrggbb, or null. */
    public static Color parseColor(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        Color named = NAMED_COLORS.get(trimmed);
        if (named != null) {
            return named;
        }
        if (trimmed.startsWith("#")) {
            String hex = trimmed.substring(1);
            try {
                if (hex.length() == 6) {
                    return new Color(Integer.parseInt(hex, 16));
                }
                if (hex.length() == 3) {
                    int r = Integer.parseInt(hex.substring(0, 1), 16) * 17;
                    int g = Integer.parseInt(hex.substring(1, 2), 16) * 17;
                    int b = Integer.parseInt(hex.substring(2, 3), 16) * 17;
                    return new Color(r, g, b);
                }
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * A colour for a line without a tagged one: golden-ratio hues from {@code startIndex}, skipping hues too close
     * to {@code used}.
     */
    public static Color distinctFallback(int startIndex, java.util.Set<Color> used) {
        int attempt = startIndex;
        for (int tries = 0; tries < 32; tries++) {
            float hue = (attempt * 0.38196602f) % 1.0f;
            Color candidate = Color.getHSBColor(hue, 0.85f, 0.85f);
            if (!closeToAny(candidate, used)) {
                return candidate;
            }
            attempt++;
        }
        return Color.getHSBColor((startIndex * 0.38196602f) % 1.0f, 0.85f, 0.85f);
    }

    private static boolean closeToAny(Color candidate, java.util.Set<Color> used) {
        for (Color existing : used) {
            int dr = candidate.getRed() - existing.getRed();
            int dg = candidate.getGreen() - existing.getGreen();
            int db = candidate.getBlue() - existing.getBlue();
            if (dr * dr + dg * dg + db * db < 3600) {
                return true;
            }
        }
        return false;
    }

    /** Background of a line badge without a tagged colour. */
    public static final Color UNTAGGED = new Color(0x757575);

    /** Returns the badge background of a line: its colour, else {@link #UNTAGGED}. */
    public static Color badgeBackground(LineInfo line) {
        return line.colour() != null ? line.colour() : UNTAGGED;
    }

    /** Returns the badge text colour: {@code colour:text} if tagged, else black or white, whichever reads better. */
    public static Color badgeForeground(LineInfo line) {
        if (line.textColour() != null) {
            return line.textColour();
        }
        Color bg = badgeBackground(line);
        double luminance = 0.2126 * bg.getRed() + 0.7152 * bg.getGreen() + 0.0722 * bg.getBlue();
        return luminance > 150 ? Color.BLACK : Color.WHITE;
    }
}
