# PT Assistant maintenance roadmap

The first priority is to protect OSM data during editing. Next, make the validator reliable on malformed and ambiguous routes, improve the secondary tools, and make the plugin easier to test from a clean checkout.

The baseline is upstream `8852cc6`, where 38 existing tests passed locally with JOSM r19726. Track the selection guard, empty nested relation, and stop-grouping fixes in [PR #84](https://github.com/JOSM/pt_assistant/pull/84). Its roundabout selection fix and the roundabout transaction fix below address different paths.

## 1. Protect edits and undo

Start each bug fix with a regression test that fails on the existing behavior. Reuse JOSM commands and share predicates where the UI and command must apply the same rule. For commands that modify the dataset, test the resulting tags, geometry, and relation members. Test that undo restores the original state and that a rejected edit leaves the dataset intact.

- [ ] **Routing Helper oneway exception.** Update `PublicTransportMendRelationAction` and its test to apply a bus-specific exception while preserving the general direction. Check both `oneway=yes` and `oneway=-1`, existing tags, undo, and which route modes can invoke the option.
- [ ] **Platform extraction.** Update `CreatePlatformNodeThroughReplaceAction` and `ExtractPlatformNodeAction`. Preserve the original node and role wherever unrelated relations refer to it. Verify a turn restriction's `via` member, route and stop-area memberships, entry and exit roles, and undo for endpoint and interior extraction.
- [ ] **Roundabout splitting.** In `SplitRoundaboutAction`, check the captured way, original edit layer, and split points after downloads. Prepare the geometry and route membership changes before applying them in one undoable operation. Cover insufficient split points, a changed layer or selection, repeated route members, and undo. Report split failures through the UI without changing relation tags.
- [ ] **Customize Stop.** In `CustomizeStopAreaOperation` and `CreateNewStopPointOperation`, prepare changes on copies and combine creation, tags, geometry, and membership updates in one undoable operation. Test an existing stop area, a new stop area, and a save that fails before applying commands.

## 2. Make route validation reliable

- [ ] **Agree on what counts as a route way.** Align `RouteUtils`, `PTWay`, and the checkers on nested members and available geometry. Test a nested relation with one way, a disconnected nested relation, and a route whose final two ways share both endpoints. Report malformed geometry, and exclude those segments from repair candidates.
- [ ] **Distinguish a missing range from a real match.** Update `PTRouteDataManager.getPTWaysBetween` and its callers in `PTAssistantValidatorTest`. Store repair templates only for a valid forward range. Test reversed stop order, missing endpoints, and repeated way occurrences.
- [ ] **Scope validation state to a run.** Replace the static segment and stop-assignment state in `SegmentChecker` and `StopToWayAssigner` with state tied to the validation run and geometry being inspected. Exercise independent datasets, consecutive validations in either order, and a stop moved from one member way to another. Keep repair candidates available to the matching validation results.
- [ ] **Separate editor decisions from map and dialog callbacks.** As fixes touch the routing and mending actions, extract the route calculations that can be tested without Swing. Keep selection, active dataset, and temporary overlay state consistent when a dialog or layer closes or a download is cancelled.

## 3. Cover secondary tools and visualization

- [ ] **Route overlays.** In `PublicTransportLayer`, handle missing `ref` values and include entry-only and exit-only stops. Test route changes and closing the last layer. Review `PTAssistantLayer` so rendering uses the graphics context from the paint callback.
- [ ] **Distance Between Stops.** Keep disconnected parts separate. Report the distance as unavailable when either stop is missing or no connected route links the pair. Test gaps, off-route stops, single-way routes, and averages built only from valid distances.
- [ ] **Relation-backed platforms.** Teach Customize Stop to handle a platform relation or report unsupported geometry before applying edits. Add a fixture with a multipolygon platform in an existing stop area.

## 4. Document and verify the build

- [ ] Update `docs/CONTRIBUTING.md` with a tested path from clean checkout to a local build and test run. Document the Ant and Maven setup, the JOSM test harness, and how to load a development JAR in JOSM.
- [ ] For editing and validation changes, record the targeted regression result and run the complete local suite. Keep current JOSM and r19044 in CI. For map modes, relation editor interactions, and multi-object undo, record an interactive check in the relevant PR.
- [ ] When shared CI stops before plugin tests, record the failing setup step separately from the plugin test status. Use the same local build instructions to verify the code while the CI issue is investigated.
