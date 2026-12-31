// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.routeexplorer;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.event.ActionEvent;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import javax.swing.AbstractAction;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.border.EmptyBorder;

import com.drew.lang.annotations.NotNull;
import com.drew.lang.annotations.Nullable;
import org.openstreetmap.josm.actions.AutoScaleAction;
import org.openstreetmap.josm.data.osm.OsmPrimitive;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapFrame;
import org.openstreetmap.josm.gui.dialogs.relation.GenericRelationEditor;
import org.openstreetmap.josm.gui.util.HighlightHelper;
import org.openstreetmap.josm.plugins.pt_assistant.network.DirectedWay;
import org.openstreetmap.josm.plugins.pt_assistant.network.Leg;
import org.openstreetmap.josm.plugins.pt_assistant.network.LineInfo;
import org.openstreetmap.josm.plugins.pt_assistant.network.SegmentSpan;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.transportmode.ITransportMode;
import org.openstreetmap.josm.plugins.pt_assistant.utils.BoundsUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;
import org.openstreetmap.josm.plugins.pt_assistant.utils.GuiUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTIcons;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;
import org.openstreetmap.josm.tools.I18n;
import org.openstreetmap.josm.tools.ImageProvider;

/**
 * The top panel that is added via {@link MapFrame#addTopPanel(Component)}.
 * This class should just handle the display and input. The state of the routing helper should be handled in {@link RouteExplorer}.
 */
public class RouteExplorerPanel extends JPanel {

    private final HighlightHelper highlighter = new HighlightHelper();

    private final JLabel relationLabel = GuiUtils.createJLabel();

    private final JLabel activeWayLabel = GuiUtils.createJLabel(true);
    private final JLabel previousWayConnectionLabel = GuiUtils.createJLabel();
    private final JLabel nextWayConnectionLabel = GuiUtils.createJLabel();
    private final JButton openRelationEditorButton = new JButton();
    private final JPanel lineBadges = LineBadges.panel();
    private final JCheckBox showOnSelection = new JCheckBox(I18n.tr("Show when a route is selected"));

    private final JPanel containerPanel = GuiUtils.createJPanel(new BorderLayout());

    private final JPanel defaultPanel;

    private final JPanel wayTraversalPanel;

    public RouteExplorerPanel(@NotNull final RouteExplorer routingHelperAction) {
        this.defaultPanel = createDefaultPanel(routingHelperAction);
        this.wayTraversalPanel = createWayTraversalPanel(
            routingHelperAction,
            activeWayLabel,
            previousWayConnectionLabel,
            nextWayConnectionLabel,
            lineBadges,
            openRelationEditorButton
        );

        showOnSelection.setOpaque(false);
        showOnSelection.setFocusable(false);
        showOnSelection.setToolTipText(I18n.tr("Without this, the panel only appears with \"Way traversal\" in the "
            + "context menu of the relation list. The preferences of PT Assistant have this setting too."));
        showOnSelection.addActionListener(e -> PTProperties.SHOW_WAY_TRAVERSAL.put(showOnSelection.isSelected()));

        // text, so that it has the text colour of the look and feel
        JButton closeButton = new JButton("\u00d7");
        closeButton.setFont(closeButton.getFont().deriveFont(Font.BOLD, closeButton.getFont().getSize2D() * 1.5f));
        closeButton.setContentAreaFilled(false);
        closeButton.setRolloverEnabled(true);
        closeButton.setBorderPainted(false);
        closeButton.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        closeButton.setToolTipText(I18n.tr("Close this panel"));
        closeButton.addActionListener(__ ->
            Optional.ofNullable(MainApplication.getMap())
                .ifPresent(map -> map.removeTopPanel(RouteExplorerPanel.class))
        );

        final JPanel mainPanel = GuiUtils.createJPanel(new BorderLayout());
        relationLabel.setBorder(new EmptyBorder(10, 10, 10, 10));
        mainPanel.add(relationLabel, BorderLayout.CENTER);
        mainPanel.add(GuiUtils.createJPanel(new FlowLayout(FlowLayout.RIGHT), showOnSelection, closeButton), BorderLayout.EAST);

        // put everything together
        setBackground(ColorPalette.forLookAndFeel(ColorPalette.ROUTING_HELPER_BACKGROUND));
        setLayout(new BorderLayout());
        add(mainPanel, BorderLayout.CENTER);
        add(containerPanel, BorderLayout.SOUTH);
    }

    public void onRelationChange(@Nullable final Relation relation, @NotNull Optional<ITransportMode> activeTransportMode) {
        showOnSelection.setSelected(PTProperties.SHOW_WAY_TRAVERSAL.get());
        relationLabel.setIcon(activeTransportMode.map(it -> it.getIcon().setSize(ImageProvider.ImageSizes.SMALLICON).get()).orElse(null));
        relationLabel.setText(relation == null ? "‹no relation selected›" : "Relation #" + relation.getId());
        onCurrentWayCleared();
    }

    public void onCurrentWayCleared() {
        highlighter.clear();
        activeWayLabel.setText("");
        previousWayConnectionLabel.setText("");
        nextWayConnectionLabel.setText("");
        LineBadges.fill(lineBadges, List.of());
        updateContainerPanel(defaultPanel);
    }

    public void onCurrentWayChange(
        @NotNull final Relation parentRelation,
        @NotNull final RelationMember member,
        @NotNull final ConnectionType previousWayConnection,
        @NotNull final ConnectionType nextWayConnection,
        final int currentWayIndex,
        final int numWaysTotal
    ) {
        highlighter.highlightOnly(member.getMember());
        Optional.ofNullable(MainApplication.getMap()).ifPresent(map -> map.mapView.zoomTo(BoundsUtils.fromBBox(member.getMember().getBBox())));
        activeWayLabel.setText("Way" + (currentWayIndex + 1) + '/' + numWaysTotal + ": #" + member.getMember().getId());
        previousWayConnectionLabel.setIcon(previousWayConnection.icon);
        previousWayConnectionLabel.setText(previousWayConnection.previousWayText);
        nextWayConnectionLabel.setIcon(nextWayConnection.icon);
        nextWayConnectionLabel.setText(nextWayConnection.nextWayText);
        LineBadges.fill(lineBadges, List.of());
        openRelationEditorButton.setAction(new AbstractAction(I18n.tr("Open in relation editor")) {
            @Override
            public void actionPerformed(ActionEvent __) {
                new GenericRelationEditor(MainApplication.getLayerManager().getActiveDataLayer(), parentRelation, Collections.singleton(member)).setVisible(true);
            }
        });
        updateContainerPanel(wayTraversalPanel);
    }

    public void onCurrentSegmentChange(
        @NotNull final Relation parentRelation,
        @NotNull final RouteExplorer.RouteSegment segment,
        @NotNull final ConnectionType previousConnection,
        @NotNull final ConnectionType nextConnection,
        final int currentSegmentIndex,
        final int numSegmentsTotal
    ) {
        highlighter.clear();
        highlighter.highlight(segment.ways());
        AutoScaleAction.zoomTo(segment.ways());
        activeWayLabel.setText(segment.label(currentSegmentIndex, numSegmentsTotal));
        previousWayConnectionLabel.setIcon(previousConnection.icon);
        previousWayConnectionLabel.setText(previousConnection.previousWayText);
        nextWayConnectionLabel.setIcon(nextConnection.icon);
        nextWayConnectionLabel.setText(nextConnection.nextWayText);
        LineBadges.fill(lineBadges, List.of());
        openRelationEditorButton.setAction(new AbstractAction(I18n.tr("Open in relation editor")) {
            @Override
            public void actionPerformed(ActionEvent __) {
                new GenericRelationEditor(
                    MainApplication.getLayerManager().getActiveDataLayer(),
                    parentRelation,
                    segment.sourceMember() != null ? Collections.singleton(segment.sourceMember()) : Collections.emptySet()
                ).setVisible(true);
            }
        });
        updateContainerPanel(wayTraversalPanel);
    }

    /** Shows a leg: the trip's ways from one stop to the next, and the lines sharing them. */
    public void onLegChange(
        @NotNull final Relation parentRelation,
        @NotNull final Leg leg,
        final int legIndex,
        final int numLegs,
        @NotNull final List<RelationMember> members
    ) {
        List<OsmPrimitive> shown = new ArrayList<>();
        leg.ways().forEach(w -> shown.add(w.way()));
        shown.add(leg.from().stop().primitive());
        shown.add(leg.to().stop().primitive());
        highlighter.clear();
        highlighter.highlight(shown);
        AutoScaleAction.zoomTo(shown);
        activeWayLabel.setText(I18n.tr("Leg {0}/{1}: {2} \u2192 {3}", legIndex + 1, numLegs,
            stopName(leg.from().stop().name()), stopName(leg.to().stop().name())));
        double metres = leg.spans().stream().mapToDouble(PtLengths::spanMetres).sum();
        previousWayConnectionLabel.setIcon(leg.gap() ? ConnectionType.NOT_CONNECTED.icon : ConnectionType.CONNECTED.icon);
        previousWayConnectionLabel.setText(leg.ways().isEmpty() ? I18n.tr("the stops are on the same way")
            : leg.gap() ? I18n.trn("{0} way, not connected", "{0} ways, not all connected", leg.ways().size(), leg.ways().size())
            : I18n.trn("{0} way, {1} m, {2}", "{0} ways, {1} m, {2}", leg.ways().size(), leg.ways().size(),
                String.format(Locale.ROOT, "%.0f", metres),
                I18n.trn("{0} bundle segment", "{0} bundle segments", leg.spans().size(), leg.spans().size())));
        nextWayConnectionLabel.setIcon(null);
        nextWayConnectionLabel.setText(I18n.tr("arrives on #{0}, departs on #{1}",
            wayId(leg.to().arrivalWay()), wayId(leg.to().departureWay())));
        Set<LineInfo> lines = new LinkedHashSet<>();
        leg.spans().forEach(span -> lines.addAll(span.segment().lines()));
        LineBadges.fill(lineBadges, new ArrayList<>(lines));
        setEditorAction(parentRelation, members);
        updateContainerPanel(wayTraversalPanel);
    }

    /** Shows the trip's stretch through one bundle segment and the lines travelling all of it. */
    public void onBundleSegmentChange(
        @NotNull final Relation parentRelation,
        @NotNull final TripNavigator.SegmentRun run,
        @NotNull final ConnectionType previousConnection,
        @NotNull final ConnectionType nextConnection,
        final int index,
        final int total,
        @NotNull final List<RelationMember> members
    ) {
        highlighter.clear();
        highlighter.highlight(run.ways());
        AutoScaleAction.zoomTo(run.ways());
        int lines = run.segment().lines().size();
        int routes = run.segment().routes().size();
        String sharedBy = lines > 1
            ? I18n.trn("shared by {0} route, {1}", "shared by {0} routes, {1}", routes, routes,
                I18n.trn("{0} line", "{0} lines", lines, lines))
            : I18n.trn("shared by {0} route", "shared by {0} routes", routes, routes);
        activeWayLabel.setText(I18n.trn("Segment {0}/{1}: {2} way, {3} m; {4}", "Segment {0}/{1}: {2} ways, {3} m; {4}",
            run.ways().size(), index + 1, total, run.ways().size(),
            String.format(Locale.ROOT, "%.0f", run.segment().lengthMetres()), sharedBy));
        previousWayConnectionLabel.setIcon(previousConnection.icon);
        previousWayConnectionLabel.setText(previousConnection.previousWayText);
        nextWayConnectionLabel.setIcon(nextConnection.icon);
        nextWayConnectionLabel.setText(nextConnection.nextWayText);
        LineBadges.fill(lineBadges, run.segment().lines());
        setEditorAction(parentRelation, members);
        updateContainerPanel(wayTraversalPanel);
    }

    private void setEditorAction(Relation parentRelation, Collection<RelationMember> members) {
        openRelationEditorButton.setAction(new AbstractAction(I18n.tr("Open in relation editor")) {
            @Override
            public void actionPerformed(ActionEvent __) {
                new GenericRelationEditor(MainApplication.getLayerManager().getActiveDataLayer(), parentRelation,
                    members).setVisible(true);
            }
        });
    }

    private static String stopName(String name) {
        return name == null || name.isBlank() ? I18n.tr("(unnamed stop)") : name;
    }

    private static String wayId(Way way) {
        return way == null ? "\u2013" : Long.toString(way.getId());
    }

    /** Lengths of partial segments. */
    private static final class PtLengths {
        private PtLengths() {
        }

        static double spanMetres(SegmentSpan span) {
            if (span.whole()) {
                return span.segment().lengthMetres();
            }
            double total = 0;
            for (DirectedWay w : span.ways()) {
                List<org.openstreetmap.josm.data.osm.Node> nodes = w.known() ? w.nodes() : w.way().getNodes();
                for (int i = 1; i < nodes.size(); i++) {
                    if (nodes.get(i - 1).isLatLonKnown() && nodes.get(i).isLatLonKnown()) {
                        total += nodes.get(i - 1).getCoor().greatCircleDistance(nodes.get(i).getCoor());
                    }
                }
            }
            return total;
        }
    }

    private void updateContainerPanel(final JPanel newPanel) {
        if (containerPanel.getComponentCount() != 1 || containerPanel.getComponent(0) != newPanel) {
            containerPanel.removeAll();
            containerPanel.add(newPanel, BorderLayout.CENTER);
            containerPanel.revalidate();
            containerPanel.repaint();
        }
    }

    /**
     * Initializes the panel shown when traversing the ways one by one
     */
    private static JPanel createWayTraversalPanel(
        final RouteExplorer routingHelperAction,
        final JLabel activeWayLabel,
        final JLabel previousWayConnectionLabel,
        final JLabel nextWayConnectionLabel,
        final JPanel lineBadges,
        final JButton openRelationEditorButton
    ) {
        final JPanel wayTraversalPanel = GuiUtils.createJPanel(new BorderLayout());

        // Left side: buttons to navigate backwards
        wayTraversalPanel.add(
            GuiUtils.createJPanel(
                new FlowLayout(FlowLayout.LEFT),
                GuiUtils.createJButton(I18n.tr("\u21e4 gap"), routingHelperAction::goToPreviousGap),
                GuiUtils.createJButton(I18n.tr("\u00ab\u00ab previous stop"), routingHelperAction::goToPreviousLeg),
                GuiUtils.createJButton("« previous segment", routingHelperAction::goToPreviousSegment),
                GuiUtils.createJButton("‹ to previous way", routingHelperAction::goToPreviousWay)
            ),
            BorderLayout.WEST
        );

        // Center: label for active element
        final JPanel activeWayPanel = new JPanel();
        activeWayPanel.setOpaque(false);
        activeWayPanel.setLayout(new BoxLayout(activeWayPanel, BoxLayout.PAGE_AXIS));

        activeWayPanel.add(activeWayLabel);
        activeWayPanel.add(previousWayConnectionLabel);
        activeWayPanel.add(nextWayConnectionLabel);
        lineBadges.setAlignmentX(Component.LEFT_ALIGNMENT);
        activeWayPanel.add(lineBadges);
        activeWayPanel.add(openRelationEditorButton);
        activeWayPanel.add(GuiUtils.createJButton(I18n.tr("Open in PT route editor"), routingHelperAction::openPtEditor));
        wayTraversalPanel.add(activeWayPanel, BorderLayout.CENTER);

        // Right side: buttons to navigate forwards
        wayTraversalPanel.add(
            GuiUtils.createJPanel(
                new FlowLayout(FlowLayout.RIGHT),
                GuiUtils.createJButton("to next way ›", routingHelperAction::goToNextWay),
                GuiUtils.createJButton("next segment »", routingHelperAction::goToNextSegment),
                GuiUtils.createJButton(I18n.tr("next stop \u00bb\u00bb"), routingHelperAction::goToNextLeg),
                GuiUtils.createJButton(I18n.tr("gap \u21e5"), routingHelperAction::goToNextGap)
            ),
            BorderLayout.EAST
        );

        return wayTraversalPanel;
    }

    private static JPanel createDefaultPanel(final RouteExplorer routingHelperAction) {
        return GuiUtils.createJPanel(
            new FlowLayout(FlowLayout.CENTER),
            GuiUtils.createJButton(
                I18n.tr("Start way traversal"),
                routingHelperAction::goToFirstWay
            ),
            GuiUtils.createJButton(I18n.tr("Open in PT route editor"), routingHelperAction::openPtEditor)
        );
    }

    public enum ConnectionType {
        CONNECTED(PTIcons.GREEN_CHECKMARK, I18n.tr("connected with previous way"), I18n.tr("connected with next way")),
        END(PTIcons.BUFFER_STOP, I18n.tr("first way in the relation"), I18n.tr("last way in the relation")),
        NOT_CONNECTED(PTIcons.STOP_SIGN, I18n.tr("not connected with previous way"), I18n.tr("not connected with next way"));

        // an ImageIcon that nothing changes after it is made
        @SuppressWarnings("ImmutableEnumChecker")
        final Icon icon;
        final String previousWayText;
        final String nextWayText;

        ConnectionType(final ImageProvider imageProvider, final String previousWayText, final String nextWayText) {
            this.icon = imageProvider.setSize(ImageProvider.ImageSizes.SMALLICON).get();
            this.previousWayText = previousWayText;
            this.nextWayText = nextWayText;
        }
    }
}
