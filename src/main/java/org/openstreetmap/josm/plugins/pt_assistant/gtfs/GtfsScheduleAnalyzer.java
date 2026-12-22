// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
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
                if (gap > 0 && gap <= 180 * 60) {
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
        return dayWindows(sortedMinutes, gapMinutes, false);
    }

    public static String dayWindows(List<Integer> sortedMinutes, int gapMinutes, boolean allowOvernightWrap) {
        if (sortedMinutes == null || sortedMinutes.isEmpty()) {
            return "";
        }
        List<int[]> clusters = new ArrayList<>();
        int start = sortedMinutes.get(0);
        int prev = start;
        for (int i = 1; i < sortedMinutes.size(); i++) {
            int cur = sortedMinutes.get(i);
            if (cur - prev > gapMinutes) {
                clusters.add(new int[] {start, prev});
                start = cur;
            }
            prev = cur;
        }
        clusters.add(new int[] {start, prev});

        if (allowOvernightWrap && clusters.size() >= 2) {
            int[] first = clusters.get(0);
            int[] last = clusters.get(clusters.size() - 1);
            if (first[0] < 360 && last[1] >= 1260 && (1440 - last[1]) + first[0] <= gapMinutes) {
                List<int[]> merged = new ArrayList<>(clusters.subList(1, clusters.size() - 1));
                merged.add(new int[] {last[0], first[1]});
                clusters = merged;
            }
        }

        return clusters.stream()
            .map(c -> c[0] == c[1] ? formatHhMm(c[0]) : formatHhMm(c[0]) + "-" + formatHhMm(c[1]))
            .collect(Collectors.joining(", "));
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

    public static String formatOpeningHours(List<Set<Integer>> minutesByDay) {
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int d = 1; d <= 7; d++) {
            Set<Integer> mins = minutesByDay.get(d - 1);
            if (mins.isEmpty()) {
                continue;
            }
            List<Integer> sorted = new ArrayList<>(mins);
            Collections.sort(sorted);
            boolean prevDayActive = !minutesByDay.get((d + 5) % 7).isEmpty();
            boolean nextDayActive = !minutesByDay.get(d % 7).isEmpty();
            String window = dayWindows(sorted, 180, prevDayActive && nextDayActive);
            if (!window.isEmpty()) {
                groups.computeIfAbsent(window, k -> new ArrayList<>()).add(d);
            }
        }
        if (groups.isEmpty()) {
            return "";
        }
        return groups.entrySet().stream()
            .map(e -> formatDayList(e.getValue()) + " " + e.getKey())
            .collect(Collectors.joining("; "));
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
                notes.add("Times found (" + dayWindows(sorted, 180) + "), no calendar dates");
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
