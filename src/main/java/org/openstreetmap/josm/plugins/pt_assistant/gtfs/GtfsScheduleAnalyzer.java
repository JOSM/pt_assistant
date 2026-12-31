// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsModels.ScheduleCategory;

/**
 * Analyzes GTFS departure times and service dates to synthesize OSM {@code opening_hours},
 * classify route variants (regular / single-day weekly / uncommon), and produce human-readable notes.
 */
public final class GtfsScheduleAnalyzer {

    public static final List<String> DAY_NAMES = List.of("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su");
    private static final Pattern HHMMSS_PATTERN = Pattern.compile("^(\\d+):(\\d{2})(?::(\\d{2})(?:\\.\\d+)?)?$");
    private static final DateTimeFormatter ISO_DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private static final int DAY_MINUTES = 1440;
    /** A longer time without a departure or arrival splits the opening hours. */
    private static final int MAX_GAP_MINUTES = 180;
    /** Between trips after midnight that a feed has partly on the evening and partly on the next day. */
    private static final int MAX_NIGHT_GAP_MINUTES = 60;

    private GtfsScheduleAnalyzer() {
    }

    public static LocalDate parseGtfsDate(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.length() == 8 && s.chars().allMatch(Character::isDigit)) {
            int y = Integer.parseInt(s.substring(0, 4));
            int m = Integer.parseInt(s.substring(4, 6));
            int d = Integer.parseInt(s.substring(6, 8));
            try {
                return LocalDate.of(y, m, d);
            } catch (DateTimeException ignored) {
                return null;
            }
        }
        if (s.length() >= 10) {
            try {
                return LocalDate.parse(s.substring(0, 10));
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    /**
     * Parses a GTFS time string (including {@code >= 24:00:00} overnight times) into seconds since midnight.
     */
    public static Integer parseGtfsSeconds(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        Matcher m = HHMMSS_PATTERN.matcher(s);
        if (m.matches()) {
            int h = Integer.parseInt(m.group(1));
            int min = Integer.parseInt(m.group(2));
            int sec = m.group(3) != null ? Integer.parseInt(m.group(3)) : 0;
            if (min >= 60 || sec >= 60) {
                return null;
            }
            return h * 3600 + min * 60 + sec;
        }
        try {
            long val = Long.parseLong(s);
            if (val > 200_000_000_000L) {
                return (int) (val / 1_000_000_000L);
            }
            if (val > 200_000_000L) {
                return (int) (val / 1_000_000L);
            }
            if (val > 200_000L) {
                return (int) (val / 1_000L);
            }
            return (int) val;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    /**
     * Parses a GTFS time string (including {@code >= 24:00:00} overnight times) into minutes since midnight.
     */
    public static Integer parseGtfsMinutes(String raw) {
        Integer secs = parseGtfsSeconds(raw);
        return secs == null ? null : secs / 60;
    }

    /**
     * Formats an OSM duration/interval value in {@code HH:MM} (when whole minutes) or {@code HH:MM:SS}.
     */
    public static String formatOsmDuration(int totalSeconds) {
        if (totalSeconds <= 0) {
            return "";
        }
        int h = totalSeconds / 3600;
        int m = (totalSeconds % 3600) / 60;
        int s = totalSeconds % 60;
        if (s == 0) {
            return String.format("%02d:%02d", h, m);
        }
        return String.format("%02d:%02d:%02d", h, m, s);
    }

    public static String computeMedianDuration(List<Integer> tripDurationSeconds) {
        if (tripDurationSeconds == null || tripDurationSeconds.isEmpty()) {
            return "";
        }
        List<Integer> positive = new ArrayList<>();
        for (Integer d : tripDurationSeconds) {
            if (d != null && d > 0) {
                positive.add(d);
            }
        }
        if (positive.isEmpty()) {
            return "";
        }
        Collections.sort(positive);
        int mid = positive.size() / 2;
        int medianSec = positive.size() % 2 == 1
            ? positive.get(mid)
            : (positive.get(mid - 1) + positive.get(mid)) / 2;
        // Round to nearest minute for clean OSM duration=HH:MM.
        int roundedSec = ((medianSec + 30) / 60) * 60;
        return formatOsmDuration(Math.max(60, roundedSec));
    }

    /**
     * Computes typical headway ({@code interval}) from per-date departure times (in seconds since midnight),
     * averaging consecutive gaps within operating windows ({@code <= 180 min}) and rounding to 30 seconds.
     * Days with fewer than 4 trips are ignored; if no day has at least 4 trips, returns {@code ""}.
     */
    public static String computeAverageInterval(Map<LocalDate, List<Integer>> departuresByDateSeconds) {
        if (departuresByDateSeconds == null || departuresByDateSeconds.isEmpty()) {
            return "";
        }
        long gapSum = 0;
        long gapCount = 0;
        for (List<Integer> deps : departuresByDateSeconds.values()) {
            if (deps == null || deps.size() < 4) {
                continue;
            }
            List<Integer> sorted = new ArrayList<>(deps);
            Collections.sort(sorted);
            for (int i = 1; i < sorted.size(); i++) {
                int gap = sorted.get(i) - sorted.get(i - 1);
                if (gap > 0 && gap <= MAX_GAP_MINUTES * 60) {
                    gapSum += gap;
                    gapCount++;
                }
            }
        }
        if (gapCount == 0) {
            return "";
        }
        int avgSec = (int) Math.round((double) gapSum / gapCount);
        // Round to nearest 30 seconds (supports e.g. 00:12:30 or 00:15).
        int rounded = ((avgSec + 15) / 30) * 30;
        return formatOsmDuration(Math.max(30, rounded));
    }

    public static double shapeDistanceKm(List<GtfsModels.GtfsShapePoint> shapePoints) {
        if (shapePoints == null || shapePoints.size() < 2) {
            return 0.0;
        }
        double metres = 0.0;
        for (int i = 1; i < shapePoints.size(); i++) {
            GtfsModels.GtfsShapePoint a = shapePoints.get(i - 1);
            GtfsModels.GtfsShapePoint b = shapePoints.get(i);
            metres += new org.openstreetmap.josm.data.coor.LatLon(a.getLat(), a.getLon())
                .greatCircleDistance(new org.openstreetmap.josm.data.coor.LatLon(b.getLat(), b.getLon()));
        }
        return metres / 1000.0;
    }

    public static String formatHhMm(int minute) {
        int h = minute / 60;
        int m = minute % 60;
        return String.format("%02d:%02d", h, m);
    }

    public static String dayWindows(List<Integer> sortedMinutes, int gapMinutes) {
        return formatWindows(clusters(sortedMinutes, gapMinutes));
    }

    /** Splits sorted minutes in {first, last} of each stretch without a gap of more than {@code gapMinutes}. */
    private static List<int[]> clusters(Collection<Integer> sortedMinutes, int gapMinutes) {
        List<int[]> clusters = new ArrayList<>();
        for (int minute : sortedMinutes) {
            int[] last = clusters.isEmpty() ? null : clusters.get(clusters.size() - 1);
            if (last == null || minute - last[1] > gapMinutes) {
                clusters.add(new int[] {minute, minute});
            } else {
                last[1] = minute;
            }
        }
        return clusters;
    }

    private static String formatWindows(List<int[]> windows) {
        return windows.stream().map(GtfsScheduleAnalyzer::formatWindow).collect(Collectors.joining(", "));
    }

    /** Formats a window that starts before 24:00 and may end after it, on the next day. */
    private static String formatWindow(int[] window) {
        if (window[0] == window[1]) {
            return formatHhMm(window[0]);
        }
        if (window[1] - window[0] >= DAY_MINUTES) {
            return "00:00-24:00";
        }
        return formatHhMm(window[0]) + "-" + formatHhMm(window[1] > DAY_MINUTES ? window[1] - DAY_MINUTES : window[1]);
    }

    public static String formatDayList(List<Integer> days1To7) {
        if (days1To7 == null || days1To7.isEmpty()) {
            return "";
        }
        List<Integer> sorted = new ArrayList<>(new TreeSet<>(days1To7));
        List<String> parts = new ArrayList<>();
        int runStart = sorted.get(0);
        int prev = runStart;
        for (int i = 1; i < sorted.size(); i++) {
            int d = sorted.get(i);
            if (d != prev + 1) {
                parts.add(formatDayRun(runStart, prev));
                runStart = d;
            }
            prev = d;
        }
        parts.add(formatDayRun(runStart, prev));
        return String.join(",", parts);
    }

    private static String formatDayRun(int start, int end) {
        if (start == end) {
            return DAY_NAMES.get(start - 1);
        }
        if (end == start + 1) {
            return DAY_NAMES.get(start - 1) + "," + DAY_NAMES.get(end - 1);
        }
        return DAY_NAMES.get(start - 1) + "-" + DAY_NAMES.get(end - 1);
    }

    /**
     * Formats when a variant runs as an {@code opening_hours} value.
     *
     * @param minutesByServiceDay the minutes at which a trip departs or arrives, for each day of service from Monday
     * on; they go on after 1440 for trips past midnight, as the times in the feed do
     * @return the value; empty if there are no minutes
     */
    public static String formatOpeningHours(List<Set<Integer>> minutesByServiceDay) {
        List<List<int[]>> windowsByDay = new ArrayList<>();
        for (Set<Integer> minutes : minutesByServiceDay) {
            windowsByDay.add(clusters(new TreeSet<>(minutes), MAX_GAP_MINUTES));
        }
        // a feed can also have the trips after midnight on the next day: they belong to the evening before
        List<int[]> tails = new ArrayList<>();
        for (int d = 0; d < 7; d++) {
            List<int[]> evening = windowsByDay.get((d + 6) % 7);
            List<int[]> day = windowsByDay.get(d);
            tails.add(!evening.isEmpty() && !day.isEmpty()
                && goesOn(evening.get(evening.size() - 1), day.get(0)) ? day.get(0) : null);
        }
        for (int d = 0; d < 7; d++) {
            int[] tail = tails.get(d);
            if (tail != null) {
                List<int[]> evening = windowsByDay.get((d + 6) % 7);
                int[] last = evening.get(evening.size() - 1);
                last[1] = Math.max(last[1], tail[1] + DAY_MINUTES);
                windowsByDay.get(d).remove(tail);
            }
        }

        // trips that only start after midnight are on the next day
        List<List<int[]>> windowsByDate = new ArrayList<>();
        for (int d = 0; d < 7; d++) {
            windowsByDate.add(new ArrayList<>());
        }
        for (int d = 0; d < 7; d++) {
            for (int[] window : windowsByDay.get(d)) {
                int later = window[0] / DAY_MINUTES;
                int start = window[0] - later * DAY_MINUTES;
                int end = window[1] - later * DAY_MINUTES;
                int date = d + later;
                // one that lasts a day or longer ends at midnight, and goes on from there on the next dates
                while (end - start >= DAY_MINUTES) {
                    windowsByDate.get(date++ % 7).add(new int[] {start, DAY_MINUTES});
                    start = 0;
                    end -= DAY_MINUTES;
                }
                if (end > 0 || date == d + later) {
                    windowsByDate.get(date % 7).add(new int[] {start, end});
                }
            }
        }
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int d = 0; d < 7; d++) {
            List<int[]> windows = windowsByDate.get(d);
            if (!windows.isEmpty()) {
                groups.computeIfAbsent(formatWindows(joined(windows)), k -> new ArrayList<>()).add(d + 1);
            }
        }
        return groups.entrySet().stream()
            .map(e -> formatDayList(e.getValue()) + " " + e.getKey())
            .collect(Collectors.joining("; "));
    }

    /** Returns the windows of a day in order, with those that follow each other within the gap as one. */
    private static List<int[]> joined(List<int[]> windows) {
        windows.sort(Comparator.comparingInt(w -> w[0]));
        List<int[]> out = new ArrayList<>();
        for (int[] window : windows) {
            int[] last = out.isEmpty() ? null : out.get(out.size() - 1);
            if (last == null || window[0] - last[1] > MAX_GAP_MINUTES) {
                out.add(window);
            } else {
                last[1] = Math.max(last[1], window[1]);
            }
        }
        return out;
    }

    /**
     * Tells whether the first window of a day is the end of the last one of the evening before. Where that already
     * has the trips after midnight, the window can also be the start of the morning, after a short night.
     */
    private static boolean goesOn(int[] evening, int[] morning) {
        int maxGap = evening[1] > DAY_MINUTES ? MAX_NIGHT_GAP_MINUTES : MAX_GAP_MINUTES;
        return morning[0] < 360 && morning[1] < 1260 && evening[0] < DAY_MINUTES && evening[1] >= 1260
            && morning[0] + DAY_MINUTES - evening[1] <= maxGap
            && morning[1] + DAY_MINUTES - evening[0] < DAY_MINUTES;
    }

    /**
     * Tells whether a variant has a short lifespan: it runs on dates that lie within {@code maxDays} days, from its
     * first to its last date, as a deviation for roadworks or an event does. A variant that runs on the first or on
     * the last date of the feed is not short-lived as far as the feed shows: the feed cuts its lifespan short, so
     * it may well have begun before or go on after.
     *
     * @param first the first date the variant runs on
     * @param last the last date the variant runs on
     * @param feedFirst the first date the feed covers
     * @param feedLast the last date the feed covers
     * @param maxDays the longest lifespan in days that counts as short; 0 or less: none does
     * @return whether the variant is short-lived
     */
    public static boolean isShortLived(LocalDate first, LocalDate last, LocalDate feedFirst, LocalDate feedLast,
        int maxDays) {
        if (maxDays <= 0 || first == null || last == null || feedFirst == null || feedLast == null) {
            return false;
        }
        if (!first.isAfter(feedFirst) || !last.isBefore(feedLast)) {
            return false;
        }
        return java.time.temporal.ChronoUnit.DAYS.between(first, last) + 1 <= maxDays;
    }

    public static final class Classification {
        private final ScheduleCategory category;
        private final String coverageLabel;
        private final List<LocalDate> exactDates;

        public Classification(ScheduleCategory category, String coverageLabel, List<LocalDate> exactDates) {
            this.category = category;
            this.coverageLabel = coverageLabel;
            this.exactDates = exactDates;
        }

        public ScheduleCategory getCategory() {
            return category;
        }

        public String getCoverageLabel() {
            return coverageLabel;
        }

        public List<LocalDate> getExactDates() {
            return exactDates;
        }
    }

    public static Classification classify(
        Set<Integer> activeWeekdays,
        Set<LocalDate> activeDatesSet,
        int[] feedWeekdayCounts
    ) {
        int activeDates = activeDatesSet.size();
        if (activeWeekdays.isEmpty()) {
            return new Classification(ScheduleCategory.UNKNOWN, "", List.of());
        }
        int expected = 0;
        for (int wd : activeWeekdays) {
            expected += feedWeekdayCounts[wd - 1];
        }
        double ratio = expected > 0 ? (double) activeDates / expected : 1.0;
        List<LocalDate> exactDates = activeDates <= 6
            ? activeDatesSet.stream().sorted().collect(Collectors.toList())
            : List.of();

        if (activeDates <= 2 || (expected >= 4 && ratio < 0.25)) {
            String wdStr = formatDayList(new ArrayList<>(activeWeekdays));
            return new Classification(ScheduleCategory.UNCOMMON, activeDates + "/" + expected + " " + wdStr, exactDates);
        }
        if (activeWeekdays.size() == 1) {
            int onlyWd = activeWeekdays.iterator().next();
            return new Classification(
                ScheduleCategory.SINGLE_DAY_WEEKLY,
                DAY_NAMES.get(onlyWd - 1) + " (" + activeDates + "/" + expected + ")",
                exactDates
            );
        }
        return new Classification(ScheduleCategory.REGULAR, "", exactDates);
    }

    public static List<String> buildNotes(
        Set<Integer> activeWeekdays,
        List<Set<Integer>> minutesByDay,
        Set<Integer> rawMinutes,
        Classification classification
    ) {
        List<String> notes = new ArrayList<>();
        if (activeWeekdays.isEmpty()) {
            if (!rawMinutes.isEmpty()) {
                List<Integer> sorted = new ArrayList<>(rawMinutes);
                Collections.sort(sorted);
                notes.add("Times found (" + dayWindows(sorted, MAX_GAP_MINUTES) + "), no calendar dates");
            } else {
                notes.add("No calendar dates or departure times in feed");
            }
            return notes;
        }

        if (classification.getCategory() == ScheduleCategory.UNCOMMON) {
            String datesStr = classification.getExactDates().stream()
                .map(ISO_DATE::format)
                .collect(Collectors.joining(", "));
            String suffix = datesStr.isEmpty() ? "" : ": " + datesStr;
            notes.add("Uncommon / event (" + classification.getCoverageLabel() + suffix + ")");
        } else if (classification.getCategory() == ScheduleCategory.SINGLE_DAY_WEEKLY) {
            notes.add("Single weekday (" + classification.getCoverageLabel() + ")");
        } else if (activeWeekdays.equals(Set.of(1, 2, 3, 4, 5))) {
            notes.add("Weekdays only (Mo-Fr)");
        } else if (activeWeekdays.equals(Set.of(6, 7))) {
            notes.add("Weekend only");
        } else if (!activeWeekdays.contains(7) && activeWeekdays.size() >= 5) {
            notes.add("Never on Sunday");
        } else if (activeWeekdays.size() <= 3) {
            notes.add("Only " + formatDayList(new ArrayList<>(activeWeekdays)));
        }

        List<Integer> allMinutes = new ArrayList<>();
        for (Set<Integer> dayMins : minutesByDay) {
            allMinutes.addAll(dayMins);
        }
        if (!allMinutes.isEmpty()) {
            boolean allNight = allMinutes.stream().allMatch(m -> m >= 1320 || m < 360);
            boolean anyLateOrNight = allMinutes.stream().anyMatch(m -> m >= 1320 || m < 300);
            if (allNight) {
                notes.add("Night only (22:00-06:00)");
            } else if (anyLateOrNight) {
                notes.add("Includes late/night trips");
            }
        }
        return notes;
    }
}
