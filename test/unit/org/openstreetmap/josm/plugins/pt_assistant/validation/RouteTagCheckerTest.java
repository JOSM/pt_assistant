// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests the check of the name and via tags of a route. */
class RouteTagCheckerTest {

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
    }

    private static Relation route(List<String> stops, String... tags) {
        DataSet ds = new DataSet();
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.put("public_transport:version", "2");
        for (int i = 0; i < tags.length; i += 2) {
            route.put(tags[i], tags[i + 1]);
        }
        for (int i = 0; i < stops.size(); i++) {
            Node stop = new Node(new LatLon(50, 4 + i / 100.0));
            stop.put("public_transport", "platform");
            stop.put("highway", "bus_stop");
            stop.put("name", stops.get(i));
            ds.addPrimitive(stop);
            route.addMember(new RelationMember("platform", stop));
        }
        ds.addPrimitive(route);
        return route;
    }

    private static List<String> found(Relation route) {
        return RouteTagChecker.check(new PTAssistantValidatorTest(), route).stream().map(TestError::getDescription).toList();
    }

    private static List<String> name(String name) {
        return found(route(List.of(), "name", name, "ref", "5", "from", "Leuven Station", "via", "Heverlee", "to", "Tervuren"));
    }

    @Test
    void nameThatAgreesIsNotReported() {
        assertEquals(List.of(), name("Bus 5: Leuven Station => Heverlee => Tervuren"));
        assertEquals(List.of(), name("Bus 5: Leuven station → Tervuren"));
        assertEquals(List.of(), name("5 Leuven => Tervuren Kasteel"));
        assertEquals(List.of(), name("Bus 5: Stn. Leuven => Tervuren"));
        // these do not say in a way that can be read where the route goes
        assertEquals(List.of(), name("De Lijn - 5 - Aarschot - Diest"));
        assertEquals(List.of(), name("Bus 5: Aarschot <=> Diest"));
        assertEquals(List.of(), name("Tourist line"));
    }

    @Test
    void nameThatDiffersIsReported() {
        assertEquals(List.of("from is Leuven Station, but the name says Aarschot"), name("Bus 5: Aarschot => Tervuren"));
        assertEquals(List.of("from is Leuven Station, but the name says Aarschot"), name("5 Aarschot => Tervuren"));
        assertEquals(List.of("to is Tervuren, but the name says Diest"), name("Bus 5: Leuven => Diest"));
        assertEquals(List.of("via is Heverlee, but the name says Bertem"), name("Bus 5: Leuven => Bertem => Tervuren"));
    }

    @Test
    void viaThatNamesNoStopIsReported() {
        List<String> stops = List.of("A", "Kungsgatan 5", "C", "D");
        assertEquals(List.of(), found(route(stops, "via", "Kungsgatan;C")));
        assertEquals(List.of("Odengatan"), found(route(stops, "via", "C;Odengatan")));
        // too few stops, or one without a name, say nothing
        assertEquals(List.of(), found(route(stops.subList(0, 2), "via", "Odengatan")));
        Relation route = route(stops, "via", "Odengatan");
        route.getMember(2).getMember().remove("name");
        assertEquals(List.of(), found(route));
    }
}
