// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.event.ActionEvent;
import java.awt.event.WindowAdapter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import org.openstreetmap.josm.actions.relation.DownloadSelectedIncompleteMembersAction;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.Notification;
import org.openstreetmap.josm.gui.dialogs.relation.DownloadRelationMemberTask;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PersonalTransportMendRelationAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation.PublicTransportMendRelationAction;
import org.openstreetmap.josm.plugins.pt_assistant.data.TravelMode;
import org.openstreetmap.josm.plugins.pt_assistant.editor.EditorTags;
import org.openstreetmap.josm.plugins.pt_assistant.utils.NotificationUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Utils;

public class RoutingAction extends AbstractRelationEditorAction {
    GenericRelationEditor editor;
    /** The helper that was started last. */
    private PublicTransportMendRelationAction helper;

    public RoutingAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, IRelationEditorUpdateOn.MEMBER_TABLE_SELECTION, EditorTags.EACH_CHANGE);
        putValue(SHORT_DESCRIPTION, tr("Routing Helper"));
        new ImageProvider("dialogs/relation", "routing_assistance.svg").getResource().attachImageIcon(this, true);
        editor = (GenericRelationEditor) editorAccess.getEditor();
        updateEnabledState();
        editor.addWindowListener(new WindowEventHandler());
        editor.getRootPane().putClientProperty(RoutingAction.class, this);
    }

    /**
     * Starts the helper in an editor, as its button does.
     *
     * @param editor the editor
     * @return false if the helper is not for the route in it
     */
    public static boolean startIn(RelationEditor editor) {
        if (editor.getRootPane().getClientProperty(RoutingAction.class) instanceof RoutingAction action && action.isEnabled()) {
            action.actionPerformed(null);
            return true;
        }
        return false;
    }

    @Override
    protected void updateEnabledState() {
        // the tags as they are in the editor: the helper applies them before it starts
        final Relation curRel = EditorTags.of(editorAccess);
        setEnabled(
            getEditor() != null && getEditor().getRelation() != null &&
                (
                    (RouteUtils.isBusRoute(curRel) && curRel.hasTag("public_transport:version", "2")) ||
                        (RouteUtils.isPTRoute(curRel) && !RouteUtils.isBusRoute(curRel)) || TravelMode.of(curRel) != null
                )
        );
    }

    void callAction() {
        start(TravelMode.of(EditorTags.of(editorAccess)) != null
            ? new PersonalTransportMendRelationAction(editorAccess) : new PublicTransportMendRelationAction(editorAccess));
    }

    /** Starts this helper; the one before it stops, so that it does not listen to the keys any more. */
    void start(PublicTransportMendRelationAction next) {
        if (helper != null) {
            helper.stop();
        }
        helper = next;
        helper.initialise();
    }

    /** Starts the helper after a download, unless the editor was closed: applying that would make a new relation. */
    void startIfOpen() {
        if (editor.getRelation() != null) {
            callAction();
        }
    }

    @Override
    public void actionPerformed(ActionEvent e) {
        Relation relation = editor.getRelation();
        if (relation.hasIncompleteMembers()) {
            downloadIncompleteRelations(relation);
            new Notification(tr("Downloading incomplete relation members. Please wait until the download has finished."))
                .setIcon(JOptionPane.INFORMATION_MESSAGE).setDuration(3600).show();
        } else {
            callAction();
        }
    }

    private void downloadIncompleteRelations(Relation relation) {

        List<Relation> parents = Collections.singletonList(relation);

        Future<?> future = MainApplication.worker
            .submit(new DownloadRelationMemberTask(parents,
                Utils.filteredCollection(DownloadSelectedIncompleteMembersAction
                    .buildSetOfIncompleteMembers(new ArrayList<>(parents)), OsmPrimitive.class),
                MainApplication.getLayerManager().getEditLayer()));

        MainApplication.worker.submit(() -> {
            try {
                NotificationUtils.downloadWithNotifications(future, tr("Incomplete relations"));
                SwingUtilities.invokeLater(this::startIfOpen);
            } catch (InterruptedException | ExecutionException e1) {
                Logging.error(e1);
            }
        });
    }

    static class WindowEventHandler extends WindowAdapter { }
}
