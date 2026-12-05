package org.openstreetmap.josm.plugins.pt_assistant.gui;


import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;


class PTAssistantPaintVisitorTest {

    @Test
    void testRouteRefTagComparator() {
        final Comparator<String> c = new PTAssistantPaintVisitor.RefTagComparator();
        assertEquals(0, c.compare("", ""));
        assertEquals(0, c.compare(null, ""));
        assertEquals(0, c.compare("", null));
        assertEquals(0, c.compare(null, null));

        assertTrue(c.compare(null, "1") < 0);
        assertTrue(c.compare("1", null) > 0);

        assertTrue(c.compare("1", "a") < 0);
        assertTrue(c.compare("a", "1") > 0);

        assertEquals(0, c.compare("ABC", "ABC"));
        assertEquals(0, c.compare("1", "1"));
        assertEquals(0, c.compare("42", "42"));

        final List<String> listToSort = Arrays.asList("ABC", "1", "123", "42", "123a", "5Ä", "Ä5", "19999999999", "54321", "");
        listToSort.sort(c);

        assertEquals(Arrays.asList("", "1", "5Ä", "42", "123", "123a", "54321", "19999999999", "ABC", "Ä5"), listToSort);
    }

    @Test
    void testShouldShowLabelsRespectsConfiguredZoomScale() {
        assertTrue(PTProperties.HIDE_LABELS_ABOVE_SCALE.getDefaultValue());
        assertEquals(0.7, PTProperties.LABEL_MAX_SCALE.getDefaultValue(), 1e-6);

        assertTrue(PTAssistantPaintVisitor.shouldShowLabels(0.5, true, 0.7));
        assertFalse(PTAssistantPaintVisitor.shouldShowLabels(0.7, true, 0.7));
        assertFalse(PTAssistantPaintVisitor.shouldShowLabels(1.5, true, 0.7));
        assertFalse(PTAssistantPaintVisitor.shouldShowLabels(0.1, true, 0.0));

        assertTrue(PTAssistantPaintVisitor.shouldShowLabels(2.0, true, 5.0));
        assertTrue(PTAssistantPaintVisitor.shouldShowLabels(10.0, false, 0.7));
    }
}
