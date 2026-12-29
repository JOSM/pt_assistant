// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Makes a PTv2 route of an older one, which can have the stops of both directions. If wanted, it also makes the route
 * for the opposite direction, and puts both in a route_master.
 */
public final class PtV2Conversion {

    /** The role of a stop in an older route: for one direction only, or with a number behind it. */
    private static final Pattern OLD_ROLE = Pattern.compile("(?:(forward|backward)[_:])?(stop|platform)(?::\\d+)?((?:_entry|_exit)_only)?");
    private static final List<String> TAGS_OF_LINE = List.of("name", "ref", "operator", "network", "colour");

    /** What is between the places in a name such as "Bus 5: A - B - C". */
    static final Pattern SEPARATOR = Pattern.compile("\\s+[-\u2013\u2014]\\s+");

    private final Relation original;
    private final Relation route;
    private final BothDirections bySide;
    private Relation opposite;
    private Relation routeMaster;
    private Relation presentRouteMaster;
    private boolean flipRoute;
    private boolean flipOpposite = true;

    /**
     * Prepares the conversion; nothing changes in the data yet.
     *
     * @param original the route
     * @param prepare changes the members before the directions are split; it gets a copy of the route
     */
    public PtV2Conversion(Relation original, Consumer<Relation> prepare) {
        this.original = original;
        this.route = new Relation(original);
        RouteUtils.setPTRouteVersion(route, "2");
        prepare.accept(route);
        this.bySide = BothDirections.of(route).map(BothDirections::withMissingRoads).orElse(null);
    }

    /**
     * Returns the directions, if no roles tell them apart, but the side of the road does.
     *
     * @return the directions, or null
     */
    public BothDirections getBySide() {
        return bySide;
    }

    /**
     * Returns the route_master of a route.
     *
     * @param route a route
     * @return the first one, or null
     */
    public static Relation routeMasterOf(Relation route) {
        return route.getReferrers().stream().filter(p -> p instanceof Relation && p.hasTag("type", "route_master"))
            .map(Relation.class::cast).findFirst().orElse(null);
    }

    /**
     * Returns the route_master of the line of a route that is not in one: with the same ref, for the same mode, not of
     * another network or operator, and with a route that has a stop in common.
     *
     * @param route a route
     * @return the one with the most stops in common, or null
     */
    public static Relation routeMasterOfLine(Relation route) {
        DataSet ds = route.getDataSet();
        if (ds == null || !route.hasKey("ref")) {
            return null;
        }
        Set<OsmPrimitive> stops = stopsOf(route);
        Relation best = null;
        long most = 0;
        for (Relation master : ds.getRelations()) {
            if (!master.isUsable() || !master.hasTag("type", "route_master") || !master.hasTag("ref", route.get("ref"))
                    || Stream.of("network", "operator").anyMatch(key -> differs(master.get(key), route.get(key)))
                    || differs(master.get("route_master"), route.get("route"))) {
                continue;
            }
            long shared = master.getMemberPrimitives(Relation.class).stream().flatMap(r -> stopsOf(r).stream()).distinct()
                .filter(stops::contains).count();
            if (shared > most) {
                most = shared;
                best = master;
            }
        }
        return best;
    }

    private static boolean differs(String a, String b) {
        return a != null && b != null && !a.equals(b);
    }

    private static Set<OsmPrimitive> stopsOf(Relation route) {
        return route.getMembers().stream().filter(PTStop::isPTStop).map(RelationMember::getMember).collect(Collectors.toSet());
    }

    /**
     * Sets in which routes from and to change places, also in the name and the note.
     *
     * @param inRoute whether they do in the converted route; by default not
     * @param inOpposite whether the route for the opposite direction gets them the other way around than the converted
     *     route; by default it does
     */
    public void flip(boolean inRoute, boolean inOpposite) {
        flipRoute = inRoute;
        flipOpposite = inOpposite;
    }

    /**
     * Splits the directions.
     *
     * @param withOpposite whether to make a route for the opposite direction
     * @param withRouteMaster whether both go in the route_master of the line, which is made if there is none
     * @param finish sorts the members of a route; it gets the converted route and the new one
     */
    public void split(boolean withOpposite, boolean withRouteMaster, Consumer<Relation> finish) {
        List<RelationMember> all = route.getMembers();
        if (flipRoute) {
            flipped(route).forEach(route::put);
        }
        route.setMembers(bySide != null ? bySide.members(1) : direction(all, "backward"));
        finish.accept(route);
        if (!withOpposite) {
            return;
        }
        opposite = new Relation(route);
        opposite.clearOsmMetadata();
        if (flipOpposite) {
            flipped(route).forEach(opposite::put);
        }
        opposite.setMembers(bySide != null ? bySide.members(-1) : reversed(direction(all, "forward")));
        finish.accept(opposite);
        if (withRouteMaster) {
            addToRouteMaster();
        }
    }

    /**
     * Keeps a round trip as one route: its stops and ways stay in their order, and the stops get the roles of PTv2.
     *
     * @param trip the round trip
     * @param finish gets the converted route
     */
    public void keep(RoundTrip trip, Consumer<Relation> finish) {
        route.setMembers(withRoles(trip.members()));
        finish.accept(route);
    }

    /**
     * Splits a round trip where it turns: the converted route goes there, the new one goes on from there.
     *
     * @param trip the round trip
     * @param turn the number of the stop where it is split, as in {@link RoundTrip#stops()}
     * @param withRouteMaster whether both go in the route_master of the line, which is made if there is none
     * @param finish gets the converted route and the new one
     */
    public void split(RoundTrip trip, int turn, boolean withRouteMaster, Consumer<Relation> finish) {
        opposite = new Relation(route);
        opposite.clearOsmMetadata();
        trip.tags(turn, true).forEach(route::put);
        trip.tags(turn, false).forEach(opposite::put);
        route.setMembers(withRoles(trip.members(turn, true)));
        opposite.setMembers(withRoles(trip.members(turn, false)));
        finish.accept(route);
        finish.accept(opposite);
        if (withRouteMaster) {
            addToRouteMaster();
        }
    }

    private static List<RelationMember> withRoles(List<RelationMember> members) {
        return members.stream().map(m -> {
            String role = PTStop.isPTStopPosition(m) ? "stop" : PTStop.isPTPlatform(m) ? "platform" : "";
            return m.getRole().startsWith(role) ? m : new RelationMember(role, m.getMember());
        }).toList();
    }

    private void addToRouteMaster() {
        presentRouteMaster = routeMasterOf(original);
        boolean isMember = presentRouteMaster != null;
        if (!isMember) {
            presentRouteMaster = routeMasterOfLine(original);
        }
        routeMaster = presentRouteMaster == null ? new Relation() : new Relation(presentRouteMaster);
        if (presentRouteMaster == null) {
            routeMaster.put("type", "route_master");
            routeMaster.put("route_master", original.get("route"));
            TAGS_OF_LINE.stream().filter(original::hasKey).forEach(key -> routeMaster.put(key, original.get(key)));
        }
        if (!isMember) {
            routeMaster.addMember(new RelationMember("", original));
        }
        routeMaster.addMember(new RelationMember("", opposite));
    }

    /**
     * Returns the tags that change if a route goes the other way: from and to, the order in via, and the names, the
     * description and the note if they have both ends in them.
     *
     * @param route a route
     * @return the new values; empty if the route does not have both from and to
     */
    public static Map<String, String> flipped(Relation route) {
        String from = route.get("from");
        String to = route.get("to");
        Map<String, String> tags = new LinkedHashMap<>();
        if (from == null || to == null) {
            return tags;
        }
        tags.put("from", to);
        tags.put("to", from);
        route.getKeys().forEach((key, value) -> {
            if ("via".equals(key)) {
                tags.put(key, reversed(value, ";"));
            } else if ("name".equals(key) || key.startsWith("name:") || "note".equals(key) || "description".equals(key)) {
                tags.put(key, swapped(value, from, to));
            }
        });
        tags.entrySet().removeIf(tag -> tag.getValue().equals(route.get(tag.getKey())));
        return tags;
    }

    /**
     * Returns a text with from and to in each other's place, and what is between them in the opposite order. It stays
     * as it is if it does not have each of them once. In "Place (Stop)" the place alone is enough.
     */
    static String swapped(String text, String from, String to) {
        String start = text.contains(from) ? from : from.replaceFirst("\\s*\\(.*", "");
        String end = text.contains(to) ? to : to.replaceFirst("\\s*\\(.*", "");
        int first = text.indexOf(start);
        int last = text.lastIndexOf(end);
        if (start.isEmpty() || end.isEmpty() || first < 0 || last < first + start.length()
                || text.lastIndexOf(start) != first || text.indexOf(end) != last) {
            return text;
        }
        String between = text.substring(first + start.length(), last);
        Matcher separator = SEPARATOR.matcher(between);
        return text.substring(0, first) + end + (separator.find() ? reversed(between, separator.group()) : between) + start
            + text.substring(last + end.length());
    }

    private static String reversed(String list, String separator) {
        List<String> parts = new ArrayList<>(List.of(list.split(Pattern.quote(separator), -1)));
        Collections.reverse(parts);
        return String.join(separator, parts);
    }

    /**
     * Returns the members without the stops for one direction; the others get the roles of PTv2.
     *
     * @param members the members of an older route
     * @param without the direction to leave out: forward or backward
     */
    static List<RelationMember> direction(List<RelationMember> members, String without) {
        List<RelationMember> out = new ArrayList<>();
        for (RelationMember member : members) {
            Matcher role = OLD_ROLE.matcher(member.getRole());
            if (!role.matches()) {
                out.add(member);
            } else if (!without.equals(role.group(1))) {
                out.add(new RelationMember(role.group(2) + (role.group(3) == null ? "" : role.group(3)), member.getMember()));
            }
        }
        return out;
    }

    /**
     * Returns whether a role tells for which direction a stop is.
     *
     * @param role the role of a member
     * @return true for roles such as backward_stop
     */
    static boolean isForOneDirection(String role) {
        Matcher matcher = OLD_ROLE.matcher(role);
        return matcher.matches() && matcher.group(1) != null;
    }

    /** Returns the stops in the opposite order, each with its stop_position first, and then the other members. */
    static List<RelationMember> reversed(List<RelationMember> members) {
        Relation all = new Relation();
        all.setMembers(members);
        List<PTStop> stops = new ArrayList<>(new PTRouteDataManager(all).getPTStops());
        Collections.reverse(stops);
        List<RelationMember> out = new ArrayList<>();
        for (PTStop stop : stops) {
            if (stop.getStopPositionRM() != null) {
                out.add(stop.getStopPositionRM());
            }
            if (stop.getPlatformRM() != null) {
                out.add(stop.getPlatformRM());
            }
        }
        List<RelationMember> others = new ArrayList<>(members.stream().filter(m -> !PTStop.isPTStop(m)).toList());
        Collections.reverse(others);
        out.addAll(others);
        return out;
    }

    /**
     * Returns the command for all changes, so they are undone in one step.
     *
     * @return the command
     */
    public Command command() {
        DataSet ds = original.getDataSet();
        List<Command> commands = new ArrayList<>();
        commands.add(new ChangeCommand(original, route));
        if (opposite != null) {
            commands.add(new AddCommand(ds, opposite));
        }
        if (presentRouteMaster != null) {
            commands.add(new ChangeCommand(presentRouteMaster, routeMaster));
        } else if (routeMaster != null) {
            commands.add(new AddCommand(ds, routeMaster));
        }
        return new SequenceCommand(tr("Convert to PTv2"), commands);
    }

    /**
     * Returns the route for the opposite direction.
     *
     * @return the route, or null if there is none
     */
    public Relation getOpposite() {
        return opposite;
    }
}
