// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Evidence;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Scope;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleSuggester.Suggestion;
import org.openstreetmap.josm.spi.preferences.Config;

class GtfsNameRuleSuggesterTest {

    private static final List<String> STREETS = List.of("Burgemeester De Boeckstraat", "Kerkstraat", "Dorpsstraat",
        "Stationsstraat", "Molenstraat", "Sint-Jansstraat", "Sint Jozefslaan");

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static Map<Scope, List<Suggestion>> suggest(String stop, String full, List<String> streets) {
        return GtfsNameRuleSuggester.suggest(stop, full, streets).stream()
            .collect(Collectors.groupingBy(Suggestion::scope, LinkedHashMap::new, Collectors.toList()));
    }

    private static String apply(String name, Suggestion... rules) {
        return GtfsNameRuleSuggester.add(GtfsNameConverter.IDENTITY, List.of(rules), name, "").convert(name);
    }

    @Test
    void theRulesGoFromThisNameToEveryAbbreviation() {
        String stop = "Gent Burg. De Boeckstr.";
        Map<Scope, List<Suggestion>> s = suggest(stop, "Burgemeester De Boeckstraat", STREETS);
        assertEquals(List.of(Scope.THIS_NAME, Scope.PHRASE, Scope.WORD, Scope.WORD_END), List.copyOf(s.keySet()));
        Suggestion exact = s.get(Scope.THIS_NAME).get(0);
        Suggestion phrase = s.get(Scope.PHRASE).get(0);
        Suggestion word = s.get(Scope.WORD).get(0);
        Suggestion end = s.get(Scope.WORD_END).get(0);
        assertEquals("Gent Burgemeester De Boeckstraat", apply(stop, exact));
        assertEquals("Gent Burg. De Boeckstr. 2", apply("Gent Burg. De Boeckstr. 2", exact));
        assertEquals("Aalst Burgemeester De Boeckstraat 2", apply("Aalst Burg. De Boeckstr. 2", phrase));
        assertEquals("Burgemeester Claesplein", apply("Burg. Claesplein", word));
        assertEquals("str.", end.from());
        assertEquals("straat", end.to());
        assertEquals("Nieuwstraat, school", apply("Nieuwstr., school", end));
        assertEquals("Gent Burgemeester De Boeckstraat", apply(stop, word, end));
        // a word of its own, and a longer word, are something else
        assertEquals("str. Tilburg. Burgstraat", apply("str. Tilburg. Burgstraat", word, end));
    }

    @Test
    void otherLanguagesWorkTheSame() {
        Suggestion rua = suggest("R. Natal, 893 - Lot. Planalto do Sol", "Rua Natal", List.of()).get(Scope.WORD).get(0);
        assertEquals("Rua Goiás, 12", apply("R. Goiás, 12", rua));
        Suggestion station = suggest("Malacky, Žel. stanica", "Železničná stanica", List.of()).get(Scope.WORD).get(0);
        assertEquals("Senec, Železničná stanica", apply("Senec, Žel. stanica", station));
        // capitals and missing accents are no reason not to see it
        assertEquals("Doctor Federico Padula 3411", apply("DR. FEDERICO PADULA 3411",
            suggest("DR. FEDERICO PADULA 3411", "Doctor Federico Padula", List.of()).get(Scope.PHRASE).get(0)));
        // the street names tell where a compound splits, also for an ending that is on no list
        Suggestion end = suggest("Birkenstg.", "Birkensteig", List.of("Birkensteig", "Amselsteig", "Waldsteig",
            "Rosensteig")).get(Scope.WORD_END).get(0);
        assertEquals("Finkensteig", apply("Finkenstg.", end));
    }

    @Test
    void aMissingSpaceAndInitialsAreWrittenOut() {
        Suggestion glued = suggest("Kol.Veteranensquare", "Kolonel Veteranensquare", List.of()).get(Scope.WORD).get(0);
        assertEquals("Kolonel Picquart", apply("Kol.Picquart", glued));
        assertEquals("Onze Lieve Vrouw", suggest("OLV kerk", "Onze Lieve Vrouw kerk", List.of())
            .get(Scope.WORD).get(0).to());
    }

    @Test
    void namesThatDoNotBelongTogetherGiveNoRule() {
        assertTrue(GtfsNameRuleSuggester.suggest("Gent De Kerkstr.", "De Molenlaan", STREETS).isEmpty());
        assertTrue(GtfsNameRuleSuggester.suggest("Gent Kerkstraat", "Kerkstraat", STREETS).isEmpty());
        assertNull(GtfsNameRuleSuggester.bestFullName("Markt", List.of("Kerkstraat")));
        assertEquals("Kerkstraat", GtfsNameRuleSuggester.bestFullName("Kerkstr.", List.of("Rue de l'Église", "Kerkstraat")));
    }

    @Test
    void theStreetsConfirmOrContradictAGeneralRule() {
        Suggestion sint = suggest("St. Jozefslaan", "Sint Jozefslaan", STREETS).get(Scope.WORD).get(0);
        GtfsNameRuleSuggester.Streets streets = new GtfsNameRuleSuggester.Streets(
            List.of("Sint Jozefslaan", "Sainte Marie", "Sint Annaplein"));
        assertEquals(Evidence.CONFIRMED, streets.check("Gent St. Annaplein", sint));
        assertEquals(Evidence.CONTRADICTED, streets.check("St. Marie", sint));
        assertEquals(Evidence.UNKNOWN, streets.check("St. Pieters", sint));
        Suggestion rua = suggest("R. Natal", "Rua Natal", List.of()).get(Scope.WORD).get(0);
        assertEquals(Evidence.UNKNOWN, new GtfsNameRuleSuggester.Streets(List.of("Rodovia Anhanguera"))
            .check("R. Ana Clara, 302", rua));
    }

    @Test
    void theRuleWorksTogetherWithThoseOfTheProfile() {
        GtfsOperatorProfile deLijn = GtfsOperatorProfile.loadAllProfiles().stream()
            .filter(p -> "be-delijn".equals(p.getId())).findFirst().orElseThrow();
        GtfsNameConverter old = deLijn.getNameConverter();
        String stop = "Gent Xav. Blommestwg.";
        List<Suggestion> rules = GtfsNameRuleSuggester.suggest(stop, "Xaverius Blommesteenweg", STREETS);
        // it has a rule for stwg. already
        assertEquals(List.of(Scope.THIS_NAME, Scope.PHRASE, Scope.WORD), GtfsNameRuleSuggester
            .effective(old, rules, stop, "").stream().map(Suggestion::scope).toList());
        for (Suggestion s : rules.subList(0, 3)) {
            GtfsNameConverter with = GtfsNameRuleSuggester.add(old, List.of(s), stop, "");
            assertTrue(!with.convert(stop).equals(old.convert(stop)), s.toString());
            assertEquals(old.getRuleCount() + 1, with.getRuleCount());
        }
        assertEquals("Xaverius Blommesteenweg",
            GtfsNameRuleSuggester.add(old, rules.subList(1, 2), stop, "").convert(stop));
    }

    @Test
    void aRuleSurvivesSavingTheProfile() throws Exception {
        Suggestion s = GtfsNameRuleSuggester.suggest("Burg. (A) $1", "Burgemeester (A) $1", STREETS).get(0);
        GtfsOperatorProfile p = GtfsOperatorProfile.GENERIC.withNameConverter(
            GtfsNameRuleSuggester.add(GtfsOperatorProfile.GENERIC.getNameConverter(), List.of(s), "Burg. (A) $1", ""));
        GtfsOperatorProfile read = GtfsOperatorProfile.fromJson(new java.io.ByteArrayInputStream(
            p.toJsonString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertEquals("Burgemeester (A) $1", read.normalizeStopName("Burg. (A) $1"));
    }

    @Test
    void theStopIsFoundInTheFeedAndOthersWithTheOldNameToo() {
        GtfsStop far = new GtfsStop("1", "", "Kerkstr.", 51.1, 3.1);
        GtfsStop near = new GtfsStop("2", "", "Kerkstr.", 51.0, 3.0);
        GtfsStop next = new GtfsStop("3", "", "Kerkstr.", 51.0005, 3.0);
        List<GtfsStop> stops = List.of(far, near, next);
        GtfsOperatorProfile generic = GtfsOperatorProfile.GENERIC;
        assertSame(near, GtfsNameRuleAction.match(Map.of(), "Kerkstr.", new LatLon(51.0001, 3.0), stops, generic));
        assertSame(next, GtfsNameRuleAction.match(Map.of("gtfs:stop_id", "3"), "x", new LatLon(51.0001, 3.0), stops,
            generic));
        assertNull(GtfsNameRuleAction.match(Map.of(), "Markt", new LatLon(51.0001, 3.0), stops, generic));

        DataSet data = new DataSet();
        Node selected = stop(data, 51.0001, "Kerkstr.");
        Node other = stop(data, 51.0006, "Kerkstr.");
        stop(data, 51.0006, "Kerkstraat");
        stop(data, 52, "Kerkstr.");
        List<Suggestion> rules = GtfsNameRuleSuggester.suggest("Kerkstr.", "Kerkstraat", STREETS);
        GtfsOperatorProfile updated = generic.withNameConverter(
            GtfsNameRuleSuggester.add(generic.getNameConverter(), rules, "Kerkstr.", ""));
        GtfsNameRuleAction.Example example = new GtfsNameRuleAction.Example(selected, "Kerkstr.", "", true,
            "Kerkstraat", stops, generic, "feed", List.of(), List.of());
        Map<OsmPrimitive, String> expected = Map.of(other, "Kerkstraat");
        assertEquals(expected, GtfsNameRuleAction.otherStops(data, example, updated));
    }

    private static Node stop(DataSet data, double lat, String name) {
        Node n = new Node(new LatLon(lat, 3.0));
        n.put("highway", "bus_stop");
        n.put("name", name);
        data.addPrimitive(n);
        return n;
    }

    @Test
    void theProfileOfAFeedIsRemembered() {
        List<GtfsOperatorProfile> profiles = GtfsOperatorProfile.loadAllProfiles();
        List<String> agencies = List.of("ERSA", "Coniferal");
        assertNull(GtfsFeedProfiles.find(profiles, agencies));
        GtfsFeedProfiles.remember(agencies, "be-delijn");
        assertEquals("be-delijn", GtfsOperatorProfile.forFeed(profiles, List.of("Coniferal", "ERSA"), List.of()).getId());
        GtfsFeedProfiles.remember(agencies, "generic");
        assertEquals("generic", GtfsFeedProfiles.find(profiles, agencies).getId());
        GtfsFeedProfiles.remember(agencies, "gone");
        assertNull(GtfsFeedProfiles.find(profiles, agencies));
        // a feed without agencies cannot be told from another one
        GtfsFeedProfiles.remember(List.of(), "be-delijn");
        assertNull(GtfsFeedProfiles.find(profiles, List.of()));
        assertNotNull(GtfsOperatorProfile.forFeed(profiles, List.of(), List.of()));
    }
}
