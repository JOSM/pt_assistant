// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * The abbreviation of an operator that mappers put before the number of its lines, such as {@code UL806}, and when
 * route_ref gets it. The {@code ref} of a route never gets it, but a route that has it is recognised.
 *
 * @param abbreviation the abbreviation; empty if there is none
 * @param style when route_ref gets it
 */
public record LinePrefixes(String abbreviation, Style style) {

    /** No abbreviation. */
    public static final LinePrefixes NONE = new LinePrefixes("", Style.SHARED_STOPS);

    /** When the lines in route_ref get the abbreviation of their operator. */
    public enum Style {
        /** At a stop of several operators, for the lines of the guests; lines that are there stay as they are. */
        SHARED_STOPS,
        /** Always. Stops are not changed for that alone. */
        ALWAYS,
        /** Never. Stops are not changed for that alone. */
        NEVER;

        /** Returns the value in the profile's file. */
        String key() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Style fromKey(String key) {
            return valueOf(key.trim().toUpperCase(Locale.ROOT));
        }

        /** Returns the texts of all styles, in their order, to choose from. */
        static List<String> texts() {
            return Stream.of(values()).map(Style::text).toList();
        }

        String text() {
            return switch (this) {
                case SHARED_STOPS -> tr("abbreviation only where operators share a stop");
                case ALWAYS -> tr("always with the abbreviation");
                case NEVER -> tr("never with the abbreviation");
            };
        }

        /** Says what the choice does. */
        static String help() {
            return tr("For lines whose operator has an abbreviation, such as UL806. At a shared stop, the operator with the "
                + "most lines goes without it, and lines that are in OSM already stay as they are. With ''always'' or "
                + "''never'', a stop is rewritten when something else about it changes; it is not reported for this alone.");
        }
    }

    /** Creates the setting; null counts as none. */
    public LinePrefixes {
        abbreviation = GtfsModels.safe(abbreviation);
        style = style == null ? Style.SHARED_STOPS : style;
    }

    /** Returns the number with the abbreviation before it, unless it starts with that itself. */
    static String full(String abbreviation, String number) {
        return number.startsWith(abbreviation) ? number : abbreviation + number;
    }

    /** Returns whether {@code ref} is the number with the abbreviation before it, with or without a space. */
    static boolean isFull(String ref, String abbreviation, String number) {
        return !abbreviation.isEmpty() && (ref.equals(full(abbreviation, number)) || ref.equals(abbreviation + number)
            || ref.equals(abbreviation + " " + number));
    }

    /** Returns whether {@code osmRef} is this operator's line {@code number}, with the abbreviation or without. */
    boolean isLine(String osmRef, String number) {
        String ref = GtfsModels.safe(osmRef);
        String wanted = GtfsModels.safe(number);
        return !ref.isEmpty() && !wanted.isEmpty()
            && (ref.equalsIgnoreCase(wanted) || isFull(ref, abbreviation, wanted));
    }

    /** Returns the {@code ref} for a route or route_master: the number, or what is there if that is it with the abbreviation. */
    String refOfRoute(String osmRef, String number) {
        return isFull(GtfsModels.safe(osmRef), abbreviation, number) ? osmRef : number;
    }
}
