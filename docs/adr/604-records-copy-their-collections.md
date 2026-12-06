# 604 records-copy-their-collections
epic: none · pr: none

## Decisions
- @convention @records — A record that production code constructs stores each `List`, `Set` or `Map` component as the result of the matching interface's `copyOf` in its canonical constructor, so no record holds a collection its caller can still change; a record production code never constructs itself, one that Jackson or Spring binds or an `ObjectMapper` reads, is exempt and keeps its components as bound. A record holding a caller's collection changed whenever the caller changed it, and its declaration could not say so.
  REJECTED: immutable collection types as component types (Guava's `ImmutableList` and kin) — the type states the guarantee, but every construction site, the JSON binding and the effect tables change with it, for the same guarantee a constructor line gives.
  REJECTED: copying in the framework-built records too — the binder builds each collection fresh and hands it to no one else, so there is no other holder to protect against, and in a request record the copy runs during binding, before Bean Validation, so a missing or null-holding collection fails in the constructor and answers 500 where the declared constraint answers 400.
  INVARIANT: every path to the store of a component declared as `List`, `Set` or `Map` in a production-built record carries a `copyOf` result, and a component declared as a concrete collection type or as `Iterable` is named — `RecordCopiesCollectionsTest`.
  INVARIANT: a request record that keeps a nullable collection turns it into a type on the line that receives it (`UpsertPlannerRequest`'s selected keywords become an `Assignment`), and its elements are constrained by Bean Validation, not by a constructor — `PlannerControllerIT` (a null keyword answers 400 and writes nothing).
  NON-GOAL: array components, collections nested inside a component, a component typed by a type variable (`Assignment.Assign` erases to `Object`), and the components of framework-built records — the first three hold whatever they are handed and are not detected, as with any mutable object inside an immutable holder, and the last is the exemption.
- @convention @records — A consumer whose output order matters takes that order from a declaration (an enum's `values()`), never from the iteration order of a map it was handed. `Map.copyOf` iterates in an order that changes from one JVM to the next, and the catalog query builds its SQL from the first entity filter.
  REJECTED: keeping an `EnumMap` behind `Collections.unmodifiableMap` for its order — the rule would need an exception, and the order would still live in how the map was built rather than where it is used.

## Takeaway
- takeaway: copy at the one place a value is born rather than at every place it is handed over, and make the constructor the place.
