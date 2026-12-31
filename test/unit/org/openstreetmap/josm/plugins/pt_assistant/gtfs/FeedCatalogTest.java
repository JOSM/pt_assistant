// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.projection.ProjectionRegistry;
import org.openstreetmap.josm.data.projection.Projections;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.FeedCatalog.Feed;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.FeedCatalog.Key;
import org.openstreetmap.josm.spi.preferences.Config;
import org.openstreetmap.josm.tools.Territories;

/** Tests which feeds {@link FeedCatalog} has for an area, and what is told about them. */
class FeedCatalogTest {

    private static final String HEADER = "data_type,status,provider,name,location.country_code,location.municipality,"
        + "location.subdivision_name,urls.direct_download,urls.latest,urls.authentication_type,"
        + "urls.api_key_parameter_name,urls.license,features,location.bounding_box.minimum_latitude,"
        + "location.bounding_box.minimum_longitude,location.bounding_box.maximum_latitude,"
        + "location.bounding_box.maximum_longitude,note\n";
    private static final Bounds STOCKHOLM = new Bounds(59.30, 18.00, 59.36, 18.12);
    private static final Bounds MANAGUA = new Bounds(12.08, -86.35, 12.18, -86.18);

    private static final String CITY = "gtfs,active,SL,Regional,SE,Stockholm,Stockholm County,"
        + "https://opendata.example.se/gtfs/sl/sl.zip,https://files.example.org/mdb-1/latest.zip,1,key,"
        + "https://example.se/licence,Headsigns|Shapes,58.7,16.9,60.7,19.2,\n";
    private static final String NATIONAL = "gtfs,active,Samtrafiken,,SE,,,https://opendata.example.se/sweden.zip,,0,,,"
        + "Headsigns,55.0,8.0,69.0,25.0,\n";
    private static final String WORLD = "gtfs,active,County Buses,,US,Somewhere,Ohio,https://example.com/buses.zip,,0,,,,"
        + "0,-90,60,20,\n";

    @BeforeAll
    static void init() {
        Preferences prefs = new Preferences();
        prefs.enableSaveOnPut(false);
        Config.setPreferencesInstance(prefs);
        // the territories need one; no other test may have set it yet
        ProjectionRegistry.setProjection(Projections.getProjectionByCode("EPSG:3857"));
        Territories.initializeInternalData();
    }

    private static FeedCatalog catalog(String... rows) throws IOException {
        return FeedCatalog.read(new StringReader(HEADER + String.join("", rows)));
    }

    private static List<String> providers(FeedCatalog catalog, Bounds area) {
        return catalog.in(area).stream().map(Feed::provider).toList();
    }

    @Test
    void theFeedWithTheSmallestAreaComesFirst() throws IOException {
        FeedCatalog catalog = catalog(NATIONAL, CITY);
        assertEquals(List.of("SL", "Samtrafiken"), providers(catalog, STOCKHOLM));
        assertEquals(List.of("Samtrafiken"), providers(catalog, new Bounds(57.6, 11.9, 57.8, 12.1)));
    }

    @Test
    void aFeedWithAFaultyAreaIsOnlyThereNearItsCountry() throws IOException {
        FeedCatalog catalog = catalog(WORLD, NATIONAL);
        assertEquals(List.of(), providers(catalog, MANAGUA));
        assertEquals(List.of("Samtrafiken"), providers(catalog, STOCKHOLM));
        // Copenhagen is across the water from Sweden
        assertEquals(List.of("Samtrafiken"), providers(catalog, new Bounds(55.65, 12.5, 55.7, 12.6)));
    }

    @Test
    void aFeedWithoutAnAreaIsLastInItsCountry() throws IOException {
        FeedCatalog catalog = catalog(CITY.replace("58.7,16.9,60.7,19.2", ",,,").replace("sl.zip", "x.zip")
            .replace("SL,", "Unknown,"), NATIONAL, CITY);
        assertEquals(List.of("SL", "Samtrafiken", "Unknown"), providers(catalog, STOCKHOLM));
        assertEquals(List.of(), providers(catalog, MANAGUA));
    }

    @Test
    void aFeedTellsAboutItsKeyShapesAndLicence() throws IOException {
        List<Feed> feeds = catalog(CITY, NATIONAL, WORLD).in(STOCKHOLM, (country, area) -> true);
        Feed city = feeds.get(0);
        assertEquals("SL — Regional", city.title());
        assertEquals("Stockholm, Stockholm County", city.place());
        assertEquals(Key.IN_ADDRESS, city.key());
        assertEquals("key", city.keyName());
        assertEquals(Boolean.TRUE, city.shapes());
        assertEquals("https://example.se/licence", city.licence());
        assertEquals(Key.NONE, feeds.get(1).key());
        assertEquals(Boolean.FALSE, feeds.get(1).shapes());
        assertEquals("", feeds.get(1).licence());
        assertNull(feeds.get(2).shapes(), "without features nothing is known about the shapes");
    }

    @Test
    void feedsThatCannotBeUsedAreLeftOut() throws IOException {
        FeedCatalog catalog = catalog(CITY.replace("gtfs,active", "gtfs,deprecated"), CITY.replace("gtfs,active", "gbfs,active"),
            CITY.replace("https://opendata.example.se/gtfs/sl/sl.zip", "file:///etc/passwd"));
        assertEquals(List.of(), providers(catalog, STOCKHOLM));
    }

    @Test
    void theSameAddressIsListedOnceWithWhatIsKnownMost() throws IOException {
        FeedCatalog catalog = catalog(CITY.replace("https://example.se/licence", "").replace("https:", "http:"), CITY);
        assertEquals(1, catalog.in(STOCKHOLM).size());
        assertEquals("https://example.se/licence", catalog.in(STOCKHOLM).get(0).licence());
    }

    @Test
    void valuesBetweenQuotesCanHaveCommasAndLines() throws IOException {
        assertEquals(List.of(List.of("a, \"b\"\nc", "d"), List.of("", "e")),
            FeedCatalog.rows(new StringReader("\"a, \"\"b\"\"\nc\",d\r\n,e")));
    }

    @Test
    void anErrorPageIsNotAList() {
        assertThrows(FeedCatalog.CatalogFormatException.class,
            () -> FeedCatalog.read(new StringReader("<html>Try again later</html>")));
        assertThrows(FeedCatalog.CatalogFormatException.class, () -> FeedCatalog.read(new StringReader("")));
    }

    private static PtnaFeedCodes codes(Map<String, String> files) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            for (Map.Entry<String, String> file : files.entrySet()) {
                zip.putNextEntry(new ZipEntry("gtfs-feeds-master/" + file.getKey()));
                zip.write(file.getValue().getBytes(StandardCharsets.UTF_8));
            }
        }
        return PtnaFeedCodes.read(new ByteArrayInputStream(bytes.toByteArray()));
    }

    @Test
    void ptnaHasACodeForTheSameAddress() throws IOException {
        PtnaFeedCodes codes = codes(Map.of(
            "SE/Samtrafiken/get-feed-name.sh", "#!/bin/bash\n#\n# print name\n#\n\necho \"SE-Samtrafiken\"\n",
            "SE/Samtrafiken/get-release-url.sh", "#!/bin/bash\n\necho \"https://www.opendata.example.se/sweden.zip?key=\"\n",
            "SE/Other/get-feed-name.sh", "echo \"SE-Other\"\n",
            "SE/Other/get-release-url.sh", "URL=\"https://example.se/$id/sl.zip\"\necho $URL\n"));
        List<Feed> feeds = catalog(CITY, NATIONAL).in(STOCKHOLM);
        assertEquals("", codes.of(feeds.get(0)));
        assertEquals("SE-Samtrafiken", codes.of(feeds.get(1)));
    }

    @Test
    void anAddressOfSeveralFeedsHasNoCode() throws IOException {
        String url = "echo \"https://opendata.example.se/sweden.zip\"\n";
        PtnaFeedCodes codes = codes(Map.of("SE/A/get-feed-name.sh", "echo \"SE-A\"\n", "SE/A/get-release-url.sh", url,
            "SE/B/get-feed-name.sh", "echo \"SE-B\"\n", "SE/B/get-release-url.sh", url));
        assertEquals("", codes.of(catalog(NATIONAL).in(STOCKHOLM).get(0)));
    }

    @Test
    void addressesDifferByTheirParameters() {
        assertEquals(FeedCatalog.address("http://www.Example.org/a/?key="), FeedCatalog.address("https://example.org/a"));
        assertFalse(FeedCatalog.address("https://example.org/a?id=1").equals(FeedCatalog.address("https://example.org/a?id=2")));
    }

    @Test
    void aDownloadedFileIsRecognised(@TempDir Path folder) throws IOException {
        Feed feed = catalog(NATIONAL).in(STOCKHOLM).get(0);
        ChosenFeeds.remember(feed, "SE-Samtrafiken", feed.download(), 1_000_000_000_000L);
        Path file = Files.createFile(folder.resolve("sweden(1).zip"));
        assertEquals("SE-Samtrafiken", ChosenFeeds.find(file).code());
        // one that was there before the click is another one
        Files.setLastModifiedTime(file, FileTime.fromMillis(900_000_000_000L));
        assertNull(ChosenFeeds.find(file));
        assertNull(ChosenFeeds.find(Files.createFile(folder.resolve("other.zip"))));
        // the last one that was chosen under this name counts, also if it has no code
        ChosenFeeds.remember(feed, "", feed.download(), 1_000_000_001_000L);
        assertTrue(ChosenFeeds.find(Files.createFile(folder.resolve("sweden.zip"))).code().isEmpty());
    }
}
