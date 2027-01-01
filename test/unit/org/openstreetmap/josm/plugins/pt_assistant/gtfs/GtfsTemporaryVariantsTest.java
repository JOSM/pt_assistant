// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import javax.swing.JCheckBox;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openstreetmap.josm.data.Preferences;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsRoute;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsStop;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariant;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.GtfsVariantSchedule;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile.ScheduleOptions;
import org.openstreetmap.josm.spi.preferences.Config;

/** Variants that run for a short time only, and what a feed's profile says about opening hours. */
class GtfsTemporaryVariantsTest {

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initConfig() {
        Config.setPreferencesInstance(new Preferences());
    }

    private static final LocalDate FEED_FIRST = LocalDate.of(2026, 12, 1);
    private static final LocalDate FEED_LAST = LocalDate.of(2027, 2, 11);

    @Test
    void aVariantIsShortLivedWhenItRunsForFewDaysInsideTheFeed() {
        LocalDate first = LocalDate.of(2026, 12, 10);
        assertTrue(GtfsScheduleAnalyzer.isShortLived(first, LocalDate.of(2026, 12, 14), FEED_FIRST, FEED_LAST, 31));
        // 31 days counted from the first to the last date, both included
        assertTrue(GtfsScheduleAnalyzer.isShortLived(first, first.plusDays(30), FEED_FIRST, FEED_LAST, 31));
        assertFalse(GtfsScheduleAnalyzer.isShortLived(first, first.plusDays(31), FEED_FIRST, FEED_LAST, 31));
        // a single day
        assertTrue(GtfsScheduleAnalyzer.isShortLived(first, first, FEED_FIRST, FEED_LAST, 1));
    }

    @Test
    void aVariantThatTheFeedCutsShortIsNotShortLived() {
        LocalDate mid = LocalDate.of(2026, 12, 10);
        // begins with the feed: it may have run for long before
        assertFalse(GtfsScheduleAnalyzer.isShortLived(FEED_FIRST, mid, FEED_FIRST, FEED_LAST, 31));
        // ends with the feed: it may go on
        assertFalse(GtfsScheduleAnalyzer.isShortLived(LocalDate.of(2027, 2, 1), FEED_LAST, FEED_FIRST, FEED_LAST, 31));
    }

    @Test
    void nothingIsShortLivedWithoutALimitOrWithoutDates() {
        LocalDate d = LocalDate.of(2026, 12, 10);
        assertFalse(GtfsScheduleAnalyzer.isShortLived(d, d, FEED_FIRST, FEED_LAST, 0));
        assertFalse(GtfsScheduleAnalyzer.isShortLived(null, null, FEED_FIRST, FEED_LAST, 31));
        assertFalse(GtfsScheduleAnalyzer.isShortLived(d, d, null, null, 31));
    }

    @Test
    void theScheduleOptionsOfAProfileArePassedOnAndKeptInItsJson() throws Exception {
        // a profile that does not say keeps what it did before: opening hours everywhere
        GtfsOperatorProfile old = GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            "{\"id\":\"x\",\"name\":\"X\"}".getBytes(StandardCharsets.UTF_8)));
        assertEquals(ScheduleOptions.DEFAULT, old.getScheduleOptions());
        assertTrue(old.getScheduleOptions().openingHours());
        assertTrue(old.getScheduleOptions().shorterVariantOpeningHours());

        ScheduleOptions set = new ScheduleOptions(14, false, false);
        GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC.withScheduleOptions(set);
        assertEquals(set, profile.getScheduleOptions());
        assertEquals(set, GtfsOperatorProfile.fromJson(new ByteArrayInputStream(
            profile.toJsonString().getBytes(StandardCharsets.UTF_8))).getScheduleOptions());
        // the other settings keep them
        assertEquals(set, profile.withLeftHandTraffic(true).getScheduleOptions());
        assertEquals(set, profile.withStopMembers(GtfsOperatorProfile.StopMembers.BOTH).getScheduleOptions());
        assertEquals(set, profile.withStopRefKeys(List.of("ref")).getScheduleOptions());
        assertEquals(set, profile.asProfileFor("y", "Y", "gr:").getScheduleOptions());
        assertEquals(0, new ScheduleOptions(-5, true, true).temporaryMaxDays());
    }

    @Test
    void aRouteGetsNoOpeningHoursWhenTheProfileLeavesThemOut() {
        GtfsRoute bus = new GtfsRoute("r1", "7", "Bus 7", 3, "", "");
        GtfsVariant variant = new GtfsVariant("r1", List.of("s1", "s2"), 20, "full", "Two");
        GtfsVariantSchedule schedule = new GtfsVariantSchedule(0, 20, 60, GtfsModels.ScheduleCategory.REGULAR,
            List.of(), "Mo-Fr 06:00-20:00", List.of(), new double[7][24], new int[7][24]);
        Map<String, GtfsStop> stops = Map.of(
            "s1", new GtfsStop("s1", "1", "One", 51.21, 4.40),
            "s2", new GtfsStop("s2", "2", "Two", 51.22, 4.41));

        for (boolean on : new boolean[] {true, false}) {
            GtfsOperatorProfile profile = GtfsOperatorProfile.GENERIC
                .withScheduleOptions(new ScheduleOptions(31, on, true));
            GtfsModels.GtfsLine line = GtfsModels.GtfsLine.groupRoutes(List.of(bus), profile).get(0);
            DataSet ds = new DataSet();
            GtfsOsmIntegrator.LineApplyResult res = GtfsOsmIntegrator.buildApplyLine(ds, line,
                List.of(new GtfsOsmIntegrator.VariantApplySpec(bus, variant, schedule, null)),
                stops, true, profile, Map.of());
            assertTrue(res.getCommand().executeCommand());
            Relation route = ds.getRelations().stream().filter(r -> "route".equals(r.get("type"))).findFirst()
                .orElseThrow();
            if (on) {
                assertEquals("Mo-Fr 06:00-20:00", route.get("opening_hours"));
            } else {
                assertNull(route.get("opening_hours"));
            }
        }
    }

    @Test
    void theFeedGivesWhenEachVariantRunsFirstAndLastAndWhatTheFeedCovers() throws Exception {
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            copy(stmt, "routes", "SELECT 'r1' AS route_id, '7' AS route_short_name, 'Line' AS route_long_name, 3 AS route_type");
            copy(stmt, "trips", "SELECT 'main' AS trip_id, 'r1' AS route_id, 'svcMain' AS service_id, '' AS shape_id, 'End' AS trip_headsign "
                + "UNION ALL SELECT 'detour', 'r1', 'svcDetour', '', 'End'");
            copy(stmt, "stop_times", "SELECT 'main' AS trip_id, 's1' AS stop_id, 1 AS stop_sequence, '08:00:00' AS departure_time "
                + "UNION ALL SELECT 'main', 's2', 2, '08:10:00' "
                + "UNION ALL SELECT 'detour', 's1', 1, '09:00:00' "
                + "UNION ALL SELECT 'detour', 's3', 2, '09:05:00' "
                + "UNION ALL SELECT 'detour', 's2', 3, '09:15:00'");
            copy(stmt, "stops", "SELECT 's1' AS stop_id, '1' AS stop_code, 'A' AS stop_name, 51.21 AS stop_lat, 4.40 AS stop_lon "
                + "UNION ALL SELECT 's2', '2', 'B', 51.22, 4.41 UNION ALL SELECT 's3', '3', 'C', 51.215, 4.405");
            // the main service runs from the first to the last date of the feed; the detour for five days between
            copy(stmt, "calendar_dates", "SELECT 'svcMain' AS service_id, '20261201' AS date, 1 AS exception_type "
                + "UNION ALL SELECT 'svcMain', '20261215', 1 UNION ALL SELECT 'svcMain', '20270211', 1 "
                + "UNION ALL SELECT 'svcDetour', '20261210', 1 UNION ALL SELECT 'svcDetour', '20261214', 1");
        }
        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);
        List<GtfsVariant> variants = feed.loadStopPatterns(List.of("r1"), false, 1);
        List<GtfsVariantSchedule> schedules = feed.loadSchedules(List.of("r1"), variants);
        assertEquals(2, schedules.size());
        for (int i = 0; i < 2; i++) {
            boolean detour = variants.get(i).getStopIds().size() == 3;
            GtfsVariantSchedule s = schedules.get(i);
            if (detour) {
                assertEquals(LocalDate.of(2026, 12, 10), s.getFirstDate());
                assertEquals(LocalDate.of(2026, 12, 14), s.getLastDate());
                assertEquals(5, s.getLifespanDays());
                assertTrue(s.isShortLived(31));
                assertFalse(s.isShortLived(0));
                assertFalse(s.isShortLived(4));
            } else {
                assertEquals(FEED_FIRST, s.getFirstDate());
                assertEquals(FEED_LAST, s.getLastDate());
                // it is the feed that stops it, not a short life
                assertFalse(s.isShortLived(100000));
            }
        }
    }

    @Test
    void anOperatorThatPublishesLessThanTheOthersHasItsOwnLastDate() throws Exception {
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            copy(stmt, "routes", "SELECT 'r1' AS route_id, 'HTM' AS agency_id, '6C' AS route_short_name, 'L' AS route_long_name, "
                + "3 AS route_type UNION ALL SELECT 'r2', 'RET', '7', 'L', 3 UNION ALL SELECT 'r3', 'HTM', '24', 'L', 3");
            copy(stmt, "trips", "SELECT 't1' AS trip_id, 'r1' AS route_id, 'new' AS service_id, '' AS shape_id, 'End' AS trip_headsign "
                + "UNION ALL SELECT 't2', 'r2', 'short', '', 'End' UNION ALL SELECT 't3', 'r2', 'year', '', 'End' "
                + "UNION ALL SELECT 't4', 'r3', 'month', '', 'End'");
            copy(stmt, "stop_times", "SELECT 't' || n AS trip_id, 's' || m AS stop_id, m AS stop_sequence, "
                + "'08:0' || m || ':00' AS departure_time FROM range(1, 5) t(n), range(1, 4) u(m) WHERE n <> 3 OR m < 3");
            copy(stmt, "stops", "SELECT 's' || m AS stop_id, '' || m AS stop_code, 'S' || m AS stop_name, "
                + "51.2 + m / 100 AS stop_lat, 4.4 AS stop_lon FROM range(1, 4) u(m)");
            // HTM stops in January, the feed goes on until December; r1 begins a few days after it, r2 has a real detour
            copy(stmt, "calendar_dates", "SELECT 'month' AS service_id, '20261230' AS date, 1 AS exception_type "
                + "UNION ALL SELECT 'month', '20270131', 1 UNION ALL SELECT 'new', '20270104', 1 "
                + "UNION ALL SELECT 'new', '20270131', 1 UNION ALL SELECT 'short', '20270104', 1 "
                + "UNION ALL SELECT 'short', '20270131', 1 UNION ALL SELECT 'year', '20261230', 1 "
                + "UNION ALL SELECT 'year', '20271211', 1");
        }
        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);
        List<String> routes = List.of("r1", "r2");
        List<GtfsVariant> variants = feed.loadStopPatterns(routes, false, 1);
        List<GtfsVariantSchedule> schedules = feed.loadSchedules(routes, variants);
        assertEquals(3, schedules.size());
        for (int i = 0; i < 3; i++) {
            GtfsVariantSchedule s = schedules.get(i);
            boolean htm = "r1".equals(variants.get(i).getRouteId());
            assertEquals(LocalDate.of(2026, 12, 30), s.getFeedFirstDate());
            assertEquals(htm ? LocalDate.of(2027, 1, 31) : LocalDate.of(2027, 12, 11), s.getFeedLastDate());
            assertEquals(!htm && variants.get(i).getStopIds().size() == 3, s.isShortLived(31));
        }
    }

    private static GtfsVariantSchedule schedule(GtfsModels.ScheduleCategory category, LocalDate first, LocalDate last) {
        return new GtfsVariantSchedule(0, 1, 1, category, List.of(), "", "", "", 0, List.of(), new double[7][24],
            new int[7][24], List.of(), first, last, FEED_FIRST, FEED_LAST);
    }

    @Test
    void theStatusSaysWhatTheBoxesHide() {
        JCheckBox uncommon = new JCheckBox("U", true);
        JCheckBox temporary = new JCheckBox("T", true);
        LocalDate day = LocalDate.of(2026, 12, 10);
        List<GtfsVariantSchedule> all = new ArrayList<>();
        all.add(null);
        all.add(schedule(GtfsModels.ScheduleCategory.REGULAR, FEED_FIRST, FEED_LAST));
        assertEquals("", GtfsBrowserDialog.hiddenNote(all, uncommon, temporary, 31));
        all.add(schedule(GtfsModels.ScheduleCategory.REGULAR, day, day));
        assertEquals("1 variant is hidden. To see it, untick: T.", GtfsBrowserDialog.hiddenNote(all, uncommon, temporary, 31));
        // this one is hidden by both boxes, and counts once
        all.add(schedule(GtfsModels.ScheduleCategory.UNCOMMON, day, day));
        assertEquals("2 variants are hidden. To see them, untick: U, T.",
            GtfsBrowserDialog.hiddenNote(all, uncommon, temporary, 31));
        temporary.setSelected(false);
        assertEquals("1 variant is hidden. To see it, untick: U.", GtfsBrowserDialog.hiddenNote(all, uncommon, temporary, 31));
    }

    @Test
    void theHoursAfterMidnightBelongToTheDayOfService() throws Exception {
        try (Connection conn = DuckDbBridge.openConnection(); Statement stmt = conn.createStatement()) {
            copy(stmt, "routes", "SELECT 'r1' AS route_id, '7' AS route_short_name, 'Line' AS route_long_name, 3 AS route_type");
            copy(stmt, "trips", "SELECT 't' || n AS trip_id, 'r1' AS route_id, 'mofr' AS service_id, '' AS shape_id, "
                + "'End' AS trip_headsign FROM range(5, 25) t(n)");
            // each hour from 05:00, the last one at 24:00
            copy(stmt, "stop_times", "SELECT 't' || n AS trip_id, 's1' AS stop_id, 1 AS stop_sequence, "
                + "n || ':00:00' AS departure_time, n || ':00:00' AS arrival_time FROM range(5, 25) t(n) "
                + "UNION ALL SELECT 't' || n, 's2', 2, n || ':20:00', n || ':20:00' FROM range(5, 25) t(n)");
            copy(stmt, "stops", "SELECT 's1' AS stop_id, '1' AS stop_code, 'A' AS stop_name, 51.21 AS stop_lat, 4.40 AS stop_lon "
                + "UNION ALL SELECT 's2', '2', 'B', 51.22, 4.41");
            // Monday 7 to Friday 11 December 2026
            copy(stmt, "calendar_dates", "SELECT 'mofr' AS service_id, CAST(20261200 + n AS VARCHAR) AS date, "
                + "1 AS exception_type FROM range(7, 12) t(n)");
        }
        DuckDbGtfsFeed feed = new DuckDbGtfsFeed(tempDir);
        GtfsVariantSchedule schedule = feed.loadSchedules(List.of("r1"), feed.loadStopPatterns(List.of("r1"), false, 1)).get(0);
        assertEquals("Mo-Fr 05:00-00:20", schedule.getOpeningHours());
    }

    @Test
    void openingHoursOfNightTrips() {
        assertEquals("Mo-Fr 05:00-00:20", hours(5, 300, 480, 660, 840, 1020, 1200, 1380, 1460));
        // the feed has the trips after midnight on the next day
        assertEquals("Mo-Su 05:00-00:20", hours(7, 20, 300, 480, 660, 840, 1020, 1200, 1380));
        // trips that start after midnight only
        assertEquals("Tu-Sa 00:30-02:00", hours(5, 1470, 1560));
        assertEquals("Mo 05:00-08:00; Tu-Fr 00:30-08:00; Sa 00:30-02:30", hours(5, 300, 480, 1470, 1590));
        assertEquals("Mo-Su 23:00-04:00", hours(7, 1380, 1500, 1680));
        assertEquals("Mo-Su 05:00-24:00", hours(7, 300, 480, 660, 840, 1020, 1200, 1380, 1440));
        assertEquals("Mo-Su 00:00-24:00", hours(7, 0, 180, 360, 540, 720, 900, 1080, 1260, 1439, 1500));
        // round the clock, but not on every day of the week
        Integer[] hourly = IntStream.rangeClosed(5, 29).mapToObj(h -> h * 60 + 20).toArray(Integer[]::new);
        assertEquals("Mo 05:20-24:00; Tu-Fr 00:00-24:00; Sa 00:00-05:20", hours(5, hourly));
        assertEquals("Mo-Su 00:00-24:00", hours(7, hourly));
        // a short night: the morning does not belong to the evening before
        assertEquals("Mo-Fr 04:30-09:00, 15:00-01:30", hours(5, 270, 400, 540, 900, 1080, 1260, 1440, 1530));
        // the trip of 23:50 ends after midnight, and the later ones are on the next day
        assertEquals("Mo-Su 05:00-01:10", hours(7, 20, 70, 300, 480, 660, 840, 1020, 1200, 1380, 1450));
        assertEquals("", hours(0, 300));
    }

    /** Returns the opening hours for the same minutes on the first days of the week. */
    private static String hours(int days, Integer... minutes) {
        return GtfsScheduleAnalyzer.formatOpeningHours(IntStream.range(0, 7)
            .mapToObj(d -> d < days ? Set.of(minutes) : Set.<Integer>of()).toList());
    }

    private void copy(Statement stmt, String table, String select) throws Exception {
        Files.createDirectories(tempDir);
        stmt.execute("COPY (" + select + ") TO '" + DuckDbBridge.escapeSqlString(
            tempDir.resolve(table + ".parquet").toString()) + "' (FORMAT PARQUET)");
    }
}
