// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;

/**
 * Compares the tags of a route that say where it goes: its name with from, via and to, and via with its stops. A name
 * is written in many ways, so only one with an arrow between the termini is looked at, and a part of a name is enough.
 */
final class RouteTagChecker {

    private static final Pattern ARROW = Pattern.compile("=>|->|→|⇒");
    private static final Pattern BOTH_WAYS = Pattern.compile("<|↔|⇔");

    private RouteTagChecker() {
    }

    /**
     * Checks a route.
     *
     * @param test the test that reports the errors
     * @param route a PT version 2 route without incomplete members
     * @return the errors; empty if there are none
     */
    static List<TestError> check(Test test, Relation route) {
        List<TestError> errors = new ArrayList<>();
        checkName(test, route, errors);
        checkVia(test, route, errors);
        return errors;
    }

    private static void checkName(Test test, Relation route, List<TestError> errors) {
        String name = value(route, "name");
        if (BOTH_WAYS.matcher(name).find()) {
            return;
        }
        List<String> places = Arrays.stream(ARROW.split(name)).map(String::trim).filter(p -> !p.isEmpty()).toList();
        if (places.size() < 2) {
            return;
        }
        compare(test, route, "from", withoutLine(places.get(0), value(route, "ref")), errors);
        compare(test, route, "to", places.get(places.size() - 1), errors);
        List<String> via = parts(route, "via");
        List<String> between = places.subList(1, places.size() - 1);
        if (via.isEmpty() || between.isEmpty()) {
            return;
        }
        boolean same = via.size() == between.size();
        for (int i = 0; same && i < via.size(); i++) {
            same = alike(via.get(i), between.get(i));
        }
        if (!same) {
            errors.add(nameError(test, route, "via", String.join(", ", between)));
        }
    }

    /** Returns the start of a name without the line: A for Bus 5: A and for 5 A; empty if it cannot be told apart. */
    private static String withoutLine(String start, String ref) {
        int colon = start.lastIndexOf(':');
        if (colon >= 0) {
            return start.substring(colon + 1);
        }
        Matcher line = Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(ref) + "(?![\\p{L}\\p{N}])").matcher(start);
        return !ref.isEmpty() && line.find() ? start.substring(line.end()) : "";
    }

    private static void compare(Test test, Relation route, String key, String inName, List<TestError> errors) {
        String value = value(route, key);
        if (!value.isEmpty() && !alike(value, inName)) {
            errors.add(nameError(test, route, key, inName.trim()));
        }
    }

    private static TestError nameError(Test test, Relation route, String key, String inName) {
        return TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_NAME_TAG)
            .message(tr("PT: The name of the route does not match its other tags"),
                marktr("{0} is {1}, but the name says {2}"), key, value(route, key), inName)
            .primitives(route).build();
    }

    /** Reports what via names if no stop is called so. It can also be a street or a village: this only informs. */
    private static void checkVia(Test test, Relation route, List<TestError> errors) {
        List<String> via = parts(route, "via");
        if (via.isEmpty()) {
            return;
        }
        List<PTStop> stops = new PTRouteDataManager(route).getPTStops();
        List<String> names = new ArrayList<>();
        for (PTStop stop : stops) {
            List<String> own = Stream.of(stop.getPlatform(), stop.getStopPosition()).filter(p -> p != null)
                .flatMap(RouteTagChecker::names).toList();
            if (own.isEmpty()) {
                // it could be this one
                return;
            }
            names.addAll(own);
        }
        if (stops.size() < 3) {
            return;
        }
        List<String> unknown = via.stream().filter(v -> names.stream().noneMatch(n -> alike(v, n))).toList();
        if (!unknown.isEmpty()) {
            errors.add(TestError.builder(test, Severity.OTHER, PTAssistantValidatorTest.ERROR_CODE_VIA_TAG)
                .message(tr("PT: The via tag of the route names no stop of the route"), marktr("{0}"),
                    String.join(", ", unknown))
                .primitives(route).build());
        }
    }

    private static Stream<String> names(OsmPrimitive stop) {
        return stop.keySet().stream().filter(k -> k.equals("name") || k.startsWith("name:") || k.endsWith("_name"))
            .map(stop::get).filter(n -> !n.isBlank());
    }

    /**
     * Returns whether the one is the other or a part of it, without differences in case and punctuation. Of a name with
     * an abbreviation, one longer word in common is enough: Osp. Monaldi, Ospedale Monaldi.
     */
    private static boolean alike(String a, String b) {
        String x = words(a);
        String y = words(b);
        return x.isBlank() || y.isBlank() || x.contains(y) || y.contains(x)
            || ((a + b).matches(".*\\p{L}\\..*")
                && Arrays.stream(x.trim().split(" ")).anyMatch(word -> word.length() > 3 && y.contains(" " + word + " ")));
    }

    private static String words(String text) {
        return " " + text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]+", " ").trim() + " ";
    }

    private static List<String> parts(Relation route, String key) {
        return Arrays.stream(value(route, key).split(";")).map(String::trim).filter(p -> !p.isEmpty()).toList();
    }

    private static String value(Relation route, String key) {
        String value = route.get(key);
        return value == null ? "" : value.trim();
    }
}
