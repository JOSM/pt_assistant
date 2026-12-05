// License: GPL. For details, see LICENSE file.
package org.openstreetmap.josm.plugins.pt_assistant.validation;

import static org.openstreetmap.josm.tools.I18n.tr;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.openstreetmap.josm.data.osm.OsmPrimitiveType;
import org.openstreetmap.josm.data.osm.Relation;
import org.openstreetmap.josm.data.osm.RelationMember;
import org.openstreetmap.josm.data.validation.Severity;
import org.openstreetmap.josm.data.validation.Test;
import org.openstreetmap.josm.data.validation.TestError;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionType;
import org.openstreetmap.josm.gui.dialogs.relation.sort.WayConnectionTypeCalculator;
import org.openstreetmap.josm.gui.progress.ProgressMonitor;
import org.openstreetmap.josm.plugins.pt_assistant.utils.RouteUtils;
import org.openstreetmap.josm.plugins.pt_assistant.utils.PTProperties;

/**
 * Performs tests for bicycle and foot routes.
 *
 * @author giackserva
 *
 */
public class BicycleFootRouteValidatorTest extends Test {

    public static final int ERROR_CODE_CONTINUITY = 3701;
    public static final int ERROR_CODE_DUPLICATE_MEMBERS = 3702;

    private final Map<RouteMembersKey, List<Relation>> duplicateRouteGroups = new LinkedHashMap<>();

    public BicycleFootRouteValidatorTest() {
        super(tr("Bicycle and foot routes Tests"));
    }

    @Override
    public void startTest(ProgressMonitor progressMonitor) {
        super.startTest(progressMonitor);
        duplicateRouteGroups.clear();
    }

    @Override
    public void visit(Relation r) {
        if (r.isDeleted() || r.hasIncompleteMembers()) {
            return;
        }

        String category = getRouteCategory(r);
        if (category == null) {
            return;
        }

        if (r.getMembersCount() > 0) {
            RouteMembersKey key = new RouteMembersKey(category, sortedMemberKeys(r));
            duplicateRouteGroups.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
        }

        if (!PTProperties.INCLUDE_NON_PT_ROUTES.get()) {
            return;
        }

        List<RelationMember> members = new ArrayList<>(r.getMembers());
        members.removeIf(m -> !m.isWay());
        WayConnectionTypeCalculator connectionTypeCalculator = new WayConnectionTypeCalculator();
        List<WayConnectionType> links = connectionTypeCalculator.updateLinks(members);

        for (Integer i : getGaps(links)) {
            TestError.Builder builder = TestError.builder(this, Severity.WARNING,
                    ERROR_CODE_CONTINUITY);
            builder.message(tr("PT: There is a gap in the {0} route", r.get("route")));
            builder.primitives(members.get(i).getWay(), members.get(i+1).getWay(), r);
            errors.add(builder.build());
        }
    }

    @Override
    public void endTest() {
        for (Map.Entry<RouteMembersKey, List<Relation>> entry : duplicateRouteGroups.entrySet()) {
            List<Relation> group = entry.getValue();
            if (group.size() >= 2) {
                TestError.Builder builder = TestError.builder(this, Severity.WARNING,
                        ERROR_CODE_DUPLICATE_MEMBERS);
                builder.message(tr("PT: Duplicate {0} route with identical members", entry.getKey().category));
                builder.primitives(new ArrayList<>(group));
                errors.add(builder.build());
            }
        }
        duplicateRouteGroups.clear();
        super.endTest();
    }

    private static String getRouteCategory(Relation r) {
        if (RouteUtils.isBicycleRoute(r)) {
            return "bicycle";
        }
        if (RouteUtils.isFootRoute(r)) {
            return "foot";
        }
        if (RouteUtils.isHorseRoute(r)) {
            return "horse";
        }
        return null;
    }

    private static List<MemberKey> sortedMemberKeys(Relation r) {
        List<MemberKey> keys = new ArrayList<>(r.getMembersCount());
        for (RelationMember member : r.getMembers()) {
            keys.add(new MemberKey(member.getType(), member.getUniqueId()));
        }
        Collections.sort(keys);
        return keys;
    }

    private static final class MemberKey implements Comparable<MemberKey> {
        private final OsmPrimitiveType type;
        private final long uniqueId;

        private MemberKey(OsmPrimitiveType type, long uniqueId) {
            this.type = type;
            this.uniqueId = uniqueId;
        }

        @Override
        public int compareTo(MemberKey other) {
            int typeCmp = this.type.compareTo(other.type);
            return typeCmp != 0 ? typeCmp : Long.compare(this.uniqueId, other.uniqueId);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof MemberKey)) {
                return false;
            }
            MemberKey other = (MemberKey) o;
            return uniqueId == other.uniqueId && type == other.type;
        }

        @Override
        public int hashCode() {
            return Objects.hash(type, uniqueId);
        }
    }

    private static final class RouteMembersKey {
        private final String category;
        private final List<MemberKey> members;

        private RouteMembersKey(String category, List<MemberKey> members) {
            this.category = category;
            this.members = members;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof RouteMembersKey)) {
                return false;
            }
            RouteMembersKey other = (RouteMembersKey) o;
            return Objects.equals(category, other.category) && Objects.equals(members, other.members);
        }

        @Override
        public int hashCode() {
            return Objects.hash(category, members);
        }
    }

    private List<Integer> getGaps(List<WayConnectionType> links) {
        List<Integer> gaps = new ArrayList<>();

        for (int i = 0; i < links.size() -1; i++) {
            if (!links.get(i).linkNext) {
                gaps.add(i);
            }
        }
        return gaps;
    }

}
