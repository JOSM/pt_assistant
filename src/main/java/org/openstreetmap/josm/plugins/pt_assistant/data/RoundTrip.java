// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.regex.Matcher;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.plugins.pt_assistant.editor.StopOrder;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * A route that comes back to where it starts, with its ways and stops in the order in which it passes them. It has
 * stops on both sides of the road, but it is one trip, not two directions in one relation. It can stay one route in
 * PTv2 too, or be split where it turns.
 */
public final class RoundTrip {

    /** With fewer stops than this there is nothing to split. */
    private static final int STOPS = 4;

    private final Relation route;
    private final StopOrder order;
    private final List<List<RelationMember>> stops;
    private final List<Double> positions;

    private RoundTrip(Relation route) {
        // the route itself can be changed with what is found here
        this.route = new Relation(route);
        this.order = StopOrder.of(this.route);
        this.stops = order.stops();
        this.positions = order.positions();
    }

    /**
     * Finds out whether a route is a round trip.
     *
     * @param route a route
     * @return the round trip, or empty if it ends elsewhere, or if its ways or stops are not in order
     */
    public static Optional<RoundTrip> of(Relation route) {
        if (route == null || !RouteUtils.isPTRoute(route)
                || route.getMembers().stream().anyMatch(m -> !m.getMember().isUsable()
                    || (m.isWay() && m.getWay().hasIncompleteNodes()) || PtV2Conversion.isForOneDirection(m.getRole()))) {
            return Optional.empty();
        }
        List<RelationMember> ways = ways(route);
        if (ways.isEmpty() || new WayConnectionTypeCalculator().updateLinks(null, ways).stream().skip(1)
                .anyMatch(link -> !link.linkPrev)) {
            return Optional.empty();
        }
        RoundTrip trip = new RoundTrip(route);
        boolean inOrder = trip.order.state() == StopOrder.State.IN_ORDER || trip.order.state() == StopOrder.State.PAIRS_APART;
        return inOrder && trip.stops.size() >= STOPS && trip.comesBack() ? Optional.of(trip) : Optional.empty();
    }

    private static List<RelationMember> ways(Relation route) {
        return route.getMembers().stream().filter(m -> m.isWay() && !PTStop.isPTStop(m)).toList();
    }

    private boolean comesBack() {
        OsmPrimitive first = stop(0);
        OsmPrimitive last = stop(stops.size() - 1);
        String name = simple(first.get("name"));
        String from = simple(route.get("from"));
        return first == last || (!name.isEmpty() && name.equals(simple(last.get("name"))))
            || (!from.isEmpty() && from.equals(simple(route.get("to"))));
    }

    private static String simple(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private OsmPrimitive stop(int number) {
        List<RelationMember> members = stops.get(number);
        // the platform comes after the stop_position
        return members.get(members.size() - 1).getMember();
    }

    /**
     * Returns the stops in the order in which the route passes them, of each its platform if there is one.
     *
     * @return the stops
     */
    public List<OsmPrimitive> stops() {
        return IntStream.range(0, stops.size()).mapToObj(this::stop).toList();
    }

    /**
     * Returns where the route can be split: at the stops that are next to its ways, but not the first and last one.
     *
     * @return the numbers of these stops in {@link #stops()}
     */
    public List<Integer> turns() {
        return IntStream.range(1, stops.size() - 1).filter(i -> !positions.get(i).isNaN()).boxed().toList();
    }

    /**
     * Returns where the route probably turns: at the stop with the name of the place between both ends in the tags of
     * the route, else at the one farthest from the first stop.
     *
     * @return the number of that stop in {@link #stops()}, or -1 if it cannot be split
     */
    public int suggestedTurn() {
        List<Integer> turns = turns();
        List<BiPredicate<String, String>> alike = List.of(String::equals, String::startsWith, String::contains);
        List<String> places = placesBetween();
        if (places.size() == 1) {
            String place = simple(places.get(0));
            Optional<Integer> named = alike.stream().flatMap(like -> turns.stream()
                .filter(i -> like.test(simple(stop(i).get("name")), place)).limit(1)).findFirst();
            if (named.isPresent()) {
                return named.get();
            }
        }
        LatLon start = GeometryUtils.primitiveCenter(stop(0));
        int best = -1;
        double most = -1;
        for (int i : turns) {
            double metres = start.greatCircleDistance(GeometryUtils.primitiveCenter(stop(i)));
            if (metres > most) {
                most = metres;
                best = i;
            }
        }
        return best;
    }

    /** Returns the places that the name, or else via, has between both ends. */
    private List<String> placesBetween() {
        String[] parts = PtV2Conversion.SEPARATOR.split(route.hasKey("name") ? route.get("name") : "");
        if (parts.length > 2) {
            return List.of(parts).subList(1, parts.length - 1);
        }
        return route.hasKey("via") ? Stream.of(route.get("via").split(";")).map(String::trim).filter(p -> !p.isEmpty()).toList()
            : List.of();
    }

    /** Returns the name of a stop, or the place in the tags of the route that it is in: "Rådmansö" for "Rådmansö kyrka". */
    private String place(int turn) {
        String name = stop(turn).get("name");
        return name == null ? null
            : placesBetween().stream().filter(p -> simple(name).contains(simple(p))).findFirst().orElse(name);
    }

    /**
     * Returns the members of the whole route, with its stops in order.
     *
     * @return the members
     */
    public List<RelationMember> members() {
        return order.sorted();
    }

    /**
     * Returns the members of one half of the route. The stop where it is split is in both halves. The way that passes
     * it too, unless two ways meet there: then each half has one of them.
     *
     * @param turn the number of the stop where the route is split
     * @param first whether to return the first half
     * @return the members
     */
    public List<RelationMember> members(int turn, boolean first) {
        List<RelationMember> ways = ways(route);
        int[] at = order.waysAt(positions.get(turn));
        List<RelationMember> half = new ArrayList<>();
        (first ? stops.subList(0, turn + 1) : stops.subList(turn, stops.size())).forEach(half::addAll);
        half.addAll(first ? ways.subList(0, at[0] + 1) : ways.subList(at[1], ways.size()));
        route.getMembers().stream().filter(m -> !m.isWay() && !PTStop.isPTStop(m)).forEach(half::add);
        return half;
    }

    /**
     * Returns the tags that change for one half of the route.
     *
     * @param turn the number of the stop where the route is split
     * @param first whether it is for the first half
     * @return the new values; null for a tag that goes away
     */
    public Map<String, String> tags(int turn, boolean first) {
        Map<String, String> tags = new LinkedHashMap<>();
        String place = place(turn);
        if (place == null) {
            return tags;
        }
        if (route.hasKey(first ? "to" : "from")) {
            tags.put(first ? "to" : "from", place);
        }
        route.getKeys().forEach((key, value) -> {
            if ("via".equals(key)) {
                List<String> via = Arrays.stream(value.split(";")).map(String::trim).toList();
                int at = via.indexOf(place);
                if (at >= 0) {
                    List<String> left = first ? via.subList(0, at) : via.subList(at + 1, via.size());
                    tags.put(key, left.isEmpty() ? null : String.join(";", left));
                }
            } else if ("name".equals(key) || key.startsWith("name:") || "note".equals(key) || "description".equals(key)) {
                tags.put(key, half(value, place, first));
            }
        });
        tags.entrySet().removeIf(tag -> Objects.equals(tag.getValue(), route.get(tag.getKey())));
        return tags;
    }

    /** Returns the part of "Bus 5: A - B - A" up to B, or from there on. Other texts stay as they are. */
    private String half(String text, String place, boolean first) {
        String end = route.get("from");
        Matcher separator = PtV2Conversion.SEPARATOR.matcher(text);
        if (end == null || !separator.find()) {
            return text;
        }
        List<String> parts = List.of(PtV2Conversion.SEPARATOR.split(text));
        int start = parts.get(0).lastIndexOf(end);
        if (start < 0 || !parts.get(parts.size() - 1).startsWith(end)) {
            return text;
        }
        List<String> half = new ArrayList<>();
        int at = parts.subList(1, parts.size() - 1).indexOf(place) + 1;
        if (first) {
            half.addAll(parts.subList(0, Math.max(1, at)));
            half.add(place);
        } else {
            half.add(parts.get(0).substring(0, start) + place);
            half.addAll(parts.subList(at > 0 ? at + 1 : parts.size() - 1, parts.size()));
        }
        return String.join(separator.group(), half);
    }
}
