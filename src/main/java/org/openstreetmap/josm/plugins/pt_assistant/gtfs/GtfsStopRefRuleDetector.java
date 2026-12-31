// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;

/**
 * Finds out whether a tag on the platforms in the OSM data holds a part of the GTFS stop_id, or the stop_id with
 * something around it, and which rule turns the one into the other.
 *
 * <p>Only a platform and a GTFS stop close to it are compared, since short numbers are part of many a stop_id.
 */
public final class GtfsStopRefRuleDetector {

    /** How far a platform may be from the GTFS stop it is compared with. */
    static final double NEAR_METRES = 100;
    /** A shorter value is part of a stop_id by chance too easily. */
    private static final int MIN_LENGTH = 2;
    /** How many of the rules that were seen most often are tried on all platforms. */
    private static final int MAX_TRIED = 20;
    private static final double METRES_PER_DEGREE = 111_320;

    /**
     * A rule that was found.
     *
     * @param key the tag
     * @param rule how its values follow from the stop_id
     * @param matches platforms whose value the rule gives for a GTFS stop close by
     * @param platforms platforms that have the tag and a GTFS stop close by
     * @param stopId the stop_id of one of the matches, as an example
     * @param ref the value of the tag for it
     */
    public record Finding(String key, GtfsStopRefRule rule, int matches, int platforms, String stopId, String ref) {
    }

    /** The values of a tag on one platform, and the GTFS stops close to it. */
    private record Seen(List<String> values, List<GtfsStop> stops) {
        /** Returns the stop for which the rule gives a value of the platform, or null. */
        GtfsStop match(GtfsStopRefRule rule) {
            return stops.stream().filter(s -> values.contains(rule.apply(s.getStopId()))).findFirst().orElse(null);
        }
    }

    private GtfsStopRefRuleDetector() {
    }

    /**
     * Proposes a rule that turns the stop_id into the value of a tag, if the stops cannot be matched by a tag as they
     * are. Call it under the read lock of the data set, or on the event dispatch thread.
     *
     * @param data the OSM data
     * @param stops stops of the feed
     * @param profile the profile in use
     * @return the rule that matches most platforms, or null if none is clearly better than what the profile does
     */
    public static Finding propose(DataSet data, Collection<GtfsStop> stops, GtfsOperatorProfile profile) {
        if (data == null || stops.isEmpty()) {
            return null;
        }
        Map<String, List<Seen>> byKey = new LinkedHashMap<>();
        for (OsmPrimitive p : data.allNonDeletedPrimitives()) {
            if (!GtfsOsmIntegrator.isOsmPlatform(p)) {
                continue;
            }
            List<GtfsStop> near = null;
            for (String key : p.keySet()) {
                // gtfs:* is for the values as they are in the feed
                if (!GtfsStopKeyDetector.isIdKey(key) || key.startsWith("gtfs")) {
                    if (!profile.getStopRefKeys().contains(key)) {
                        continue;
                    }
                }
                if (near == null) {
                    near = near(p, stops);
                }
                if (!near.isEmpty()) {
                    byKey.computeIfAbsent(key, k -> new ArrayList<>()).add(new Seen(values(p.get(key)), near));
                }
            }
        }
        int known = 0;
        Finding best = null;
        for (Map.Entry<String, List<Seen>> e : byKey.entrySet()) {
            int asIs = (int) e.getValue().stream().filter(seen -> seen.stops().stream().anyMatch(
                s -> seen.values().contains(s.getStopId()) || seen.values().contains(profile.stopRef(s)))).count();
            known = Math.max(known, asIs);
            if (!e.getKey().startsWith("gtfs") && !"local_ref".equals(e.getKey())) {
                Finding found = bestRule(e.getKey(), e.getValue());
                if (found != null && (best == null || found.matches() > best.matches())) {
                    best = found;
                }
            }
        }
        boolean clear = best != null && best.matches() >= GtfsStopKeyDetector.MIN_MATCHES
            && best.matches() >= GtfsStopKeyDetector.MIN_SHARE * best.platforms();
        return clear && best.matches() > known ? best : null;
    }

    private static Finding bestRule(String key, List<Seen> seen) {
        Map<GtfsStopRefRule, Integer> candidates = new LinkedHashMap<>();
        for (Seen s : seen) {
            Set<GtfsStopRefRule> here = new LinkedHashSet<>();
            for (String value : s.values()) {
                s.stops().forEach(stop -> here.addAll(rules(stop.getStopId(), value)));
            }
            here.forEach(rule -> candidates.merge(rule, 1, Integer::sum));
        }
        List<GtfsStopRefRule> tried = candidates.entrySet().stream()
            .sorted(Map.Entry.<GtfsStopRefRule, Integer>comparingByValue(Comparator.reverseOrder()))
            .limit(MAX_TRIED).map(Map.Entry::getKey).toList();
        Finding best = null;
        for (GtfsStopRefRule rule : tried) {
            int matches = 0;
            GtfsStop example = null;
            for (Seen s : seen) {
                GtfsStop match = s.match(rule);
                if (match != null) {
                    matches++;
                    example = example == null ? match : example;
                }
            }
            // on a tie the first one stays: the rule with the fixed text was put before the general one
            if (example != null && (best == null || matches > best.matches())) {
                best = new Finding(key, rule, matches, seen.size(), example.getStopId(),
                    rule.apply(example.getStopId()));
            }
        }
        return best;
    }

    /**
     * Returns the rules that turn a stop_id into a value, the most specific first; none if neither is a part of the
     * other, or if they are equal.
     */
    static List<GtfsStopRefRule> rules(String stopId, String value) {
        if (value.length() < MIN_LENGTH || stopId.length() < MIN_LENGTH || stopId.equals(value)) {
            return List.of();
        }
        List<GtfsStopRefRule> out = new ArrayList<>();
        int inValue = value.indexOf(stopId);
        if (inValue >= 0) {
            out.add(GtfsStopRefRule.of("(.+)", Matcher.quoteReplacement(value.substring(0, inValue)) + "$1"
                + Matcher.quoteReplacement(value.substring(inValue + stopId.length()))));
            return out;
        }
        for (int at = stopId.lastIndexOf(value); at >= 0; at = at == 0 ? -1 : stopId.lastIndexOf(value, at - 1)) {
            String before = stopId.substring(0, at);
            String after = stopId.substring(at + value.length());
            String core = value.chars().allMatch(Character::isDigit) ? "(\\d+)" : "(.+)";
            out.add(GtfsStopRefRule.of(escape(before) + "(.+)" + escape(after), "$1"));
            String beforeZeros = before.replaceFirst("0+$", "");
            boolean suffixApart = !sameKind(last(value), first(after));
            if (beforeZeros.length() < before.length() && !sameKind(last(beforeZeros), '0')) {
                out.add(GtfsStopRefRule.of(escape(beforeZeros) + "0*(.+)" + escape(after), "$1"));
                if (suffixApart) {
                    out.add(GtfsStopRefRule.of(shape(beforeZeros) + "0*" + core + shape(after), "$1"));
                }
            }
            if (suffixApart && !sameKind(last(before), first(value))) {
                out.add(GtfsStopRefRule.of(shape(before) + core + shape(after), "$1"));
            }
        }
        return out;
    }

    private static char first(String s) {
        return s.isEmpty() ? ' ' : s.charAt(0);
    }

    private static char last(String s) {
        return s.isEmpty() ? ' ' : s.charAt(s.length() - 1);
    }

    /** Returns whether both are digits or both letters: a pattern cannot tell then where the one part ends. */
    private static boolean sameKind(char a, char b) {
        return (Character.isDigit(a) && Character.isDigit(b)) || (Character.isLetter(a) && Character.isLetter(b));
    }

    /** Returns a pattern for exactly this text. */
    private static String escape(String text) {
        return text.replaceAll("([\\\\.\\[\\]{}()*+?^$|])", "\\\\$1");
    }

    /** Returns a pattern for texts built like this one: any number for a number, any word for a word. */
    private static String shape(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length();) {
            char c = text.charAt(i);
            int end = i + 1;
            while (end < text.length() && sameKind(c, text.charAt(end))) {
                end++;
            }
            out.append(Character.isDigit(c) ? "\\d+" : Character.isLetter(c) ? "\\p{L}+" : escape(String.valueOf(c)));
            i = end;
        }
        return out.toString();
    }

    private static List<String> values(String raw) {
        List<String> out = new ArrayList<>();
        for (String part : raw.split(";")) {
            if (!part.isBlank()) {
                out.add(part.trim());
            }
        }
        return out;
    }

    private static List<GtfsStop> near(OsmPrimitive platform, Collection<GtfsStop> stops) {
        LatLon at = platform.getBBox().isValid() ? platform.getBBox().getCenter() : null;
        if (at == null) {
            return List.of();
        }
        double latDeg = NEAR_METRES / METRES_PER_DEGREE;
        return stops.stream().filter(s -> Math.abs(s.getLat() - at.lat()) <= latDeg && s.hasValidCoords()
            && at.greatCircleDistance(new LatLon(s.getLat(), s.getLon())) <= NEAR_METRES).toList();
    }
}
