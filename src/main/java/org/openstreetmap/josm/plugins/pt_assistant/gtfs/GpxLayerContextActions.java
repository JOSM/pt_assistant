// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.gtfs;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;

import javax.swing.AbstractAction;
import javax.swing.JOptionPane;

import org.openstreetmap.josm.data.osm.IRelation;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.properties.PropertiesDialog;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionGroup;
import org.openstreetmap.josm.gui.layer.GpxLayer;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorButton;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * Right-click context menu actions for the Tags/Membership pane ({@link PropertiesDialog})
 * and Relation Editor to select or isolate the GPX layer linked to a route relation.
 */
public final class GpxLayerContextActions {

    private GpxLayerContextActions() {
    }

    public static void installOnPropertiesDialog(PropertiesDialog dialog) {
        if (dialog == null) {
            return;
        }
        Supplier<Relation> tagSelectionSupplier = GpxLayerContextActions::selectedRelationInEditLayer;
        dialog.getPropertyPopupMenuHandler().addSeparator();
        dialog.getPropertyPopupMenuHandler().addAction(new SelectLinkedGpxAction(tagSelectionSupplier));
        dialog.getPropertyPopupMenuHandler().addAction(new ShowOnlyLinkedGpxAction(tagSelectionSupplier));

        Supplier<Relation> membershipSupplier = () -> {
            IRelation<?> rel = dialog.getSelectedMembershipRelation();
            return rel instanceof Relation r ? r : selectedRelationInEditLayer();
        };
        dialog.getMembershipPopupMenuHandler().addSeparator();
        dialog.getMembershipPopupMenuHandler().addAction(new SelectLinkedGpxAction(membershipSupplier));
        dialog.getMembershipPopupMenuHandler().addAction(new ShowOnlyLinkedGpxAction(membershipSupplier));
    }

    public static IRelationEditorActionGroup createRelationEditorActionGroup() {
        return new IRelationEditorActionGroup() {
            @Override
            public int order() {
                return 40;
            }

            @Override
            public List<AbstractRelationEditorAction> getActions(IRelationEditorActionAccess editorAccess) {
                return Arrays.asList(
                    new RelationEditorSelectGpxAction(editorAccess),
                    new RelationEditorShowOnlyGpxAction(editorAccess)
                );
            }
        };
    }

    public static boolean hasGpxForRelation(Relation relation) {
        return org.openstreetmap.josm.plugins.pt_assistant.data.GpxGuide.forRelation(
            relation, org.openstreetmap.josm.plugins.pt_assistant.validation.GpxItineraryChecker.collectLoadedGpxTracks()
        ) != null;
    }

    public static AbstractRelationEditorAction createRelationEditorAlignGpxAction(
        IRelationEditorActionAccess editorAccess
    ) {
        return new RelationEditorAlignGpxAction(editorAccess);
    }

    private static Relation selectedRelationInEditLayer() {
        OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
        if (layer == null) {
            return null;
        }
        Collection<Relation> selected = layer.getDataSet().getSelectedRelations();
        return selected.isEmpty() ? null : selected.iterator().next();
    }

    private static void performAction(Relation relation, boolean showOnly) {
        if (relation == null) {
            new Notification(tr("No route relation selected."))
                .setIcon(JOptionPane.INFORMATION_MESSAGE).show();
            return;
        }
        GpxLayer gpx = GtfsGpxLayerHelper.findLinkedGpxLayer(relation);
        if (gpx == null) {
            new Notification(tr("No open GPX layer matches this relation''s gtfs:shape_id or converted_by tag."))
                .setIcon(JOptionPane.INFORMATION_MESSAGE).show();
            return;
        }
        if (showOnly) {
            GtfsGpxLayerHelper.showOnlyGpxLayer(gpx);
        } else {
            GtfsGpxLayerHelper.selectGpxLayer(gpx);
        }
    }

    private static final class SelectLinkedGpxAction extends AbstractAction {
        private final Supplier<Relation> relationSupplier;

        SelectLinkedGpxAction(Supplier<Relation> relationSupplier) {
            super(tr("Select linked GPX layer"));
            new ImageProvider("dialogs/relation", "gpx_select.svg").getResource().attachImageIcon(this, true);
            this.relationSupplier = relationSupplier;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            performAction(relationSupplier.get(), false);
        }
    }

    private static final class ShowOnlyLinkedGpxAction extends AbstractAction {
        private final Supplier<Relation> relationSupplier;

        ShowOnlyLinkedGpxAction(Supplier<Relation> relationSupplier) {
            super(tr("Show only linked GPX layer"));
            new ImageProvider("dialogs/relation", "gpx_show_only.svg").getResource().attachImageIcon(this, true);
            this.relationSupplier = relationSupplier;
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            performAction(relationSupplier.get(), true);
        }
    }

    private static final class RelationEditorSelectGpxAction extends AbstractRelationEditorAction implements EditorButton.Placed {
        @Override
        public EditorButton place() {
            return EditorButton.GPX;
        }

        RelationEditorSelectGpxAction(IRelationEditorActionAccess editorAccess) {
            super(editorAccess);
            putValue(NAME, tr("Select linked GPX layer"));
            putValue(SHORT_DESCRIPTION, tr("Select the GPX layer linked to this relation in the Layer List"));
            new ImageProvider("dialogs/relation", "gpx_select.svg").getResource().attachImageIcon(this, true);
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(GtfsGpxLayerHelper.findLinkedGpxLayer(editorAccess.getEditor().getRelation()) != null);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            performAction(editorAccess.getEditor().getRelation(), false);
        }
    }

    private static final class RelationEditorShowOnlyGpxAction extends AbstractRelationEditorAction implements EditorButton.Placed {
        @Override
        public EditorButton place() {
            return EditorButton.GPX;
        }

        RelationEditorShowOnlyGpxAction(IRelationEditorActionAccess editorAccess) {
            super(editorAccess);
            putValue(NAME, tr("Show only linked GPX layer"));
            putValue(SHORT_DESCRIPTION, tr("Show only the GPX layer linked to this relation and hide all other GPX layers"));
            new ImageProvider("dialogs/relation", "gpx_show_only.svg").getResource().attachImageIcon(this, true);
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(GtfsGpxLayerHelper.findLinkedGpxLayer(editorAccess.getEditor().getRelation()) != null);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            performAction(editorAccess.getEditor().getRelation(), true);
        }
    }

    private static final class RelationEditorAlignGpxAction extends AbstractRelationEditorAction implements EditorButton.Placed {
        @Override
        public EditorButton place() {
            return EditorButton.WAYS_ALONG_GPX;
        }

        private static final long serialVersionUID = 1L;

        RelationEditorAlignGpxAction(IRelationEditorActionAccess editorAccess) {
            super(editorAccess);
            putValue(NAME, tr("Add/remove ways along GPX"));
            putValue(SHORT_DESCRIPTION,
                tr("Use the linked GPX track to add suitable route ways and remove ways that leave the track"));
            new ImageProvider("dialogs/relation", "gpx_select.svg").getResource().attachImageIcon(this, true);
            updateEnabledState();
        }

        @Override
        protected void updateEnabledState() {
            setEnabled(hasGpxForRelation(editorAccess.getEditor().getRelation()));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (isEnabled()) {
                new org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PublicTransportMendRelationAction(
                    editorAccess).actionPerformed(e);
            }
        }
    }
}
