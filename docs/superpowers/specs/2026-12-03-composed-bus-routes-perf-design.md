# ComposedBusRoutes Performance Optimization Design

**Date:** 2026-12-03
**Branch:** `perf/composed-bus-routes` (branched from `feat/composed-bus-routes`)

## Problem

`ComposedBusRoutes.build(relations)` walks all relations in the dataset, runs `WayConnectionTypeCalculator`, hashes full node lists in `DirectedWay`, groups shared subroutes, and matches stops on every call. Currently:

1. `PublicTransportLayer.paint(...)` calls `ComposedBusRoutes.build(selectedRelations)` on every Swing repaint (pan, zoom, focus).
2. `SegmentChecker` rebuilds `ComposedBusRoutes.build(data.getRelations())` in `modifyStopByStopErrorMessages()`, `buildComposedRepair()`, and `EligibilityLookup` (only `EligibilityLookup` caches per dataset version).
3. `RelatedBusRouteChecks.findAlternatives(...)` rebuilds `ComposedBusRoutes.build(data.getRelations())` from scratch.
4. `DirectedWay` uses `List<Node>` in `equals`/`hashCode`, making every map lookup O(N) in way node count; `WayOccurrence` and `Subroute` duplicate freshly allocated node lists with `List.copyOf(...)`; and `ComposedRouteRepair.findDonors(...)` linearly scans all routes in the dataset.

## Design

### 1. Dataset-Scoped & Selection-Scoped Caching

- **`ComposedBusRoutes.forDataSet(DataSet data)`**:
  - Returns an empty model when `data == null`.
  - Maintains a synchronized `WeakHashMap<DataSet, DatasetSnapshot>` so closed datasets can be garbage-collected.
  - Each `DatasetSnapshot` attaches a `DataSetListenerAdapter` to `data` that increments an `AtomicLong version` on any dataset mutation (edits, tag/member changes, undo/redo) and holds a `WeakReference<ComposedBusRoutes>` for the last built version.
  - Note: `DataSet` listeners fire on any primitive/relation/node/tag change in the dataset, so `version` is a conservative, exact invalidation signal.
- **Unify `SegmentChecker` & `RelatedBusRouteChecks`**:
  - `RelatedBusRouteChecks.findAlternatives(...)` calls `ComposedBusRoutes.forDataSet(activeRoute.getDataSet())`.
  - `SegmentChecker` unifies `EligibilityLookup`, `modifyStopByStopErrorMessages()`, and `buildComposedRepair(...)` onto one dataset-versioned `ComposedRouteRepair` cache backed by `ComposedBusRoutes.forDataSet(data)`.
- **`PublicTransportLayer` paint cache**:
  - Cache the last painted `ComposedBusRoutes` in `PublicTransportLayer` keyed by `(WeakReference<DataSet>, datasetVersion, Set<Relation> selectedRelationsKey)` using a lightweight `DataSetListenerAdapter` on the current edit `DataSet` (detaching/reattaching when the edit `DataSet` changes).
  - Pan, zoom, and window repaints reuse the cached `ComposedBusRoutes` without rebuilding.

### 2. `ComposedBusRoutes` Internals

- **O(1) `DirectedWay` key**:
  - Key `DirectedWay` by `(Way way, Node first, Node second, Node last, int size)` with a precomputed `hashCode`.
  - Including `second` and `size` distinguishes forward vs. backward on closed loop ways (where `first == last`) as well as distinct roundabout arcs, while keeping `equals` and `hashCode` O(1).
- **Avoid redundant list copies & reuse calculator**:
  - Wrap freshly created internal `ArrayList`s in `appendRun` / `WayOccurrence` and `Subroute` with `Collections.unmodifiableList(...)` instead of `List.copyOf(...)`.
  - Reuse a single `WayConnectionTypeCalculator` instance per `build(...)` call if stateless across `updateLinks` calls (verified by unit tests).

### 3. `ComposedRouteRepair` Way Index

- In `ComposedRouteRepair`'s constructor, build `Map<Way, List<RouteOccurrence>>` mapping each `Way` to `(Relation, pathIndex)` pairs.
- `findDonors(PTRouteSegment segment)` looks up occurrences of `target.first.way()` instead of scanning every route and every way in the dataset linearly.

### 4. Verification

- Add unit tests in `ComposedBusRoutesTest` for:
  - `ComposedBusRoutes.forDataSet(DataSet)` cache hit on unchanged dataset and invalidation on dataset edits/undo.
  - Closed-loop ways traversed forward vs. backward not colliding under the O(1) `DirectedWay` key.
- Verify `ComposedRouteRepairTest` passes with the `Way` index.
- Add a test for `PublicTransportLayer` cache reuse/invalidation on selection and dataset changes.
- Run the full unit test suite.
