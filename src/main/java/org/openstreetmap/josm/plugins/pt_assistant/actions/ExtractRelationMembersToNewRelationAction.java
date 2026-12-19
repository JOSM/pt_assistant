// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions;

import static java.util.Collections.emptyList;

import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import javax.swing.JCheckBox;
import javax.swing.JOptionPane;
import javax.swing.JTextField;

import org.openstreetmap.josm.command.AddCommand;
import org.openstreetmap.josm.command.ChangeCommand;
import org.openstreetmap.josm.command.Command;
import org.openstreetmap.josm.command.SequenceCommand;
import org.openstreetmap.josm.data.UndoRedoHandler;
import org.openstreetmap.josm.data.osm.DataSet;
import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.dialogs.relation.IRelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.MemberTableModel;
import org.openstreetmap.josm.gui.dialogs.relation.RelationDialogManager;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditor;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorUpdateOn;
import org.openstreetmap.josm.gui.layer.OsmDataLayer;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.PathEntry;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Route;
import org.openstreetmap.josm.plugins.pt_assistant.data.ComposedBusRoutes.Subroute;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.ImageProvider;
import org.openstreetmap.josm.tools.Logging;
import org.openstreetmap.josm.tools.Utils;

/**
 * Extracts selected members to a new route relation and substitutes them with
 * this new route relation in the original relation (or parent superroutes).
 *
 * @author Florian, Polyglot
 */
public class ExtractRelationMembersToNewRelationAction extends AbstractRelationEditorAction {
    private static final List<String> DEFAULT_COPIED_TAGS = Arrays.asList(
            "type", "route", "cycle_network", "network", "operator", "ref");

    public ExtractRelationMembersToNewRelationAction(IRelationEditorActionAccess editorAccess) {
        super(editorAccess, IRelationEditorUpdateOn.MEMBER_TABLE_SELECTION,
                IRelationEditorUpdateOn.MEMBER_TABLE_CHANGE,
                IRelationEditorUpdateOn.TAG_CHANGE);
        new ImageProvider("dialogs/relation", "extract_relation").getResource().attachImageIcon(this);
        updateEnabledState();
    }

    @Override
    public void actionPerformed(ActionEvent actionEvent) {
        final MemberTableModel memberTableModel = editorAccess.getMemberTableModel();
        IRelationEditor editor = editorAccess.getEditor();
        final Relation originalRelation = editor.getRelation();
        if (originalRelation == null || originalRelation.getDataSet() == null) {
            return;
        }

        final Collection<RelationMember> selectedMembers = memberTableModel.getSelectedMembers();
        List<Command> commands = new ArrayList<>();

        String title = I18n.tr("Extract part from relation?");
        String question = I18n.trn(
                "Do you want to create a new relation with the selected member?",
                "Do you want to create a new relation with the {0} selected members?",
                selectedMembers.size(), selectedMembers.size());
        List<Relation> parentRelations = new ArrayList<>(
                Utils.filteredCollection(originalRelation.getReferrers(), Relation.class));
        parentRelations.removeIf(parentRelation -> !Objects.equals(parentRelation.get("type"), "superroute"));
        final int numberOfParentRelations = parentRelations.size();
        final JCheckBox cbReplaceInSuperrouteRelations = new JCheckBox(I18n.trn(
                "This route is a member of {0} superroute relation, add the extracted relation there instead of in this relation?",
                "This route is a member of {0} superroute relations, add the extracted relation there instead of in these relations?",
                numberOfParentRelations, numberOfParentRelations));
        final JCheckBox cbConvertToSuperroute = new JCheckBox(I18n.tr("Convert this relation to superroute"));
        final JCheckBox cbProposed = new JCheckBox(I18n.tr("subrelation is proposed"));
        final JCheckBox cbDeviation = new JCheckBox(I18n.tr("subrelation is deviation"));
        final JCheckBox cbFindAllSegmentsAutomatically = new JCheckBox(
                I18n.tr("Process complete route relation for segments and extract into multiple sub route relations"));
        final JTextField tfNameTag = new JTextField(originalRelation.get("name"));

        ArrayList<Object> paramsList = new ArrayList<>();
        paramsList.add(question);
        paramsList.add(tfNameTag);
        if (numberOfParentRelations > 0) {
            cbReplaceInSuperrouteRelations.setSelected(true);
            paramsList.add(cbReplaceInSuperrouteRelations);
        }
        if (originalRelation.hasTag("cycle_network", "cycle_highway")) {
            paramsList.add(cbDeviation);
            paramsList.add(cbProposed);
        }
        paramsList.add(cbConvertToSuperroute);
        if (RouteUtils.isVersionTwoPTRoute(originalRelation)) {
            cbConvertToSuperroute.setSelected(true);
            cbFindAllSegmentsAutomatically.setSelected(true);
            paramsList.add(cbFindAllSegmentsAutomatically);
        }

        if (JOptionPane.showConfirmDialog(
                getMemberTable(),
                paramsList.toArray(new Object[0]),
                title,
                JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.QUESTION_MESSAGE) != JOptionPane.OK_OPTION) {
            return;
        }

        DataSet dataSet = originalRelation.getDataSet();
        if (cbFindAllSegmentsAutomatically.isSelected()) {
            OsmDataLayer layer = MainApplication.getLayerManager().getEditLayer();
            RelationEditor ed = RelationDialogManager.getRelationDialogManager()
                    .getEditorForRelation(layer, originalRelation);
            if (ed != null) {
                ed.dispose();
            }
            final Relation clonedRelation = new Relation(originalRelation);
            splitInSegments(originalRelation, clonedRelation, cbConvertToSuperroute.isSelected(), commands);
            commands.add(new ChangeCommand(originalRelation, clonedRelation));
            UndoRedoHandler.getInstance().add(
                    new SequenceCommand(I18n.tr("Replace ways with segment relations"), commands));

            RelationEditor newEditor = RelationEditor.getEditor(
                    getEditor().getLayer(),
                    (Relation) dataSet.getPrimitiveById(originalRelation.getId(), OsmPrimitiveType.RELATION),
                    emptyList());
            newEditor.setVisible(true);
            newEditor.setAlwaysOnTop(true);
            try {
                newEditor.reloadDataFromRelation();
            } catch (IndexOutOfBoundsException e) {
                Logging.trace(e);
            }
        } else {
            List<Integer> selectedIndices = Arrays.stream(memberTableModel.getSelectedIndices())
                    .boxed().collect(Collectors.toList());
            if (selectedIndices.isEmpty()) {
                return;
            }
            Relation clonedRelation = new Relation(originalRelation);
            Map<String, String> extraTags = new HashMap<>();
            String name = tfNameTag.getText();
            if (cbProposed.isSelected()) {
                extraTags.put("state", "proposed");
                name = I18n.tr("{0} (proposed)", name);
            }
            if (cbDeviation.isSelected()) {
                name = I18n.tr("{0} (deviation)", name);
            }
            if (name != null && !name.isEmpty()) {
                extraTags.put("name", name);
            }
            boolean replaceInOriginal = !cbReplaceInSuperrouteRelations.isSelected();
            Relation extractedRelation = extractSelectedMembers(
                    originalRelation,
                    clonedRelation,
                    selectedIndices,
                    DEFAULT_COPIED_TAGS,
                    extraTags,
                    replaceInOriginal,
                    commands);
            if (extractedRelation != null) {
                if (extractedRelation.isNew() && cbConvertToSuperroute.isSelected() && replaceInOriginal) {
                    clonedRelation.put("type", "superroute");
                }
                if (replaceInOriginal) {
                    commands.add(new ChangeCommand(originalRelation, clonedRelation));
                }
                if (cbReplaceInSuperrouteRelations.isSelected()) {
                    addExtractedRelationToParentSuperrouteRelations(
                            originalRelation, commands, parentRelations, selectedIndices, extractedRelation);
                }
                UndoRedoHandler.getInstance().add(
                        new SequenceCommand(I18n.tr("Extract ways to relation"), commands));

                RelationEditor extraEditor = RelationEditor.getEditor(
                        getEditor().getLayer(), extractedRelation, emptyList());
                extraEditor.setVisible(true);
                extraEditor.setAlwaysOnTop(true);
            }
            editor.reloadDataFromRelation();
        }
    }

    static Relation extractSelectedMembers(
            Relation sourceRelation,
            Relation targetClone,
            List<Integer> selectedIndices,
            Collection<String> copiedTagKeys,
            Map<String, String> extraTags,
            boolean replaceInTarget,
            List<Command> commands) {
        if (sourceRelation == null || targetClone == null || selectedIndices.isEmpty()
                || sourceRelation.getDataSet() == null) {
            return null;
        }
        List<Integer> sortedIndices = selectedIndices.stream().distinct().sorted().collect(Collectors.toList());
        List<RelationMember> extractedMembers = new ArrayList<>(sortedIndices.size());
        for (int idx : sortedIndices) {
            if (idx < 0 || idx >= targetClone.getMembersCount()) {
                return null;
            }
            extractedMembers.add(targetClone.getMember(idx));
        }

        DataSet dataSet = sourceRelation.getDataSet();
        Relation extracted = findMatchingRelation(dataSet, sourceRelation, extractedMembers)
                .orElseGet(() -> {
                    Relation created = new Relation();
                    for (String key : copiedTagKeys) {
                        String val = sourceRelation.get(key);
                        if (val != null) {
                            created.put(key, val);
                        }
                    }
                    if (!created.hasKey("type")) {
                        created.put("type", "route");
                    }
                    extraTags.forEach(created::put);
                    created.setMembers(extractedMembers);
                    commands.add(new AddCommand(dataSet, created));
                    return created;
                });

        if (replaceInTarget) {
            for (int i = sortedIndices.size() - 1; i >= 0; i--) {
                targetClone.removeMember(sortedIndices.get(i));
            }
            int insertAt = Math.min(sortedIndices.get(0), targetClone.getMembersCount());
            targetClone.addMember(insertAt, new RelationMember("", extracted));
        }
        return extracted;
    }

    private static Optional<Relation> findMatchingRelation(
            DataSet dataSet, Relation sourceRelation, List<RelationMember> members) {
        String routeTag = sourceRelation.get("route");
        for (Relation candidate : dataSet.getRelations()) {
            if (candidate.equals(sourceRelation) || candidate.isIncomplete() || candidate.isDeleted()) {
                continue;
            }
            if (Objects.equals(routeTag, candidate.get("route"))
                    && candidate.getMembers().equals(members)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    static void splitInSegments(
            Relation originalRelation,
            Relation clonedRelation,
            boolean convertToSuperroute,
            List<Command> commands) {
        DataSet dataSet = originalRelation.getDataSet();
        if (dataSet == null) {
            return;
        }
        ComposedBusRoutes composed = ComposedBusRoutes.forDataSet(dataSet);
        Route composedRoute = composed.routes().stream()
                .filter(r -> r.relation().equals(originalRelation))
                .findFirst()
                .orElse(null);
        if (composedRoute == null) {
            return;
        }
        Map<Subroute, Relation> extractedBySubroute = new HashMap<>();
        List<RelationMember> updatedMembers = new ArrayList<>();
        // Keep stop/platform members in their original positions; replace shared subroutes with child relations.
        Map<Integer, PathEntry> entryByFirstMemberIndex = new HashMap<>();
        Map<Integer, PathEntry> entryByAnyMemberIndex = new HashMap<>();
        for (PathEntry entry : composedRoute.path()) {
            if (!entry.ways().isEmpty()) {
                entryByFirstMemberIndex.put(entry.ways().get(0).memberIndex(), entry);
                entry.ways().forEach(w -> entryByAnyMemberIndex.put(w.memberIndex(), entry));
            }
        }
        for (int i = 0; i < clonedRelation.getMembersCount(); i++) {
            PathEntry starting = entryByFirstMemberIndex.get(i);
            if (starting != null && starting.subroute() != null) {
                Subroute sub = starting.subroute();
                Relation subRelation = extractedBySubroute.computeIfAbsent(sub, ignored -> {
                    List<RelationMember> subMembers = sub.ways().stream()
                            .map(way -> new RelationMember("", way))
                            .collect(Collectors.toList());
                    return findMatchingRelation(dataSet, originalRelation, subMembers).orElseGet(() -> {
                        Relation created = new Relation();
                        for (String key : Arrays.asList("type", "route")) {
                            String val = originalRelation.get(key);
                            if (val != null) {
                                created.put(key, val);
                            }
                        }
                        created.setMembers(subMembers);
                        commands.add(new AddCommand(dataSet, created));
                        return created;
                    });
                });
                updatedMembers.add(new RelationMember("", subRelation));
            } else if (!entryByAnyMemberIndex.containsKey(i)
                    || entryByAnyMemberIndex.get(i).subroute() == null) {
                updatedMembers.add(clonedRelation.getMember(i));
            }
        }
        if (convertToSuperroute) {
            clonedRelation.put("type", "superroute");
        }
        clonedRelation.setMembers(updatedMembers);
    }

    private static void addExtractedRelationToParentSuperrouteRelations(
            Relation originalRelation,
            List<Command> commands,
            List<Relation> parentRelations,
            List<Integer> selectedIndices,
            Relation extractedRelation) {
        for (Relation superroute : parentRelations) {
            int index = 0;
            for (RelationMember member : superroute.getMembers()) {
                if (member.getMember().getId() == originalRelation.getId()) {
                    Relation clonedParentRelation = new Relation(superroute);
                    if (!selectedIndices.isEmpty() && selectedIndices.get(0) != 0) {
                        index++;
                    }
                    index = Math.max(0, Math.min(index, superroute.getMembersCount()));
                    clonedParentRelation.addMember(index, new RelationMember("", extractedRelation));
                    commands.add(new ChangeCommand(superroute, clonedParentRelation));
                    break;
                }
                index++;
            }
        }
    }

    @Override
    public boolean isExpertOnly() {
        return true;
    }

    @Override
    protected void updateEnabledState() {
        final boolean hasSelection = editorAccess.getMemberTableModel().getSelectedIndices().length > 0
                || !editorAccess.getSelectionTableModel().getSelection().isEmpty();
        final boolean hasRouteTag = Optional.ofNullable(editorAccess.getTagModel().get("type"))
                .filter(it -> it.getValue().matches("route|superroute"))
                .isPresent();
        final boolean newEnabledState = hasSelection && hasRouteTag;

        if (newEnabledState) {
            putValue(SHORT_DESCRIPTION, I18n.tr("Extract selected part of the route into new relation"));
        } else {
            putValue(SHORT_DESCRIPTION,
                    I18n.tr("Extract into new relation (needs type=route/superroute tag and at least one selected relation member)"));
        }
        setEnabled(newEnabledState);
    }
}
