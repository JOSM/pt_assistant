// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.pt_assistant.gui.RememberedQuestion;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;

/** Tests which answers to the questions about GPX tracks are kept. */
@BasicPreferences
class GpxQuestionTest {

    @BeforeEach
    @AfterEach
    void askAgain() {
        GpxQuestion.LOAD.put(GpxQuestion.Load.ASK);
        GpxQuestion.SHOW.put(GpxQuestion.Show.ASK);
    }

    @Test
    void onlyAnAnswerForGoodIsKept() {
        assertEquals(GpxQuestion.Load.NO, RememberedQuestion.answered(GpxQuestion.LOAD, GpxQuestion.Load.NO, false));
        assertEquals(GpxQuestion.Load.ASK, GpxQuestion.LOAD.get());
        assertNull(RememberedQuestion.answered(GpxQuestion.LOAD, null, true), "the window was closed");
        assertEquals(GpxQuestion.Load.ASK, GpxQuestion.LOAD.get());
        assertEquals(GpxQuestion.Load.LINE, RememberedQuestion.answered(GpxQuestion.LOAD, GpxQuestion.Load.LINE, true));
        assertEquals(GpxQuestion.Load.LINE, GpxQuestion.LOAD.get());
        assertEquals(GpxQuestion.Show.ASK, GpxQuestion.SHOW.get(), "the other question is still asked");
    }

    @Test
    void whatWasAnsweredForGoodIsNotAskedAgain() {
        GpxQuestion.SHOW.put(GpxQuestion.Show.ONLY);
        assertEquals(GpxQuestion.Show.ONLY, GpxQuestion.ask(GpxQuestion.SHOW, GpxQuestion.Show.ASK, "title", "text", Map.of()));
    }
}
