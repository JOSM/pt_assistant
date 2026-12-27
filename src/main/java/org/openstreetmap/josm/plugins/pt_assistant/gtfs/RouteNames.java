// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * How the routes of a feed are named. The name follows from other tags, so it can be shown without a name tag.
 *
 * @param nameTag what becomes of the name tag
 * @param layout what comes in front of the termini
 * @param separator what comes between the termini, one of {@link #SEPARATORS}
 * @param via whether routes that differ only on the way get a via tag
 * @param alwaysShown whether JOSM shows this name also for a route that has a name tag
 */
public record RouteNames(NameTag nameTag, Layout layout, String separator, boolean via, boolean alwaysShown) {

    /** What can come between the termini. */
    static final List<String> SEPARATORS = List.of("=>", "->", "→", "-");
    /** The names as they always were, and no via tags. */
    public static final RouteNames DEFAULT = new RouteNames(NameTag.WRITE, Layout.MODE, "=>", false, false);

    private static final int CASE = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    private static final Pattern VEHICLE = Pattern.compile("(?<!\\p{L})(autobus|bus|coach|trolleybus|trolley|tram|streetcar|"
        + "light rail|metro|subway|train|ferry|line|linie|lijn|ligne|linha|linka|l[ií]nea|linea)(?!\\p{L})", CASE);
    private static final Pattern BETWEEN_TERMINI = Pattern.compile("[-=]>|[→⇒↔–—]|\\s-\\s");
    private static final Pattern OWN_TEXT = Pattern.compile("[\\p{L}\\p{N}]");

    /** What becomes of the name tag of a route. */
    public enum NameTag {
        /** The name that follows from the other tags goes in it. */
        WRITE,
        /** It stays as it is; a new route has none. */
        KEEP,
        /** It is removed if it only repeats other tags; a new route has none. */
        REMOVE,
        /** As with {@link #REMOVE}, and the name that follows from the other tags goes in {@code note}. */
        NOTE
    }

    /** What comes in front of the termini. */
    public enum Layout {
        /** Bus 5: A => B. */
        MODE,
        /** Operator - 5 - A - B. */
        OPERATOR
    }

    public RouteNames {
        nameTag = nameTag == null ? NameTag.WRITE : nameTag;
        layout = layout == null ? Layout.MODE : layout;
        separator = SEPARATORS.contains(separator) ? separator : "=>";
    }

    /**
     * Returns the name that follows from the tags of a route.
     *
     * @param tags the tags of the route
     * @return the name, or an empty string if the tags do not tell the line and where it goes
     */
    public String compose(Map<String, String> tags) {
        String ref = value(tags, "ref");
        String from = value(tags, "from");
        String to = value(tags, "to");
        if (ref.isEmpty() || from.isEmpty() || to.isEmpty()) {
            return "";
        }
        String way = Stream.of(Stream.of(from), Arrays.stream(value(tags, "via").split(";")).map(String::trim), Stream.of(to))
            .flatMap(s -> s).filter(s -> !s.isEmpty()).collect(Collectors.joining(" " + separator + " "));
        if (layout == Layout.MODE) {
            return GtfsModels.capitalize(value(tags, "route")) + " " + ref + ": " + way;
        }
        String operator = value(tags, "operator").isEmpty() ? value(tags, "network") : value(tags, "operator");
        return (operator.isEmpty() ? "" : operator + " - ") + ref + " - " + way;
    }

    /** Returns whether a name tag that only repeats other tags is removed. */
    boolean removesName() {
        return nameTag == NameTag.REMOVE || nameTag == NameTag.NOTE;
    }

    /**
     * Returns the note for a route, if its name goes there.
     *
     * @param before the tags the route has now
     * @param after the tags it gets
     * @return the note; null if it stays as it is, also because a mapper wrote something else in it
     */
    String note(Map<String, String> before, Map<String, String> after) {
        String note = value(before, "note");
        String name = nameTag == NameTag.NOTE ? compose(after) : "";
        boolean ours = note.isEmpty() || isComposed(note, before) || isComposed(note, after);
        return name.isEmpty() || name.equals(note) || !ours ? null : name;
    }

    /**
     * Returns whether the name only repeats other tags. One with something of its own, as of a tourist line, does not.
     *
     * @param name the name of a route
     * @param tags its other tags
     */
    static boolean isComposed(String name, Map<String, String> tags) {
        String text = GtfsModels.singleSpaced(name);
        if (!hasOwnText(text, tags, List.of("ref", "from", "to", "via"))) {
            return true;
        }
        // the termini may be written in another way than in from and to
        String ref = value(tags, "ref");
        Matcher line = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(ref) + "(?![\\p{L}\\p{N}])").matcher(text);
        return !ref.isEmpty() && line.find() && !hasOwnText(text.substring(0, line.start()), tags, List.of())
            && BETWEEN_TERMINI.matcher(text.substring(line.end())).find();
    }

    private static boolean hasOwnText(String text, Map<String, String> tags, List<String> keys) {
        String rest = text;
        List<String> known = Stream.concat(Stream.of("operator", "network"), keys.stream())
            .flatMap(k -> Arrays.stream(value(tags, k).split(";"))).map(String::trim).filter(v -> !v.isEmpty())
            .sorted(Comparator.comparing(String::length).reversed()).toList();
        for (String value : known) {
            rest = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(value) + "(?![\\p{L}\\p{N}])", CASE)
                .matcher(rest).replaceAll(" ");
        }
        return OWN_TEXT.matcher(VEHICLE.matcher(rest).replaceAll(" ")).find();
    }

    private static String value(Map<String, String> tags, String key) {
        return GtfsModels.singleSpaced(tags.get(key));
    }

    /** Returns what this does, for a list of changes. */
    List<String> describe() {
        String example = compose(Map.of("route", "bus", "operator", tr("Operator"), "ref", "5", "from", "A", "via", "B", "to", "C"));
        return List.of(switch (nameTag) {
            case WRITE -> tr("Routes get a name tag such as {0}", example);
            case KEEP -> tr("The name tag of routes stays as it is; JOSM shows routes without one as {0}", example);
            case REMOVE -> tr("Routes get no name tag; JOSM shows them as {0}", example);
            case NOTE -> tr("Routes get no name tag, but a note such as {0}", example);
        }, via ? tr("Routes that differ only on the way get a via tag") : tr("Routes get no via tag"));
    }
}
