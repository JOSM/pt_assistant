// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteDataManager;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTStop;

/**
 * Suggests the tags of a route that follow from its stops: from and to, and the name that follows from these. The
 * suggested name changes when from or to is not accepted.
 */
public final class RouteTagSuggestions {

    /**
     * A tag to change.
     *
     * @param key the key
     * @param now the value it has; empty if there is none
     * @param suggested the value to give it; empty to remove the tag
     */
    public record Suggestion(String key, String now, String suggested) {
    }

    private final Relation route;
    private final RouteNames names;
    private final String first;
    private final String last;
    private final Set<String> refused = new HashSet<>();

    /**
     * Creates the suggestions for a route; all are accepted at first.
     *
     * @param route the route, with its members in order; those that are not downloaded are left out
     * @param names how the routes of its operator are named; null if that is not known
     */
    public RouteTagSuggestions(Relation route, RouteNames names) {
        this.route = new Relation();
        this.route.setKeys(route.getKeys());
        this.route.setMembers(route.getMembers().stream().filter(m -> !m.getMember().isIncomplete()).toList());
        this.names = names;
        PTRouteDataManager manager = new PTRouteDataManager(this.route);
        this.first = nameOf(manager.getFirstStop());
        this.last = nameOf(manager.getLastStop());
    }

    private static String nameOf(PTStop stop) {
        return stop == null ? "" : GtfsModels.singleSpaced(stop.getName());
    }

    /**
     * Accepts or refuses the suggestion for a tag.
     *
     * @param key the key
     * @param accept whether it is accepted
     */
    public void accept(String key, boolean accept) {
        if (accept) {
            refused.remove(key);
        } else {
            refused.add(key);
        }
    }

    /**
     * Returns whether the suggestion for a tag is accepted.
     *
     * @param key the key
     * @return true if it is, also if there is none
     */
    public boolean isAccepted(String key) {
        return !refused.contains(key);
    }

    /**
     * Returns the tags to change, given which of from and to are accepted.
     *
     * @return the suggestions, also those that are refused
     */
    public List<Suggestion> list() {
        List<Suggestion> out = new ArrayList<>();
        Map<String, String> before = route.getKeys();
        Map<String, String> after = new LinkedHashMap<>(before);
        suggest(out, after, "from", first);
        suggest(out, after, "to", last);
        String name = before.getOrDefault("name", "");
        if (names != null && names.removesName()) {
            if (!name.isEmpty() && (RouteNames.isComposed(name, before) || RouteNames.isComposed(name, after))) {
                out.add(new Suggestion("name", name, ""));
            }
            String note = names.note(before, after);
            if (note != null) {
                out.add(new Suggestion("note", before.getOrDefault("note", ""), note));
            }
        } else if (after.containsKey("from") && after.containsKey("to")) {
            suggest(out, after, "name", composedName(after));
        }
        return out;
    }

    /** Returns the suggestions that are accepted. */
    public List<Suggestion> accepted() {
        return list().stream().filter(s -> isAccepted(s.key())).toList();
    }

    private void suggest(List<Suggestion> out, Map<String, String> tags, String key, String value) {
        String now = tags.getOrDefault(key, "");
        if (!value.isEmpty() && !value.equals(now)) {
            out.add(new Suggestion(key, now, value));
            if (isAccepted(key)) {
                tags.put(key, value);
            }
        }
    }

    private String composedName(Map<String, String> tags) {
        Relation tagged = new Relation();
        tagged.setKeys(tags);
        PTRouteDataManager manager = new PTRouteDataManager(tagged);
        return names == null ? manager.getComposedName() : manager.getComposedName(names);
    }
}
