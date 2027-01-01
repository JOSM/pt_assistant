// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.marktr;
import static org.openstreetmap.josm.tools.I18n.tr;
import static org.openstreetmap.josm.tools.I18n.trn;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import org.openstreetmap.josm.command.ChangeMembersCommand;
import org.openstreetmap.josm.command.ChangePropertyCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;
import org.openstreetmap.josm.plugins.pt_assistant.data.StopRoles;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GeometryUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PlaceNames;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

/**
 * Finds the tags and roles that PTv2 asks for and a route lacks: its version, its ends, whether it is a round trip, and
 * ways without a role.
 */
final class PtV2TagChecker {

    /** The key that tells how a route is mapped. */
    private static final String VERSION = "public_transport:version";
    /** The key that tells whether a route ends where it starts. */
    private static final String ROUNDTRIP = "roundtrip";
    /** With fewer stops than this, a route that ends where it starts says nothing. */
    private static final int STOPS_OF_A_ROUND_TRIP = 3;
    /** Two stops with the same name this close are one stop, in metres. */
    private static final double SAME_STOP_METRES = 200;

    /** Only has static methods. */
    private PtV2TagChecker() {
    }

    /**
     * Finds a route without a version: nearly all checks are left out for it.
     *
     * @param test the test that reports the error
     * @param route a route whose members are downloaded
     * @return a warning if the route is mapped as in version 2, information if not; empty if it has a version
     */
    static List<TestError> checkVersion(Test test, Relation route) {
        if (!RouteUtils.isPTRoute(route) || !route.hasTag("type", "route") || route.hasKey(VERSION)
                || route.hasTag("bus", "on_demand")) {
            return List.of();
        }
        String description = tr("Without this tag, most checks are left out");
        if (!isMappedForVersionTwo(test, route)) {
            return List.of(TestError.builder(test, Severity.OTHER, PTAssistantValidatorTest.ERROR_CODE_NO_VERSION)
                .message(tr("PT: The route has no public_transport:version"), description)
                .primitives(route).build());
        }
        return List.of(TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_NO_VERSION)
            .message(tr("PT: The route looks like version 2, but has no public_transport:version=2"), description)
            .primitives(route).fix(() -> new ChangePropertyCommand(route, VERSION, "2")).build());
    }

    /**
     * Returns whether the stops come first, all roles are ones of PTv2, and the ways are in order without a gap.
     *
     * @param test the test that checks
     * @param route the route
     * @return whether it is mapped as in version 2
     */
    private static boolean isMappedForVersionTwo(Test test, Relation route) {
        int stops = 0;
        boolean waysBegan = false;
        for (RelationMember member : route.getMembers()) {
            if (StopRoles.kindOf(member) != null) {
                if (waysBegan || !member.getRole().matches("(stop|platform)(_entry_only|_exit_only)?")) {
                    return false;
                }
                stops++;
            } else if (RouteUtils.isPTWay(member) && isRoleOfWay(member.getRole())) {
                waysBegan = true;
            } else {
                return false;
            }
        }
        if (stops < 2 || !waysBegan) {
            return false;
        }
        RouteChecker checker = new RouteChecker(route, test);
        checker.performSortingTest();
        return !checker.getHasGap();
    }

    /**
     * Returns whether a way can have the role in version 2.
     *
     * @param role the role
     * @return whether it can
     */
    private static boolean isRoleOfWay(String role) {
        return role.isEmpty() || "hail_and_ride".equals(role);
    }

    /**
     * Finds the ways with a role that PTv2 does not have, such as forward. The fix takes the roles away.
     *
     * @param test the test that reports the error
     * @param route a PTv2 route
     * @return one error for all those ways, or none
     */
    static List<TestError> checkWayRoles(Test test, Relation route) {
        List<OsmPrimitive> ways = route.getMembers().stream().filter(PtV2TagChecker::hasNeedlessRole)
            .map(RelationMember::getMember).distinct().toList();
        return ways.isEmpty() ? List.of() : List.of(
            TestError.builder(test, Severity.WARNING, PTAssistantValidatorTest.ERROR_CODE_WAY_ROLES)
                .message(tr("PT: Ways of the route have a role"),
                    trn("{0} way: in version 2, the order of the ways tells the direction",
                        "{0} ways: in version 2, the order of the ways tells the direction", ways.size(), ways.size()))
                .primitives(route).highlight(ways).fix(() -> removeRoles(route)).build());
    }

    /**
     * Returns whether it is a way with a role; one with the role of a stop can be a platform that lacks its tags.
     *
     * @param member a member of a route
     * @return whether the role can go
     */
    private static boolean hasNeedlessRole(RelationMember member) {
        String role = member.getRole();
        return member.isWay() && StopRoles.kindOf(member) == null && !isRoleOfWay(role)
            && !role.startsWith("platform") && !role.startsWith("stop");
    }

    /**
     * Takes the needless roles of the ways away.
     *
     * @param route the route
     * @return the command
     */
    private static Command removeRoles(Relation route) {
        return new ChangeMembersCommand(route, route.getMembers().stream()
            .map(m -> hasNeedlessRole(m) ? new RelationMember("", m.getMember()) : m).toList());
    }

    /**
     * Finds what a route does not say about its ends, for information: from and to, and whether it is a round trip.
     *
     * @param test the test that reports the errors
     * @param route a PTv2 route
     * @return the errors
     */
    static List<TestError> checkEnds(Test test, Relation route) {
        List<TestError> errors = new ArrayList<>();
        List<String> lacking = Stream.of("from", "to").filter(key -> !route.hasKey(key)).toList();
        if (!lacking.isEmpty()) {
            errors.add(TestError.builder(test, Severity.OTHER, PTAssistantValidatorTest.ERROR_CODE_NO_FROM_TO)
                .message(tr("PT: The route does not say where it starts or ends"), marktr("Missing tags: {0}"),
                    String.join(", ", lacking))
                .primitives(route).build());
        }
        checkRoundTrip(test, route, errors);
        return errors;
    }

    /**
     * Compares the roundtrip tag with the first and the last stop.
     *
     * @param test the test that reports the errors
     * @param route the route
     * @param errors where the errors are put
     */
    private static void checkRoundTrip(Test test, Relation route, List<TestError> errors) {
        PTRouteDataManager manager = new PTRouteDataManager(route);
        if (manager.getPTStopCount() < STOPS_OF_A_ROUND_TRIP) {
            return;
        }
        OsmPrimitive first = object(manager.getFirstStop());
        OsmPrimitive last = object(manager.getLastStop());
        LatLon start = GeometryUtils.primitiveCenter(first);
        LatLon end = GeometryUtils.primitiveCenter(last);
        if (start == null || end == null) {
            return;
        }
        boolean near = start.greatCircleDistance(end) <= SAME_STOP_METRES;
        boolean sameName = PlaceNames.of(first).anyMatch(a -> PlaceNames.of(last).anyMatch(a::equalsIgnoreCase));
        TestError.Builder builder = TestError.builder(test, Severity.OTHER, PTAssistantValidatorTest.ERROR_CODE_ROUNDTRIP)
            .primitives(route).highlight(first == last ? List.of(first) : List.of(first, last));
        if (!route.hasKey(ROUNDTRIP) && (first == last || (near && sameName))) {
            errors.add(builder.message(tr("PT: The route ends where it starts, but has no roundtrip=yes"))
                .fix(() -> new ChangePropertyCommand(route, ROUNDTRIP, "yes")).build());
        } else if (route.hasTag(ROUNDTRIP, "yes") && !near) {
            errors.add(builder.message(tr("PT: The route has roundtrip=yes, but does not end where it starts")).build());
        }
    }

    /**
     * Returns the object that stands for a stop: its platform if it has one.
     *
     * @param stop the stop
     * @return the object
     */
    private static OsmPrimitive object(PTStop stop) {
        return stop.getPlatform() != null ? stop.getPlatform() : stop.getStopPosition();
    }
}
