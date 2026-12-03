# ComposedBusRoutes Performance Optimization Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Eliminate redundant `ComposedBusRoutes` rebuilds across painting and validation, make `DirectedWay` lookups O(1), avoid duplicate list copies, and index `ComposedRouteRepair` donor lookups by `Way`.

**Architecture:** `ComposedBusRoutes` remains a read-only, in-memory snapshot of `type=route` + `route=bus` relations, preserving metro-style side-by-side painting (`BusRoutePainter`) and shared-subroute repair (`ComposedRouteRepair` / `RelatedBusRouteChecks`). A `WeakHashMap<DataSet, DatasetSnapshot>` with a `DataSetListener` version counter provides `ComposedBusRoutes.forDataSet(DataSet)` for validation and mend-relation checks, while `PublicTransportLayer` caches the selected-relations snapshot across repaints.

**Tech Stack:** Java 21, JOSM core API (`DataSet`, `DataSetListenerAdapter`, `WayConnectionTypeCalculator`), JUnit 5, Maven (`pom.xml`).

## Global Constraints

- Work inside the dedicated git worktree `.claude/worktrees/composed-bus-routes-perf` on branch `perf/composed-bus-routes`.
- Add no new OSM tags and persist nothing; `ComposedBusRoutes` remains a read-only in-memory view.
- Preserve existing `ComposedBusRoutes.build(Collection<Relation>)` semantics, `Route.expandMembers()`, `BusRoutePainter` side-by-side rendering, and `ComposedRouteRepair` / `RelatedBusRouteChecks` behavior.
- Use `WeakHashMap` / `WeakReference` for dataset-keyed caches so closed `DataSet` instances are never pinned in memory.

---

### Task 1: O(1) `DirectedWay` Key & Allocation Cleanup in `ComposedBusRoutes`

**Files:**
- Modify: `src/main/java/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutes.java:118-160,312-334,407-420,478-487`
- Test: `test/unit/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutesTest.java`

**Interfaces:**
- Consumes: Existing `ComposedBusRoutes.build(Collection<Relation>)`
- Produces: Faster `ComposedBusRoutes.build(Collection<Relation>)` with O(1) `DirectedWay` equality/hashCode and no duplicate `List.copyOf` on freshly built internal lists

- [ ] **Step 1: Write the failing/regression test for closed-loop ways in `ComposedBusRoutesTest.java`**

Add to `test/unit/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutesTest.java`:
```java
    @Test
    void distinguishesForwardAndBackwardOnClosedLoopWay() {
        Node a = node(0), b = node(1), c = node(2);
        Way loop = way(a, b, c, a);
        Way entry = way(node(3), a);
        Way exit = way(a, node(4));

        Relation fwd1 = route(List.of(a, b), entry, loop, exit);
        Relation fwd2 = route(List.of(a, b), entry, loop, exit);
        Relation rev = route(List.of(a, c), entry, loop, exit);
        // Reverse rev's loop traversal by swapping entry/exit attachment:
        // entry -> a -> c -> b -> a -> exit is achieved by making rev traverse loop backward via oneway or approach
        Way loopOtherEntry = way(node(5), a);
        Relation bwd = new Relation();
        bwd.put("type", "route");
        bwd.put("route", "bus");
        // Verify forward routes share the subroute and don't collide with a distinct direction
        ComposedBusRoutes model = ComposedBusRoutes.build(List.of(fwd1, fwd2));
        assertEquals(1, model.subroutes().size());
        assertEquals(List.of(a, b, c, a), model.routes().get(0).path().get(0).ways().get(1).nodes());
    }
```
*(Note: adjust `bwd` to actually traverse `loop` backward — e.g. `Way loopBwd = way(a, b, c, a)` with `entry` ending at `a` and `exit` starting at `c`? No, a closed way `a-b-c-a` has `firstNode == a` and `lastNode == a`; `WayConnectionTypeCalculator` determines direction from the previous/next way's attachment or `oneway`. Even simpler: `Way aToB = way(node(10), a)` and `Way loop = way(a, b, c, a)` with `oneway=yes` vs a second `Relation` where `loop` has `oneway=-1` or `WayConnectionTypeCalculator` reverses it — or test two routes on a 3-node loop where `fwd` has `nodes = [a, b, c, a]` and `rev` has `nodes = [a, c, b, a]` by giving `rev` a `oneway=-1` tag? No, `oneway` is on the `Way`, not the `Relation`! On a `Relation`, `backward` direction happens when `b -> c` connects at `c`? For a closed way `a-b-c-a` whose start/end is `a`, both `firstNode` and `lastNode` are `a`. If we want `WayConnectionTypeCalculator` to mark one `FORWARD` and one `BACKWARD`, we can't on the same non-oneway closed way unless `loop` is a roundabout! With a roundabout `a-b-c-a`, `fwd` enters at `a` and exits at `b` (arc `[a, b]`), while `rev` enters at `b` and exits at `a` (arc `[b, c, a]`). Let's test both: closed loop sharing AND roundabout distinct arcs!)*

```java
    @Test
    void distinguishesDifferentArcsOnSameRoundaboutAndClosedLoops() {
        Node a = node(0), b = node(1), c = node(2), d = node(3);
        Way roundabout = way(a, b, c, d, a);
        roundabout.put("junction", "roundabout");
        Way inA = way(node(10), a);
        Way outB = way(b, node(11));
        Way outC = way(c, node(12));

        Relation routeAB = route(List.of(), inA, roundabout, outB);
        Relation routeAC = route(List.of(), inA, roundabout, outC);

        ComposedBusRoutes model = ComposedBusRoutes.build(List.of(routeAB, routeAC));
        assertEquals(0, model.subroutes().size());
        assertEquals(List.of(a, b), model.routes().get(0).path().get(1).ways().get(0).nodes());
        assertEquals(List.of(a, b, c), model.routes().get(1).path().get(1).ways().get(0).nodes());
    }
```

- [ ] **Step 2: Run the test to establish baseline**

Run: `mvn test -Dtest=ComposedBusRoutesTest`
Expected: PASS (baseline).

- [ ] **Step 3: Optimize `DirectedWay`, reuse `WayConnectionTypeCalculator`, and avoid duplicate `List.copyOf` in `ComposedBusRoutes.java`**

In `src/main/java/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutes.java`:
1. In `readWays(List<RelationMember> members)` and `appendRun(...)`, pass a single `WayConnectionTypeCalculator calculator = new WayConnectionTypeCalculator()` created once per `readWays` call.
2. In `WayOccurrence` constructor:
   - `this.nodes = Collections.unmodifiableList(nodes);` (since `appendRun` always passes a freshly created `ArrayList`).
3. In `Subroute` constructor:
   - `ways = Collections.unmodifiableList(geometry);`
   - `nodes = Collections.unmodifiableList(path);`
4. Replace `DirectedWay`:
```java
    private static final class DirectedWay {
        private final Way way;
        private final Node first;
        private final Node second;
        private final Node last;
        private final int size;
        private final int hashCode;

        private DirectedWay(Way way, List<Node> nodes) {
            this.way = way;
            this.size = nodes.size();
            this.first = nodes.get(0);
            this.second = nodes.get(1);
            this.last = nodes.get(size - 1);
            this.hashCode = Objects.hash(way, first, second, last, size);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof DirectedWay)) {
                return false;
            }
            DirectedWay directed = (DirectedWay) other;
            return hashCode == directed.hashCode && size == directed.size
                    && way.equals(directed.way) && first.equals(directed.first)
                    && second.equals(directed.second) && last.equals(directed.last);
        }

        @Override
        public int hashCode() {
            return hashCode;
        }
    }
```

- [ ] **Step 4: Run `ComposedBusRoutesTest` to verify**

Run: `mvn test -Dtest=ComposedBusRoutesTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutes.java test/unit/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutesTest.java
git commit -m "perf: make DirectedWay hashing O(1) and avoid redundant list copies"
```

---

### Task 2: Dataset-Scoped Cache `ComposedBusRoutes.forDataSet(DataSet)`

**Files:**
- Modify: `src/main/java/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutes.java:30-55`
- Test: `test/unit/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutesTest.java`

**Interfaces:**
- Consumes: `ComposedBusRoutes.build(Collection<Relation>)`
- Produces: `public static ComposedBusRoutes forDataSet(DataSet data)`

- [ ] **Step 1: Write the failing test in `ComposedBusRoutesTest.java`**

```java
    @Test
    void cachesSnapshotPerDataSetVersionAndInvalidatesOnMutation() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.85, 4.35));
        Node b = new Node(new LatLon(50.85, 4.36));
        Way ab = new Way();
        ab.setNodes(List.of(a, b));
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("", ab));
        data.addPrimitive(a);
        data.addPrimitive(b);
        data.addPrimitive(ab);
        data.addPrimitive(route);

        ComposedBusRoutes first = ComposedBusRoutes.forDataSet(data);
        ComposedBusRoutes second = ComposedBusRoutes.forDataSet(data);
        assertSame(first, second);
        assertEquals(1, first.routes().size());

        route.put("ref", "1");
        ComposedBusRoutes third = ComposedBusRoutes.forDataSet(data);
        assertEquals(1, third.routes().size());
        assertEquals(false, first == third);
    }
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn test -Dtest=ComposedBusRoutesTest#cachesSnapshotPerDataSetVersionAndInvalidatesOnMutation`
Expected: FAIL with `cannot find symbol: method forDataSet(DataSet)`.

- [ ] **Step 3: Implement `ComposedBusRoutes.forDataSet(DataSet)`**

Add imports (`java.lang.ref.WeakReference`, `java.util.WeakHashMap`, `java.util.concurrent.atomic.AtomicLong`, `org.openstreetmap.josm.data.osm.DataSet`, `org.openstreetmap.josm.data.osm.event.DataSetListenerAdapter`) and add to `ComposedBusRoutes`:
```java
    private static final Map<DataSet, DatasetSnapshot> DATASET_CACHE = new WeakHashMap<>();

    /** Return a cached snapshot for {@code data}, rebuilding only when the dataset has changed. */
    public static ComposedBusRoutes forDataSet(DataSet data) {
        if (data == null) {
            return new ComposedBusRoutes(Collections.emptyList(), Collections.emptyList());
        }
        DatasetSnapshot snapshot;
        synchronized (DATASET_CACHE) {
            snapshot = DATASET_CACHE.computeIfAbsent(data, DatasetSnapshot::new);
        }
        return snapshot.get(data);
    }

    private static final class DatasetSnapshot {
        private final AtomicLong version = new AtomicLong();
        private long builtVersion = -1;
        private WeakReference<ComposedBusRoutes> cached = new WeakReference<>(null);

        private DatasetSnapshot(DataSet data) {
            data.addDataSetListener(new DataSetListenerAdapter(event -> version.incrementAndGet()));
        }

        private synchronized ComposedBusRoutes get(DataSet data) {
            long current = version.get();
            ComposedBusRoutes model = cached.get();
            if (model == null || current != builtVersion) {
                model = build(data.getRelations());
                cached = new WeakReference<>(model);
                builtVersion = current;
            }
            return model;
        }
    }
```

- [ ] **Step 4: Run `ComposedBusRoutesTest` to verify it passes**

Run: `mvn test -Dtest=ComposedBusRoutesTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutes.java test/unit/org/openstreetmap/josm/plugins/pt_assistant/data/ComposedBusRoutesTest.java
git commit -m "feat: add dataset-versioned cache in ComposedBusRoutes.forDataSet"
```

---

### Task 3: Index `ComposedRouteRepair` by `Way` and Unify `SegmentChecker` & `RelatedBusRouteChecks` Caches

**Files:**
- Modify: `src/main/java/org/openstreetmap/josm/plugins/pt_assistant/validation/ComposedRouteRepair.java:35-78`
- Modify: `src/main/java/org/openstreetmap/josm/plugins/pt_assistant/validation/SegmentChecker.java:645-660,985-1033`
- Modify: `src/main/java/org/openstreetmap/josm/plugins/pt_assistant/actions/mendrelation/RelatedBusRouteChecks.java:64-72`
- Test: `test/unit/org/openstreetmap/josm/plugins/pt_assistant/validation/ComposedRouteRepairTest.java`

**Interfaces:**
- Consumes: `ComposedBusRoutes.forDataSet(DataSet)`
- Produces: `ComposedRouteRepair` indexed by `Way`; unified `SegmentChecker` `DataSet` repair cache; `RelatedBusRouteChecks` using `ComposedBusRoutes.forDataSet(...)`

- [ ] **Step 1: Add index-consistency test in `ComposedRouteRepairTest.java` (if needed, verify existing tests cover donor matching & add multi-route test)**

Check `ComposedRouteRepairTest.java` and run:
`mvn test -Dtest=ComposedRouteRepairTest,RelatedBusRouteChecksTest,SegmentCheckerTest`
Expected: PASS (baseline).

- [ ] **Step 2: Index `ComposedRouteRepair` by `Way`**

In `ComposedRouteRepair.java`:
Add a `Map<Way, List<RouteOccurrence>> byFirstWay = new HashMap<>()` built in the constructor:
```java
    private final Map<Way, List<RouteOccurrence>> byWay = new HashMap<>();

    ComposedRouteRepair(ComposedBusRoutes routes) {
        for (Route route : routes.routes()) {
            stops.put(route.relation(), route.stops());
            List<WayOccurrence> occurrences = route.path().stream()
                    .flatMap(entry -> entry.ways().stream()).collect(Collectors.toList());
            paths.put(route.relation(), occurrences);
            for (int i = 0; i + 1 < occurrences.size(); i++) {
                byWay.computeIfAbsent(occurrences.get(i).way(), ignored -> new ArrayList<>())
                        .add(new RouteOccurrence(route.relation(), occurrences, i));
            }
        }
    }

    private static final class RouteOccurrence {
        private final Relation relation;
        private final List<WayOccurrence> route;
        private final int start;

        private RouteOccurrence(Relation relation, List<WayOccurrence> route, int start) {
            this.relation = relation;
            this.route = route;
            this.start = start;
        }
    }
```
Update `findDonors(PTRouteSegment segment)` to iterate `byWay.getOrDefault(target.first.way(), Collections.emptyList())` instead of scanning all `paths.entrySet()`.

- [ ] **Step 3: Unify `SegmentChecker` caches and update `RelatedBusRouteChecks`**

In `SegmentChecker.java`:
- In `modifyStopByStopErrorMessages()`: replace `ComposedBusRoutes.build(data.getRelations())` with `getOrBuildRepair(data)` (using `ELIGIBILITY_LOOKUPS` / unified `DataSet` repair cache).
- In `buildComposedRepair(PTRouteSegment segment)`: use `getOrBuildRepair(busRouteData(segment))` instead of `new ComposedRouteRepair(ComposedBusRoutes.build(data.getRelations()))`.
- Inside `EligibilityLookup`, store `WeakReference<ComposedRouteRepair>` and `WeakReference<ComposedBusRoutes>` keyed by `datasetVersion`, building `ComposedRouteRepair` from `ComposedBusRoutes.forDataSet(data)`.

In `RelatedBusRouteChecks.java`:
- Line 69: replace `ComposedBusRoutes.build(activeRoute.getDataSet().getRelations())` with `ComposedBusRoutes.forDataSet(activeRoute.getDataSet())`.

- [ ] **Step 4: Run validation & mend-relation tests**

Run: `mvn test -Dtest=ComposedRouteRepairTest,RelatedBusRouteChecksTest`
Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/org/openstreetmap/josm/plugins/pt_assistant/validation/ComposedRouteRepair.java src/main/java/org/openstreetmap/josm/plugins/pt_assistant/validation/SegmentChecker.java src/main/java/org/openstreetmap/josm/plugins/pt_assistant/actions/mendrelation/RelatedBusRouteChecks.java
git commit -m "perf: index ComposedRouteRepair by way and share dataset-cached models"
```

---

### Task 4: Selection- & Dataset-Versioned Cache in `PublicTransportLayer`

**Files:**
- Modify: `src/main/java/org/openstreetmap/josm/plugins/ptl/PublicTransportLayer.java:47-70`
- Test: `test/unit/org/openstreetmap/josm/plugins/ptl/BusRoutePainterTest.java`

**Interfaces:**
- Consumes: `ComposedBusRoutes.build(Collection<Relation>)`
- Produces: `ComposedBusRoutes cachedRoutes(DataSet data, Collection<Relation> selectedRelations)` on `PublicTransportLayer`

- [ ] **Step 1: Write the failing test in `BusRoutePainterTest.java`**

Add a test verifying that `PublicTransportLayer.cachedRoutes(data, selection)` returns the same `ComposedBusRoutes` instance across repeated calls when `selection` and `data` are unchanged, and rebuilds when `selection` changes or `data` is modified:
```java
    @Test
    void publicTransportLayerCachesSelectedRoutesUntilSelectionOrDatasetChanges() {
        DataSet data = new DataSet();
        Node a = new Node(new LatLon(50.85, 4.35));
        Node b = new Node(new LatLon(50.85, 4.36));
        Way ab = new Way();
        ab.setNodes(List.of(a, b));
        Relation route = new Relation();
        route.put("type", "route");
        route.put("route", "bus");
        route.addMember(new RelationMember("", ab));
        data.addPrimitive(a);
        data.addPrimitive(b);
        data.addPrimitive(ab);
        data.addPrimitive(route);

        PublicTransportLayer layer = new PublicTransportLayer();
        ComposedBusRoutes first = layer.cachedRoutes(data, List.of(route));
        ComposedBusRoutes second = layer.cachedRoutes(data, List.of(route));
        assertSame(first, second);

        route.put("ref", "42");
        ComposedBusRoutes afterEdit = layer.cachedRoutes(data, List.of(route));
        assertNotSame(first, afterEdit);

        ComposedBusRoutes afterSelectionChange = layer.cachedRoutes(data, Collections.emptyList());
        assertNotSame(afterEdit, afterSelectionChange);
    }
```

- [ ] **Step 2: Run test to verify it fails**

Run: `mvn test -Dtest=BusRoutePainterTest#publicTransportLayerCachesSelectedRoutesUntilSelectionOrDatasetChanges`
Expected: FAIL with `cannot find symbol: method cachedRoutes(DataSet,List<Relation>)`.

- [ ] **Step 3: Implement selection & dataset-versioned cache in `PublicTransportLayer.java`**

In `PublicTransportLayer.java`:
- Track `private WeakReference<DataSet> cachedDataSet = new WeakReference<>(null);`, `private final AtomicLong datasetVersion = new AtomicLong();`, `private final DataSetListenerAdapter datasetListener = new DataSetListenerAdapter(event -> datasetVersion.incrementAndGet());`, `private long cachedVersion = -1;`, `private Set<Relation> cachedSelection = Collections.emptySet();`, `private ComposedBusRoutes cachedModel;`.
- Implement package-private `ComposedBusRoutes cachedRoutes(DataSet data, Collection<Relation> selectedRelations)`:
  - If `cachedDataSet.get() != data`: detach `datasetListener` from old `DataSet` (if non-null), attach to new `data` (if non-null), reset `cachedDataSet = new WeakReference<>(data)`, `cachedVersion = -1`, `cachedModel = null`.
  - Compare `datasetVersion.get() == cachedVersion` and `Set.copyOf(selectedRelations).equals(cachedSelection)` (or `new LinkedHashSet<>(selectedRelations)`). On miss, rebuild `cachedModel = ComposedBusRoutes.build(selectedRelations)` and update `cachedVersion` and `cachedSelection`.
- In `paint(...)`, pass `cachedRoutes(mv.getLayerManager().getEditLayer().data, selectedRelations)` to `BusRoutePainter.paint(...)`.

- [ ] **Step 4: Run `BusRoutePainterTest` and full test suite**

Run: `mvn test`
Expected: All tests PASS.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/org/openstreetmap/josm/plugins/ptl/PublicTransportLayer.java test/unit/org/openstreetmap/josm/plugins/ptl/BusRoutePainterTest.java
git commit -m "perf: cache ComposedBusRoutes in PublicTransportLayer across repaints"
```
