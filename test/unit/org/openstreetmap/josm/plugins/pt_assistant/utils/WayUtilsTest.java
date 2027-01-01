package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.User;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.TestUtil;

class WayUtilsTest {
    private final Map<Long, Node> NODES = new HashMap<>();


    @Test
    void testIsTouchingOtherWay() throws NoSuchMethodException, IllegalAccessException, InvocationTargetException {
        final Way WAY1 = createWay(1, 1, 2, 3, 4);
        final Way WAY2 = createWay(2, 4, 5, 6, 1);
        final Way WAY3 = createWay(3, 1, 7, 8, 9);
        final Way WAY4 = createWay(4, 4, 10, 11);
        final Way WAY5 = createWay(5, 12, 13, 14, 15, 4);
        final Way WAY6 = createWay(6, 16, 2, 3, 17);
        final Way WAY7 = createWay(7);
        final Way WAY8 = createWay(8, 1);
        final Way WAY9 = createWay(9, 18);

        // if one parameter is null → false
        assertFalse(WayUtils.isTouchingOtherWay(null, null));
        assertFalse(WayUtils.isTouchingOtherWay(null, WAY1));
        assertFalse(WayUtils.isTouchingOtherWay(WAY1, null));

        // both endnodes match → true
        assertTrue(WayUtils.isTouchingOtherWay(WAY1, WAY1));
        assertTrue(WayUtils.isTouchingOtherWay(WAY1, WAY2));
        assertTrue(WayUtils.isTouchingOtherWay(WAY2, WAY1));
        assertTrue(WayUtils.isTouchingOtherWay(WAY1, WAY3));
        assertTrue(WayUtils.isTouchingOtherWay(WAY3, WAY1));
        assertTrue(WayUtils.isTouchingOtherWay(WAY1, WAY4));
        assertTrue(WayUtils.isTouchingOtherWay(WAY4, WAY1));
        assertTrue(WayUtils.isTouchingOtherWay(WAY1, WAY5));
        assertTrue(WayUtils.isTouchingOtherWay(WAY5, WAY1));

        // only middle nodes match → false
        assertFalse(WayUtils.isTouchingOtherWay(WAY1, WAY6));
        assertFalse(WayUtils.isTouchingOtherWay(WAY6, WAY1));

        // empty way → false
        assertFalse(WayUtils.isTouchingOtherWay(WAY1, WAY7));
        assertFalse(WayUtils.isTouchingOtherWay(WAY7, WAY1));
        assertFalse(WayUtils.isTouchingOtherWay(WAY7, WAY7));

        // one-node-way → true, if end node
        assertTrue(WayUtils.isTouchingOtherWay(WAY1, WAY8));
        assertTrue(WayUtils.isTouchingOtherWay(WAY8, WAY1));
        assertFalse(WayUtils.isTouchingOtherWay(WAY1, WAY9));
        assertFalse(WayUtils.isTouchingOtherWay(WAY9, WAY1));

    }

    private Way createWay(final long wayId, final long... nodeIds) throws NoSuchMethodException, InvocationTargetException, IllegalAccessException {
        final Way w = new Way(wayId);
        w.setNodes(LongStream.of(nodeIds).mapToObj(nodeId -> {
            final Node nodeFromCache = NODES.get(nodeId);
            if (nodeFromCache != null) {
                return nodeFromCache;
            } else {
                final Node newNode = new Node(nodeId);
                newNode.setChangesetId((int) nodeId);
                newNode.setUser(User.createOsmUser(nodeId, "User" + nodeId));
                newNode.setInstant(Instant.now());
                newNode.setCoor(new LatLon(nodeId, nodeId));
                NODES.put(nodeId, newNode);
                return newNode;
            }
        }).collect(Collectors.toList()));
        TestUtil.invokeHiddenMethod(w, OsmPrimitive.class, "setIncomplete", void.class, new Class<?>[]{ boolean.class }, false);
        return w;
    }

    @Test
    void testIsSuitableForBusesHandlesAccessNoAndBusOrPsvOverrides() {
        Way pedestrianBusYes = new Way();
        pedestrianBusYes.put("highway", "pedestrian");
        pedestrianBusYes.put("access", "no");
        pedestrianBusYes.put("bus", "yes");
        assertTrue(WayUtils.isSuitableForBuses(pedestrianBusYes));
        assertTrue(RouteUtils.isWaySuitableForBuses(pedestrianBusYes));

        Way footwayPsvYes = new Way();
        footwayPsvYes.put("highway", "footway");
        footwayPsvYes.put("access", "no");
        footwayPsvYes.put("psv", "yes");
        assertTrue(WayUtils.isSuitableForBuses(footwayPsvYes));

        Way residentialAccessNo = new Way();
        residentialAccessNo.put("highway", "residential");
        residentialAccessNo.put("access", "no");
        assertFalse(WayUtils.isSuitableForBuses(residentialAccessNo));
    }

    @Test
    void testAccessNoWithMotorVehicleAllowedIsSuitableForBusesUnlessTheyAreExcluded() {
        Way road = new Way();
        road.put("highway", "residential");
        road.put("access", "no");
        road.put("motor_vehicle", "yes");
        assertTrue(WayUtils.isSuitableForBuses(road), "a bus is a motor vehicle");

        road.put("bus", "no");
        assertFalse(WayUtils.isSuitableForBuses(road), "bus=no is more specific");
        road.remove("bus");
        road.put("psv", "no");
        assertFalse(WayUtils.isSuitableForBuses(road), "psv=no is more specific");
        road.remove("psv");

        road.put("motor_vehicle", "private");
        assertFalse(WayUtils.isSuitableForBuses(road));
        road.put("motor_vehicle", "no");
        assertFalse(WayUtils.isSuitableForBuses(road));

        road.put("motor_vehicle", "yes");
        road.put("highway", "footway");
        assertFalse(WayUtils.isSuitableForBuses(road), "only the access is lifted, the road type still counts");
    }

    @Test
    void testIsSuitableForBusesHandlesDirectionalAndNonNoBusOrPsvValues() {
        Way busBackwardPermissive = new Way();
        busBackwardPermissive.put("highway", "pedestrian");
        busBackwardPermissive.put("bus:backward", "permissive");
        assertTrue(WayUtils.isSuitableForBuses(busBackwardPermissive));

        Way busForwardDestination = new Way();
        busForwardDestination.put("highway", "footway");
        busForwardDestination.put("bus:forward", "destination");
        assertTrue(WayUtils.isSuitableForBuses(busForwardDestination));

        Way psvBackwardYes = new Way();
        psvBackwardYes.put("highway", "track");
        psvBackwardYes.put("psv:backward", "yes");
        assertTrue(WayUtils.isSuitableForBuses(psvBackwardYes));

        Way busNoOnly = new Way();
        busNoOnly.put("highway", "pedestrian");
        busNoOnly.put("bus:backward", "no");
        assertFalse(WayUtils.isSuitableForBuses(busNoOnly));
    }

    @Test
    void testBuswayTrackIsSuitableForAllPsvVehicles() {
        Way buswayTrack = new Way();
        buswayTrack.put("highway", "pedestrian");
        buswayTrack.put("access", "no");
        buswayTrack.put("busway", "track");
        assertTrue(WayUtils.isSuitableForBuses(buswayTrack));
        assertTrue(RouteUtils.isWaySuitableForBuses(buswayTrack));
        assertTrue(RouteUtils.isWaySuitableForPublicTransport(buswayTrack));

        Way buswayTrackOneway = new Way();
        buswayTrackOneway.put("highway", "residential");
        buswayTrackOneway.put("oneway", "yes");
        buswayTrackOneway.put("busway", "track");
        org.junit.jupiter.api.Assertions.assertEquals(1, RouteUtils.isOnewayForPublicTransport(buswayTrackOneway),
            "only opposite_track says that buses go against the traffic");

        Way buswayNone = new Way();
        buswayNone.put("highway", "pedestrian");
        buswayNone.put("busway", "no");
        assertFalse(WayUtils.isSuitableForBuses(buswayNone));
    }

    @Test
    void testBuswayOnlyCountsAsALaneOrATrackOnARoadThatBusesMayUse() {
        Way separate = new Way();
        separate.put("highway", "pedestrian");
        separate.put("busway", "separate");
        assertFalse(WayUtils.isSuitableForBuses(separate), "the bus goes on the other way");

        Way noHighway = new Way();
        noHighway.put("busway", "lane");
        assertFalse(WayUtils.isSuitableForBuses(noHighway));

        Way forbidden = new Way();
        forbidden.put("highway", "footway");
        forbidden.put("busway", "lane");
        forbidden.put("bus", "no");
        assertFalse(WayUtils.isSuitableForBuses(forbidden));
    }

    @Test
    void testExplicitOnewayForBusesBeatsABuswayLaneOrTrack() {
        Way plain = new Way();
        plain.put("highway", "residential");
        plain.put("oneway", "yes");
        plain.put("busway", "track");
        plain.put("oneway:bus", "yes");
        org.junit.jupiter.api.Assertions.assertEquals(1, RouteUtils.isOnewayForPublicTransport(plain));
        plain.put("busway:both", "lane");
        plain.remove("busway");
        org.junit.jupiter.api.Assertions.assertEquals(1, RouteUtils.isOnewayForPublicTransport(plain));

        Way contraflow = new Way();
        contraflow.put("highway", "residential");
        contraflow.put("oneway", "yes");
        contraflow.put("busway", "opposite_track");
        contraflow.put("oneway:bus", "yes");
        org.junit.jupiter.api.Assertions.assertEquals(0, RouteUtils.isOnewayForPublicTransport(contraflow),
            "a way against the traffic is still an exemption");
    }

    private static Way way(String... tags) {
        Way way = new Way();
        for (int i = 0; i < tags.length; i += 2) {
            way.put(tags[i], tags[i + 1]);
        }
        return way;
    }

    private static Relation route(String mode) {
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", mode);
        return route;
    }

    @Test
    void testABusLaneWithTheTrafficDoesNotLiftAOneway() {
        for (String key : new String[] {"busway", "busway:left", "busway:right", "busway:both"}) {
            assertEquals(1, RouteUtils.isOnewayForPublicTransport(way("highway", "primary", "oneway", "yes", key, "lane")));
            assertEquals(0, RouteUtils.isOnewayForPublicTransport(
                way("highway", "primary", "oneway", "yes", key, "opposite_lane")));
            assertEquals(1, RouteUtils.isOnewayForPublicTransport(way("highway", "primary", "oneway", "yes", key, "track")));
        }
    }

    @Test
    void testTheMostSpecificOnewayTagCounts() {
        Way onlyForBuses = way("highway", "primary", "oneway:bus", "yes");
        assertEquals(1, RouteUtils.isOnewayForPublicTransport(onlyForBuses));
        assertEquals(0, RouteUtils.isOnewayForPublicTransport(onlyForBuses, route("tram")));
        Way bothTags = way("highway", "primary", "oneway", "yes", "oneway:psv", "no", "oneway:bus", "yes");
        assertEquals(1, RouteUtils.isOnewayForPublicTransport(bothTags, route("bus")));
        assertEquals(0, RouteUtils.isOnewayForPublicTransport(bothTags, route("share_taxi")));
        Way against = way("highway", "primary", "oneway", "yes", "oneway:bus", "-1");
        assertEquals(-1, RouteUtils.isOnewayForPublicTransport(against, route("coach")));
        assertEquals(1, RouteUtils.isOnewayForPublicTransport(way("highway", "primary", "oneway:motor_vehicle", "yes")));
    }

    @Test
    void testARoadThatForbidsBusesIsNotSuitable() {
        assertFalse(WayUtils.isSuitableForBuses(way("highway", "residential", "bus", "no")));
        assertFalse(WayUtils.isSuitableForBuses(way("highway", "residential", "psv", "no")));
        assertFalse(WayUtils.isSuitableForBuses(way("highway", "residential", "psv", "yes", "bus", "no")));
        assertTrue(WayUtils.isSuitableForBuses(way("highway", "residential", "psv", "no", "bus", "yes")));
        assertFalse(WayUtils.isSuitableForBuses(way("highway", "footway", "cycleway", "shared_lane")));
        assertTrue(WayUtils.isSuitableForBuses(way("highway", "residential", "cycleway", "shared_lane")));
    }
}
