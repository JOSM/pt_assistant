// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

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

    public static final String[] DAY_NAMES = {"Mo", "Tu", "We", "Th", "Fr", "Sa", "Su"};
    private static final Pattern HHMM_PATTERN = Pattern.compile("^(\\d+):(\\d{2})(?::\\d{2}(?:\\.\\d+)?)?$");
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
            return LocalDate.of(y, m, d);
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
     * Parses a GTFS time string (including {@code >= 24:00:00} overnight times) into minutes since midnight.
     */
    public static Integer parseGtfsMinutes(String raw) {
        if (raw == null) {
            return null;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return null;
        }
        Matcher m = HHMM_PATTERN.matcher(s);
        if (m.matches()) {
            return Integer.parseInt(m.group(1)) * 60 + Integer.parseInt(m.group(2));
        }
        try {
            long val = Long.parseLong(s);
            if (val > 200_000_000_000L) {
                return (int) (val / 60_000_000_000L);
            }
            if (val > 200_000_000L) {
                return (int) (val / 60_000_000L);
            }
            if (val > 200_000L) {
                return (int) (val / 60_000L);
            }
            return (int) (val / 60L);
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    public static String formatHhMm(int minute) {
        int h = minute / 60;
        int m = minute % 60;
        return String.format("%02d:%02d", h, m);
    }

    public static String dayWindows(List<Integer> sortedMinutes, int gapMinutes) {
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

        if (clusters.size() >= 2) {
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
            return DAY_NAMES[start - 1];
        }
        if (end == start + 1) {
            return DAY_NAMES[start - 1] + "," + DAY_NAMES[end - 1];
        }
        return DAY_NAMES[start - 1] + "-" + DAY_NAMES[end - 1];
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
            String window = dayWindows(sorted, 180);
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
                DAY_NAMES[onlyWd - 1] + " (" + activeDates + "/" + expected + ")",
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
