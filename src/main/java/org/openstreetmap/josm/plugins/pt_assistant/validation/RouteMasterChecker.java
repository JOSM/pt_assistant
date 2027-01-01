// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsTripChangeAnalyzer;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Finds the routes that are in the route_master of another line: those of another mode, with another line number of
 * the operator ({@code ref:*}), or with another {@code ref}. A tag that one of the two lacks says nothing.
 * Also finds the routes that are in more than one route_master.
 */
final class RouteMasterChecker {

    /**
     * A tag that tells a route and its route_master apart.
     *
     * @param key the key of the tag
     * @param routeValue its value on the route
     * @param masterValue its value on the route_master
     */
    private record Mismatch(String key, String routeValue, String masterValue) {
    }

    private RouteMasterChecker() {
    }

    /**
     * Checks a route_master with all its routes, or a route with all the route_masters it is in.
     *
     * @param test the test that reports the errors
     * @param relation the route_master or the route
     * @return an error for each route in a route_master it does not belong in
     */
    static List<TestError> check(Test test, Relation relation) {
        List<TestError> errors = new ArrayList<>();
        if (isUsable(relation, "route_master")) {
            checkMembers(test, relation, errors);
            for (Relation route : new LinkedHashSet<>(relation.getMemberPrimitives(Relation.class))) {
                checkPair(test, relation, route, errors);
                checkSeveral(test, route, errors);
            }
        } else if (isUsable(relation, "route")) {
            for (OsmPrimitive referrer : relation.getReferrers()) {
                if (referrer instanceof Relation master && isUsable(master, "route_master")) {
                    checkPair(test, master, relation, errors);
                }
            }
            checkSeveral(test, relation, errors);
        }
        return errors;
    }

    private static void checkPair(Test test, Relation master, Relation route, List<TestError> errors) {
        if (!isUsable(route, "route") || !RouteUtils.isPTRoute(route)) {
            return;
        }
        Mismatch m = mismatch(master, route);
        if (m != null) {
            errors.add(TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_ROUTE_MASTER_MEMBER)
                .message(tr("PT: Route in the route_master of another line"),
                    marktr("{0} is {1} on the route and {2} on the route_master"),
                    m.key(), m.routeValue(), m.masterValue())
                .primitives(master, route)
                .highlight(route)
                .build());
        }
    }

    /**
     * Reports what is in the route_master of a line of public transport and is no route.
     *
     * @param test the test that reports the errors
     * @param master the route_master
     * @param errors where the errors are put
     */
    private static void checkMembers(Test test, Relation master, List<TestError> errors) {
        if (!RouteUtils.isPTMode(master.get("route_master"))) {
            return;
        }
        List<OsmPrimitive> others = master.getMemberPrimitivesList().stream().distinct()
            .filter(m -> !(m instanceof Relation) || (!m.isIncomplete() && !m.hasTag("type", "route"))).toList();
        if (!others.isEmpty()) {
            errors.add(TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_ROUTE_MASTER_CONTENT)
                .message(tr("PT: The route_master has members that are not routes"))
                .primitives(master)
                .highlight(others)
                .build());
        }
    }

    private static void checkSeveral(Test test, Relation route, List<TestError> errors) {
        if (!isUsable(route, "route") || !RouteUtils.isPTRoute(route)) {
            return;
        }
        List<Relation> masters = route.getReferrers().stream()
            .filter(r -> r instanceof Relation master && isUsable(master, "route_master")).map(Relation.class::cast)
            .sorted(Comparator.comparingLong(Relation::getUniqueId)).toList();
        if (masters.size() > 1) {
            List<Relation> all = new ArrayList<>(masters);
            all.add(route);
            errors.add(TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_SEVERAL_ROUTE_MASTERS)
                .message(tr("PT: Route in more than one route_master"))
                .primitives(all)
                .highlight(route)
                .build());
        }
    }

    private static boolean isUsable(Relation relation, String type) {
        return !relation.isDeleted() && !relation.isIncomplete() && relation.hasTag("type", type);
    }

    /** Returns the tag that shows that the route is not of the line of the route_master, or null if none does. */
    private static Mismatch mismatch(Relation master, Relation route) {
        String masterMode = master.get("route_master");
        if (!GtfsTripChangeAnalyzer.compatibleModes(route.get("route"), masterMode)) {
            return new Mismatch("route", route.get("route"), masterMode);
        }
        // the number an operator has for the line is more precise than ref, which the variants of a line may differ in
        Mismatch other = null;
        for (String key : master.keySet()) {
            if (key.startsWith("ref:") && !values(master, key).isEmpty() && !values(route, key).isEmpty()) {
                if (overlap(values(master, key), values(route, key))) {
                    return null;
                }
                other = new Mismatch(key, route.get(key), master.get(key));
            }
        }
        if (other != null) {
            return other;
        }
        Set<String> masterRefs = values(master, "ref");
        Set<String> routeRefs = values(route, "ref");
        if (masterRefs.isEmpty() || routeRefs.isEmpty() || overlap(masterRefs, routeRefs)
                || routeRefs.stream().anyMatch(r -> masterRefs.stream().anyMatch(m -> isVariantOf(r, m)))) {
            return null;
        }
        return new Mismatch("ref", route.get("ref"), master.get("ref"));
    }

    /** Returns whether {@code ref} is the number {@code lineRef} with letters after it: 43b is a variant of 43. */
    private static boolean isVariantOf(String ref, String lineRef) {
        return lineRef.matches(".*\\d") && ref.startsWith(lineRef) && ref.substring(lineRef.length()).matches("\\p{L}+");
    }

    private static boolean overlap(Set<String> a, Set<String> b) {
        return a.stream().anyMatch(b::contains);
    }

    /** Returns the values of a tag, without differences in case and spaces. */
    private static Set<String> values(Relation relation, String key) {
        Set<String> values = new LinkedHashSet<>();
        String value = relation.get(key);
        if (value != null) {
            for (String part : value.split("ref".equals(key) ? RouteUtils.REF_SEPARATORS : ";")) {
                String normalized = part.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
                if (!normalized.isEmpty()) {
                    values.add(normalized);
                }
            }
        }
        return values;
    }
}
