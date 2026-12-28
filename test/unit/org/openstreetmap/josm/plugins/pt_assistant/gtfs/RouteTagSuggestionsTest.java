// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteNames.Layout;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteNames.NameTag;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteTagSuggestions.Suggestion;

/** Tests which tags are suggested for a route. */
class RouteTagSuggestionsTest {

    private final Relation route = new Relation();

    private static RouteNames names(NameTag nameTag) {
        return new RouteNames(nameTag, Layout.MODE, "=>", false, false);
    }

    private void stop(String name, double lat) {
        Node stop = new Node(new LatLon(lat, 4));
        stop.put("public_transport", "platform");
        stop.put("highway", "bus_stop");
        if (name != null) {
            stop.put("name", name);
        }
        route.addMember(new RelationMember("platform", stop));
    }

    @BeforeEach
    void makeRoute() {
        route.put("type", "route");
        route.put("route", "bus");
        route.put("ref", "5");
        route.put("public_transport:version", "2");
    }

    private void threeStops() {
        stop("Station", 50);
        stop("Church", 50.1);
        stop("Market  Square", 50.2);
    }

    @Test
    void suggestsFromToAndTheNameThatFollows() {
        threeStops();
        route.put("from", "Somewhere");
        assertEquals(List.of(new Suggestion("from", "Somewhere", "Station"), new Suggestion("to", "", "Market Square"),
            new Suggestion("name", "", "Bus 5: Station => Market Square")),
            new RouteTagSuggestions(route, names(NameTag.WRITE)).list());
    }

    @Test
    void theNameFollowsWhatIsAccepted() {
        threeStops();
        route.put("from", "Somewhere");
        RouteTagSuggestions suggestions = new RouteTagSuggestions(route, names(NameTag.WRITE));
        suggestions.accept("from", false);
        assertEquals(List.of(new Suggestion("to", "", "Market Square"),
            new Suggestion("name", "", "Bus 5: Somewhere => Market Square")), suggestions.accepted());
        assertEquals(3, suggestions.list().size());
        // without to there is nothing to make a name of
        suggestions.accept("to", false);
        assertEquals(List.of(), suggestions.accepted());
        suggestions.accept("to", true);
        suggestions.accept("from", true);
        assertEquals("Bus 5: Station => Market Square", suggestions.accepted().get(2).suggested());
    }

    @Test
    void nothingToSuggestIfTheTagsAreRight() {
        threeStops();
        route.put("from", "Station");
        route.put("to", "Market Square");
        route.put("name", "Bus 5: Station => Market Square");
        assertEquals(List.of(), new RouteTagSuggestions(route, names(NameTag.WRITE)).list());
    }

    @Test
    void theNameStaysIfTheProfileSaysSo() {
        threeStops();
        route.put("name", "Bus 5");
        assertEquals(List.of("from", "to"), new RouteTagSuggestions(route, names(NameTag.KEEP)).list().stream()
            .map(Suggestion::key).toList());
    }

    @Test
    void removesANameThatOnlyRepeatsOtherTags() {
        threeStops();
        route.put("name", "Bus 5: Station => Market Square");
        List<Suggestion> changes = new RouteTagSuggestions(route, names(NameTag.NOTE)).list();
        assertTrue(changes.contains(new Suggestion("name", "Bus 5: Station => Market Square", "")), changes.toString());
        assertTrue(changes.contains(new Suggestion("note", "", "Bus 5: Station => Market Square")), changes.toString());

        route.put("name", "Coastal Explorer");
        assertTrue(new RouteTagSuggestions(route, names(NameTag.REMOVE)).list().stream()
            .noneMatch(s -> "name".equals(s.key())));
    }

    @Test
    void anUnknownOperatorGetsTheUsualName() {
        threeStops();
        route.put("operator", "TestLines");
        assertEquals("TestLines 5 Station - Market Square",
            new RouteTagSuggestions(route, null).list().get(2).suggested());
    }

    @Test
    void routesWithoutStopsOrNamesGetNothing() {
        assertEquals(List.of(), new RouteTagSuggestions(route, null).list());
        stop(null, 50);
        stop(null, 50.1);
        assertEquals(List.of(), new RouteTagSuggestions(route, null).list());
    }
}
