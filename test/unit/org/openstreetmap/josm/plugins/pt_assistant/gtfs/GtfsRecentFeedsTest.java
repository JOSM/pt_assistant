// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.spi.preferences.Config;

/** Tests {@link GtfsRecentFeeds}. */
class GtfsRecentFeedsTest {

    @TempDir
    Path dir;
    private Path cache;

    @BeforeEach
    void initJosm() throws Exception {
        Config.setPreferencesInstance(new Preferences());
        cache = Files.createDirectory(dir.resolve("cache"));
    }

    private Path archive(String name) throws Exception {
        return Files.writeString(dir.resolve(name), "x");
    }

    private Path copy(String name) throws Exception {
        Path copy = Files.createDirectory(cache.resolve(name));
        Files.writeString(copy.resolve(".complete"), "zip:" + name);
        return copy;
    }

    private List<String> labels() {
        return GtfsRecentFeeds.list(cache).stream().map(GtfsRecentFeeds.Entry::label).toList();
    }

    @Test
    void theLastOpenedFeedIsFirstAndEachIsThereOnce() throws Exception {
        Path a = archive("a.zip");
        Path b = archive("b.zip");
        GtfsRecentFeeds.opened(cache, a, copy("a"), List.of("Agency"));
        GtfsRecentFeeds.opened(cache, b, copy("b"), List.of("One", "Two", "Three"));
        assertEquals(List.of("One and others — b.zip", "Agency — a.zip"), labels());
        GtfsRecentFeeds.opened(cache, a, cache.resolve("a"), List.of("Agency"));
        assertEquals(List.of("Agency — a.zip", "One and others — b.zip"), labels());
    }

    @Test
    void everyFeedKeepsItsFilter() throws Exception {
        Path a = archive("a.zip");
        Path b = archive("b.zip");
        GtfsRecentFeeds.opened(cache, a, copy("a"), List.of());
        GtfsRecentFeeds.rememberFilter(cache, a, "216");
        GtfsRecentFeeds.opened(cache, b, copy("b"), List.of());
        GtfsRecentFeeds.opened(cache, a, cache.resolve("a"), List.of());
        assertEquals("216", GtfsRecentFeeds.find(cache, a).filter());
        assertEquals("", GtfsRecentFeeds.find(cache, b).filter());
    }

    @Test
    void aFeedWhoseArchiveIsGoneIsOpenedFromItsCopy() throws Exception {
        Path a = archive("a.zip");
        Path copy = copy("a");
        GtfsRecentFeeds.opened(cache, a, copy, List.of());
        assertEquals(a, GtfsRecentFeeds.find(cache, a).existing());
        Files.delete(a);
        assertEquals(copy, GtfsRecentFeeds.find(cache, a).existing());
        assertEquals("zip:a", GtfsParquetCache.referenceFeedId(copy, copy), "the same feed as before");
        Files.delete(copy.resolve(".complete"));
        assertNull(GtfsRecentFeeds.find(cache, a).existing());
    }

    @Test
    void theCopiesThatAreThereAreTheFirstFeeds() throws Exception {
        Path copy = copy("20261201-AMS-gtfs_zip-0bd456971bd6d2bd");
        copy("other_zip-1111111111111111");
        Files.createDirectory(cache.resolve(".staging-parquet-1"));
        assertEquals(List.of("20261201-AMS-gtfs_zip", "other_zip"), labels());

        // opened from its archive it is not there twice, and the others stay
        GtfsRecentFeeds.opened(cache, archive("AMS.zip"), copy, List.of("ARRIVA"));
        assertEquals(List.of("ARRIVA — AMS.zip", "other_zip"), labels());
    }

    @Test
    void theListDoesNotGrowForEver() throws Exception {
        for (int i = 0; i < 20; i++) {
            GtfsRecentFeeds.opened(cache, archive(i + ".zip"), copy("c" + i), List.of());
        }
        assertEquals(15, labels().size());
        assertTrue(labels().contains("19.zip"));
    }
}
