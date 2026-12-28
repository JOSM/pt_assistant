// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.data;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.osm.DataSet;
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

    private final Relation original;
    private final Relation route;
    private final BothDirections bySide;
    private Relation opposite;
    private Relation routeMaster;
    private boolean newRouteMaster;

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
        this.bySide = BothDirections.of(route).orElse(null);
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
     * Splits the directions.
     *
     * @param withOpposite whether to make a route for the opposite direction
     * @param withRouteMaster whether that one goes in the route_master, which is made if there is none
     * @param finish sorts the members of a route; it gets the converted route and the new one
     */
    public void split(boolean withOpposite, boolean withRouteMaster, Consumer<Relation> finish) {
        List<RelationMember> all = route.getMembers();
        route.setMembers(bySide != null ? bySide.members(1) : direction(all, "backward"));
        finish.accept(route);
        if (!withOpposite) {
            return;
        }
        opposite = new Relation(route);
        opposite.clearOsmMetadata();
        opposite.put("from", route.get("to"));
        opposite.put("to", route.get("from"));
        opposite.put("name", swapped(route.get("name"), route.get("from"), route.get("to")));
        opposite.setMembers(bySide != null ? bySide.members(-1) : reversed(direction(all, "forward")));
        finish.accept(opposite);
        if (withRouteMaster) {
            Relation present = routeMasterOf(original);
            newRouteMaster = present == null;
            routeMaster = newRouteMaster ? new Relation() : new Relation(present);
            if (newRouteMaster) {
                routeMaster.put("type", "route_master");
                routeMaster.put("route_master", original.get("route"));
                TAGS_OF_LINE.stream().filter(original::hasKey).forEach(key -> routeMaster.put(key, original.get(key)));
                routeMaster.addMember(new RelationMember("", original));
            }
            routeMaster.addMember(new RelationMember("", opposite));
        }
    }

    /** Returns the name with from and to in each other's place, or as it is if it does not have each of them once. */
    static String swapped(String name, String from, String to) {
        if (name == null || from == null || to == null || from.isEmpty() || to.isEmpty()) {
            return name;
        }
        int start = name.indexOf(from);
        int end = name.lastIndexOf(to);
        if (start < 0 || end < start + from.length() || name.lastIndexOf(from) != start || name.indexOf(to) != end) {
            return name;
        }
        return name.substring(0, start) + to + name.substring(start + from.length(), end) + from
            + name.substring(end + to.length());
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
        if (newRouteMaster) {
            commands.add(new AddCommand(ds, routeMaster));
        } else if (routeMaster != null) {
            commands.add(new ChangeCommand(routeMasterOf(original), routeMaster));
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
