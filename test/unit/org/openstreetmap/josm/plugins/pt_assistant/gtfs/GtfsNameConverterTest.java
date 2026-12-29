// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsLine;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;

/** The names that come from a feed have no double spaces. */
class GtfsNameConverterTest {

    @Test
    void doubleSpacesOfTheFeedBecomeOne() {
        assertEquals("Rodovia Régis Bittencourt, km 273,4",
            GtfsNameConverter.IDENTITY.convert("Rodovia  Régis Bittencourt, km 273,4 "));
        assertEquals("JUAN XXIII 1571", GtfsNameConverter.IDENTITY.convert("JUAN  XXIII \t 1571"));
        assertEquals("A B", GtfsNameConverter.IDENTITY.convert("A\u00a0B"));
    }

    @Test
    void aRuleSeesTheNameOfTheFeedAndLeavesNoDoubleSpaces() {
        GtfsNameConverter converter = GtfsNameConverter.IDENTITY.withRules(List.of(
            new GtfsNameConverter.Rule(1, false, false, false, "Halte", ""),
            new GtfsNameConverter.Rule(2, false, false, false, "X  Y", "Z")));
        assertEquals("Leuven Markt", converter.convert("Leuven Halte Markt"));
        assertEquals("Leuven Z", converter.convert("Leuven X  Y"));
    }

    @Test
    void theLongNameOfALineHasNoDoubleSpaces() {
        GtfsRoute route = new GtfsRoute("r1", "5", "Centro -  Terminal", 3, "");
        assertEquals("Centro - Terminal", route.getLongName());
        assertEquals("Centro - Terminal", GtfsLine.groupRoutes(List.of(route), null).get(0).getLongName());
    }

    /** The city is written without a space behind it, but one that is typed does no harm. */
    @Test
    void aCityIsLeftOutWithOrWithoutASpaceBehindIt() {
        for (String city : java.util.List.of("Stockholm", "Stockholm ", " Stockholm")) {
            GtfsNameConverter names = new GtfsNameConverter(java.util.List.of(), null, java.util.Set.of(),
                java.util.List.of("City station"), java.util.List.of(new GtfsNameConverter.CityOmission(city, "")));
            assertEquals("Slussen kajen", names.convert("Stockholm Slussen kajen"));
            assertEquals("Stockholm City station", names.convert("Stockholm City station"));
            assertEquals("Stockholmsvägen", names.convert("Stockholmsvägen"));
            assertEquals("Lilla Stockholm", names.convert("Lilla Stockholm"));
        }
    }
}
