// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Set;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Compares names of stops with names of places in the tags of routes. */
class PlaceNamesTest {

    @ParameterizedTest
    @CsvSource({
        "Leuven Station, leuven station, true",
        "Montabaur, 'Montabaur, Bahnhof (6)', true",
        "'Montabaur, Bahnhof', Bahnhof Montabaur, true",
        "Köln Hbf, Koeln Hauptbahnhof, true",
        "Hauptstr., Hauptstraße, true",
        "Liège Guillemins, Liege-Guillemins, true",
        "Osp. Monaldi, Ospedale Monaldi, true",
        "Aarschot, Leuven Station, false",
        "Aarschot Station, Leuven Station, false"})
    void alikeIgnoresHowANameIsWritten(String a, String b, boolean expected) {
        assertEquals(expected, PlaceNames.alike(a, b));
        assertEquals(expected, PlaceNames.alike(b, a));
    }

    @ParameterizedTest
    @CsvSource({
        "Aarschot Station, Aarschot Markt, true",
        "Aarschott Markt, Station Aarschot, true",
        "Rathaus, Rathausplatz, true",
        "Bahnhof, Busbahnhof, true",
        "Zoo, Zoologie, false",
        "Aarschot Station, Leuven Station, false",
        "Gent Zuid, Gent Dampoort, false"})
    void similarNeedsAWordThatTellsPlacesApart(String a, String b, boolean expected) {
        assertEquals(expected, PlaceNames.similar(a, b, Set.of("gent")));
        assertEquals(expected, PlaceNames.similar(b, a, Set.of("gent")));
    }

    @ParameterizedTest
    @CsvSource({
        "Bahnhof (1), Bahnhof (6), true",
        "'ZOB, Steig B', ZOB, true",
        "Gare quai 3, gare, true",
        "Bahnhof (Nord), Bahnhof, false",
        "Platz 3, Platz 4, false",
        "Bahnhof, Busbahnhof, false"})
    void theBayDoesNotMakeItAnotherStop(String a, String b, boolean expected) {
        assertEquals(expected, PlaceNames.sameStop(a, b));
        assertEquals(expected, PlaceNames.sameStop(b, a));
    }
}
