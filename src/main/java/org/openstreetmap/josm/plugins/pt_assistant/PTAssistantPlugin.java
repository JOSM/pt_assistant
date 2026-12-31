// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant;

import static org.openstreetmap.josm.gui.help.HelpUtil.ht;
import static org.openstreetmap.josm.tools.I18n.trc;

import java.awt.KeyboardFocusManager;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import javax.swing.ButtonGroup;
import javax.swing.JMenu;
import javax.swing.JRadioButtonMenuItem;

import org.openstreetmap.josm.actions.UploadAction;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.event.SelectionEventManager;
import org.openstreetmap.josm.data.validation.OsmValidator;
import org.openstreetmap.josm.gui.IconToggleButton;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MainMenu;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.dialogs.relation.RelationEditorHooks;
import org.openstreetmap.josm.gui.dialogs.relation.actions.AbstractRelationEditorAction;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionAccess;
import org.openstreetmap.josm.gui.dialogs.relation.actions.IRelationEditorActionGroup;
import org.openstreetmap.josm.gui.preferences.PreferenceSetting;
import org.openstreetmap.josm.plugins.Plugin;
import org.openstreetmap.josm.plugins.PluginInformation;
import org.openstreetmap.josm.plugins.pt_assistant.actions.AddStopPositionAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.CompareRoutesWithGpxAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.ConvertToV2Action;
import org.openstreetmap.josm.plugins.pt_assistant.actions.CreatePlatformNodeAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.CreatePlatformNodeThroughReplaceAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.CreatePlatformShortcutAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.DoubleSplitAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.EdgeSelectionAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.EndStopRolesUploadHook;
import org.openstreetmap.josm.plugins.pt_assistant.actions.ExtractPlatformNodeAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.ExtractRelationMembersToNewRelationAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.PTWizardAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.RoutingAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SortPTRouteMembersAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SortPTRouteMembersMenuBar;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SplitRoundaboutAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.TransferToPlatformWayAction;
import org.openstreetmap.josm.plugins.pt_assistant.actions.SuggestStopsAction;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GpxLayerContextActions;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsBrowserAction;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceLookup;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsReferenceSession;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RouteExplorer;
import org.openstreetmap.josm.plugins.pt_assistant.data.PTRouteSegment;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.TransportNameFormat;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTAssistantLayerManager;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTViewMode;
import org.openstreetmap.josm.plugins.pt_assistant.gui.PTVisualizationDialog;
import org.openstreetmap.josm.plugins.pt_assistant.stoparea.CustomizeStopAction;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.plugins.pt_assistant.validation.BicycleFootRouteValidatorTest;
import org.openstreetmap.josm.plugins.pt_assistant.validation.OnewayValidationReevaluator;
import org.openstreetmap.josm.plugins.pt_assistant.validation.PTAssistantValidatorTest;
import org.openstreetmap.josm.plugins.pt_assistant.validation.RouteErrorReevaluator;
import org.openstreetmap.josm.plugins.ptl.DistanceBetweenStops;
import org.openstreetmap.josm.plugins.ptl.PublicTransportLayer;

/**
 * This is the main class of the PTAssistant plugin.
 *
 * @author darya / Darya Golovko
 *
 */
public class PTAssistantPlugin extends Plugin {

    /**
     * last fix that was can be re-applied to all similar route segments, can be
     * null if unavailable
     */
    private static PTRouteSegment lastFix;

    /** list of relation currently highlighted by the layer */
    private static List<Relation> highlightedRelations = new ArrayList<>();

    private final RouteExplorer routeExplorer = new RouteExplorer();

    /**
     * Main constructor.
     *
     * @param info
     *            Required information of the plugin. Obtained from the jar file.
     */
    public PTAssistantPlugin(PluginInformation info) {
        super(info);
        OsmValidator.addTest(PTAssistantValidatorTest.class);
        OsmValidator.addTest(BicycleFootRouteValidatorTest.class);
        GtfsReferenceSession.register();
        TransportNameFormat.register();
        org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater.register();

        UploadAction.registerUploadHook(new EndStopRolesUploadHook());

        // "Public Transport" menu
        JMenu PublicTransportMenu = MainApplication.getMenu()
            .addMenu("Public Transport", trc("menu", "Public Transport"), KeyEvent.VK_P, 5, ht("/Menu/Public Transport"));
        addToMenu(PublicTransportMenu);

        SelectionEventManager.getInstance().addSelectionListener(routeExplorer);
        SelectionEventManager.getInstance().addSelectionListener(PTAssistantLayerManager.PTLM);
        KeyboardFocusManager.getCurrentKeyboardFocusManager().addPropertyChangeListener("focusedWindow", PTAssistantLayerManager.PTLM);
        MainApplication.getLayerManager().addLayerChangeListener(new OnewayValidationReevaluator());
        MainApplication.getLayerManager().addAndFireLayerChangeListener(new RouteErrorReevaluator());
        initialiseShortcutsForCreatePlatformNode();
        addButtonsToRelationEditor();
    }

    /**
     * Called when the JOSM map frame is created or destroyed.
     */
    @Override
    public void mapFrameInitialized(MapFrame oldFrame, MapFrame newFrame) {
        if (newFrame != null) {
            // JOSM may load DuckDB after this plugin; now all plugins are there
            org.openstreetmap.josm.plugins.pt_assistant.osmcache.OsmCacheUpdater.register();
        }
        if (oldFrame == null && newFrame != null) {
            newFrame.addToggleDialog(new PTVisualizationDialog());
            GpxLayerContextActions.installOnPropertiesDialog(newFrame.propertiesDialog);
            newFrame.relationListDialog.getPopupMenuHandler().addAction(
                new org.openstreetmap.josm.plugins.pt_assistant.editor.MemberLoader.OpenSelectedAction());
            newFrame.relationListDialog.getPopupMenuHandler().addAction(routeExplorer.new ShowAction());
            newFrame.addMapMode(new IconToggleButton(new AddStopPositionAction()));
            newFrame.addMapMode(new IconToggleButton(new EdgeSelectionAction()));
            newFrame.addMapMode(new IconToggleButton(new DoubleSplitAction()));
            org.openstreetmap.josm.plugins.pt_assistant.wizard.PTWizard.offerOnce();
        } else if (newFrame == null) {
            clearHighlightedRelations();
        }
    }

    /**
     * Sets up the pt_assistant tab in JOSM Preferences
     */
    @Override
    public PreferenceSetting getPreferenceSetting() {
        return new PTAssistantPluginPreferences();
    }

    public static PTRouteSegment getLastFix() {
        return lastFix;
    }

    /**
     * Remembers the last fix and enables/disables the Repeat last fix menu
     *
     * @param segment
     *            The last fix, call be null to disable the Repeat last fix menu
     */
    public static void setLastFix(PTRouteSegment segment) {
        lastFix = segment;
    }

    /**
     * Used in unit tests
     *
     * @param segment
     *            route segment
     */
    public static void setLastFixNoGui(PTRouteSegment segment) {
        lastFix = segment;
    }

    public static List<Relation> getHighlightedRelations() {
        return new ArrayList<>(highlightedRelations);
    }

    public static void addHighlightedRelation(Relation highlightedRelation) {
        highlightedRelations.add(highlightedRelation);
    }

    public static void clearHighlightedRelations() {
        highlightedRelations.clear();
    }

    static void addToMenu(JMenu menu) {
        MainMenu.add(menu, new SplitRoundaboutAction());
        MainMenu.add(menu, new CreatePlatformNodeAction());
        MainMenu.add(menu, new TransferToPlatformWayAction());
        MainMenu.add(menu, new ExtractPlatformNodeAction());
        MainMenu.add(menu, new SortPTRouteMembersMenuBar());
        menu.addSeparator();
        MainMenu.add(menu, new PTWizardAction());
        menu.addSeparator();
        MainMenu.add(menu, new PublicTransportLayer.AddLayerAction());
        MainMenu.add(menu, new DistanceBetweenStops());
        MainMenu.add(menu, new CompareRoutesWithGpxAction());
        MainMenu.add(menu, new org.openstreetmap.josm.plugins.pt_assistant.actions.ImpreciseGpxAreasAction());
        MainMenu.add(menu, new GtfsBrowserAction());
        MainMenu.add(menu, new org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsStopRefLookupAction());
        MainMenu.add(menu, new org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsNameRuleAction());
        MainMenu.add(menu, new org.openstreetmap.josm.plugins.pt_assistant.osmcache.CachedNetworkLayer.ShowAction());
        MainMenu.add(menu, new org.openstreetmap.josm.plugins.pt_assistant.stoparea.CreateStopAreasAction());
        MainMenu.add(menu, new org.openstreetmap.josm.plugins.pt_assistant.stoparea.AreaSettingsAction());
        menu.add(createViewModeMenu());
        menu.addSeparator();
        MainMenu.add(menu, new CustomizeStopAction());
        MainMenu.add(menu, new org.openstreetmap.josm.plugins.pt_assistant.stoparea.StopsFromGpxAction());
    }

    private static JMenu createViewModeMenu() {
        JMenu viewModeMenu = new JMenu(org.openstreetmap.josm.tools.I18n.tr("Visualization Mode"));
        ButtonGroup group = new ButtonGroup();
        java.util.Map<PTViewMode, JRadioButtonMenuItem> menuItems = new java.util.EnumMap<>(PTViewMode.class);
        PTViewMode current = PTProperties.getPaintViewMode();
        for (PTViewMode mode : PTViewMode.values()) {
            JRadioButtonMenuItem item = new JRadioButtonMenuItem(
                org.openstreetmap.josm.tools.I18n.tr(mode.getLabelKey()),
                mode == current
            );
            item.addActionListener(e -> {
                PTProperties.setPaintViewMode(mode);
                if (MainApplication.getMap() != null) {
                    MainApplication.getMap().mapView.repaint();
                }
            });
            group.add(item);
            viewModeMenu.add(item);
            menuItems.put(mode, item);
        }
        PTProperties.addViewChangeListener(() -> {
            JRadioButtonMenuItem active = menuItems.get(PTProperties.getPaintViewMode());
            if (active != null) {
                active.setSelected(true);
            }
        });
        return viewModeMenu;
    }

    private static void initialiseShortcutsForCreatePlatformNode() {
        new CreatePlatformShortcutAction();
        new CreatePlatformNodeThroughReplaceAction();
    }

    private void addButtonsToRelationEditor() {
        IRelationEditorActionGroup ptRouteTools = new IRelationEditorActionGroup() {
            @Override
            public int order() {
                return 0;
            }

            @Override
            public List<AbstractRelationEditorAction> getActions(IRelationEditorActionAccess editorAccess) {
                org.openstreetmap.josm.plugins.pt_assistant.actions.OpenRelationEditors.add(editorAccess);
                org.openstreetmap.josm.plugins.pt_assistant.editor.StopsBesideWaysTab.addTo(editorAccess);
                Relation relation = editorAccess.getEditor().getRelation();
                if (relation == null || !org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils.isPTRoute(relation)) {
                    return List.of();
                }
                List<AbstractRelationEditorAction> actions = new java.util.ArrayList<>();
                actions.add(new SortPTRouteMembersAction(editorAccess));
                if (ConvertToV2Action.canConvert(relation)) {
                    actions.add(new ConvertToV2Action(editorAccess));
                }
                actions.add(new org.openstreetmap.josm.plugins.pt_assistant.editor.SuggestTagsAction(editorAccess));
                if (GpxLayerContextActions.hasGpxForRelation(relation)) {
                    actions.add(GpxLayerContextActions.createRelationEditorAlignGpxAction(editorAccess));
                }
                AbstractRelationEditorAction updateStops =
                    GtfsReferenceLookup.relationEditorUpdateStopsAction(editorAccess);
                if (updateStops != null) {
                    actions.add(updateStops);
                }
                return actions;
            }
        };
        RelationEditorHooks.addActionsToMembers(ptRouteTools);

        IRelationEditorActionGroup routingGroup = new IRelationEditorActionGroup() {
            @Override
            public int order() {
                return 10;
            }

            @Override
            public List<AbstractRelationEditorAction> getActions(IRelationEditorActionAccess editorAccess) {
                return Arrays.asList(new RoutingAction(editorAccess));
            }
        };

        IRelationEditorActionGroup otherActions = new IRelationEditorActionGroup() {
            @Override
            public int order() {
                return 30;
            }

            @Override
            public List<AbstractRelationEditorAction> getActions(IRelationEditorActionAccess editorAccess) {
                return Arrays.asList(
                    new SuggestStopsAction(editorAccess),
                    new ExtractRelationMembersToNewRelationAction(editorAccess)
                );
            }
        };
        RelationEditorHooks.addActionsToMembers(routingGroup);
        RelationEditorHooks.addActionsToMembers(otherActions);

        IRelationEditorActionGroup gpxGroup = GpxLayerContextActions.createRelationEditorActionGroup();
        RelationEditorHooks.addActionsToMembers(gpxGroup);
        RelationEditorHooks.addActionsToSelection(gpxGroup);
        RelationEditorHooks.addActionsToMembers(new IRelationEditorActionGroup() {
            @Override
            public int order() {
                return 50;
            }

            @Override
            public List<AbstractRelationEditorAction> getActions(IRelationEditorActionAccess editorAccess) {
                return GtfsReferenceLookup.relationEditorActions(editorAccess);
            }
        });
        RelationEditorHooks.addActionsToMembers(new IRelationEditorActionGroup() {
            @Override
            public int order() {
                return 5;
            }

            @Override
            public List<AbstractRelationEditorAction> getActions(IRelationEditorActionAccess editorAccess) {
                return List.of(new org.openstreetmap.josm.plugins.pt_assistant.editor.OpenPtEditorAction(editorAccess));
            }
        });
    }
}
