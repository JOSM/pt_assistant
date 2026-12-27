// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Tag edits as one map: a key with a value sets that value, a key with {@code null} removes the tag. Shared by the
 * analyzers that propose edits and the updaters that apply them, so that both treat set, removed and unchanged tags
 * the same way.
 */
final class TagEdits {

    private TagEdits() {
    }

    /**
     * Returns the edits that {@code toSet} and {@code toRemove} describe, in one map. Blank keys and blank values are
     * left out.
     */
    static Map<String, String> of(Map<String, String> toSet, Set<String> toRemove) {
        Map<String, String> edits = new LinkedHashMap<>();
        toSet.forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null && !v.isBlank()) {
                edits.put(k, v);
            }
        });
        for (String k : toRemove) {
            if (k != null && !k.isBlank()) {
                edits.put(k, null);
            }
        }
        return edits;
    }

    /** Returns the tags that {@code edits} sets. */
    static Map<String, String> toSet(Map<String, String> edits) {
        Map<String, String> out = new LinkedHashMap<>();
        edits.forEach((k, v) -> {
            if (v != null) {
                out.put(k, v);
            }
        });
        return out;
    }

    /** Returns the keys that {@code edits} removes. */
    static Set<String> toRemove(Map<String, String> edits) {
        Set<String> out = new LinkedHashSet<>();
        edits.forEach((k, v) -> {
            if (v == null) {
                out.add(k);
            }
        });
        return out;
    }

    /**
     * Merges the edits of several rows for one object. Returns {@code null} if two rows disagree: different values
     * for one key, or one sets a key that another removes.
     */
    static <T> Map<String, String> merge(List<T> rows, Function<T, Map<String, String>> toSet,
                                         Function<T, Set<String>> toRemove) {
        Map<String, String> merged = new LinkedHashMap<>();
        for (T row : rows) {
            for (Map.Entry<String, String> e : of(toSet.apply(row), toRemove.apply(row)).entrySet()) {
                if (merged.containsKey(e.getKey()) && !Objects.equals(merged.get(e.getKey()), e.getValue())) {
                    return null;
                }
                merged.put(e.getKey(), e.getValue());
            }
        }
        return merged;
    }

    /** Drops the edits that would change nothing on an object with {@code tags}. */
    static void dropNoOps(Map<String, String> tags, Map<String, String> edits) {
        edits.entrySet().removeIf(e -> Objects.equals(trimToNull(tags.get(e.getKey())), trimToNull(e.getValue())));
    }

    /** Returns whether {@code edits} only take double spaces out of {@code tags}, which is no reason to report an object. */
    static boolean onlySpaces(Map<String, String> tags, Map<String, String> edits) {
        return edits.entrySet().stream().allMatch(e -> e.getValue() != null && tags.get(e.getKey()) != null
            && GtfsModels.singleSpaced(tags.get(e.getKey())).equals(GtfsModels.singleSpaced(e.getValue())));
    }

    /** Returns the value of {@code key} once {@code edits} are applied to {@code tags}, empty if it has none. */
    static String after(Map<String, String> tags, Map<String, String> edits, String key) {
        String v = edits.containsKey(key) ? edits.get(key) : tags.get(key);
        return v == null ? "" : v.trim();
    }

    /** Returns whether every key in {@code keys} has the same value in {@code live} as in {@code cached}. */
    static boolean unchanged(Map<String, String> live, Map<String, String> cached, Collection<String> keys) {
        for (String k : keys) {
            if (!Objects.equals(trimToNull(live.get(k)), trimToNull(cached.get(k)))) {
                return false;
            }
        }
        return true;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
