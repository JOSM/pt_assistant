// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Scope;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Suggestion;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameScan.Proposal;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameScan.Rename;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsNameScanTest {

    private final DataSet data = new DataSet();
    private final List<GtfsStop> stops = new ArrayList<>();

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    /** Adds a stop of the feed in a place of its own, with a street there. */
    private void place(String stopName, String street) {
        double lat = 52 + 0.01 * stops.size();
        stops.add(new GtfsStop("s" + stops.size(), "", stopName, lat, 20));
        if (street != null) {
            // 1 km, with nodes at the ends only
            Node a = new Node(new LatLon(lat + 0.0005, 19.993));
            Node b = new Node(new LatLon(lat + 0.0005, 20.008));
            Way w = new Way();
            w.setNodes(List.of(a, b));
            w.put("highway", "residential");
            w.put("name", street);
            data.addPrimitiveRecursive(w);
        }
    }

    private Node osmStop(int place, String name) {
        Node n = new Node(new LatLon(52 + 0.01 * place + 0.0001, 20));
        n.put("public_transport", "platform");
        n.put("name", name);
        data.addPrimitive(n);
        return n;
    }

    private GtfsNameScan scan() {
        return new GtfsNameScan(stops, GtfsNameScan.read(data));
    }

    private Map<String, Proposal> proposals() {
        return scan().scan(GtfsNameConverter.IDENTITY).proposals().stream()
            .collect(Collectors.toMap(p -> p.rule().from() + ">" + p.rule().to(), p -> p));
    }

    private static Map<String, String> names(List<Rename> renames) {
        return renames.stream().collect(Collectors.toMap(Rename::oldName, Rename::newName));
    }

    @Test
    void anAbbreviationIsTickedAndAWordThatStartsTheSameIsNot() {
        place("Kpt Pałaca", "Kapitana Stanisława Pałaca");
        place("Szpital", "Szpitalna");
        place("Mireckiego", "Józefa Mireckiego");
        Map<String, Proposal> found = proposals();
        assertEquals(2, found.size(), found.toString());
        assertTrue(found.get("Kpt>Kapitana").sure());
        assertEquals("Kapitana Stanisława Pałaca", found.get("Kpt>Kapitana").fullName());
        assertFalse(found.get("Szpital>Szpitalna").sure());
    }

    @Test
    void whatLooksLikeAnAbbreviation() {
        assertTrue(GtfsNameRuleSuggester.looksAbbreviated("Kpt", "Kapitana"));
        assertTrue(GtfsNameRuleSuggester.looksAbbreviated("Szpit.", "Szpitalna"));
        assertTrue(GtfsNameRuleSuggester.looksAbbreviated("OLV", "Onze Lieve Vrouw"));
        assertFalse(GtfsNameRuleSuggester.looksAbbreviated("Szpital", "Szpitalna"));
        // letters are left out in the middle, but it can be read
        assertFalse(GtfsNameRuleSuggester.looksAbbreviated("Stara", "Starowiejska"));
        // a Czech hill, not short for the poet
        assertFalse(GtfsNameRuleSuggester.looksAbbreviated("Vrch", "Vrchlického"));
        // a script that does not write vowels tells nothing
        assertFalse(GtfsNameRuleSuggester.looksAbbreviated("شرع", "شارع"));
    }

    @Test
    void anAbbreviationWithSeveralMeaningsGetsRulesForTheStreets() {
        place("St. Żeromskiego", "Stefana Żeromskiego");
        place("St. Wyspiańskiego", "Stanisława Wyspiańskiego");
        place("Al. Róż", "Aleja Róż");
        Map<String, Proposal> found = proposals();
        assertEquals(Scope.WORD, found.get("Al.>Aleja").rule().scope());
        assertEquals(3, found.size(), found.toString());
        // the street is the whole name of the stop
        assertEquals(Scope.THIS_NAME, found.get("St. Żeromskiego>Stefana Żeromskiego").rule().scope());
        assertTrue(found.get("St. Wyspiańskiego>Stanisława Wyspiańskiego").sure());
    }

    @Test
    void anInitialBecomesAWordOnlyIfSeveralStreetsHaveIt() {
        place("R. Natal", "Rua Natal");
        assertEquals(Scope.THIS_NAME, proposals().get("R. Natal>Rua Natal").rule().scope());
        place("R. Goiás", "Rua Goiás");
        place("R. Bahia, 12", "Rua Bahia");
        place("R. Sergipe", null);
        place("ZŠ Dr. J. Dérera", "Jánošíkova");
        assertFalse(proposals().get("J.>Jánošíkova").sure());
        Proposal rua = proposals().get("R.>Rua");
        assertEquals(4, rua.changes());
        assertEquals(3, rua.confirmed());
        assertTrue(rua.sure());
    }

    @Test
    void whatTheProfileWritesOutIsNotProposedAgain() {
        place("Kpt Pałaca", "Kapitana Pałaca");
        Suggestion rule = proposals().get("Kpt>Kapitana").rule();
        GtfsNameConverter with = GtfsNameRuleSuggester.add(GtfsNameConverter.IDENTITY, List.of(rule), "Kpt Pałaca", "");
        assertEquals(List.of(), scan().scan(with).proposals());
    }

    @Test
    void stopsWithoutAStreetAreCounted() {
        place("Kpt Pałaca", null);
        place("Szpital", "Leśna");
        GtfsNameScan.Result r = scan().scan(GtfsNameConverter.IDENTITY);
        assertEquals(2, r.names());
        assertEquals(List.of(stops.get(0)), r.withoutStreet());
        // the name of the OSM stop there helps too
        osmStop(0, "Kapitana Pałaca");
        assertTrue(proposals().containsKey("Kpt>Kapitana"));
    }

    @Test
    void osmNamesAreWrittenOutAsInTheFeedOrTheStreet() {
        place("Filipa de Girarda", null);
        place("Kpt Pałaca", null);
        place("Mireckiego", "Józefa Mireckiego");
        place("Rolna", "Piotra Skargi");
        place("Dittricha", "Karola Dittricha");
        Node girarda = osmStop(0, "F. de Girarda");
        osmStop(1, "Kpt. Pałaca");
        osmStop(2, "Żyrardów Środkowa / Mireckiego");
        osmStop(3, "P. Skargi/Rolna");
        osmStop(4, "Dittricha");
        assertEquals(Map.of("F. de Girarda", "Filipa de Girarda", "P. Skargi/Rolna", "Piotra Skargi/Rolna"),
            names(scan().renames(GtfsOperatorProfile.GENERIC)));
        // a new rule for the feed gives the full name for OSM too
        GtfsOperatorProfile with = GtfsOperatorProfile.GENERIC.withNameConverter(GtfsNameRuleSuggester.add(
            GtfsNameConverter.IDENTITY, GtfsNameRuleSuggester.suggest("Kpt Pałaca", "Kapitana Pałaca", List.of()),
            "Kpt Pałaca", ""));
        List<Rename> all = scan().renames(with);
        assertEquals("Kapitana Pałaca", names(all).get("Kpt. Pałaca"));
        Rename r = all.stream().filter(x -> x.oldName().startsWith("F.")).findFirst().orElseThrow();
        assertTrue(r.fromFeed());
        assertEquals(List.of(girarda), r.stops().stream().map(GtfsNameScan.OsmStop::primitive).toList());
    }

    @Test
    void aNameThatCanMeanTwoStreetsIsLeftAlone() {
        place("Rondo", "Jana Kowalskiego");
        osmStop(0, "J. Kowalskiego");
        assertEquals(Map.of("J. Kowalskiego", "Jana Kowalskiego"), names(scan().renames(GtfsOperatorProfile.GENERIC)));
        stops.add(new GtfsStop("x", "", "Józefa Kowalskiego", 52.0002, 20));
        stops.add(new GtfsStop("y", "", "Julii Kowalskiego", 52.0002, 20));
        assertEquals(Map.of(), names(scan().renames(GtfsOperatorProfile.GENERIC).stream()
            .filter(Rename::fromFeed).toList()));
    }

    /** Adds a building 100 m from a stop. */
    private void building(int place, String key, String value, String name) {
        double lat = 52 + 0.01 * place - 0.0009;
        Way w = new Way();
        Node first = new Node(new LatLon(lat, 20));
        w.setNodes(List.of(first, new Node(new LatLon(lat, 20.0002)), new Node(new LatLon(lat - 0.0002, 20)), first));
        w.put("building", "yes");
        w.put(key, value);
        w.put("name", name);
        data.addPrimitiveRecursive(w);
    }

    @Test
    void aChurchAtTheStopExplainsTheAbbreviationsAndNoMore() {
        place("Kośc. św. Jana", "Rolna");
        building(0, "amenity", "place_of_worship", "Kościół Świętego Jana Chrzciciela");
        Map<String, Proposal> found = proposals();
        Proposal p = found.get("Kośc. św. Jana>Kościół Świętego Jana");
        assertEquals(1, found.size(), found.toString());
        assertFalse(p.sure());
        assertEquals("amenity=place_of_worship", p.source().kind());
        assertEquals(100, p.source().metres(), 5);
        assertEquals("Kościół Świętego Jana Chrzciciela", p.fullName());
    }

    @Test
    void theSaintDecidesTheEnding() {
        place("Szkoła św. Jana", "Rolna");
        place("Szkoła św. Anny", "Leśna");
        place("Pętla", "Świętego Jana");
        place("Zajezdnia", "Świętej Anny");
        place("Most św. Jana", "Polna");
        // another school at the stop says nothing about this one
        building(1, "amenity", "school", "Szkoła Świętego Marka");
        Map<String, Proposal> found = proposals();
        assertEquals(Set.of("św. Jana>Świętego Jana", "św. Anny>Świętej Anny"), found.keySet());
        Proposal jan = found.get("św. Jana>Świętego Jana");
        assertEquals(Scope.PHRASE, jan.rule().scope());
        assertEquals(2, jan.changes());
        assertFalse(jan.sure());
        assertEquals("highway=residential", jan.source().kind());
        assertTrue(jan.source().metres() > 1000);
        GtfsNameConverter with = GtfsNameRuleSuggester.add(GtfsNameConverter.IDENTITY, List.of(jan.rule()),
            "Szkoła św. Jana", "");
        assertEquals("Most Świętego Jana", with.convert("Most św. Jana", ""));
        assertEquals("Szkoła św. Anny", with.convert("Szkoła św. Anny", ""));
    }

    @Test
    void whatLooksAbbreviatedComesFirst() {
        place("Szpital", "Szpitalna");
        place("Szpital Nowy", "Szpitalna");
        place("Szkoła św. Jana", "Rolna");
        place("Pętla", "Świętego Jana");
        assertEquals(List.of("św. Jana", "Szpital"), scan().scan(GtfsNameConverter.IDENTITY).proposals().stream()
            .map(p -> p.rule().from()).toList());
    }

    @Test
    void namesThatDoNotAgreeExplainNothing() {
        place("Dom J. Kowalskiego", "Rolna");
        place("Pętla", "Jana Kowalskiego");
        assertEquals(Set.of("J. Kowalskiego>Jana Kowalskiego"), proposals().keySet());
        place("Zajezdnia", "Józefa Kowalskiego");
        GtfsNameScan.Result r = scan().scan(GtfsNameConverter.IDENTITY);
        assertEquals(List.of(), r.proposals());
        assertEquals(List.of(stops.get(0)), r.unexplained());
    }

    @Test
    void aFullWordIsNotTakenForAnAbbreviationOfABuilding() {
        place("Szpital", "Rolna");
        building(0, "amenity", "hospital", "Szpitalna Apteka");
        place("Kośc.", "Leśna");
        building(1, "amenity", "place_of_worship", "Kościół Świętej Anny");
        place("Kośc. Nowy", "Polna");
        Map<String, Proposal> found = proposals();
        // without a word in common it is for the stop at the church only
        assertEquals(Set.of("Kośc.>Kościół"), found.keySet());
        assertEquals(Scope.THIS_NAME, found.get("Kośc.>Kościół").rule().scope());
        assertEquals(1, found.get("Kośc.>Kościół").changes());
    }

    @Test
    void whatARuleForAllNamesWritesOutGetsNoRuleOfItsOwn() {
        place("Kpt. Pałaca", "Kapitana Pałaca");
        place("Szkoła kpt. Pałaca", "Rolna");
        place("Szkoła Kpt. Nowaka", "Leśna");
        building(2, "amenity", "school", "Szkoła Kapitana Nowaka");
        // the school shows less than all abbreviations of this name
        place("Kpt. Lisa kpt. Wrony", "Polna");
        place("Al. LAS LOMAS", "Krótka");
        place("Pętla", "Alberta Las Casas");
        Map<String, Proposal> found = proposals();
        assertEquals(Set.of("Kpt.>Kapitana", "kpt. Pałaca>Kapitana Pałaca"), found.keySet());
        assertEquals(3, found.get("Kpt.>Kapitana").changes());
    }

    @Test
    void anEditedRuleKeepsTheSpaceThatWasMissing() {
        Suggestion glued = new Suggestion(Scope.WORD, "Kol.", "Kolonel ", "x");
        assertEquals("Kolonels ", GtfsNameScanDialog.edited(glued, "Kolonels").to());
    }
}
