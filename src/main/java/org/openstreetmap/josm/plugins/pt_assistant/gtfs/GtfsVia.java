// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;

/**
 * Finds the stops for the via tag: where the trips of a line go from the same first to the same last stop along
 * different stops, the most prominent stop that only the one variant has tells it from the others.
 */
final class GtfsVia {

    /** More stops than this in a via tag do not make it clearer. */
    private static final int MAX_VIA = 2;
    /** Stations are known better than other stops that as many lines call at. */
    private static final Pattern STATION = Pattern.compile("(?<!\\p{L})(station|stanica|stn|stanice|nádraží|dworzec|gare|"
        + "(haupt)?bahnhof|hbf|bf|estaci[oó]n?|estação|rodovi[aá]ri[ao]|stazione|terminal)(?!\\p{L})",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private GtfsVia() {
    }

    /**
     * A stop of a variant.
     *
     * @param name its name, as in OSM
     * @param use how much it is used
     */
    record Call(String name, Use use) {
    }

    /**
     * How prominent a station is: a stop where many lines call is known better than one along the road.
     *
     * @param lines how many routes of the feed call there
     * @param trips how many trips of the feed call there
     */
    record Use(int lines, int trips) {
        static final Use NONE = new Use(0, 0);
    }

    /**
     * Returns a variant to compare with the others of its line.
     *
     * @param line which line it belongs to
     * @param variant the variant
     * @param stops its stops, by stop_id
     * @param profile gives the names of the stops
     * @param use how much the stops are used, by stop_id
     * @param temporary whether it runs for a short time only
     */
    static Trail trail(Object line, GtfsVariant variant, Map<String, GtfsStop> stops, GtfsOperatorProfile profile,
        Map<String, Use> use, boolean temporary) {
        List<Call> calls = new ArrayList<>();
        for (String id : variant.getStopIds()) {
            GtfsStop stop = stops.get(id);
            if (stop != null) {
                // which bay it is does not matter on the way
                String name = profile.normalizeStopName(stop);
                PlatformInName.Split split = profile.getPlatformInName().split(name);
                calls.add(new Call(split == null ? name : split.name(), use.getOrDefault(id, Use.NONE)));
            }
        }
        return new Trail(line, calls, temporary);
    }

    /**
     * A variant to find the via stops of.
     *
     * @param line which line it belongs to; only variants of the same line are compared
     * @param calls its stops, in order
     * @param temporary whether it runs for a short time only: the others need no via because of it
     */
    record Trail(Object line, List<Call> calls, boolean temporary) {
        private String end(boolean last) {
            return calls.isEmpty() ? "" : calls.get(last ? calls.size() - 1 : 0).name();
        }

        private Set<String> names() {
            Set<String> names = new HashSet<>();
            calls.forEach(call -> names.add(call.name()));
            return names;
        }
    }

    /**
     * Returns the via stops of each variant, in the order of the variants. A variant without stops of its own has
     * none: it is the direct one.
     */
    static List<List<String>> find(List<Trail> trails) {
        Map<List<Object>, List<Trail>> groups = new HashMap<>();
        for (Trail trail : trails) {
            groups.computeIfAbsent(List.of(trail.line(), trail.end(false), trail.end(true)), k -> new ArrayList<>()).add(trail);
        }
        List<List<String>> result = new ArrayList<>(trails.size());
        for (Trail trail : trails) {
            List<Set<String>> others = new ArrayList<>();
            for (Trail other : groups.get(List.of(trail.line(), trail.end(false), trail.end(true)))) {
                if (other != trail && (trail.temporary() || !other.temporary())) {
                    others.add(other.names());
                }
            }
            result.add(via(trail, others));
        }
        return result;
    }

    private static List<String> via(Trail trail, List<Set<String>> others) {
        Set<String> own = trail.names();
        // one with the same stops cannot be told apart, and one with more has a via itself
        List<Set<String>> left = new ArrayList<>(others);
        left.removeIf(other -> other.containsAll(own));
        List<Integer> chosen = new ArrayList<>();
        while (!left.isEmpty() && chosen.size() < MAX_VIA) {
            int best = -1;
            long bestTold = 0;
            for (int i = 1; i < trail.calls().size() - 1; i++) {
                Call call = trail.calls().get(i);
                if (call.name().isEmpty() || call.name().equals(trail.end(false)) || call.name().equals(trail.end(true))) {
                    continue;
                }
                long told = left.stream().filter(other -> !other.contains(call.name())).count();
                if (told > bestTold || (told > 0 && told == bestTold && better(trail, i, best))) {
                    best = i;
                    bestTold = told;
                }
            }
            if (best < 0) {
                break;
            }
            String name = trail.calls().get(best).name();
            left.removeIf(other -> !other.contains(name));
            chosen.add(best);
        }
        Collections.sort(chosen);
        return chosen.stream().map(i -> trail.calls().get(i).name()).toList();
    }

    /** Returns whether the stop is more prominent, or as prominent and closer to the middle of the variant. */
    private static boolean better(Trail trail, int index, int than) {
        Call one = trail.calls().get(index);
        Call other = trail.calls().get(than);
        int byUse = Integer.compare(one.use().lines(), other.use().lines());
        if (byUse == 0) {
            byUse = Boolean.compare(STATION.matcher(one.name()).find(), STATION.matcher(other.name()).find());
        }
        if (byUse == 0) {
            byUse = Integer.compare(one.use().trips(), other.use().trips());
        }
        int middle = trail.calls().size() - 1;
        return byUse > 0 || (byUse == 0 && Math.abs(2 * index - middle) < Math.abs(2 * than - middle));
    }

    /**
     * Returns how much the stations of a feed are used. The stops of a station count together: those with the same
     * parent station, else those with the same name close to each other.
     *
     * @param stops the stops
     * @param trips the trips per route that call at each stop, by stop_id
     */
    static Map<String, Use> use(Collection<GtfsStop> stops, Map<String, Map<String, Integer>> trips) {
        Map<String, List<List<GtfsStop>>> stations = new LinkedHashMap<>();
        for (GtfsStop stop : stops) {
            String key = stop.getParentStation().isEmpty() ? "name:" + GtfsTerminusBays.nameWithoutBay(stop)
                : "station:" + stop.getParentStation();
            List<List<GtfsStop>> sameKey = stations.computeIfAbsent(key, k -> new ArrayList<>(1));
            List<GtfsStop> station = sameKey.stream().filter(s -> !stop.getParentStation().isEmpty()
                || GtfsTerminusBays.areClose(s.get(0), stop)).findFirst().orElse(null);
            if (station == null) {
                station = new ArrayList<>(2);
                sameKey.add(station);
            }
            station.add(stop);
        }
        Map<String, Use> result = new HashMap<>();
        for (List<List<GtfsStop>> sameKey : stations.values()) {
            for (List<GtfsStop> station : sameKey) {
                Set<String> routes = new HashSet<>();
                int count = 0;
                for (GtfsStop stop : station) {
                    Map<String, Integer> atStop = trips.getOrDefault(stop.getStopId(), Map.of());
                    routes.addAll(atStop.keySet());
                    count += atStop.values().stream().mapToInt(Integer::intValue).sum();
                }
                Use use = new Use(routes.size(), count);
                station.forEach(stop -> result.put(stop.getStopId(), use));
            }
        }
        return result;
    }
}
