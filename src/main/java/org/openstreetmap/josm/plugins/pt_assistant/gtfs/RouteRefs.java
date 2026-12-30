// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The route_ref of a stop: which lines of the feed it has, and which of them get the abbreviation of their operator.
 * The lines of a feed whose operators have abbreviations come as {@code UL|806}, as the same number can be a line of two
 * operators; a line without abbreviation is just its number.
 */
final class RouteRefs {

    private static final String SEPARATOR = "|";

    private record Line(String abbreviation, String number) {
        String full() {
            return LinePrefixes.full(abbreviation, number);
        }
    }

    /**
     * The route_ref a stop gets.
     *
     * @param value the route_ref
     * @param sameLines whether OSM has these lines already, with the abbreviation or without
     */
    record Result(String value, boolean sameLines) {
        /**
         * Returns whether the stop gets it.
         *
         * @param osm the route_ref in OSM
         * @param otherEdits whether something else about the stop changes; the way its lines are written is no reason
         */
        boolean changes(String osm, boolean otherEdits) {
            return (!sameLines || otherEdits)
                && !GtfsStopChangeAnalyzer.parseTokens(osm).equals(GtfsStopChangeAnalyzer.parseTokens(value));
        }
    }

    private RouteRefs() {
    }

    /** Returns a line of the feed with the abbreviation of its operator, if it has one. */
    static String encode(String abbreviation, String number) {
        return abbreviation.isEmpty() || number.isEmpty() ? number : abbreviation + SEPARATOR + number;
    }

    /** Returns the lines of the feed to show or compare: the numbers alone. */
    static Set<String> numbers(String feedLines) {
        return parse(feedLines).stream().map(Line::number).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Returns the lines of an OSM route_ref without the abbreviations of the operators of the feed. */
    static Set<String> numbers(String osm, GtfsOperatorProfile profile) {
        return GtfsStopChangeAnalyzer.parseTokens(osm).stream().map(t -> number(t, profile.getLineAbbreviations()))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /** Returns the number in {@code token}: what follows one of the abbreviations, if that starts with a digit. */
    static String number(String token, Collection<String> abbreviations) {
        for (String a : abbreviations) {
            String rest = !a.isEmpty() && token.startsWith(a) ? token.substring(a.length()).trim() : "";
            if (!rest.isEmpty() && Character.isDigit(rest.charAt(0))) {
                return rest;
            }
        }
        return token;
    }

    private static List<Line> parse(String feedLines) {
        List<Line> out = new ArrayList<>();
        for (String token : GtfsStopChangeAnalyzer.parseTokens(feedLines)) {
            int at = token.indexOf(SEPARATOR);
            out.add(at <= 0 ? new Line("", token) : new Line(token.substring(0, at), token.substring(at + 1)));
        }
        return out;
    }

    /**
     * Returns the route_ref of a stop: the lines of the feed, plus those in OSM that the profile leaves out of the
     * comparison ({@link GtfsOperatorProfile#isRouteRefExcluded}), such as on-demand lines that the feed does not have.
     *
     * @param osm the route_ref in OSM; may be empty
     * @param feedLines the lines of the feed that call there
     * @param profile the operator profile
     */
    static Result of(String osm, String feedLines, GtfsOperatorProfile profile) {
        List<Line> lines = parse(feedLines);
        Set<String> left = new LinkedHashSet<>(GtfsStopChangeAnalyzer.parseTokens(osm));
        Set<String> excluded = left.stream()
            .filter(t -> profile.isRouteRefExcluded(t)
                || profile.isRouteRefExcluded(number(t, profile.getLineAbbreviations())))
            .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<Line, String> mapped = match(lines, left);
        boolean sameLines = mapped.size() == lines.size() && excluded.containsAll(left);

        LinePrefixes.Style style = profile.getLinePrefixes().style();
        Map<Line, String> written = new LinkedHashMap<>();
        if (style == LinePrefixes.Style.SHARED_STOPS) {
            written.putAll(mapped);
            String home = home(lines, mapped);
            for (Line line : lines) {
                if (!mapped.containsKey(line)) {
                    boolean full = !line.abbreviation().isEmpty()
                        && (asGuest(line, mapped, home) || written.containsValue(line.number()));
                    written.put(line, full ? line.full() : line.number());
                }
            }
        } else {
            lines.forEach(l -> written.put(l, style == LinePrefixes.Style.ALWAYS ? l.full() : l.number()));
        }

        // the lines with an abbreviation come after those without, as mappers write them
        Set<String> out = new LinkedHashSet<>();
        lines.stream().sorted(Comparator.comparing(l -> written.get(l).equals(l.number()) ? "" : l.abbreviation()))
            .forEach(l -> out.add(written.get(l)));
        out.addAll(excluded);
        return new Result(String.join(";", out), sameLines);
    }

    /** Finds each line in the route_ref of OSM, and takes what was found out of {@code left}. */
    private static Map<Line, String> match(List<Line> lines, Set<String> left) {
        Map<Line, String> out = new LinkedHashMap<>();
        for (Line line : lines) {
            left.stream().filter(t -> LinePrefixes.isFull(t, line.abbreviation(), line.number())).findFirst()
                .ifPresent(t -> out.put(line, t));
            left.remove(out.get(line));
        }
        String home = home(lines, Map.of());
        for (String token : List.copyOf(left)) {
            List<Line> same = lines.stream().filter(l -> !out.containsKey(l) && l.number().equals(token)).toList();
            // two operators can have a line with this number: then it is that of the one that goes without abbreviation
            Line line = same.size() == 1 ? same.get(0)
                : same.stream().filter(l -> l.abbreviation().isEmpty()).findFirst()
                    .or(() -> same.stream().filter(l -> l.abbreviation().equals(home)).findFirst()).orElse(null);
            if (line != null) {
                out.put(line, token);
                left.remove(token);
            }
        }
        return out;
    }

    /**
     * Returns the abbreviation of the operator that goes without it at a stop: the only one there, the one whose lines
     * have none in OSM, or the one with the most lines; null if that is undecided.
     */
    private static String home(List<Line> lines, Map<Line, String> mapped) {
        Set<String> without = mapped.entrySet().stream().filter(e -> e.getValue().equals(e.getKey().number()))
            .map(e -> e.getKey().abbreviation()).collect(Collectors.toSet());
        if (without.size() == 1) {
            return without.iterator().next();
        }
        Map<String, Integer> counts = new HashMap<>();
        lines.forEach(l -> counts.merge(l.abbreviation(), 1, Integer::sum));
        int most = counts.values().stream().mapToInt(Integer::intValue).max().orElse(0);
        List<String> first = counts.keySet().stream().filter(a -> counts.get(a) == most).toList();
        return first.size() == 1 ? first.get(0) : null;
    }

    /** Returns whether a line that is new at a stop gets the abbreviation: as the operator's other lines there. */
    private static boolean asGuest(Line line, Map<Line, String> mapped, String home) {
        Set<Boolean> others = mapped.entrySet().stream().filter(e -> e.getKey().abbreviation().equals(line.abbreviation()))
            .map(e -> !e.getValue().equals(e.getKey().number())).collect(Collectors.toSet());
        return others.size() == 1 ? others.iterator().next() : !Objects.equals(home, line.abbreviation());
    }

    /** Returns whether a route_ref has the line, with the abbreviation of its operator or without. */
    static boolean contains(String routeRef, LinePrefixes operator, String number) {
        return routeRef != null && Arrays.stream(routeRef.split(";")).anyMatch(ref -> operator.isLine(ref, number));
    }
}
