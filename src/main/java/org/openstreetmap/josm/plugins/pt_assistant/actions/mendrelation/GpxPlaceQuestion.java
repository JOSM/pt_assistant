// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.actions.mendrelation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.openstreetmap.josm.data.Bounds;
import org.openstreetmap.josm.data.coor.LatLon;
import org.openstreetmap.josm.data.osm.Way;
import org.openstreetmap.josm.gui.MainApplication;
import org.openstreetmap.josm.gui.MapView;
import org.openstreetmap.josm.plugins.pt_assistant.PTAssistantPluginPreferences;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxImpreciseAreas;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.OffPoint;
import org.openstreetmap.josm.plugins.pt_assistant.data.GpxRouteComparison.TrackEntry;
import org.openstreetmap.josm.plugins.pt_assistant.gtfs.GtfsOperatorProfile;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel;
import org.openstreetmap.josm.plugins.pt_assistant.routeexplorer.RoutingHelperChoicePanel.ChoiceOption;
import org.openstreetmap.josm.plugins.pt_assistant.utils.ColorPalette;

/** Shows a place where a route runs beside its GPX track, and asks which of the two is wrong. */
public final class GpxPlaceQuestion {

    private static final Color TRACK_COLOUR = new Color(6, 182, 212);
    private static final Color TRACK_BORDER = new Color(15, 23, 42);
    /** What is shown around the place, in metres. */
    private static final double AROUND_METRES = 40;

    private GpxPlaceQuestion() {
    }

    /**
     * What the mapper can answer. The question is off the map before one of these runs.
     *
     * @param imprecise the track is imprecise here: gets whether that is so for all tracks of its feed
     * @param routeWrong the route is wrong here
     * @param stop leaves this and the other places as they are
     */
    public record Answers(Consumer<Boolean> imprecise, Runnable routeWrong, Runnable stop) {
    }

    /**
     * Zooms to the place, draws its roads and the track, and asks. Call it on the event dispatch thread.
     *
     * @param track the track
     * @param ways the roads of the place
     * @param points where they are too far from the track
     * @param number the number of this place, from 1
     * @param count how many places there are
     * @return takes the question off the map without an answer
     */
    public static Runnable show(TrackEntry track, List<Way> ways, List<OffPoint> points, int number, int count,
            Answers answers) {
        double metres = points.stream().mapToDouble(OffPoint::metres).max().orElse(0);
        Bounds box = new Bounds(points.get(0).at(), points.get(0).at());
        points.forEach(point -> box.extend(point.at()));
        // the track is as far from the roads as they deviate
        MainApplication.getMap().mapView.zoomTo(GpxImpreciseAreas.grow(box, metres + AROUND_METRES));

        boolean numeric = PTAssistantPluginPreferences.NUMERICAL_OPTIONS.get();
        List<ChoiceOption> choices = new ArrayList<>();
        if (track.feed() != null) {
            choices.add(new ChoiceOption(numeric ? '1' : 'A', tr("The GPX tracks of this feed are imprecise here ({0})",
                feedName(track.feed())), null, () -> answers.imprecise().accept(true)));
        }
        choices.add(new ChoiceOption((char) ((numeric ? '1' : 'A') + choices.size()),
            tr("Only this GPX track is imprecise here"), null, () -> answers.imprecise().accept(false)));
        List<ChoiceOption> others = List.of(
            new ChoiceOption(numeric ? '6' : 'N', tr("The route is wrong here: keep the warning"), null,
                answers.routeWrong()),
            new ChoiceOption('\u238B', tr("Stop"), null, answers.stop()));
        SolutionComparison shown = SolutionComparison.open(layer(track, ways));
        shown.ask(tr("Place {0} of {1}: the route (orange) is up to {2} m from GPX track ''{3}'' (blue). What is wrong?",
            number, count, Math.round(metres), track.name()), choices, others, null);
        MainApplication.getMap().mapView.repaint();
        return shown::close;
    }

    /** Returns the name of the operator profile, or its id if it is gone. */
    public static String feedName(String profileId) {
        return GtfsOperatorProfile.loadAllProfiles().stream().filter(profile -> profile.getId().equals(profileId))
            .map(GtfsOperatorProfile::getName).findFirst().orElse(profileId);
    }

    private static MendRelationOverlay.Drawing layer(TrackEntry track, List<Way> ways) {
        List<ProposalLines.OnRoad> roads = List.of(new ProposalLines.OnRoad('?', ColorPalette.ORANGE,
            ways.stream().map(Way::getNodes).toList()));
        return new MendRelationOverlay.Drawing() {
            @Override
            public void paint(Graphics2D g, MapView mv, Bounds bbox) {
                ProposalLines.drawOnRoad(g, roads, mv.getBounds(new java.awt.Rectangle()), mv::getPoint);
                Path2D line = new Path2D.Double();
                for (LatLon point : track.points()) {
                    Point2D at = mv.getPoint2D(point);
                    if (line.getCurrentPoint() == null) {
                        line.moveTo(at.getX(), at.getY());
                    } else {
                        line.lineTo(at.getX(), at.getY());
                    }
                }
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(TRACK_BORDER);
                g2.setStroke(new BasicStroke(7, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(line);
                g2.setColor(TRACK_COLOUR);
                g2.setStroke(new BasicStroke(4, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                g2.draw(line);
                g2.dispose();
            }
        };
    }
}
