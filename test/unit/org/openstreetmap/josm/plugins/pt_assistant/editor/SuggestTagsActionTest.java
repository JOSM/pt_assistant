// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.gui.tagging.TagEditorModel;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.RouteTagSuggestions.Suggestion;

/** Tests what the accepted suggestions do to the tags in the editor. */
class SuggestTagsActionTest {

    @Test
    void changesAddsAndRemovesTags() {
        TagEditorModel tags = new TagEditorModel();
        tags.initFromTags(Map.of("from", "A", "name", "Bus 5", "ref", "5"));
        SuggestTagsAction.apply(List.of(new Suggestion("from", "A", "B"), new Suggestion("to", "", "C"),
            new Suggestion("name", "Bus 5", "")), tags);
        assertEquals(Map.of("from", "B", "to", "C", "ref", "5"), tags.getTags());
        assertTrue(tags.isDirty());
    }
}
