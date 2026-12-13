// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.DiagramStop;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.Kind;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.PlacePos;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.Result;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.Style;
import org.openstreetmap.josm.plugins.pt_assistant.editor.LineDiagramLayout.Variant;

class LineDiagramLayoutTest {

    /** A stop at x hundred metres east; the opposite direction's stop is a different object across the road. */
    private static DiagramStop stop(String name, int hundredMetres, String side) {
        return new DiagramStop(name, new LatLon(51.0 + (side.equals("b") ? 0.0002 : 0), 4.0 + hundredMetres * 0.0014),
            name + "/" + side + "/" + hundredMetres, null);
    }

    private static Variant variant(String label, Kind kind, DiagramStop... stops) {
        return new Variant(label, kind, Color.BLUE, List.of(stops), label);
    }

    private static Map<String, PlacePos> byName(Result result, int strip) {
        Map<String, PlacePos> out = new HashMap<>();
        for (PlacePos p : result.places()) {
            out.merge(p.place().name(), p, (a, b) -> strip == 0 ? (a.y() <= b.y() ? a : b) : (a.y() >= b.y() ? a : b));
        }
        return out;
    }

    private List<Variant> line() {
        // main: A B C D E; branch: A B X Y E (leaves after B, rejoins at E); return: E D C B A on the other side
        List<Variant> variants = new ArrayList<>();
        variants.add(variant("main", Kind.ROUTE, stop("A", 0, "a"), stop("B", 1, "a"), stop("C", 2, "a"),
            stop("D", 3, "a"), stop("E", 4, "a")));
        variants.add(variant("branch", Kind.ROUTE, stop("A", 0, "a"), stop("B", 1, "a"), stop("X", 20, "a"),
            stop("Y", 30, "a"), stop("E", 4, "a")));
        variants.add(variant("return", Kind.ROUTE, stop("E", 4, "b"), stop("D", 3, "b"), stop("C", 2, "b"),
            stop("B", 1, "b"), stop("A", 0, "b")));
        variants.add(variant("short", Kind.GTFS_UNMAPPED, stop("B", 1, "a"), stop("C", 2, "a")));
        return variants;
    }

    @Test
    void foldedMapPutsBothDirectionsOnOneLineAndBranchesBeside() {
        Result result = LineDiagramLayout.layout(line(), Style.FOLDED, false);
        Map<String, PlacePos> at = byName(result, 0);
        assertEquals(7, result.places().size(), "A B C D E X Y, both directions folded");
        // order along the line
        assertTrue(at.get("A").x() < at.get("B").x());
        assertTrue(at.get("B").x() < at.get("C").x());
        assertTrue(at.get("D").x() < at.get("E").x());
        assertTrue(at.get("B").x() < at.get("X").x() && at.get("X").x() < at.get("Y").x()
            && at.get("Y").x() < at.get("E").x());
        // the main line on one track, the branch beside it
        assertEquals(at.get("A").y(), at.get("C").y());
        assertEquals(at.get("X").y(), at.get("Y").y());
        assertTrue(at.get("X").y() != at.get("A").y());
        // served in both directions, except the branch
        assertTrue(at.get("C").forward() && at.get("C").backward());
        assertTrue(at.get("X").forward() && !at.get("X").backward());
        // the return runs reversed, the GTFS variant is kept as is
        assertTrue(result.paths().get(2).reversed());
        assertFalse(result.paths().get(3).reversed());
        assertEquals(Kind.GTFS_UNMAPPED, result.paths().get(3).variant().kind());
        assertEquals(2, result.paths().get(3).points().size());
    }

    @Test
    void portraitSwapsTheAxes() {
        Result landscape = LineDiagramLayout.layout(line(), Style.FOLDED, false);
        Result portrait = LineDiagramLayout.layout(line(), Style.FOLDED, true);
        assertEquals(landscape.width(), portrait.height());
        assertEquals(landscape.height(), portrait.width());
        Map<String, PlacePos> l = byName(landscape, 0);
        Map<String, PlacePos> p = byName(portrait, 0);
        assertEquals(l.get("C").x(), p.get("C").y());
        assertEquals(l.get("C").y(), p.get("C").x());
    }

    @Test
    void perDirectionAndPerVariantAlignSharedStopsInColumns() {
        Result perDirection = LineDiagramLayout.layout(line(), Style.PER_DIRECTION, false);
        // C is drawn once per direction, in the same column
        List<PlacePos> cs = perDirection.places().stream().filter(p -> p.place().name().equals("C")).toList();
        assertEquals(2, cs.size());
        assertEquals(cs.get(0).x(), cs.get(1).x());
        assertTrue(cs.get(0).y() != cs.get(1).y());

        Result rows = LineDiagramLayout.layout(line(), Style.PER_VARIANT, false);
        assertEquals(3.0, rows.height());
        List<PlacePos> bs = rows.places().stream().filter(p -> p.place().name().equals("B")).toList();
        assertEquals(4, bs.size(), "B in every variant's row");
        assertEquals(1, bs.stream().mapToDouble(PlacePos::x).distinct().count());
    }

    @Test
    void sameNameFarApartStaysTwoPlaces() {
        List<Variant> variants = List.of(
            variant("one", Kind.ROUTE, stop("Kerk", 0, "a"), stop("Markt", 1, "a")),
            variant("two", Kind.ROUTE, stop("Kerk", 50, "a"), stop("Markt", 1, "b")));
        Result result = LineDiagramLayout.layout(variants, Style.FOLDED, false);
        assertEquals(3, result.places().size(), "Kerk 5 km apart are two places; Markt across the road is one");
    }
}
