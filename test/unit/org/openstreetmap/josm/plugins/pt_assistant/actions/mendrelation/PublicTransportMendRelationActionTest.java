// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;

class PublicTransportMendRelationActionTest {
    @Test
    void continuesFromOptionBAtAnInteriorJunctionOnADownloadedOneWay() {
        Node entry = new Node(new LatLon(50.8884127, 4.7042645));
        Node before = new Node(new LatLon(50.8884305, 4.7042065));
        Node between = new Node(new LatLon(50.8883445, 4.7044867));
        Node after = new Node(new LatLon(50.8882219, 4.7047958));
        Way downloaded = new Way();
        downloaded.setNodes(List.of(before, entry, between, after));
        downloaded.put("highway", "tertiary");
        downloaded.put("oneway", "yes");
        Way target = new Way();
        target.setNodes(List.of(after, new Node(new LatLon(50.8881, 4.7049))));
        Relation bus = new Relation();
        bus.put("route", "bus");

        assertTrue(PublicTransportMendRelationAction.frontierBounds(entry).contains(between.getCoor()));
        List<Way> pieces = PublicTransportMendRelationAction.previewPieces(downloaded, entry, target);
        assertEquals(2, pieces.size());
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(bus, pieces.get(0), entry));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(bus, pieces.get(1), entry));
        assertEquals(List.of(entry, between, after), pieces.get(1).getNodes());
        assertEquals(List.of(before, entry, between, after), downloaded.getNodes());
    }

    @Test
    void splitsWay242667072AtInteriorJunctionWith1428111193InManaguaRuta6() throws Exception {
        org.openstreetmap.josm.spi.preferences.Config.setPreferencesInstance(
            new org.openstreetmap.josm.data.Preferences());
        org.openstreetmap.josm.data.projection.ProjectionRegistry.setProjection(
            org.openstreetmap.josm.data.projection.Projections.getProjectionByCode("EPSG:3857"));
        org.openstreetmap.josm.data.osm.DataSet ds;
        try (java.io.InputStream in = java.nio.file.Files.newInputStream(
                java.nio.file.Path.of("test/data/routing-helper-managua-ruta-6.osm"))) {
            ds = org.openstreetmap.josm.io.OsmReader.parseDataSet(in, null);
        }
        Way w1428111193 = (Way) ds.getPrimitiveById(1428111193L, org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY);
        Way w242667072 = (Way) ds.getPrimitiveById(242667072L, org.openstreetmap.josm.data.osm.OsmPrimitiveType.WAY);
        Node junction = (Node) ds.getPrimitiveById(13129240188L, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        Node stopNode = (Node) ds.getPrimitiveById(2523942646L, org.openstreetmap.josm.data.osm.OsmPrimitiveType.NODE);
        org.junit.jupiter.api.Assertions.assertNotNull(w1428111193);
        org.junit.jupiter.api.Assertions.assertNotNull(w242667072);
        org.junit.jupiter.api.Assertions.assertNotNull(junction);
        org.junit.jupiter.api.Assertions.assertNotNull(stopNode);
        org.junit.jupiter.api.Assertions.assertTrue(w1428111193.containsNode(junction));
        org.junit.jupiter.api.Assertions.assertFalse(w1428111193.isFirstLastNode(junction));
        org.junit.jupiter.api.Assertions.assertTrue(w242667072.containsNode(junction));
        org.junit.jupiter.api.Assertions.assertFalse(w242667072.isFirstLastNode(junction));

        // w242667072 has junction 13129240188 as an interior node, so previewPieces splits it into 2 pieces.
        List<Way> pieces = PublicTransportMendRelationAction.previewPieces(w242667072, junction, w1428111193);
        assertEquals(2, pieces.size());
        assertEquals(junction, pieces.get(1).firstNode());
    }

    @Test
    void checksTravelDirectionOnlyWhenTheWayHasARestriction() {
        Relation route = new Relation();
        route.put("route", "bus");
        Node first = new Node();
        Node last = new Node();
        Way way = new Way();
        way.setNodes(List.of(first, last));

        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, first));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));

        way.put("oneway", "yes");
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, first));
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));

        way.put("oneway:bus", "no");
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));

        way.remove("oneway:bus");
        way.put("oneway", "-1");
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, first));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));
    }

    @Test
    void doesNotFlagWaysWithoutOnewayEvenWhenTraversedInReverse() {
        Relation busRoute = new Relation();
        busRoute.put("route", "bus");
        Node first = new Node();
        Node middle = new Node();
        Node last = new Node();

        Way residential = new Way();
        residential.setNodes(List.of(first, middle, last));
        residential.put("highway", "residential");

        assertEquals(0, RouteUtils.isOnewayForPublicTransport(residential));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, residential, first));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, residential, last));

        residential.put("oneway", "no");
        assertEquals(0, RouteUtils.isOnewayForPublicTransport(residential));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, residential, first));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, residential, last));

        assertEquals(0, RouteUtils.isOnewayForBicycles(residential));
    }

    @Test
    void handlesOnewayExemptionsAndImpliedOnewaysWithoutFalsePositives() {
        Relation busRoute = new Relation();
        busRoute.put("route", "bus");
        Node first = new Node();
        Node last = new Node();

        for (String[] exemption : List.of(
                new String[] { "oneway:bus", "no" },
                new String[] { "oneway:psv", "no" },
                new String[] { "busway", "lane" },
                new String[] { "busway", "opposite_lane" },
                new String[] { "busway:left", "lane" },
                new String[] { "busway:right", "lane" })) {
            Way way = new Way();
            way.setNodes(List.of(first, last));
            way.put("highway", "tertiary");
            way.put("oneway", "yes");
            way.put(exemption[0], exemption[1]);

            assertEquals(0, RouteUtils.isOnewayForPublicTransport(way));
            assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, way, first));
            assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, way, last));
        }

        Way motorway = new Way();
        motorway.setNodes(List.of(first, last));
        motorway.put("highway", "motorway");
        assertEquals(1, RouteUtils.isOnewayForPublicTransport(motorway));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, motorway, first));
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, motorway, last));

        motorway.put("oneway", "no");
        assertEquals(0, RouteUtils.isOnewayForPublicTransport(motorway));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, motorway, last));

        Way roundabout = new Way();
        roundabout.setNodes(List.of(first, last));
        roundabout.put("junction", "roundabout");
        assertEquals(1, RouteUtils.isOnewayForPublicTransport(roundabout));
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, roundabout, first));
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, roundabout, last));

        Way busOnlyOneway = new Way();
        busOnlyOneway.setNodes(List.of(first, last));
        busOnlyOneway.put("highway", "unclassified");
        busOnlyOneway.put("oneway:bus", "yes");
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, busOnlyOneway, first));
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(busRoute, busOnlyOneway, last));
    }

    @Test
    void checksBicycleOnewayTagsWithoutFalsePositives() {
        Node first = new Node();
        Node last = new Node();
        Way way = new Way();
        way.setNodes(List.of(first, last));
        way.put("highway", "residential");

        assertEquals(0, RouteUtils.isOnewayForBicycles(way));

        way.put("oneway", "yes");
        assertEquals(1, RouteUtils.isOnewayForBicycles(way));

        way.put("oneway:bicycle", "no");
        assertEquals(0, RouteUtils.isOnewayForBicycles(way));

        way.remove("oneway:bicycle");
        way.put("cycleway", "opposite_lane");
        assertEquals(0, RouteUtils.isOnewayForBicycles(way));

        way.remove("cycleway");
        way.put("oneway", "-1");
        assertEquals(-1, RouteUtils.isOnewayForBicycles(way));
    }

    @Test
    void psvEncompassesBusTrolleybusAndTramInRestrictionsAndOneway() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.0, 4.0));
        Node via = new Node(new LatLon(50.0005, 4.0));
        Node b = new Node(new LatLon(50.0005, 4.0005));
        Way from = new Way();
        from.setNodes(List.of(a, via));
        Way to = new Way();
        to.setNodes(List.of(via, b));
        Relation restriction = new Relation();
        restriction.put("type", "restriction");
        restriction.put("restriction", "no_left_turn");
        restriction.put("except", "bicycle; psv");
        restriction.addMember(new RelationMember("from", from));
        restriction.addMember(new RelationMember("via", via));
        restriction.addMember(new RelationMember("to", to));
        data.addPrimitive(a);
        data.addPrimitive(via);
        data.addPrimitive(b);
        data.addPrimitive(from);
        data.addPrimitive(to);
        data.addPrimitive(restriction);

        for (String mode : List.of("bus", "trolleybus", "tram")) {
            Relation route = new Relation();
            route.put("route", mode);
            assertNull(PublicTransportMendRelationAction.violatedRestriction(route, to, from, via));
        }

        Relation train = new Relation();
        train.put("route", "train");
        assertEquals("no_left_turn restriction violated",
                PublicTransportMendRelationAction.violatedRestriction(train, to, from, via));

        restriction.remove("except");
        restriction.put("type", "restriction:psv");
        restriction.put("restriction:psv", "no_left_turn");
        for (String mode : List.of("bus", "trolleybus", "tram")) {
            Relation route = new Relation();
            route.put("route", mode);
            assertEquals("no_left_turn restriction violated",
                    PublicTransportMendRelationAction.violatedRestriction(route, to, from, via));
        }

        from.put("oneway:psv", "yes");
        for (String mode : List.of("bus", "trolleybus", "tram")) {
            Relation route = new Relation();
            route.put("route", mode);
            assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, from, via));
        }
    }

    @Test
    void busExceptionOverridesPsvRestrictionForBus() {
        Relation route = new Relation();
        route.put("route", "bus");
        Node first = new Node();
        Node last = new Node();
        Way way = new Way();
        way.setNodes(List.of(first, last));
        way.put("oneway", "yes");
        way.put("oneway:psv", "yes");

        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));
        way.put("oneway:bus", "no");
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(route, way, last));
    }

    @Test
    void busExceptionPreservesBothOnewayDirectionsAndSupportsUndo() {
        DataSet dataSet = new DataSet();
        Node first = new Node(new LatLon(50, 4));
        Node last = new Node(new LatLon(50, 4.001));
        dataSet.addPrimitive(first);
        dataSet.addPrimitive(last);
        Way forward = new Way();
        forward.setNodes(List.of(first, last));
        forward.put("oneway", "yes");
        forward.put("oneway:bus", "yes");
        forward.put("highway", "residential");
        dataSet.addPrimitive(forward);
        Way reverse = new Way();
        reverse.setNodes(List.of(first, last));
        reverse.put("oneway", "-1");
        dataSet.addPrimitive(reverse);
        Relation route = new Relation();
        route.put("route", "bus");
        List<RelationMember> members = List.of(new RelationMember("", forward), new RelationMember("", reverse));
        route.setMembers(members);
        dataSet.addPrimitive(route);
        boolean routeWasModified = route.isModified();

        Command command = PublicTransportMendRelationAction.createBusOnewayExceptionCommand(List.of(forward, reverse));
        assertTrue(command.executeCommand());
        assertEquals("yes", forward.get("oneway"));
        assertEquals("-1", reverse.get("oneway"));
        assertEquals("no", forward.get("oneway:bus"));
        assertEquals("no", reverse.get("oneway:bus"));
        assertEquals("residential", forward.get("highway"));
        assertEquals(members, route.getMembers());
        assertEquals(routeWasModified, route.isModified());

        command.undoCommand();
        assertEquals("yes", forward.get("oneway"));
        assertEquals("-1", reverse.get("oneway"));
        assertEquals("yes", forward.get("oneway:bus"));
        assertNull(reverse.get("oneway:bus"));
        assertEquals(members, route.getMembers());
    }

    @Test
    void offersModeOnewayExceptionForRoutesWithOnewayConflict() {
        Relation route = new Relation();
        String conflict = "vehicle travels against oneway restriction";
        assertFalse(PublicTransportMendRelationAction.canAddBusOnewayException(route, conflict));

        route.put("route", "bus");
        assertTrue(PublicTransportMendRelationAction.canAddBusOnewayException(route, conflict));
        assertFalse(PublicTransportMendRelationAction.canAddBusOnewayException(route, "unconnected ways"));
        assertFalse(PublicTransportMendRelationAction.canAddBusOnewayException(route, null));

        for (String mode : List.of("tram", "trolleybus", "bicycle")) {
            route.put("route", mode);
            assertTrue(PublicTransportMendRelationAction.canAddBusOnewayException(route, conflict));
        }
    }

    @Test
    void seedsWaysFromStopsUsingOtherRoutesFirstAndModeSuitableFallback() {
        DataSet data = new DataSet();
        Node stop1 = new Node(new LatLon(50.8500, 4.3500));
        stop1.put("public_transport", "stop_position");
        Node stop2 = new Node(new LatLon(50.8510, 4.3500));
        stop2.put("public_transport", "stop_position");
        Node end1 = new Node(new LatLon(50.8500, 4.3510));
        Node end2 = new Node(new LatLon(50.8510, 4.3510));
        Node footEnd = new Node(new LatLon(50.8512, 4.3500));
        data.addPrimitive(stop1);
        data.addPrimitive(stop2);
        data.addPrimitive(end1);
        data.addPrimitive(end2);
        data.addPrimitive(footEnd);

        Way otherBusWay = new Way();
        otherBusWay.setNodes(List.of(stop1, end1));
        otherBusWay.put("highway", "tertiary");
        Way preferredByOther = new Way();
        preferredByOther.setNodes(List.of(stop1, end2));
        preferredByOther.put("highway", "residential");
        Way footway = new Way();
        footway.setNodes(List.of(stop2, footEnd));
        footway.put("highway", "footway");
        Way fallbackRoad = new Way();
        fallbackRoad.setNodes(List.of(stop2, end2));
        fallbackRoad.put("highway", "unclassified");
        data.addPrimitive(otherBusWay);
        data.addPrimitive(preferredByOther);
        data.addPrimitive(footway);
        data.addPrimitive(fallbackRoad);

        Relation otherRoute = new Relation();
        otherRoute.put("type", "route");
        otherRoute.put("route", "bus");
        otherRoute.addMember(new RelationMember("stop", stop1));
        otherRoute.addMember(new RelationMember("", preferredByOther));
        data.addPrimitive(otherRoute);

        Relation target = new Relation();
        target.put("type", "route");
        target.put("route", "bus");
        target.addMember(new RelationMember("stop", stop1));
        target.addMember(new RelationMember("stop", stop2));
        data.addPrimitive(target);

        assertEquals(List.of(preferredByOther, fallbackRoad),
                PublicTransportMendRelationAction.seedWaysFromStops(target));
    }

    @Test
    void infersExitNodeFromPreviousWayAsTheUnsharedEndpoint() {
        Node a = new Node(new LatLon(50.8500, 4.3500));
        Node b = new Node(new LatLon(50.8500, 4.3510));
        Node c = new Node(new LatLon(50.8500, 4.3520));
        Way first = new Way();
        first.setNodes(List.of(a, b));
        Way second = new Way();
        second.setNodes(List.of(b, c));

        List<RelationMember> members = List.of(
                new RelationMember("", first),
                new RelationMember("", second));
        assertEquals(c, PublicTransportMendRelationAction.inferExitNodeFromPrevious(members, 1, second));
    }

    @Test
    void psvYesAllowsBusTrolleybusAndTram() {
        Way psvStreet = new Way();
        psvStreet.put("highway", "pedestrian");
        psvStreet.put("access", "no");
        psvStreet.put("psv", "yes");

        Way busOnly = new Way();
        busOnly.put("highway", "service");
        busOnly.put("access", "no");
        busOnly.put("bus", "yes");

        Way closedStreet = new Way();
        closedStreet.put("highway", "residential");
        closedStreet.put("access", "no");

        for (String mode : List.of("bus", "trolleybus", "tram")) {
            Relation route = new Relation();
            route.put("type", "route");
            route.put("route", mode);
            assertTrue(PublicTransportMendRelationAction.isWaySuitableForMode(route, psvStreet),
                    "psv=yes should allow " + mode);
            assertFalse(PublicTransportMendRelationAction.isWaySuitableForMode(route, closedStreet),
                    "access=no without psv/mode override should not allow " + mode);
        }

        Relation busRoute = new Relation();
        busRoute.put("type", "route");
        busRoute.put("route", "bus");
        assertTrue(PublicTransportMendRelationAction.isWaySuitableForMode(busRoute, busOnly));
    }

    @Test
    void trolleybusOnewayExceptionExemptsTrolleybusNotBus() {
        Node a = new Node(new LatLon(50.8500, 4.3500));
        Node b = new Node(new LatLon(50.8500, 4.3510));
        Way w = new Way();
        w.setNodes(List.of(a, b));
        w.put("highway", "residential");
        w.put("oneway", "yes");
        w.put("oneway:trolleybus", "no");

        Relation trolley = new Relation();
        trolley.put("type", "route");
        trolley.put("route", "trolleybus");
        assertTrue(PublicTransportMendRelationAction.checkOneWaySatisfiability(trolley, w, b));

        Relation bus = new Relation();
        bus.put("type", "route");
        bus.put("route", "bus");
        assertFalse(PublicTransportMendRelationAction.checkOneWaySatisfiability(bus, w, b));
    }

    @Test
    void trolleybusIsSuitableForOffWireBusRoadsUnlessForbidden() {
        Way unwiredRoad = new Way();
        unwiredRoad.put("highway", "secondary");
        unwiredRoad.put("trolley_wire", "no");

        Way forbiddenRoad = new Way();
        forbiddenRoad.put("highway", "secondary");
        forbiddenRoad.put("trolleybus", "no");

        Relation trolley = new Relation();
        trolley.put("type", "route");
        trolley.put("route", "trolleybus");
        assertTrue(PublicTransportMendRelationAction.isWaySuitableForMode(trolley, unwiredRoad));
        assertFalse(PublicTransportMendRelationAction.isWaySuitableForMode(trolley, forbiddenRoad));
    }

    @Test
    void nonSplitRoundaboutIsNotBlockedEvenAtSeamNode() {
        Node seam = new Node(new LatLon(50.0, 4.0));
        Node r2 = new Node(new LatLon(50.0001, 4.0001));
        Node r3 = new Node(new LatLon(50.0, 4.0002));
        Node approachStart = new Node(new LatLon(49.999, 4.0));

        Way approach = new Way();
        approach.setNodes(List.of(approachStart, seam));
        approach.put("highway", "residential");

        Way nonSplitRoundabout = new Way();
        nonSplitRoundabout.setNodes(List.of(seam, r2, r3, seam));
        nonSplitRoundabout.put("highway", "residential");
        nonSplitRoundabout.put("junction", "roundabout");

        Way splitRoundabout = new Way();
        splitRoundabout.setNodes(List.of(r2, r3, seam));
        splitRoundabout.put("highway", "residential");
        splitRoundabout.put("junction", "roundabout");

        Relation bus = new Relation();
        bus.put("type", "route");
        bus.put("route", "bus");

        assertFalse(PublicTransportMendRelationAction.isCandidateBlockedByOnewayOrSplitRoundabout(
                bus, approach, seam, nonSplitRoundabout));
        assertTrue(PublicTransportMendRelationAction.isCandidateBlockedByOnewayOrSplitRoundabout(
                bus, approach, seam, splitRoundabout));
    }

    @Test
    void formatsRelevantOnewayTagsForRemovalPanel() {
        Way way = new Way();
        way.put("highway", "residential");
        way.put("name", "Bismarckstraße");
        way.put("lit", "yes");
        way.put("oneway", "yes");
        way.put("oneway:bicycle", "yes");

        String formatted = PublicTransportMendRelationAction.formatRelevantOnewayTags(List.of(way));
        assertEquals("highway=residential, oneway=yes, oneway:bicycle=yes", formatted);

        String info = PublicTransportMendRelationAction.buildRemovalPromptInfo(
                "vehicle travels against oneway restriction", List.of(way));
        assertTrue(info.contains("vehicle travels against oneway restriction"));
        assertTrue(info.contains("oneway=yes"));
        assertTrue(info.contains("oneway:bicycle=yes"));
        assertFalse(info.contains("Bismarckstraße"));
    }

    @Test
    void addsModeSpecificOnewayExceptionForNonBusRoutes() {
        DataSet ds = new DataSet();
        Way w = new Way();
        w.put("highway", "residential");
        w.put("oneway", "yes");
        ds.addPrimitive(w);

        Relation trolleybus = new Relation();
        trolleybus.put("type", "route");
        trolleybus.put("route", "trolleybus");
        ds.addPrimitive(trolleybus);

        assertEquals("oneway:trolleybus", PublicTransportMendRelationAction.onewayExceptionKey(trolleybus));
        assertTrue(PublicTransportMendRelationAction.canAddBusOnewayException(
                trolleybus, "vehicle travels against oneway restriction"));

        Command cmd = PublicTransportMendRelationAction.createOnewayExceptionCommand(trolleybus, List.of(w));
        assertTrue(cmd.executeCommand());
        assertEquals("no", w.get("oneway:trolleybus"));
    }

    @Test
    void platformWaysAreNotTreatedAsRouteItineraryWays() {
        Way highwayPlatform = new Way();
        highwayPlatform.put("highway", "platform");
        highwayPlatform.put("oneway", "yes");

        Way ptPlatform = new Way();
        ptPlatform.put("public_transport", "platform");

        Way street = new Way();
        street.put("highway", "residential");

        assertFalse(PublicTransportMendRelationAction.isRouteWayMember(new RelationMember("", highwayPlatform)));
        assertFalse(PublicTransportMendRelationAction.isRouteWayMember(new RelationMember("platform", ptPlatform)));
        assertFalse(PublicTransportMendRelationAction.isRouteWayMember(new RelationMember("platform", street)));
        assertTrue(PublicTransportMendRelationAction.isRouteWayMember(new RelationMember("", street)));
    }

    @Test
    void inferExitNodeFromPreviousSkipsPlatformWaysBetweenRouteWays() {
        Node a = new Node(new LatLon(50.8500, 4.3500));
        Node b = new Node(new LatLon(50.8500, 4.3510));
        Node c = new Node(new LatLon(50.8500, 4.3520));

        Way first = new Way();
        first.setNodes(List.of(a, b));
        first.put("highway", "residential");

        Way platform = new Way();
        platform.setNodes(List.of(new Node(new LatLon(50.8501, 4.3510)), new Node(new LatLon(50.8501, 4.3515))));
        platform.put("highway", "platform");
        platform.put("oneway", "yes");

        Way second = new Way();
        second.setNodes(List.of(b, c));
        second.put("highway", "residential");

        List<RelationMember> members = List.of(
                new RelationMember("", first),
                new RelationMember("", platform),
                new RelationMember("", second));
        assertEquals(c, PublicTransportMendRelationAction.inferExitNodeFromPrevious(members, 2, second));
    }

    @Test
    void routingHelperChoicePanelDisplaysInfoAndWrapsActionButtons() {
        RoutingHelperChoicePanel panel = new RoutingHelperChoicePanel(
                "Error: vehicle travels against oneway restriction | Oneway tags: oneway=yes",
                List.of(),
                List.of(
                        new ChoiceOption('A', "Remove ways", null, () -> {}),
                        new ChoiceOption('C', "Add oneway:bus=no to way", null, () -> {})
                ));
        assertEquals(2, panel.getComponentCount());
        assertTrue(panel.getPreferredSize().height > 0);
        assertTrue(panel.getPreferredSize().width > 0);
    }
}
