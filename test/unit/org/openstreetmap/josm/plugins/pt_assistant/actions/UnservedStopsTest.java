// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Node;
import org.openstreetmap.josm.plugins.pt_assistant.actions.UnservedStops.Answer;

/** Tests what is asked about the stops that a route cannot serve. */
class UnservedStopsTest {

    @Test
    void afterRemoveAllNothingIsAsked() {
        Deque<Answer> answers = new ArrayDeque<>(List.of(Answer.KEEP, Answer.REMOVE, Answer.REMOVE_ALL));
        List<String> asked = new ArrayList<>();
        UnservedStops stops = new UnservedStops(number -> {
            asked.add(number);
            return answers.remove();
        });
        List<Boolean> removed = Stream.of("5-1", "5-2", "5-3", "5-4", "5-5")
            .map(number -> stops.remove(new Node(new LatLon(50, 4)), number)).toList();
        assertEquals(List.of(false, true, true, true, true), removed);
        assertEquals(List.of("5-1", "5-2", "5-3"), asked);
    }
}
