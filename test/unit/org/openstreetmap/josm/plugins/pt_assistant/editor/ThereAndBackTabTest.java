// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.editor;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import javax.swing.JLabel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;

import org.junit.jupiter.api.Test;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTable;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.gui.tagging.TagEditorModel;
import org.openstreetmap.josm.plugins.pt_assistant.TestEditors;
import org.openstreetmap.josm.plugins.pt_assistant.TestFiles;
import org.openstreetmap.josm.plugins.pt_assistant.editor.ThereAndBackRows.Kind;
import org.openstreetmap.josm.plugins.pt_assistant.editor.ThereAndBackRows.Row;
import org.openstreetmap.josm.testutils.annotations.BasicPreferences;
import org.openstreetmap.josm.testutils.annotations.Main;
import org.openstreetmap.josm.testutils.annotations.Projection;

/** Tests of {@link ThereAndBackTab}, with cycle highway F18. */
@BasicPreferences
@Main
@Projection
class ThereAndBackTabTest {
    private MemberTable memberTable;
    private MemberTableModel members;
    private final TagEditorModel tags = new TagEditorModel();

    private ThereAndBackTab tabOf(InputStream file) {
        DataSet ds = TestFiles.importOsmFile(file, "F18");
        Relation f18 = (Relation) ds.getPrimitiveById(13030631, OsmPrimitiveType.RELATION);
        members = TestEditors.memberTable(f18);
        members.populate(f18);
        tags.initFromPrimitive(f18);
        memberTable = new MemberTable(new OsmDataLayer(ds, "F18", null), f18, members);
        return new ThereAndBackTab(TestEditors.access(tags, memberTable, members));
    }

    @Test
    void theWaysThereAndBackAreNextToEachOther() {
        ThereAndBackTab tab = tabOf(TestFiles.F18_AFTER());
        List<Row> rows = tab.rows();
        int part = IntStream.range(0, rows.size()).filter(i -> rows.get(i).left() == 84).findFirst().orElseThrow() + 1;

        assertEquals(Kind.PART, rows.get(part).kind());
        assertEquals("The directions part here", tab.text(part, 0));
        for (int i = 0; i < 5; i++) {
            assertEquals(85 + i, rows.get(part + 1 + i).member(0));
            assertEquals(91 + i, rows.get(part + 1 + i).member(1));
        }
        assertEquals("\u2193 Guido Gezellestraat", tab.text(part + 6, 0));
        assertEquals("", tab.text(part + 6, 1));
        assertEquals(Kind.JOIN, rows.get(part + 7).kind());
        assertEquals("\u2195 Veert", tab.text(part + 8, 0));
        assertEquals(96, rows.get(part + 8).member(1), "the last way goes over both columns");
        assertEquals(part + 9, rows.size());
    }

    @Test
    void theWaysThatGoBothWaysAreInTheMiddle() {
        ThereAndBackTab tab = tabOf(TestFiles.F18_AFTER());
        for (int row = 0; row < tab.rows().size(); row++) {
            for (int column = 0; column < 2; column++) {
                JLabel cell = (JLabel) tab.table().prepareRenderer(tab.table().getCellRenderer(row, column), row, column);
                assertEquals(tab.rows().get(row).isWhole() ? SwingConstants.CENTER : SwingConstants.LEADING,
                    cell.getHorizontalAlignment(), cell.getText());
            }
        }
    }

    @Test
    void everyMemberIsShownOnce() {
        for (InputStream file : List.of(TestFiles.F18_BEFORE(), TestFiles.F18_AFTER())) {
            List<Row> rows = tabOf(file).rows();
            assertEquals(IntStream.range(0, members.getRowCount()).boxed().toList(),
                rows.stream().flatMapToInt(r -> IntStream.of(r.left(), r.right())).filter(i -> i >= 0).sorted().boxed().toList());
        }
    }

    @Test
    void theSelectionIsThatOfTheEditor() {
        ThereAndBackTab tab = tabOf(TestFiles.F18_AFTER());
        int row = IntStream.range(0, tab.rows().size()).filter(i -> tab.rows().get(i).right() == 95).findFirst().orElseThrow();

        tab.table().changeSelection(row, 1, false, false);

        assertArrayEquals(new int[] {95}, memberTable.getSelectedRows());
    }

    private static int rowOf(ThereAndBackTab tab, int member) {
        return IntStream.range(0, tab.rows().size()).filter(i -> tab.rows().get(i).left() == member || tab.rows().get(i).right() == member)
            .findFirst().orElseThrow();
    }

    @Test
    void onlyTheCellsThatWereClickedAreSelected() {
        ThereAndBackTab tab = tabOf(TestFiles.F18_AFTER());
        tab.table().changeSelection(rowOf(tab, 85), 0, false, false);
        tab.table().changeSelection(rowOf(tab, 95), 1, true, false);
        assertArrayEquals(new int[] {85, 95}, memberTable.getSelectedRows());

        tab.table().changeSelection(rowOf(tab, 85), 0, true, false);
        assertArrayEquals(new int[] {95}, memberTable.getSelectedRows(), "a second time takes it away");

        tab.table().changeSelection(rowOf(tab, 86), 0, false, false);
        tab.table().changeSelection(rowOf(tab, 88), 0, false, true);
        assertArrayEquals(new int[] {86, 87, 88}, memberTable.getSelectedRows(), "a range in one column");
    }

    @Test
    void theTabFollowsTheTags() throws Exception {
        ThereAndBackTab tab = tabOf(TestFiles.F18_AFTER());
        int odd = rowOf(tab, 65);
        assertTrue(tab.text(odd, 0).endsWith("needs a role"));

        Relation foot = busRoute();
        foot.put("route", "foot");
        tags.initFromPrimitive(foot);
        SwingUtilities.invokeAndWait(() -> { });
        assertFalse(tab.text(odd, 0).endsWith("needs a role"), "people can walk both ways along a oneway street");

        tags.initFromPrimitive(busRoute());
        SwingUtilities.invokeAndWait(() -> { });
        assertEquals(List.of(), tab.rows());
        assertEquals("This is no bicycle, foot or horse route.", tab.summary());
    }

    @Test
    void aRouteWithoutWaysIsSaidToHaveNone() throws Exception {
        ThereAndBackTab tab = tabOf(TestFiles.F18_AFTER());
        members.remove(IntStream.range(0, members.getRowCount()).toArray());
        SwingUtilities.invokeAndWait(() -> { });
        assertEquals("The route has no ways yet.", tab.summary());
    }

    @Test
    void theTabSaysThatAWayIsHidden() throws Exception {
        ThereAndBackTab tab = tabOf(TestFiles.F18_AFTER());
        members.setValue(95, new RelationMember("forward", new Way(123456789L)));
        members.fireTableDataChanged();
        SwingUtilities.invokeAndWait(() -> { });
        assertEquals("A way that is not downloaded hides where the directions join", tab.text(rowOf(tab, 90) + 1, 0));
    }

    private static Relation busRoute() {
        Relation bus = new Relation();
        bus.put("type", "route");
        bus.put("route", "bus");
        return bus;
    }

    private String roleCell(int member) {
        Component c = memberTable.prepareRenderer(memberTable.getCellRenderer(member, 0), member, 0);
        return ((JLabel) c).getText();
    }

    @Test
    void theListOfJosmTellsThereFromBack() {
        tabOf(TestFiles.F18_AFTER());

        assertEquals("backward  \u2193 there", roleCell(85));
        assertEquals("forward  \u2191 back", roleCell(92));
        assertEquals("", roleCell(96));
        assertTrue(roleCell(65).endsWith("needs a role"));
        assertEquals("backward", members.getValue(85).getRole(), "the role itself stays as it is");

        members.updateRole(new int[] {85}, "");
        assertEquals("", roleCell(85));

        tags.initFromPrimitive(busRoute());
        assertEquals("forward", roleCell(86), "only for the routes that it is meant for");
    }

    @Test
    void theTabWaitsForABicycleRoute() {
        tags.initFromPrimitive(busRoute());
        int before = tags.getTableModelListeners().length;
        ThereAndBackTab.addTo(TestEditors.access(tags, null, null));
        assertEquals(before + 1, tags.getTableModelListeners().length);
    }

    @Test
    void theWaysArePutInOrder() {
        ThereAndBackTab tab = tabOf(TestFiles.F18_AFTER());
        assertFalse(tab.sortButton().isVisible());
        List<RelationMember> right = IntStream.range(0, members.getRowCount()).mapToObj(members::getValue).toList();
        List<RelationMember> wrong = new ArrayList<>(right);
        wrong.add(85, wrong.remove(93));
        IntStream.range(0, wrong.size()).forEach(i -> members.setValue(i, wrong.get(i)));
        members.fireTableDataChanged();
        tab.refresh();
        assertTrue(tab.sortButton().isVisible());
        assertTrue(tab.rows().stream().anyMatch(r -> r.member(1) == 85), "it is shown in its place");

        tab.sortButton().doClick();
        tab.refresh();
        assertEquals(right, IntStream.range(0, members.getRowCount()).mapToObj(members::getValue).toList());
        assertFalse(tab.sortButton().isVisible());
    }
}
