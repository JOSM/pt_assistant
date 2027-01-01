// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gui;

import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trc;

import java.awt.Color;

import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Problem;
import org.openstreetmap.josm.plugins.pt_assistant.data.ThereAndBack.Use;

/** The colours and the words for ways that are taken there, back or both, the same on the map and in the relation editor. */
public final class DirectionLook {
    private static final Color BOTH = new Color(0, 255, 255);
    private static final Color THERE = new Color(255, 0, 0);
    private static final Color BACK = new Color(0, 0, 255);

    /** The red for what is wrong, on a light background. */
    public static final Color PROBLEM = new Color(0xB71C1C);

    private DirectionLook() {
        // only static methods
    }

    /** Returns the colour of ways that are taken like this. */
    public static Color colour(Use use) {
        return switch (use) {
            case THERE -> THERE;
            case BACK -> BACK;
            case BOTH, OTHER, UNKNOWN -> BOTH;
        };
    }

    /** Returns the colour on the map of a selected way that is taken like this. */
    public static Color selectedColour(Use use) {
        return switch (use) {
            case THERE -> Color.YELLOW;
            case BACK -> new Color(128, 0, 128);
            case BOTH, OTHER, UNKNOWN -> Color.GREEN;
        };
    }

    /**
     * Returns this background with some of the colour in it for a way that is only taken there or back, so that a text on
     * it can still be read; those that are taken both ways stay as they are, so that the others stand out.
     */
    public static Color tint(Color background, Use use) {
        if (use != Use.THERE && use != Use.BACK) {
            return background;
        }
        Color colour = colour(use);
        return new Color(mix(background.getRed(), colour.getRed()), mix(background.getGreen(), colour.getGreen()),
            mix(background.getBlue(), colour.getBlue()));
    }

    private static int mix(int background, int colour) {
        return background + (colour - background) * 22 / 100;
    }

    /** Returns a red that can be read on this background. */
    public static Color warning(Color background) {
        return LegLanePlanner.readableOn(background).equals(Color.BLACK) ? PROBLEM : new Color(0xFFABAB);
    }

    /** Returns an arrow for a list that goes from the start of the route to its end. */
    public static String arrow(Use use) {
        return switch (use) {
            case BOTH -> "\u2195";
            case THERE -> "\u2193";
            case BACK -> "\u2191";
            case OTHER, UNKNOWN -> "";
        };
    }

    /** Returns the word for a direction; empty for ways that are taken both ways. */
    public static String word(Use use) {
        return switch (use) {
            case THERE -> trc("on the way there", "there");
            case BACK -> trc("on the way back", "back");
            case BOTH, OTHER, UNKNOWN -> "";
        };
    }

    /** Returns a text with a warning after it that says what is wrong in a few words. */
    public static String withWarning(String text, Problem problem) {
        return (text.isEmpty() ? "" : text + "  ") + "\u26A0 " + brief(problem);
    }

    /** Returns what is wrong in a few words. */
    public static String brief(Problem problem) {
        return switch (problem) {
            case NOT_DOWNLOADED -> tr("not downloaded");
            case ROLE_MISSING -> tr("needs a role");
            case ROLE_NOT_NEEDED -> tr("needs no role");
            case AGAINST_ONEWAY -> tr("against the oneway direction");
            case NOT_CONNECTED -> tr("not connected");
            case WRONG_ORDER -> tr("in the wrong order");
            case NO_WAY_BACK -> tr("no way back");
            case NOT_JOINED -> tr("does not join");
        };
    }

    /** Returns what is wrong and what can be done about it. */
    public static String explanation(Problem problem) {
        return switch (problem) {
            case NOT_DOWNLOADED -> tr("This way is not downloaded, so nothing can be said about it.");
            case ROLE_MISSING -> tr("This way can only be taken in one direction, so it belongs to the way there or to the way "
                + "back, and needs the role forward or backward. The other direction needs other ways.");
            case ROLE_NOT_NEEDED -> tr("This way is listed for the way there and for the way back. It is taken in both "
                + "directions, so list it once, without a role.");
            case AGAINST_ONEWAY -> tr("With this role the way is taken against its oneway direction.");
            case NOT_CONNECTED -> tr("This way does not touch the one before it in the same direction.");
            case WRONG_ORDER -> tr("The ways of the way back are listed in the order in which they are taken. List them the other "
                + "way round: like the way there, they start where the directions part.");
            case NO_WAY_BACK -> tr("The route only goes in one direction from here. Add the way back after the way there, or remove "
                + "the roles if the ways are taken in both directions.");
            case NOT_JOINED -> tr("The way back does not start where the way there ends.");
        };
    }
}
