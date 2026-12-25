// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsVia.Call;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsVia.Trail;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsVia.Use;

/** The stops that tell routes with the same termini apart. */
class GtfsViaTest {

    /** Stops written as name, name:lines or name:lines:trips. */
    private static Trail trail(String line, boolean temporary, String... stops) {
        return new Trail(line, Arrays.stream(stops).map(s -> s.split(":")).map(p -> new Call(p[0],
            new Use(p.length > 1 ? Integer.parseInt(p[1]) : 1, p.length > 2 ? Integer.parseInt(p[2]) : 1))).toList(), temporary);
    }

    private static Trail trail(String... stops) {
        return trail("5", false, stops);
    }

    @Test
    void aSingleStopOnEachBranchIsTheVia() {
        assertEquals(List.of(List.of("North"), List.of("South")),
            GtfsVia.find(List.of(trail("A", "North", "B"), trail("A", "South", "B"))));
    }

    @Test
    void theStopWithTheMostLinesIsTheVia() {
        assertEquals(List.of(List.of("Hospital"), List.of("Market")), GtfsVia.find(List.of(
            trail("A", "Shared:9", "Lane:1:500", "Hospital:4:20", "Field:1", "B"), trail("A", "Shared:9", "Market:3", "Mill:2", "B"))));
    }

    @Test
    void ofStopsWithAsManyLinesAStationComesFirstAndThenTheMostTrips() {
        Trail direct = trail("A", "Elsewhere", "B");
        assertEquals(List.of("Senec, Žel. stanica"),
            GtfsVia.find(List.of(trail("A", "Krče:2:90", "Senec, Žel. stanica:2:10", "B"), direct)).get(0));
        assertEquals(List.of("Busy"), GtfsVia.find(List.of(trail("A", "Quiet:2:10", "Busy:2:90", "B"), direct)).get(0));
        // a word that only contains such a word is none
        assertEquals(List.of("Busy"), GtfsVia.find(List.of(trail("A", "Stationers:2:10", "Busy:2:90", "B"), direct)).get(0));
    }

    @Test
    void theDirectOneHasNoVia() {
        assertEquals(List.of(List.of(), List.of("Hospital")),
            GtfsVia.find(List.of(trail("A", "X", "B"), trail("A", "X", "Hospital", "B"))));
    }

    @Test
    void twoStopsInTheirOrderTellMoreApartThanOne() {
        assertEquals(List.of("P", "Q"), GtfsVia.find(List.of(trail("A", "P", "Q", "B"), trail("A", "P", "R", "B"),
            trail("A", "S", "Q", "B"))).get(0));
    }

    @Test
    void otherTerminiOtherLinesAndTemporaryOnesDoNotCount() {
        Trail main = trail("A", "X", "B");
        assertEquals(List.of(), GtfsVia.find(List.of(main, trail("A", "Y", "C"))).get(0));
        assertEquals(List.of(), GtfsVia.find(List.of(main, trail("6", false, "A", "Y", "B"))).get(0));
        // the temporary one has a via itself
        assertEquals(List.of(List.of(), List.of("Detour")),
            GtfsVia.find(List.of(main, trail("5", true, "A", "Detour", "B"))));
        // the same stops cannot be told apart
        assertEquals(List.of(List.of(), List.of()), GtfsVia.find(List.of(main, main)));
        assertEquals(List.of(List.of()), GtfsVia.find(List.of(trail())));
    }

    @Test
    void theStopsOfAStationCountTogether() {
        GtfsStop there = new GtfsStop("1", "1", "Market", 51.0, 4.0);
        GtfsStop back = new GtfsStop("2", "2", "Market", 51.0003, 4.0);
        GtfsStop otherTown = new GtfsStop("3", "3", "Market", 52.0, 5.0);
        Map<String, Use> use = GtfsVia.use(List.of(there, back, otherTown),
            Map.of("1", Map.of("r1", 10, "r2", 5), "2", Map.of("r1", 10, "r3", 1), "3", Map.of("r9", 2)));
        assertEquals(new Use(3, 26), use.get("1"));
        assertEquals(use.get("1"), use.get("2"));
        assertEquals(new Use(1, 2), use.get("3"));
    }
}
