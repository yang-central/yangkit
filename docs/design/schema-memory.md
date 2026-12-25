# YangKit schema memory design

| Topic | Details |
|---|---|
| Status | M5.2 compatibility fixes are in the development branch. Sections 9.12–9.14 cover API and wire compatibility, regression tests, heap use and rollback. M5, M5.1 and M5.2 each passed a 24-hour soak. See [§9.15](#915-final-24-hour-soak-results-2026-12-24) for GC pause risks. Sharing remains opt-in. |
| Measurement baseline | YangKit 1.7.0, `main` at `1dfb9338`. The branch subsequently incorporated 1.8.1 at `5e1326fc`. The historical measurements still refer to the original builds. |
| Development branch | `codex/schema-memory`. The new entry points are available from this branch only. See the [developer guide](../DEVELOPER_GUIDE.md) and [migration guide](schema-memory-migration.md). |
| Scope | YANG/YIN parsing, schema construction and lookup, XPath, data validation and codecs |
| Primary workload | A UI generator walks the entire schema and holds references to nodes from a large grouping instantiated at hundreds of sites. |
| Secondary workload | Independent schema contexts for devices from different vendors and software releases load many identical modules. |

[Decisions](#1-design-decisions) · [Baseline](#2-baseline) · [Ownership](#3-object-ownership) · [Construction](#4-construction-and-validation) · [UI generation](#5-public-api-and-ui-generation) · [Concurrency](#6-validation-and-concurrency) · [Cross-context reuse](#7-reuse-across-schema-contexts) · [Verification](#8-verification-and-release-criteria) · [Rollout](#9-implementation-and-rollback)

For deployment decisions, start with [M3 language coverage](#97-m3-core-sample-and-instance-semantics-2026-12-16), [M4 repository behavior](#99-m4-cross-context-declaration-reuse-2026-12-16), [M5.2 compatibility](#914-m52-wire-format-and-registry-compatibility-2026-12-17) and the [soak results](#915-final-24-hour-soak-results-2026-12-24).

## 1. Design decisions

**Preserve the complete logical schema tree. Share immutable definitions across instances and store only a lightweight node and local changes at each site.** First address deep copies introduced by `uses` within one `YangSchemaContext`. Then share context-independent declarations across contexts.

A UI generator can still walk from a service node to adapter operations, requests, parameters and enumerations. It can read localized extensions, constraints and defaults. Two sites may render the same input control, but each needs its own path, data binding and validation result. Existing YANG models, JSON/XML payloads and UI traversal code should work unchanged.

Allocate a stable, lightweight object for each logical schema node. Holding references to all of them must never recreate the full set of deep copies. Limit lazy creation to derived information that can be discarded. Sections 1–8 describe the design and acceptance criteria. Section 9 records what each milestone actually implements.

1. **Complete structure.** Preserve node kinds, order, visibility, virtual nodes, declaration provenance and the distinct semantics of child queries.
2. **Independent instances.** Keep refinements, augments, deviations, ancestors, feature selection and XPath bindings local to each site.
3. **Timely diagnostics.** Report schema errors during schema validation even when application code never visits the affected nodes.
4. **Reclamation.** Caches must let released contexts become collectible. Check references through parents, diagnostics, XPath and plugins.
5. **Rollback.** Keep the original builder available while mutable APIs and plugins migrate. Make sharing opt-in and keep object semantics stable for the lifetime of each context.

### 1.1 Alternatives

| Approach | Decision and rationale |
|---|---|
| Replace the adapter subtree with `anydata` | Rejected. The outer schema traversal stops at the payload boundary. The UI would have to resolve another schema, and document boundaries, paths and some codec behavior would change. |
| Store adapters centrally and reference template IDs | Rejected. Requires migration of existing data and UI bindings. |
| Defer cloning until first access | Rejected. A full traversal retains every clone. Schema validation alone may trigger expansion. |
| Share existing `Module`, `Leaf` or `YangContext` objects across sites | Rejected. Mutable parent links, build state and bindings can leak across contexts. |
| Share only strings, URIs and empty collections | Useful as a separate optimization. Repeated statement trees still dominate this workload. |
| Immutable definitions, lightweight instances and sparse overrides | Preferred. Preserves visible structure and paths. Requires separating responsibilities currently combined in `Statement`. |

## 2. Baseline

### 2.1 From files to heap objects

| Entry point | Original behavior | Opportunity |
|---|---|---|
| [YangYinParser](../../yangkit-parser/src/main/java/org/yangcentral/yangkit/parser/YangYinParser.java) | Parses files into `parseResult`. Modules retain source text. | Separate content from per-load provenance. A module and `parseResult` can reference the same object, so count it once. |
| [YangSchemaContextImpl.validate](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/schema/YangSchemaContextImpl.java) | Builds dependencies, clears changed modules, sets contexts and runs `init`, `build`, `validate` and `afterValidate`. | Preserve phase boundaries and separate mutable construction from published results. |
| [UsesImpl.buildSelf](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/stmt/UsesImpl.java) | Resolves groupings in `GRAMMAR`. In `SCHEMA_BUILD`, clones data definitions, actions and notifications, initializes and builds them again, then applies local augments and refinements. | Instantiate eligible sites while preserving target resolution and diagnostic order. |
| [YangStatementImpl.clone / initChildren](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/stmt/YangStatementImpl.java) | Recursively creates substatements, records `clonedBy` and creates a `YangContext` for each child. | Share declaration contents and resolve owners, contexts and provenance per site. |
| [SchemaNodeSupport](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/stmt/SchemaNodeSupport.java) | Holds parent, tree type and support flags. Copies the ancestor path when building an absolute path. | Share prefixes and materialize the full sequence of steps on demand. |
| [SchemaNodeContainerImpl](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/stmt/SchemaNodeContainerImpl.java) | Handles raw schema children, data children, tree nodes and effective children separately. | Use the same instances for all traversals, preserving order and filters. |

### 2.2 How repeated grouping instances multiply

In a private nine-module sample, the adapter grouping contains nested groupings for operations, checks, four API operations and scripts. The 167 outer sites expand to 668 API content instances and 1,336 script instances. These measurements vary only the number of outer sites in temporary copies. The sample is outside the repository.

| Outer sites | SchemaNode | DataNode | Uses | Heap increase after validation |
|---:|---:|---:|---:|---:|
| 0 | 394 | 382 | 10 | 1.49 MiB |
| 1 | 565 | 537 | 25 | 1.99 MiB |
| 167 | 28,951 | 26,267 | 2,515 | 55.63 MiB |

The count follows `getSchemaNodeChildren()` recursively, includes virtual nodes and classifies nodes by the `DataNode` and `Uses` interfaces. Each site adds 171 schema nodes, including 155 data nodes. The 167 sites add 25,885 data nodes, about 98.5% of the total. These counts depend on the model alone, regardless of how much adapter data a device supplies.

The process histogram for the full sample contained about 146,000 `YangContext`, 457,000 `ArrayList`, 67,000 `DefaultYangUnknown` and 18,500 `TypeImpl` objects. Use these process-wide counts to locate allocation hotspots. An earlier experiment sharing module namespaces and repeated strings still used about 55.09 MiB. On App6 the same changes reduced the heap for 31 identical contexts from 172.57 MiB to 101.14 MiB. Measure the two workloads separately.

### 2.3 Full UI traversal

Three independent JVMs ran JDK 17 with G1 and `-Xms256m -Xmx1g`. Each warmed up three times with the single-site model. The table gives the median post-GC increase in used heap relative to the warm baseline. This experiment ran separately from the previous one.

| Sample point | Median heap increase |
|---|---:|
| After parsing and validation | 55.03 MiB |
| First full traversal, retaining all 26,267 `DataNode` references | 55.15 MiB |
| Ten more traversals with the original references still live | 55.15 MiB |

The simulator recursively calls `getDataNodeChildren()` from the context. It reads identifiers, path steps, config, mandatory and active flags, descriptions, two levels of extensions, types, restrictions, effective defaults, `must` and `when`. Almost all the cost occurs before traversal. The figures estimate used heap. They do not measure exclusive retained size, peak heap or total UI memory. API checks and data round trips verify the fields and bindings required by the UI. The external UI itself is outside the test scope.

## 3. Object ownership

```mermaid
flowchart TD
    Source["Source content"] --> Decl["Immutable module declarations"]
    Decl --> Group["Grouping definitions and nested references"]
    Group --> PlanA["Bound template in context A"]
    Group --> PlanB["Bound template in context B"]
    PlanA --> A1["Site A1"]
    PlanA --> A2["Site A2"]
    PlanB --> B1["Site B1"]
    A1 --> V1["Typed node views at A1"]
    A2 --> V2["Typed node views at A2"]
    B1 --> V3["Typed node views at B1"]
    A2 --> Patch["Overrides specific to A2"]
```

Arrows show construction order. At runtime, instances reference templates. Shared definitions keep no list of consumers. **Only unbound, immutable declarations can cross context boundaries.** Initially, a bound template is reusable within one successful build of one context.

| Proposed object | Lifetime or scope | Holds | Must exclude |
|---|---|---|---|
| SourceBlob | Bounded source repository | Content digest, raw content, encoding | Devices, sessions, load paths, contexts |
| ModuleDefinition / StatementDefinition | One parser configuration | Keywords, arguments, source offsets, order, child indexes, extension declarations | ModuleImpl, contexts, back references, validation records |
| GroupingTemplate | One context build | Local node IDs, declaration references, nested template edges, local name indexes, position-independent results | Actual parents, documents, mutable XPath evaluators |
| GroupingInstance | One occurrence of `uses` | Template, actual parent, namespace at the use site, enclosing instance, private overrides | State from other sites |
| LeafView, ListView, ContainerView and peers | One logical occurrence | Owning instance, local ID, actual parent chain or parent index | Deep copies of declarations, full path arrays per node |
| BuildSession | One build | Phase results, dependency graph, pending changes, transient validation state | Long-lived back references after publication |
| EvaluationSession | One validation or evaluation | Current document, context node, variables, evaluation stack | Document references reachable from shared templates or global caches |

### 3.1 Identity, paths and nested instances

Declaration identity combines module content, parser configuration and a file-local declaration ID. Instance identity combines the context build, the chain of `uses` sites and a template-local ID. Neither QName nor declaration alone identifies an instance. IDs are valid only for that build and must never serve as persistent device identifiers.

Suppose both `/service/a` and `/service/b` use the same adapter definition and each reuses a request definition under `create` and `update`. The four `request/url` occurrences share one declaration and have four distinct instances. A change targets exactly one nested occurrence. Templates keep edges to nested `uses` instead of copying each child template into its parents.

Within one build, enumeration, QName lookup and path lookup must return the same `SchemaNode` object for a given site. Different sites have distinct objects. Preserve `equals`, `hashCode` and ancestor checks. Business equality cannot justify merging instances. Use arrays indexed by instance ID or an equivalent structure to avoid a `HashMap` per site. Only immutable content is shared.

### 3.2 Memory budget

Let G count declarations and auxiliary statements in a template, N its logical schema nodes, K its occurrences and D all instance-specific changes. Count nested occurrences after expansion.

- The original builder costs roughly `K × full statement tree(G)` plus path and binding state for every node.
- The target budget is `shared definitions(G) + K × lightweight nodes(N) + overrides(D) + required bindings and indexes`.
- Traversal time and the number of stable node instances still scale with logical node count. D grows when many sites have independent changes.

At 32–64 bytes per instance, 26,267 data nodes would occupy roughly 0.8–1.6 MiB. This planning estimate excludes virtual nodes, indexes, definitions, diagnostics, paths and collections. Verify it with heap histograms and reference analysis before drawing conclusions about total memory.

## 4. Construction and validation

### 4.1 Preserve the existing phases

Follow [BuildPhase](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/base/BuildPhase.java) and the actual call sites. The main `uses` clone occurs in `SCHEMA_BUILD`, even though the enum also includes `SCHEMA_EXPAND`. Preserve execution order during migration.

| Phase | Responsibility |
|---|---|
| Parsing and init | Record declaration order, source maps, local scopes and IDs. Until cross-context sharing is enabled, derive templates from the original declarations in this context. |
| LINKAGE | Resolve import, include, belongs-to and revision against this module set. Distinguish implemented modules from import-only modules. |
| GRAMMAR | Resolve groupings, typedefs and extensions at the definition site. Preserve reference counts and unused warnings. A traversal stack distinguishes recursion from repeated references. |
| SCHEMA_BUILD | Instantiate supported `uses`, register logical children, check collisions and resolve local augment and refine targets in the original order. |
| SCHEMA_EXPAND / SCHEMA_MODIFIER | Preserve order and dependencies. Record changes against each target instance and check external augments, deviations and conflicts. |
| SCHEMA_TREE | Complete tree types, parent links, paths, visibility and position-dependent indexes. Preserve special path semantics for virtual nodes. |
| validate / afterValidate | Check every position-dependent constraint, reference and warning. Collect results in the original order. Publish only successful builds. |

The table assigns responsibilities. The existing context calls `build` per module. `ImportImpl` also advances imported modules recursively during `LINKAGE`, and `IncludeImpl` depends on the YANG version. Keep that schedule initially. Check that declarations and lexical dependencies are ready before creating a template. Track active builds on a stack to detect cycles. A global phase scheduler would need separate tests for cycles, submodules, input permutations and diagnostic order.

### 4.2 Build templates and instantiate them

The following pseudocode describes the control flow. Its names are internal to the design.

```text
bindUses(uses, parent, session):
    grouping = resolveInDeclarationScope(uses)
    plan = session.templateFor(grouping, lexicalScope)
    instance = newInstance(plan, parent, uses, session)
    for entry in plan.entriesInSourceOrder:
        if entry is nestedUses:
            bindUses(entry, instance.virtualParentFor(entry), session)
        else:
            registerTypedView(instance, entry)
    resolveLocalTargetsInExistingOrder(instance, uses)
    return instance
```

Cache only results proven independent of location. For a result that depends on a binding, either include that dependency in the template key or defer the work until instantiation. Prefer deferral initially. Across modules, preserve both lexical scope at the declaration and the effective namespace at the use site. Pass the outer namespace into nested instances even when it differs from the grouping module's namespace.

Resolve the site namespace, `SchemaTreeType`, inherited config and feature activity at instantiation. Index candidates by local name and verify QNames at the site. When an augment targets a choice, synthesize shorthand cases, insert them and check collisions on the instance. File parsing preserves extension prefixes and names. The context binds extension types after resolving imports.

Template compilation creates no concrete parent chain. Register nodes in the existing order and preserve `uses`, `augment`, `choice` and `case` boundaries. Flattening everything into a QName map would lose collisions, order and path information. On failure, preserve the source declaration and instance chain for diagnostics and discard unpublished state.

### 4.3 Local overrides and writes

Start with the shared declaration value, apply legal changes at this site in phase order, then resolve inheritance and effective values. Existing validation rules decide which changes are legal. A later write cannot resolve a conflict. Allocate overrides only on change and index them by local ID. Distinguish an untouched property from an explicit value or deletion. Track child insertion order and removal.

| Scenario | Implementation | Check |
|---|---|---|
| A and B use the same grouping. Only B refines `mandatory`. | Store the override on B. | A retains the original declaration, effective value and required-field flag. |
| A grouping contains a fixed `uses` augment. | Store the added definitions and relative target in the template. Confirm resolution at each site. | Each site gets one addition in the correct namespace. |
| Another module augments only A. | Record the new nodes and source module in A's child overrides. | B never sees them. Raw, data and effective children match the original builder. |
| A deviation removes a default or declares a node unsupported. | Distinguish deletion from inheritance at the target and apply existing visibility rules. | Other contexts remain independent and provenance is traceable. |
| Two nested uses refer to one template. | Each instance has its own local ID space. | A change under `create` leaves `update` intact. |
| A change affects many subtrees and lacks equivalent behavior. | Select the original builder before construction and record why. | Never switch a partially shared result in place after publication. |

Only the builder can write overrides. Freeze them after validation. Publish changes in a new build. Arbitrary in-place edits to published shared views are outside the initial scope.

## 5. Public API and UI generation

### 5.1 Types and traversal contracts

Keep the public signatures of [SchemaNode](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/model/api/stmt/SchemaNode.java), [SchemaNodeContainer](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/model/api/stmt/SchemaNodeContainer.java) and [YangStatement](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/model/api/stmt/YangStatement.java). Views implement the interfaces appropriate to their roles. Leaves implement `Leaf`, lists implement `YangList`, and `uses` implements both `Uses` and `VirtualSchemaNode`. A generic proxy that changes `instanceof` results could select the wrong control or codec.

| Call | Required behavior |
|---|---|
| `getSchemaNodeChildren()` | Enumerate direct schema children, including virtual nodes such as uses and augment, in the original order. |
| `getDataNodeChildren()` | Follow existing rules through virtual nodes, choices and cases to return data nodes. Individual lookups must agree with enumeration. |
| `getTreeNodeChildren()` | Descend according to `TreeNode` rules. Data children alone are insufficient. |
| `getEffectiveSchemaNodeChildren(ignoreNamespace)` | Respect activity, namespace and virtual nodes for both argument values. |
| `getSubElements()`, `getEffectiveSubStatements()` | Distinguish declared structure from effective statements. Preserve per-implementation handling of defaults, extensions, children and order. |
| `getParentStatement()`, `getParentSchemaNode()`, `getClosestAncestorNode()` | Represent statement ownership, schema parentage and closest effective ancestor separately. |
| `getRefGrouping()`, `clonedBy()`, `getElementPosition()` | Return the original source objects and available locations within this context. Keep additional declaration and instance provenance for diagnostics. |

Views implement model interfaces directly, avoiding the mutable graph of `YangStatementImpl`. An instance array preserves stable `SchemaNode` identity. Look up occurrences by ID, independently of structural equality. Prefix sharing retains the `SchemaPathImpl` family and step-based comparisons, including absolute and relative paths with identical steps. Test and review pre-existing equality defects separately.

The first version adds no methods that third-party implementations must supply. Audit plugins that cast to classes such as `LeafImpl`, reflect on fields or mutate statements while reading. Keep unverified plugins on the original builder. An optional template ID could later help a UI reuse layouts. It cannot serve as a form data key.

### 5.2 Sharing non-schema statements

`Leaf.getType()` returns a `Type`, itself a `YangStatement` with access to its parent, context and derived types. Returning a single `TypeImpl` at every site would expose the wrong parent. Separate shared content from site-specific behavior in four steps.

1. Templates hold immutable type names, enumeration order, ranges, patterns, descriptions and extensions. Bind typedefs, identities and prefixes within the context.
2. Return lightweight, owner-aware views for `Type`, `Description`, `Default`, `YangUnknown` and related statements. Navigation through children stays at the current site. Custom extensions need compatible parsing and runtime behavior before they can use this path.
3. Wrap metadata on demand without retaining every wrapper a UI visits. Where identity must be stable, reuse by instance and local ID and budget separately. Use lightweight defaults for implicit `mandatory` and `require-instance` to avoid repeated initialization and builds. Discard temporary lists and path steps returned by value. Track metadata views separately to catch scans that retain thousands of contexts and collections.
4. `getContext()` must still return a concrete [YangContext](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/base/YangContext.java). Provide a read-only implementation or internal read-only path that resolves self, current module, grouping, namespace and enclosing lexical scope on demand. Use shared scope tables. An empty-cache getter must avoid allocating six tables per statement. Audit all reachable collections and nested objects.

Localized declaration data can be shared. When choosing an effective label, the UI must account for language, effective description and overrides at the site. Include applications that retain every metadata view in high-load tests so garbage collection cannot hide the extra cost.

**Runtime type binding** extends through the `Type` interface. Keep only position-independent parts in the template.

| Property | Binding in shared mode |
|---|---|
| leafref, typedef references and union members | `Type.getRestriction()` and `Union.getActualTypes()` return local bindings. `LeafRef.getReferencedNode()` targets the correct instance. Validation and codecs see the same result. |
| key and unique | Resolve actual leaves and `isKey` per list. References across nested instances need the full chain in addition to a template ID. |
| Inherited or explicit default | Preserve the original argument. Decode against the current type and prefix environment without writing the result into a shared typedef. |

### 5.3 UI acceptance example

This example omits the module header.

```yang
grouping adapter {
  container request {
    leaf url {
      type string;
      description "Request URL";
    }
  }
}

container a {
  uses adapter;
}

container b {
  uses adapter {
    refine "request/url" {
      mandatory true;
    }
  }
}
```

| Observable property | A | B |
|---|---|---|
| Field path without namespaces | `/a/request/url` | `/b/request/url` |
| Type and label | string, Request URL | string, Request URL |
| Required | No | Yes |
| Declaration | `url` in `adapter` | Same declaration |
| Parent at this site | A's `request` | B's `request` |

Two consecutive API traversals must yield the same field order and paths. Write different URLs to A and B, then serialize, deserialize and read both values independently. Omitting B's required value must produce a diagnostic at B. In a separate `if-feature` variant, disabling a feature in a second context must leave the first context's fields unchanged.

### 5.4 Paths and mutable APIs

[SchemaPathImpl](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/schema/SchemaPathImpl.java) originally copied parent steps into a child path stack. Internally, a shared path holds an immutable parent reference and final QName. Materialize steps from root to leaf on request. Lookup can walk the parent chain or use an index. Preserve virtual-node behavior, including the absence of an absolute path for `UsesImpl`. Compare construction, equality, hashing, relative paths and cross-module QNames against the baseline.

Existing mutators include `SchemaPath.addStep()`, `Leaf.setType()`, `YangStatement.addChild()`, `setContext()` and `clear()`. Protect internal paths by returning detached copies wherever callers need mutable paths. Published read-only nodes must explicitly reject writes, including indirect operations such as iterator removal and `Map.Entry` updates. Callers that edit models continue to use mutable mode.

| Proposed mode | Entry point and lifetime | Mutability |
|---|---|---|
| LEGACY | Existing parse, module addition/removal, validation and revalidation after changes | Existing contract and default |
| SHARED_READ_ONLY | Explicit compilation of sources and options returns a validated context or diagnostics | Mutable internally during construction, query-only after publication. Repeated validation returns equivalent results for this version. Edits require a new build. |

In shared mode, `getParseResult()` returns a read-only map organized by original source with elements projected on demand. `getReferencedBy()` returns the complete ordered references for this version, backed by compact occurrence records. `clearValidateResult()` throws `UnsupportedOperationException`. Legacy mutation contracts remain unchanged.

Keep compilation separate from existing parse calls to avoid exposing unfinished results. Distinguish an invalid model from an unsupported feature. Never automatically fall back on model errors or change mutability after publication. The existing APIs must retain their default behavior until their write contracts can be honored.

## 6. Validation and concurrency

### 6.1 Validation by dependency

| Level | Examples | Storage and reuse |
|---|---|---|
| Declaration and template | Local keywords, argument syntax, duplicates, independent constraints | Reuse results free of instance references. Rebuild diagnostics per site wherever the original builder did so. |
| Context bindings | Imported revisions, typedefs, identities, extension policy, feature set | Current build only |
| Each site | Name collisions, inherited config, key, unique, leafref targets, XPath reachability, action and notification placement | Check every site before completing schema validation. Retain required targets and overrides. |
| Data document | when, must, actual leafref values, cardinality, types, defaults and cross-node constraints | Evaluate independently for each document. Keep data objects out of templates. |

Identical expressions such as `../mode`, `current()` and paths to external ancestors can resolve to different nodes. Share only immutable, stateless syntax. [YangXPathImpl](../../yangkit-xpath-impl/src/main/java/org/yangcentral/yangkit/xpath/impl/YangXPathImpl.java) supports mutable XPath context, variables and evaluation modes, and [YangDataImpl](../../yangkit-data-impl/src/main/java/org/yangcentral/yangkit/data/impl/model/YangDataImpl.java) passes context between calls. Reuse the compiled expression and static binding, then allocate `YangContextSupport` for each ordinary evaluation. `current()` reads the current input. Nested evaluation preserves the outer mode. Callers manage explicitly supplied `YangContext` objects. Initialize functions once per version. Extensions, variable tables and live binding changes still need independent concurrency checks. Before sharing expressions across sites, audit syntax trees, prefixes and evaluators for hidden mutable state.

Diagnostics preserve severity, error tag, application code, target, original file location and available paths. Include the instance chain without holding an entire build session for each warning. Valid models can produce warnings. Compare contents, counts and order of errors and warnings as well as `isOk()`.

### 6.2 Publication and reclamation

1. Build a candidate in an isolated `BuildSession`. Keep incomplete objects invisible to readers and release transient graphs and failed cache entries on failure.
2. After validation, freeze declarations, overrides, indexes and reachable internal state. Each successful build creates a fresh context. Its owner swaps the reference atomically. Old nodes still resolve to their original context via `getContext()`. Pin one version per request throughout traversal.
3. Readers use published objects only. Publish only complete immutable results of lazy calculations. Avoid permanent thread-local references to documents, plugins or contexts.
4. Existing documents and UIs may keep reading an older version. Once those references disappear, its instances, indexes, diagnostics and evaluators should become collectible. Repository capacity and active users determine the lifetime of shared declarations.

A read-only schema alone cannot guarantee codec thread safety. Use separate documents and evaluation sessions in concurrency tests. Audit mutable request state in each codec. Concurrent calls on one mutable codec instance are outside the initial guarantees.

## 7. Reuse across schema contexts

### 7.1 Cache keys and invalidation

| Cache | Key components | Behavior on change |
|---|---|---|
| File contents | SHA-256 of raw bytes and byte length, with content comparison where needed | Separate different contents even with identical names and revisions. Reuse identical contents across paths while keeping per-source diagnostics. |
| Immutable declarations | Content key, YANG/YIN format, encoding, parser-affecting options, parser and extension registry versions | Disable affected sharing when an extension handler depends on external state or lacks a stable version. |
| Bound templates | Current build, declaration ID, lexical scope and all precomputed binding conditions | Release with the context version. A grouping name alone cannot key position-dependent results. |
| Instances and diagnostics | Current version and occurrence identity | Keep outside the cross-context repository. |

Module name and revision select dependencies but cannot distinguish vendor edits. Each context handles its own YANG Library, submodules, imports, features, deviations, implementation status and leniency settings. Include any option affecting parsing in the declaration key as well. Initially rebuild the entire affected context when a dependency changes. Evaluate incremental builds later.

### 7.2 Capacity and concurrent loading

The caller or service owns a repository bounded by estimated bytes and entry count, with controls to disable or clear it. Schedule a single parsing task per cold key. Concurrent callers share its result or failure. Remove failed placeholders so later calls can retry. One implementation registers a `CompletableFuture` with `putIfAbsent`, parses outside the lock and removes a failure only if both key and task still match. Each task parses one file. Never resolve imports recursively or wait for dependencies under a lock. Eviction drops only the repository reference. Monitor live application models separately because they can outlive eviction and exceed the cache budget.

Prefer raw bytes in `SourceBlob` and decode using a known charset and format. Verify legacy YANG charset defaults, newline normalization and original YIN text separately. Reuse source text while preserving `Module.getOriginalString()`, document module-text queries and source locations. Avoid global module or context pools and global string interning. Consider reuse of entire identical model sets only after verifying read-only lifetimes, plugin behavior and XPath concurrency.

## 8. Verification and release criteria

### 8.1 Reproducible public fixtures

Required tests must run without private files. Generate synthetic models in parser tests with controlled declaration counts, depth and repetition. Fix input order, capture a baseline snapshot and supply identical inputs to both modes.

- The base module's `operation` contains a request container, 31 direct leaves and two containers, `before` and `after`, each using a one-leaf `script`. These 36 data nodes cover enumerations, defaults, relative `when` and two levels of localized extensions.
- `adapter` contains one list with key and mode leaves, four operation containers each declaring `uses operation`, and four ordinary leaves. The result is `1 + 2 + 4 × (1 + 36) + 4 = 155` data nodes per site. The 15 uses include adapter, common, attributes, 4 operations and 8 scripts.
- The consumer declares 167 service containers by default. Only the first K use `adapter`, with K set to 0, 1, 10, 50 or 167. Stress groups of 500 and 1,000 containers each have a zero-site control. Expect exactly `155 × K` additional data nodes in each group.
- Generate variants with cross-module nesting, external targets, refine, augment, deviation and invalid references. Count each variant separately. Keep synthetic results separate from the sample in §2.

### 8.2 Differential tests

Run each mode in its own process. Compare ordered snapshots keyed by module, namespace, declaration position and full occurrence chain. For virtual nodes without absolute paths, use the parent chain and declaration ordinal. Sorting by QName could hide ordering defects. Report the site, field and both values for each difference.

| Test group | Minimum coverage | Pass criteria |
|---|---|---|
| Tree and lookup | Four child APIs, both namespace filters, path lookup, choice/case, RPC input/output, action, notification | Types, order, visibility, parents and identity on repeated access match the baseline. |
| UI metadata | Types, derived types, enumerations, restrictions, effective defaults, key, mandatory, config, descriptions, unknown extensions and language | All fields match. Bindings remain independent at two sites. |
| Scope and changes | Local typedef and grouping shadowing, submodules, nested uses, local and external augment, refine, deviation | Only intended sites change. Conflicts and invalid targets surface in the same phase. |
| XPath and references | Internal and external leafrefs, relative paths, prefixes, current(), when, must, cycles | Positive and negative cases and error locations agree. Validation covers unvisited nodes. |
| Context isolation | Identical names and revisions with different contents, identical contents across paths, different imports, features, leniency, import-only modules | Results stay independent in any order and reference the current source. |
| Data and codecs | Supported JSON, XML, CBOR and Proto cases, invalid data, defaults, round trips | Equivalent values, namespaces and diagnostics. Retain existing tests. |
| Lifecycle | Repeat validation, retries, concurrent loads, version changes during reads, release, eviction, cancellation | No partial publication, cross-document state or accidental strong references to old instances. |
| Plugins and writes | Adapted extensions, incompatible plugins, setters, collection edits, clone and clear | Visible mode selection. Writes explicitly succeed or fail. Shared definitions stay intact. |

Differential tests expose changes. Track baseline defects separately with minimal reproducers. Keep any changes in expected behavior explicit.

### 8.3 Measuring memory and elapsed time

Match JDK, heap, GC, input and warm-up across modes. Ordinary tests assert deterministic counts and semantics. Measure in a controlled performance job with at least five independent JVMs and report medians and ranges. Exclude forced GC from timing. Record build peak, allocations, GC pauses and initial and repeat traversal times.

| Point | Action | Question |
|---|---|---|
| T0 | Release warm-up models, keep the required runtime and clear the repository. | Which caches remain in the baseline? |
| T1 | Finish parsing, building and schema validation. Retain the context. | Is there still a full clone tree? |
| T2 | Run the §2.3 scan and retain every `DataNode`. | Does first access allocate many long-lived objects? |
| T3 | Traverse ten more times, verify the digest and retain the original nodes. | Do caches grow on each pass? |
| T4 | Also read and retain metadata, contexts, paths and extensions as a UI might. | What is the worst-case cost of views and compatibility layers? Report separately. |
| T5 | Release UI state, documents and contexts. Measure before and after clearing the repository. | Which objects remain due to application references, caching or leaks? |

Sample live heap after GC at each point and report `Ti − T0`. Use strong references or checksums to keep required objects live. Compare counts with `jcmd <pid> GC.class_histogram`. Investigate anomalies via dominator trees and paths to GC roots on an isolated machine. Run a separate soak without forcing GC. Keep heap dumps outside the repository because they may contain business data.

Test 1, 11 and 31 identical App6 contexts, partially overlapping vendor sets and fully distinct sets. Measure cold starts, warm caches and concurrent first loads. Report marginal cost per context as `(H31 − H1) / 30`, with H the heap delta at the same point. Test eviction and reloading with caching disabled, very small and normal capacities.

### 8.4 Acceptance targets

These are engineering targets. See §9 for measured scope and results. Include full results in release reviews. Runs that fall back to LEGACY count only toward legacy coverage.

| Category | Target |
|---|---|
| Single-context core sample | Preserve 28,951 SchemaNodes, 26,267 DataNodes and existing semantics. Target **≤ 10 MiB** at T3 relative to T0 against roughly 55 MiB on the same machine. |
| Full traversal | No sustained growth of instances, contexts or path caches from T2 to T3. Separate application and library retention at T4. |
| Sharing | Declaration and position-independent template counts stay stable as sites increase. Parse reusable declarations once across identical contexts while cached. |
| Correctness | Existing Maven tests, differential and negative tests and Java API checks pass with zero unexplained differences. |
| Reclamation | Retired versions become collectible after repeated loads. Cache usage stays within limits. Remove failed tasks and record peak heap to assess OOM risk. |
| Performance and concurrency | Compare builds, first and warm traversals and data validation under fixed conditions. Investigate and review any median slowdown over 10%. Require concurrent reads, updates and at least 24 hours of repeated loads without cross-context contamination or sustained growth. |

## 9. Implementation and rollback

### 9.1 Milestones

| Phase | Scope | Deliverables and exit criteria |
|---|---|---|
| M0 baseline | Parser, model and data tests | Synthetic generator, snapshots, staged heap samples, commands and environment. Demonstrate detection of accidental sharing. |
| M0.1 XPath | xpath-impl, JSON integration | Eliminate retained evaluation state. Check normal, exceptional and interleaved calls for interference. |
| M0.2 compatibility | model-impl, parser, xpath-impl | Audit concrete casts, mutable bindings and equality contracts. Pin site and path behavior. |
| M1 single level | yangkit-model-impl, yangkit-model-api | Read-only compilation, separate declarations and instances, typed container and leaf views. Pass §5.3 without refine and measure per-instance cost. |
| M2 repeated sites | Model implementation, extension registry | Nested uses, lists, enumerations, defaults, extensions and independent parents. Scan all 167 sites and verify that auxiliary statements avoid recursive cloning. |
| M3 semantics | Model, XPath, data and codecs | Overrides, cross-module binding, actions, notifications, diagnostics and evaluation. Verify fields and bindings entirely in shared mode on the core sample. |
| M3.1 review | Model, XPath, codecs and examples | Pin instance restrictions, change semantics and diagnostics. Isolate samples. Measure validation and heap. |
| M4 multiple contexts | Parser, declarations, source repository | Bounded caching, concurrent loading, invalidation and isolation of different content under identical names. Complete multi-context tests. |
| M4.1 edge cases | Parser, registry, model, XPath | Align encoding, error categories, extension removal, references and cross-module instantiation. |
| M4.2 construction | Parser and model | Reuse grammar checks for matching file sets. Measure allocation, elapsed time and concurrent peaks. |
| M5 stability | All modules and existing APIs | Source and binary compatibility, full regression, stress and reclamation reports, migration and rollback drills. |
| M5.1 review | Model, repository and verification scripts | Align typedef back references, prevent stale plans after registry changes and isolate soak builds. Keep the separate branch. |
| M5.2 compatibility | Protobuf and registry | Preserve SIMPLE field numbers for the same model. Isolate descriptors and verify cold/warm parity after policy changes and cross-version reads and writes. |

Measure namespace reuse, lazy empty collections and path compression independently. Include a build-peak control. Building a complete clone tree and converting it afterward would keep two models live precisely when memory pressure is highest.

### 9.2 Staged rollout and rollback

- Report requested and actual modes, unsupported features, counts of templates, sites, views, overrides and diagnostics, cache hits and evictions and build time. Keep device IDs and full business paths out of metric labels.
- Compare offline before enabling individual model sets. Return an explicit unsupported diagnostic for incompatible plugins or statements. Rebuild the entire context in LEGACY only with caller permission. Disable automatic fallback for performance acceptance.
- Stop publication on incorrect paths, missing fields, cross-context interference or severe memory regression. Prefer the last verified version. If necessary, disable the new entry point, rebuild from the same sources and options in LEGACY and switch after validation. Build in a separate process if both versions cannot fit.
- Preserve business models and device data. Drain requests before releasing the retired version. Clear affected cache entries as needed. Include a drill with the old UI still holding nodes.

### 9.3 Checks before merging

1. Compare existing Java APIs with main, recompile baseline test sources and run their original bytecode. Cover §5.3 with field snapshots, paths, validation and round trips.
2. Check the 10 MiB budget against M1 and M2 instance costs. If exceeded, break down retention by views, paths, extensions, XPath, diagnostics and indexes before compressing fields or deriving them on demand.
3. Size caches and build concurrency for the vendor mix. Test peak memory during updates and simultaneous cache misses. Keep caches bounded even while production workload data is unavailable.
4. Review default-mode changes separately. Preserve existing entry points and migration paths until write compatibility is resolved.

### 9.4 Initial implementation (2026-12-16)

Single-context benchmarks and regression tests used the original builder, including recursive cloning by `uses`. Section 9.5 covers the read-only entry point separately.

| Scope | Implemented | Follow-up checks |
|---|---|---|
| M0 | [Synthetic generator](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/GroupingFixture.java), [traversal and heap measurement](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaMemoryTest.java), [instance semantics](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/GroupingIdentityTest.java) | Field-by-field comparisons, round trips and concurrent context loading |
| M0.1 | [Evaluation isolation](../../yangkit-xpath-impl/src/test/java/org/yangcentral/yangkit/xpath/impl/YangXPathEvaluationTest.java), [JSON document retention test](../../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/SchemaXPathRetentionTest.java) | Nested deref, extension functions, request-local variables and sustained concurrency |
| M0.2 | Fewer concrete casts in substatement edits and identifier lookup. Preserved equality and path hashing. [Path snapshots](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaPathSharingTest.java) cover independent parent/child appends and copied lists. | Examine `ChoiceImpl.removeCase` and type assumptions in `YangStatementImpl.equals` and `YangXPathImpl.equals`. `Referencable` uses object identity for back references, so temporary wrapper identity is insufficient. |
| Independent savings | Shared path prefixes, matching Namespace and URI reuse, preallocated clone child capacity and lazy empty extension lists | Preserve QName mutability. Audit all reachable objects in read-only mode. |

Run ordinary tests and the benchmark from the repository root. The benchmark requires explicit activation because it forces GC. Use at least five independent runs for comparisons. `schema.sites` sets the service container count and `schema.mounts` the number using the grouping.

```sh
mvn test
mvn -pl yangkit-parser -am test -Dtest=SchemaMemoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dschema.memory=true \
  -Dschema.sites=167 -Dschema.mounts=167 \
  -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
```

Five JVMs per version ran alternately on JDK 17, normalized to T0. The baseline used production code from `1dfb9338` with identical test code. These are local measurements.

| Workload | Baseline median (range) | Initial changes median (range) |
|---|---:|---:|
| Synthetic T3, 26,052 data nodes | 38.76 MiB (38.46–38.81) | 32.74 MiB (32.68–33.05) |
| Synthetic T4, retaining contexts, path steps and effective substatements | 56.59 MiB (56.29–56.64) | 48.84 MiB (48.78–49.14) |
| Private sample from §2.3 at T3, 26,267 data nodes | 55.18 MiB (55.15–55.21) | 47.52 MiB (47.52–47.61) |
| Synthetic parsing and validation | 325.90 ms (290.26–348.07) | 294.20 ms (266.02–325.80) |
| Synthetic first traversal | 20.64 ms (17.25–22.05) | 21.11 ms (20.19–23.09) |
| Synthetic mean per subsequent traversal over ten passes | 20.74 ms (18.19–22.25) | 16.74 ms (16.32–18.30) |

Both workloads preserved traversal digests and counts. The synthetic model contained 2,505 Uses. Digests flag changes quickly but still require full differential checks. T4 held only the listed objects. Future runs need all indirect metadata. An exploratory run with 31 identical App6 contexts reduced heap from 172.46 MiB to 122.91 MiB without cross-context sharing. It lacked five-run confirmation.

A separate experiment kept one schema live. Two JSON documents triggered `must` at two sites, then only weak document references remained in the test. Both survived GC on the baseline until `contextData` was cleared on their respective expressions. After the fix, both were collectible by the first sample in all three JVMs. The repository test checks reference edges directly to avoid depending on GC scheduling.

### 9.5 M1 single-level read-only uses prototype (2026-12-16)

This section records M1's historical scope. See §9.7 for subsequent capabilities and usage.

Use the explicit [YangYinParser](../../yangkit-parser/src/main/java/org/yangcentral/yangkit/parser/YangYinParser.java) entry point on the development branch. It returns a compiled, validated context. Existing `parse` methods retain their mutable behavior.

```java
YangSchemaContext schema = YangYinParser.compileReadOnly(new File("sites.yang"));
List<DataNode> sites = schema.getDataNodeChildren();
```

M1 also accepted an input stream and source name, such as `compileReadOnly(input, "sites.yang")`, or a single .yang file or directory containing one model file. Stream ownership follows the original parser's close behavior. Each compilation publishes an independent version. Repeated `validate()` calls return that version's diagnostics.

- M1 supported module-level groupings used at several sites in one main module, containers, leaves, unconstrained built-in string and boolean types and basic metadata including description, reference, status, units, presence, config, mandatory and default.
- YIN, multiple modules, local groupings, nested uses, lists, enumerations, extensions, refine, augment and XPath were outside M1. The `getReason()` method on [SchemaCompilationException](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/model/api/schema/SchemaCompilationException.java) distinguishes `UNSUPPORTED` from `INVALID_MODEL`. Parsing and file access retain their own exceptions. No automatic fallback or partial publication occurs.
- The [declaration compiler](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/DeclarationContext.java) captures sources before building. Only this entry point bypasses recursive cloning in `UsesImpl`. Existing validators check declarations. Binding checks duplicate names and config conflicts at each site. Published warnings point to read-only statements to avoid retaining the temporary parse tree.
- [Node views](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/NodeView.java) have stable per-site identity. Occurrences share declarations and read-only QNames within a module. Bind parents, effective config, mandatory descendants and path prefixes locally. Type, Description, Default and YangContext are returned on demand. T4 counts application retention. Language specification queries return detached copies of built-in specifications to protect the mutable global registry.
- [Model tests](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/ReadOnlySchemaTest.java) cover §5.3 without refine, field and path parity, config differences, presence, write protection, clone-free compilation, version isolation and concurrent reads. [JSON tests](../../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/ReadOnlyJsonTest.java) deserialize, validate and round-trip independent data at two sites.

#### Single-level comparison

The [fixture generator](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/GroupingFixture.java) builds 167 service containers using one grouping each. Each site has a request container and 154 string leaves with descriptions and defaults. Both modes visited 26,052 data nodes and 167 Uses with digest `62dffcf03cbafbf1`. M0's nested fixture retains the distinct `NESTED` workload name.

```sh
for workload in FLAT_LEGACY FLAT_READ_ONLY
do
  mvn -pl yangkit-parser -am test -Dtest=SchemaMemoryTest#measure \
    -Dsurefire.failIfNoSpecifiedTests=false -Dschema.memory=true \
    -Dschema.workload="$workload" -Dschema.sites=167 -Dschema.mounts=167 \
    -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
done
```

On OpenJDK 17.0.20 with the heap and GC settings above, five independent JVMs per mode ran [SchemaMemoryTest.measure](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaMemoryTest.java) directly in alternating order. Each warmed up three times and reset at T0. Values are medians and ranges. Timing excludes forced GC. Construction includes input generation.

| Phase | Original | Read-only |
|---|---|---|
| T1 after compilation and validation | 26.44 MiB (26.43–26.53) | 0.72 MiB (0.72–0.72) |
| T2 all nodes retained after first pass | 27.33 MiB (27.32–27.42) | 1.01 MiB (1.01–1.01) |
| T3 after ten more passes | 27.33 MiB (27.32–27.42) | 1.01 MiB (1.01–1.01) |
| T4 retaining node contexts, path steps and effective substatements | 42.37 MiB (42.37–42.47) | 8.54 MiB (8.54–8.54) |
| T5 references released | −0.30 MiB (−0.30–−0.30) | −0.25 MiB (−0.25–−0.25) |
| Construction | 254.28 ms (245.51–290.75) | 18.60 ms (16.87–21.24) |
| First traversal | 14.71 ms (13.70–15.46) | 9.83 ms (9.71–10.06) |
| Mean per subsequent pass over ten traversals | 6.57 ms (6.42–7.27) | 5.07 ms (4.69–5.29) |

In the same environment, `Instrumentation.getObjectSize` showed Uses falling from 112 B to 40 B, Container from 136 B to 48 B and Leaf from 120 B to 32 B. These shallow sizes exclude child arrays, declarations, paths and referenced objects.

Heap growth fell by about 96.3% at T3 and 79.8% at T4. Precision was 0.01 MiB. Negative T5 values reflect warm-up baseline variation. These deltas measure neither exact retained size nor peak heap. The single-level fixture lacks nested instances and extensions, so the 10 MiB target in §8.4 still needed verification. Section 9.6 covers M2's nested workload. Cross-context reuse was scheduled for M4.

### 9.6 M2 nested uses and repeated sites (2026-12-16)

M2 added directories and in-memory source sets to the stream and single-file entry points in §9.5. Supply UTF-8 YANG files with all dependencies and one revision per main module, or a `Map<String, String>` from source names to YANG text. Callers explicitly select read-only compilation.

```java
YangSchemaContext schema = YangYinParser.compileReadOnly(new File("models"));
List<DataNode> roots = schema.getDataNodeChildren();
```

**Binding and sharing**

1. The [compiler](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/DeclarationContext.java) checks modules, imports and extension handlers. The [module view](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/ModuleView.java) registers all main modules and module-level groupings before resolving references. Forward references and import aliases work. Nested uses store references only. Cycles stop compilation.
2. Create child views only for actual instances, including imported groupings. Resolve declaration prefixes in the current module. Data QNames, paths and JSON identifiers use the site namespace. Instances of one declaration share a read-only QName within the same effective module. Release build indexes after binding.
3. [Lists](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/ListView.java) resolve key and unique after binding children. Keys, unique references, parents and config belong to each instance. The same leaf under a plain container loses the key flag. Lists support min-elements, max-elements and ordered-by. Leaf defaults never create entries automatically.
4. [Enumerations](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/EnumValues.java) store members with explicit or assigned numbers per declaration. Member views point to the local Type. M2 covers unrestricted string, boolean, uint32 and enumeration with defaults. Generic extensions preserve keywords, arguments, definitions and nested extensions. Registered custom handlers cause rejection before compilation.
5. For the synthetic fixture, [M2’s `when` implementation](https://github.com/yang-central/yangkit/blob/179d1c2f6fb783a256af694b84f43678652bcb14/yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/SiblingWhen.java) initially supported only string equality with an unprefixed sibling leaf, such as `../method = 'post'`. Compilation checks targets and cycles per site. Expression access creates an XPath object for that evaluation.

**Coverage**

[Nested tests](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/NestedReadOnlyTest.java) verify unexpanded uses in intermediate trees and published grouping declarations. Both modes agree on node order, paths, JSON identifiers, modules, types, effective statements, defaults, keys, unique constraints, enumerations and extensions. Tests cover shared provenance, independent parents, back-reference counts, rejection of custom handlers and invalid models. [JSON tests](../../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/ReadOnlyJsonTest.java) reuse the same list key at two sites across two modules, check independent round trips and failing when paths, then revalidate the original document.

With 167 sites, field comparisons and read-only heap sampling, 657 of 658 tests passed. The examples module skipped one. Run the full suite and sample each mode separately with these commands.

```sh
mvn test -Dschema.compareMounts=167 -Dschema.memory=true -Dschema.workload=NESTED_READ_ONLY \
  -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"

for workload in NESTED NESTED_READ_ONLY
do
  mvn -pl yangkit-parser -am test -Dtest=SchemaMemoryTest#measure \
    -Dsurefire.failIfNoSpecifiedTests=false -Dschema.memory=true \
    -Dschema.workload="$workload" -Dschema.sites=167 -Dschema.mounts=167 \
    -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
done
```

**Synthetic nested model**

M0's two-module generator produced 2,505 Uses and 26,052 DataNodes at 167 sites. Both digests were `8a7ed4acac3581f4`. Five independent JVMs per mode alternated direct calls to `SchemaMemoryTest.measure()` using §9.5 settings and warm-up. The table shows medians and ranges.

| Phase | Original | Read-only |
|---|---|---|
| T1 after compilation and validation | 32.24 MiB (32.22–32.55) | 1.06 MiB (1.06–1.06) |
| T2 all data nodes retained after first pass | 32.69 MiB (32.66–33.00) | 1.34 MiB (1.33–1.34) |
| T3 after ten more passes | 32.69 MiB (32.66–33.00) | 1.34 MiB (1.33–1.34) |
| T4 retaining contexts, path steps and effective substatements | 48.78 MiB (48.76–49.09) | 9.70 MiB (9.70–9.70) |
| T5 references released | −0.30 MiB (−0.30–−0.29) | −0.26 MiB (−0.26–−0.26) |
| Construction | 311.88 ms (275.07–325.11) | 32.62 ms (25.66–35.32) |
| First traversal | 20.57 ms (19.57–21.65) | 10.91 ms (10.77–11.32) |
| Mean per subsequent pass over ten traversals | 17.30 ms (16.88–20.50) | 12.37 ms (10.27–14.37) |

T3 fell by about 95.9% and T4 by 80.1%. Negative T5 values reflect warm-up variation. One separate Maven run per mode gave T3 of 33.21 and 1.74 MiB and T4 of 49.31 and 10.11 MiB. Launch methods affect these post-GC estimates.

**M2 limits.** A simulated UI scanned the synthetic fixture. M2 lacked typedef, leafref, union, leaf-list, refine, augment, general XPath, submodules, revision selection and custom handlers. The 10 MiB T3 target in §8.4 required M3's support for the private core sample. The original entry point remained available. Cross-context caching was scheduled for M4.

### 9.7 M3 core sample and instance semantics (2026-12-16)

**Result**

`YangYinParser.compileReadOnly` built the entire single-context core sample without LEGACY fallback. With all nodes retained after ten further passes, median heap fell from 47.95 MiB to 3.01 MiB, a 93.7% reduction meeting the §8.4 T3 target. Keeping every context, path step and effective substatement brought T4 to 11.44 MiB. UI clients should hold node references and read derived information on demand. Measurements exclude external generator caches.

**Implementation**

- The declaration phase resolves dependencies and runs initialization, LINKAGE, GRAMMAR and SCHEMA_BUILD. Read-only compilation skips legacy uses cloning and clone-dependent refine writes. It preserves root order and maps each original object to its module's instance view by identity.
- `Modifiers` resolves relative and cross-module absolute targets per site, applies augments in rounds, then handles refine and deviation. Only affected instances store property overrides, must changes or disabled flags. Declared and effective queries stay separate.
- `Bindings` propagates config and support, computes mandatory, binds key and unique, then checks XPath, types, leafref cycles and defaults. Relative leafrefs in typedefs and unions resolve using both site and declaration. Each XPath request creates an independent evaluator.
- Supported constructs include module-level typedefs, integers, string, boolean, enumeration, union, leafref, range, length, pattern, leaf-list, choice and explicit or shorthand cases. Actions, RPC inputs and outputs and notifications keep separate trees. Ordinary data lookup traverses uses, augment, choice and case.
- Local typedefs and groupings, submodules, revision selection, features, semantic extension handlers, some built-in types and changes to type, unique and leaf-list defaults remained outside scope. Use the original entry point for full language support or writes. M4 covers cross-context reuse, capacity and eviction.

**Comparison and regression**

Reading the same private ZIP in identical order, both modes produced 28,951 SchemaNodes including 2,515 Uses, 26,267 DataNodes and digest `c982884389a3aa38`. Ordered snapshots compared paths, config, keys, types, enumerations, effective substatements and extensions. For 213 warnings, tests compared severity, tag, application tag, message and source in order. For 168 clone warnings with only module name and revision in legacy mode, read-only results had to name the matching file and include line and column. Other locations matched exactly.

Synthetic tests covered isolated changes, cross-module references, invalid targets, cycles, concurrent document validation and targeted round trips in JSON, XML, CBOR and Proto. The original codecs also missed CBOR container fields and Proto RPC input fields beneath uses. Two containers or input/output nodes sharing a grouping with only an `id` leaf reproduced the defect. Looking only at data definitions missed `id`. The fix reads active instantiated data nodes and restores virtual parents from the data path when writing CBOR. Both modes share the tests. Review generated Proto descriptors where previously missing fields now appear.

Of 672 Maven tests including the core sample and 167 synthetic sites, 671 passed and IETFCasesTest skipped one. The external UI and some language and lifecycle combinations from §8.2 remained untested. The read-only entry point stayed experimental.

**Single-context measurements**

Each mode ran `SchemaMemoryTest.measure()` directly in five alternating JVMs on OpenJDK 17.0.20, G1, `-Xms256m -Xmx1g`. Each process warmed up three times on a small nested model in the same mode. Build time includes ZIP reading. Values are medians and ranges. T1–T5 use T0 after forced GC as the baseline. Five additional JVMs per mode sampled used heap every 2 ms and at build completion. Peaks include temporary objects and may miss short spikes.

| Metric | Original | Read-only |
|---|---|---|
| Sampled peak increase during construction | 179.90 MiB (177.79–181.47) | 32.69 MiB (32.20–32.74) |
| T1 after compilation and validation | 47.05 MiB (46.99–47.06) | 2.77 MiB (2.77–2.77) |
| T2 all data nodes retained after first pass | 47.95 MiB (47.90–47.96) | 3.01 MiB (3.01–3.01) |
| T3 after ten more passes | 47.95 MiB (47.90–47.96) | 3.01 MiB (3.01–3.01) |
| T4 additional metadata retained | 64.02 MiB (63.96–64.03) | 11.44 MiB (11.44–11.44) |
| T5 references released | −0.03 MiB (−0.03–−0.02) | 0.02 MiB (0.02–0.02) |
| Construction | 534.98 ms (463.54–574.15) | 144.15 ms (138.36–147.19) |
| First traversal | 63.10 ms (62.15–63.35) | 15.42 ms (14.62–16.25) |
| Mean per subsequent pass over ten traversals | 53.91 ms (53.33–54.25) | 10.71 ms (10.34–13.38) |

With each build held live, `jcmd <pid> GC.class_histogram` found 146,328 YangContext, 18,406 LeafImpl and 2,523 UsesImpl objects in legacy mode. Read-only mode retained 1,824 Declaration, 18,406 LeafView and 2,523 UsesView objects. Neither DeclarationContext nor the three legacy classes appeared. Histograms include declaration-side nodes beyond the instantiated tree. Small negative T5 readings reflect warm-up and sampling variation. Model heap alone cannot establish application peaks or safe limits for concurrent vendor loads.

**Reproduction**

From the repository root, set `ARCHIVE` to the absolute path of a local ZIP. Tests read UTF-8 YANG files in archive order without extracting them. Private files are excluded from the repository. Archive-specific comparisons skip when no sample is supplied. Maven starts test JVMs differently, so startup and warm-up can affect values.

```sh
mvn test -Dschema.compareMounts=167 -Dschema.archive="$ARCHIVE"

for workload in ARCHIVE ARCHIVE_READ_ONLY; do
  for peak in false true; do
    mvn -pl yangkit-parser -am test -Dtest=SchemaMemoryTest#measure \
      -Dsurefire.failIfNoSpecifiedTests=false -Dschema.memory=true \
      -Dschema.archive="$ARCHIVE" -Dschema.workload="$workload" \
      -Dschema.peak="$peak" -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
  done
done
```

### 9.8 M3.1 review fixes and validation measurements (2026-12-16)

**Fixes**

| Review item | Implementation and verification |
|---|---|
| P0-1 and P0-3 placement | Check action, notification, keyless list ancestors, case and choice config inheritance on the final parent chain. Detect QName collisions across uses, augment, choice and case, allowing equal local names in distinct namespaces. |
| P0-2 disabled subtrees | Propagate support before binding active nodes. Skip constraints within disabled branches. Active keys, unique constraints, default cases and leafrefs cannot depend on removed targets. Declaration queries still find disabled nodes. Use `isActive()` or effective queries for display. |
| P0-4 and P0-5 changes and classification | `deviate replace` can replace implicit config. Reject add and delete. Valid YANG 1.1 derived enumeration subsets yield UNSUPPORTED. Unknown members or changed values yield INVALID_MODEL. Keep explicit entry points without automatic fallback. |
| P1-1 and P1-5 references and diagnostics | Keep statement identity and lexical parents during construction. Register modifier path references before unused-import warnings. Locate back references and diagnostics by declaration identity and release the source index after publication. Test imports used only by augment, deviation, types or XPath, plus genuinely unused imports. |
| P1-3 and P1-4 API consistency | Replace the sibling regex for when with XPath validation. A shorthand leaf points to its synthetic Case and remains discoverable through choice in the declaration index. A mandatory leaf inside an optional choice no longer makes its parent required. |
| P2 paths and fixtures | `SchemaPathImpl` throws `ModelException` for a known prefix with a missing module. Move private ZIPs outside the repository, isolate old artifacts containing samples and exclude ZIPs from resource copies, binary and source JARs. Verify with a synthetic ZIP. |

The review ran 32 synthetic model sets through both entry points. Both had accepted duplicate names across cases and notifications under keyless lists. Read-only mode now rejects them. The original builder retains both behaviors and may only warn or preserve default flags on disabled nodes. Read-only mode rejects dangling active references before publication and stops defaults propagating from disabled children. Account for these differences during migration.

**P1-2 XPath**

- Each expression declaration owns a private compiled tree. Modules prepare prefix and function bindings. Each evaluation creates document state. The validator owns site-specific key predicate overrides so the shared syntax tree stays unchanged.
- Public XPath wrappers can be rebound, clearing old bindings. On the first `getRootExpr()` call each wrapper parses an independent mutable tree. Ordinary document validation bypasses this path. Dependency checks for partial data filters may still incur this cost.
- Tests verify isolation of syntax tree edits, namespace overrides, rebinding, current() and concurrent documents. Invalid leafref, must and when inputs failed data validation in both modes.

**Validation benchmark**

`XPathValidationBenchmarkTest` uses 100 sites with 4 leaves each and relative leafref, must and when expressions. Each iteration decodes a fresh document and times only `doc.validate().isOk()`. Using §9.7 settings, 5 independent JVMs per mode alternated direct test calls. Each ran 120 warm-ups and 151 measurements. Values show the median and range of process medians.

| Metric | Original | Read-only |
|---|---|---|
| Validation per document | 0.368 ms (0.354–0.394) | 0.285 ms (0.278–0.299) |
| Thread allocation per call | 0.990 MiB (0.966–0.999) | 0.646 MiB (0.641–0.657) |

Median read-only validation time dropped about 22.6% and allocation about 34.7%. A temporary review harness measured 1.315 ms for read-only mode. Both columns above use the same repository benchmark. Launcher, JIT and machine load affect absolute results. Allocation includes short-lived objects and cannot be added to T3.

Each command starts an independent Maven test process.

```sh
for mode in legacy shared; do
  mvn -pl yangkit-data-json-codec -am test -Dtest=XPathValidationBenchmarkTest \
    -Dsurefire.failIfNoSpecifiedTests=false -Dschema.xpath.mode="$mode" \
    -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
done
```

**Core sample rerun and scope**

The §9.7 rerun used five JVMs per entry point. Both produced 28,951 SchemaNodes, 2,515 Uses, 26,267 DataNodes and digest `c982884389a3aa38`. Ordered metadata and 213 warnings matched under the same rules. The table shows medians. Separate processes sampled peaks every 2 ms.

| Metric | Original | Read-only |
|---|---:|---:|
| Sampled peak increase during construction | 177.12 MiB | 24.74 MiB |
| T1 after compilation and validation | 47.29 MiB | 2.77 MiB |
| T2 all data nodes retained after first pass | 48.20 MiB | 2.88 MiB |
| T3 after ten more passes | 48.20 MiB | 2.88 MiB |
| T4 retaining contexts, path steps and effective substatements | 64.26 MiB | 11.30 MiB |
| T5 references released | −0.02 MiB | −0.14 MiB |
| Construction | 612.96 ms | 111.54 ms |
| First traversal | 62.06 ms | 16.04 ms |
| Mean per subsequent pass over ten traversals | 53.17 ms | 10.74 ms |

Shared T3 fell about 94.0%, meeting the 10 MiB target. T4 still exceeded 10 MiB. Prefer retaining node references in UI code. Negative T5 values reflect baseline error. Peak sampling can miss short allocations.

Including the core sample, 167 synthetic instances, heap sampling and XPath benchmarking, 682 of 683 tests passed. IETFCasesTest skipped one. A separate Maven package run without the sample or Javadoc passed 679 tests and skipped 4, including 3 opt-in tests. A synthetic ZIP verified the resource and both JAR exclusions. External distribution of earlier artifacts was unverified.

M3.1 covered one context and a simulated UI scan in the repository. API compatibility, the 24-hour soak, cross-context reuse and eviction remained open. Read-only compilation stayed opt-in.

### 9.9 M4 cross-context declaration reuse (2026-12-16)

#### Entry points and isolation

An application loading similar device models within one service can own a [YangSourceRepository](../../yangkit-parser/src/main/java/org/yangcentral/yangkit/parser/YangSourceRepository.java). The example limits it to 128 files or an estimated 64 MiB, whichever comes first. Original entry points still load independently.

```java
YangSourceRepository repository = new YangSourceRepository(128, 64L << 20);
YangSchemaContext a = YangYinParser.compileReadOnly(new File("vendor-a"), repository);
YangSchemaContext b = YangYinParser.compileReadOnly(new File("vendor-b"), repository);
YangSourceRepository.Stats stats = repository.stats();
```

- Read-only compilation accepts files, directories, source maps and named input streams. Hits reuse declarations, normalized text, enumeration tables, regular expressions and encapsulated XPath expressions. Each context still binds dependencies, paths, individual uses and diagnostics. The §9.7 scope remains unchanged and unsupported constructs fail explicitly.
- App6 uses features. For models like these, call `YangYinParser.parseWithRepository(directory, repository)` and then `validate()`. Editable contexts share source and syntax information while keeping complete editable statements and expanded uses. Prefer read-only mode to reduce grouping expansion. Neither entry point falls back automatically. Each has separate cache entries.
- Supply UTF-8 YANG with one module per file. Editable loading also supports submodules. Use the original API for YIN, other encodings, externally stateful factories or additional parser options. Stabilize the registry before loading. Read-only Position objects use the current source and compare by value. SchemaNode identity is stable within each context.

#### Cache behavior

Each load reads input and matches raw SHA-256, length, byte-for-byte content, parser entry point and statement factory generation. The repository lives in one JVM with fixed parser implementation, format and encoding. Path, module name and revision are outside the key. Different line endings create distinct entries even if `getOriginalString()` normalizes them identically. Map strings use UTF-8 bytes. Factory registration or removal invalidates hits on older entries, which expire by eviction or explicit clearing. A generation change during loading prevents publication.

[DeclarationFile](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/DeclarationFile.java) stores line and column positions against a content ID. The initial parser uses its own statement tree. Hits and concurrent waiters reconstruct separate grammar inputs from detached file declarations. Remap sources on load. Grammar checking, dependency resolution and validation still run in the current context at M4. A missing import fails the build. Adding the dependency allows reuse of already parsed files.

An access-ordered LRU limits both entry count and estimated bytes. Estimates include bytes, text, declarations and expressions. Actual memory depends on object layout and JVM. Zero for either limit disables completed-entry retention. Oversized files bypass retention. Callers parse or wait outside the lock. One task parses each key. Remove failed tasks and give each waiter its own source location. Clearing detaches pending tasks. Old requests can finish without refilling the cleared repository. Clearing and eviction leave active models valid.

`stats()` reports current entries, estimated bytes and in-flight tasks, plus cumulative parses, direct hits, coalesced waits, file parse failures and capacity evictions. Counters survive `clear()`. Share per service or trust domain, size for the repeated working set and prefer the original entry point if hits remain rare. Bound concurrent builds and application-held versions separately.

#### Multi-context measurements

[MultiContextMemoryTest](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/MultiContextMemoryTest.java) used OpenJDK 17.0.20, G1, 256 MiB initial heap and 1 GiB maximum. Each independent JVM warmed up three times, released models and repository, then measured T0. The table gives three-run medians. H1, H11 and H31 are post-GC T1 deltas (§8.3) in MiB with the indicated contexts and repository retained. Marginal cost per run is (H31 − H1) / 30. Build times in ms include reading and validation. The first load starts with an empty repository after warm-up. Later loads average the remaining 30. T4 metadata retention is excluded.

| Workload | Mode | H1 | H11 | H31 | Marginal MiB | First ms | Later ms each |
|---|---|---:|---:|---:|---:|---:|---:|
| App6 | Editable | 3.461 | 43.321 | 122.758 | 3.977 | 61.40 | 34.77 |
| App6 | Shared editable | 4.735 | 32.351 | 87.366 | 2.754 | 62.71 | 27.66 |
| Core | Read-only | 2.415 | 31.714 | 90.041 | 2.921 | 37.14 | 25.56 |
| Core | Shared read-only | 2.557 | 23.913 | 66.846 | 2.143 | 39.40 | 23.52 |
| Partial overlap | Read-only | −0.258 | 1.595 | 5.273 | 0.184 | 9.27 | 4.19 |
| Partial overlap | Shared read-only | −0.248 | 1.106 | 3.783 | 0.134 | 8.83 | 3.28 |
| Distinct | Read-only | −0.258 | 1.597 | 5.279 | 0.185 | 10.79 | 3.88 |
| Distinct | Shared read-only | −0.249 | 1.653 | 5.429 | 0.189 | 9.86 | 3.95 |

App6 parsed 30 files once each, recorded 900 hits and reduced H31 by about 28.8%. The core sample parsed 9 files once each, recorded 270 hits and cut H31 another 25.8% relative to M3.1 read-only. Both first loads consumed more memory to retain keys and declarations. The initial implementation built the first request's statement tree twice. The rerun eliminated that duplication.

Each synthetic set contains two modules and 12 sites. Header comments vary while semantics and counts stay fixed. Partial overlap shares the definitions file, giving 32 parses and 30 hits. Distinct files gave 62 parses, zero hits and about 0.15 MiB more at H31. Negative H1 values on small samples reflect warm-up and GC variability. Focus on marginal cost. Separate single runs at zero and one entry yielded no hits. Zero retained nothing. One entry caused 929 App6 and 278 core evictions.

Weak references showed zero surviving contexts after releasing all 31 in each run. Live heap before and after clearing suggested repository retention of roughly 2.43 MiB for App6 and 0.87 MiB for the core sample. Applications may still reference evicted declarations. The short check leaves long-term behavior to the 24-hour soak.

Eight contexts loaded concurrently from cold in independent JVMs. Values are three-run medians with heap sampled every 2 ms. Each shared file parsed once. Peaks include temporary allocations before GC and may miss short spikes. Faster concurrent loading with little peak reduction does not justify raising concurrency limits.

| Workload | Original time | Shared time | Original peak delta | Shared peak delta |
|---|---:|---:|---:|---:|
| App6 | 493.57 ms | 226.13 ms | 168.34 MiB | 167.49 MiB |
| Core | 286.07 ms | 191.97 ms | 151.73 MiB | 151.50 MiB |

#### Reproduction and regression

Run each combination from the repository root in a separate process. Set `schema.multi` to `app6`, `archive`, `partial` or `distinct`. Only `archive` needs an external `-Dschema.archive=/absolute/path/to/sample.zip`. Set `schema.entries` to −1 for the original mode, 0 for no retention, 1 for frequent eviction or 128 for normal capacity. Add `-Dschema.peak=true` for eight concurrent cold loads. Launcher and JVM warm-up affect absolute results.

```sh
mvn -pl yangkit-parser -am test -Dtest=MultiContextMemoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dschema.multi=app6 -Dschema.entries=128 \
  -Dschema.directory="$PWD/yangkit-examples/src/main/resources/App6/yangs" \
  -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
```

- Tests cover rewritten files sharing name and revision, replaced dependencies, source and diagnostic isolation, registry generations, concurrent hits and retries, in-flight work during clear, active objects after eviction, editable isolation and concurrent JSON, leafref and XPath validation across contexts.
- With `schema.directory` pointing to App6, the core sample, 167 synthetic sites, heap and cross-context measurements and XPath benchmarking enabled, 694 of 695 passed. IETFCasesTest skipped one. Default packaging without Javadoc passed 688 and skipped 7. Both had zero failures or errors.
- M5 was scheduled to verify existing API compatibility, sustained load and rollback. Reuse requires an explicitly supplied repository.

### 9.10 M4.1 review fixes (2026-12-16)

- Unregistering an extension through `YangUnknownRegister` removes the matching factory and advances the generation. Repeated removal is safe and preserves independently replaced factories.
- Read-only and repository-backed editable entry points strictly decode UTF-8. Invalid files fail without entering the cache. Original editable parsing preserves legacy encoding. Validate repository and inputs before reading. Duplicate module copies consistently yield `UNSUPPORTED`.
- Augmenting a choice rejects direct uses as a shorthand branch but allows uses within explicit cases. Relative refine and augment in nested groupings map the defining module's own prefix to the site namespace. External prefixes and absolute targets retain lexical bindings.
- Nodes disabled by `deviate not-supported` keep declared typedef references, including union members, while skipping effective constraint validation. Legacy unused warnings depend on declared references. A minimal reproducer kept one legacy reference with no warning in either mode. Restoring that reference preserved warning behavior. Deduplicate imports by identity and release the index before publication.
- Default XPath evaluation uses a read-only environment without variables. Callers may set a private variable context per binding. Tests verify that editing variables, namespaces or visitor syntax trees at one site leaves others unchanged.

### 9.11 M4.2 reuse of complete grammar checks (2026-12-17)

#### Scope

M4 file hits avoided parsing YANG text but still used reflection to reconstruct temporary statements. Initialization reparsed when, must and path, then ran LINKAGE, GRAMMAR and SCHEMA_BUILD. M4.2 keeps full checks on the first build. For identical ordered inputs it reuses a validated [GrammarPlan](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/GrammarPlan.java) and constructs context-local views directly from declarations.

| Request | Behavior |
|---|---|
| Same bytes, registry generation, read-only mode and file order | Skip temporary statements and repeated XPath parsing. Remap renamed files to the current source. |
| Added, removed or changed dependency, reordered files or new factory generation | Repeat full grammar checks while reusing eligible file declarations. |
| Warning text may depend on source | Bind for this request only. Check again next time. |
| Editable mode | Create a separate writable statement tree and reuse files as in §9.9. |

The first request must complete grammar checks and instance binding before publication. Concurrent callers share the completed result and create their own instances. On failure remove the placeholder. Waiters check independently for local error paths. The repository stores only ordered file identities, declarations, root order, declaration paths for import references and known unused-warning templates. Each context rebuilds paths, diagnostics, imports, instances, overrides, leafref targets and XPath contexts. Every load checks instance constraints.

Evict plans in access order. File and plan counts each have a `maxEntries` limit. They share `maxEstimatedBytes` with priority for files. Evicting a file invalidates every dependent plan. `clear()` detaches in-flight parsing and grammar checks. Older requests can finish without overwriting new entries. `estimatedBytes` includes `planBytes`. `plans` counts retained groups. `grammarBuilds`, `grammarHits` and `grammarJoins` count complete checks, direct reuse and joins on in-flight checks respectively. Track file hits and full-plan hits separately.

#### Comparison with M4

M4 commit `988f223f` was exported and rebuilt in a temporary directory. Both builds used the same [MultiContextMemoryTest](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/MultiContextMemoryTest.java) and external core sample, OpenJDK 17.0.20, G1, 256 MiB initial and 1 GiB maximum heap, 128 entries and 64 MiB repository capacity. Each scenario ran in five independent JVMs per version in alternating order. The table gives medians. Each of three warm-ups used a fresh repository to force three complete grammar checks on both builds.

| Core sample with read-only repository | M4 | M4.2 |
|---|---:|---:|
| First context | 41.95 ms | 41.90 ms |
| Mean per subsequent context | 29.51 ms | 22.01 ms |
| Thread allocation per subsequent context | 28.172 MiB | 17.576 MiB |
| Live heap delta for 1 context | 2.555 MiB | 2.560 MiB |
| Live heap delta for 11 contexts | 23.943 MiB | 23.874 MiB |
| Live heap delta for 31 contexts | 66.877 MiB | 66.607 MiB |
| Estimated repository bytes | 1,037,256 | 1,056,122 |
| 8 concurrent cold loads, peak delta | 144.93 MiB | 95.50 MiB |
| 8 concurrent cold loads, total allocation | 236.081 MiB | 164.977 MiB |
| 8 concurrent cold loads, elapsed | 189.09 ms | 193.81 ms |
| 8 concurrent warm loads, peak delta | 138.73 MiB | 95.50 MiB |
| 8 concurrent warm loads, total allocation | 229.627 MiB | 142.940 MiB |
| 8 concurrent warm loads, elapsed | 183.58 ms | 141.34 ms |

With full hits, allocation per subsequent context fell about 37.6% and mean time fell 25.4%. Peak deltas for 8 concurrent cold and warm loads fell about 34.1% and 31.2%. Cold loads waited for the first check and binding, adding about 2.5% elapsed time. Live heap for 31 contexts was nearly unchanged. No weakly referenced contexts survived release. Sampling every 2 ms can miss spikes and depends on GC timing. HotSpot thread counters measure cumulative bytes allocated during reading and validation across loader threads, separately from post-GC live heap.

Use §9.9 with `-Dschema.multi=archive`, a local sample and `-Dschema.freshWarmup=true`. The default loads 31 contexts sequentially. Run `-Dschema.peak=true` separately for 8 concurrent cold loads. Adding `-Dschema.prime=true` first loads and releases a context while keeping the repository for 8 concurrent warm loads. Use the updated test class for older builds to keep warm-up and accounting consistent.

One additional run gave 31-context live heap deltas of 87.41 MiB for editable App6, 3.80 MiB for partial overlap and 5.44 MiB for distinct inputs. Partial overlap still hits individual files but a changed group requires new grammar checks. The §9.9 CLI and original entry points remain available.

#### Regression and limitations

- Enhanced tests with App6, the external core sample, 167 sites, heap measurement and XPath validation passed 704 of 705. IETFCasesTest skipped one. Default packaging without Javadoc passed 698 and skipped 7. No failures or errors.
- Coverage includes renamed files, root order, dependency replacement, rebinding references and warnings, retries, byte and count eviction, clearing during checks, one complete check for 8 concurrent callers, cross-context validation and editable parity.
- Plan reuse requires an explicit repository and matching complete read-only inputs. Monitor file and group hit rates for diverse or changing vendors. Estimated capacity cannot bound active contexts or concurrent builds. API compatibility, the 24-hour soak and rollback drills were scheduled for M5.

### 9.12 M5 stability checks (2026-12-17)

M5 used production code from M4.2 commit `0d6f6ed3`. See the [migration and rollback guide](schema-memory-migration.md) for entry points, publication, rollback and interpreting soak reports. Section 9.15 contains the 24-hour results. Sharing remains opt-in with the original entry points unchanged.

#### Public API compatibility

Both builds used JDK 17 with main at `1dfb9338` as the baseline. Three checks cover the existing YangKit API and reproducible behavior in the repository. They require no external UI project.

1. The [signature check](../../tools/check-schema-api.py) compared 601 existing public or protected types and 4,226 members across 12 JARs. It found no removals, signature changes or new mandatory abstract methods. The reverse control detected 21 missing items as expected.
2. All baseline test sources recompiled against candidate production classes in an isolated directory.
3. Replaced candidate test classes with 78 byte-for-byte verified baseline class files. Running them against candidate code without recompilation passed 625 of 626 tests. IETFCasesTest skipped one. No failures or errors.

Relative to main the branch added 11 types and 10 members to existing types, including `compileReadOnly` and `parseWithRepository`. Original `parse` methods and default loading behavior stayed unchanged. M5 itself changed only tests, verification scripts and documentation. Checks exclude reflection, serialization formats and external dependencies on implementation details.

#### Core sample and stress groups

Five independent OpenJDK 17 JVMs per mode used G1 and `-Xms256m -Xmx1g`. Original, uncached read-only and full-hit read-only modes all yielded 28,951 SchemaNodes, 26,267 DataNodes, 2,515 uses and digest `c982884389a3aa38` across ten passes. Three separate processes compared original, cold and full-hit loading. SHA-256 over the ordered fields, each prefixed by a four-byte length before its UTF-8 bytes, matched across processes. Each produced 213 diagnostics. Full regression also compared individual fields and diagnostics. Model API calls simulated UI reads.

| Post-GC heap delta from T0, MiB | Original | Read-only without repository | Read-only full hit |
|---|---:|---:|---:|
| T1 after validation | 47.28 | 2.77 | 3.15 |
| T2 all nodes retained | 48.18 | 2.88 | 3.26 |
| T3 after ten more passes | 48.18 | 2.88 | 3.26 |
| T3 five-run range | 48.15–48.22 | 2.88–2.88 | 3.26–3.26 |
| T4 retaining contexts, paths and effective substatements | 64.25 | 11.31 | 11.68 |
| T5 released and repository cleared | −0.02 | −0.13 | 0.10 |

The full-hit group primed its repository after T0 and required `grammarHits == 1`, including repository retention in the heap figures. T3 fell about 93.2%, meeting the 10 MiB target with no sustained growth between T2 and T3. T4 exceeded 10 MiB. Budget separately for derived objects retained by applications. Small T5 variations are sampling noise. Times below are medians and five-run ranges in milliseconds, excluding priming from full-hit construction.

| Phase | Original | Read-only without repository | Read-only full hit |
|---|---:|---:|---:|
| Construction | 603.69 (546.23–658.05) | 123.98 (110.44–127.52) | 42.24 (39.14–45.94) |
| First traversal | 63.81 (62.10–64.91) | 17.60 (16.56–18.30) | 16.83 (14.89–17.27) |
| Mean per subsequent pass over ten traversals | 55.32 (54.49–55.89) | 10.45 (10.07–10.68) | 10.12 (9.88–10.40) |

A synthetic `NESTED_READ_ONLY` stress run with 0, 1, 10, 50 and 167 sites among 167 containers always produced 167 + 155 × site count data nodes. Fully populated groups with 500 and 1,000 containers yielded 78,000 and 156,000 DataNodes, T3 of 5.04 and 10.62 MiB and T4 of 54.73 MiB for the larger group. These single runs check scaling only.

#### Reclamation and rollback

A separate process ran `jcmd GC.class_histogram` on the core sample without disturbing soak JVMs. The first two columns share one repository. The last two show release of all application contexts followed by clearing the repository.

| Object | 1 context | 8 contexts | Repository only | Repository cleared |
|---|---:|---:|---:|---:|
| CompiledSchema | 1 | 8 | 0 | 0 |
| ModuleView | 9 | 72 | 0 | 0 |
| LeafView | 18,406 | 147,248 | 0 | 0 |
| Declaration | 1,824 | 1,824 | 1,824 | 10 |
| CompiledXPath | 27 | 27 | 27 | 0 |
| DeclarationFile | 9 | 9 | 9 | 0 |
| GrammarPlan | 1 | 1 | 1 | 0 |

The 10 remaining Declaration objects represent implicit defaults. [Rollback tests](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaRolloutTest.java) verified collection of 31 retired contexts, modules and nodes through weak references while retaining plans and the new version. Clearing also allowed collection of source text.

- Both real and synthetic samples exercised original loading, read-only publication, invalid candidate rejection and rebuilding and switching back through the original entry point. Old fields and document associations remained readable. Stale candidates could not overwrite rollback. Interrupting one waiter left other callers for that file unaffected.
- Original, cold and warm builds preserved §5.3 field order and properties. JSON round trips kept A and B URLs independent. Removing A's value was valid. Removing B's failed only at B. The original YANG Library path isolated enabled and disabled feature variants. Read-only mode rejected the variant explicitly.
- Enhanced regression included the core sample, App6, 167 sites, multiple contexts, heap and collection checks, a 20-second loop and XPath benchmarking. Of 712 tests, 711 passed and IETFCasesTest skipped one. Default packaging without Javadoc passed 702 and skipped 10. No failures or errors.

#### Short loop and soak configuration

The 20-second loop completed 518 swaps, rejected 30 invalid candidates and evicted 239 entries. At the final sample, 513 retired contexts had been collected and 5 awaited GC. The test never forced GC.

An independent 24-hour soak started at 08:15 Singapore time on 2026-12-17 with a fixed runtime classpath, the external core sample, three marker modules sharing name and revision, G1, 128–256 MiB heap and a two-second interval.

### 9.13 M5.1 review fixes and rerun (2026-12-17)

Candidate `d60128ea` includes reference fix `830795e5`. The original `parse` and default mode stayed unchanged. Acceptance covered the public API, data round trips and stability without an external UI project.

#### References and caching

- [GrammarPlan](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/GrammarPlan.java) stores typedef reference coordinates in legacy grammar order and accounts for their size. Typedefs pointing to one type share coordinates and resolve to the same Type object within each context. The cache retains no bound reference objects.
- [Bindings](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/Bindings.java) appends references in legacy build order per instance root, processing explicit types before nested uses. Follow derived chains and union members and deduplicate paths to one typedef by identity. Recording references requires no leafref target resolution in unused or disabled branches. `getElementPosition()` locates the site and `clonedBy()` the original declaration.
- [Reference comparisons](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/TypedefReferencesTest.java) cover original, uncached read-only, cold and full-hit modes. Cases include unused, single, repeated, nested and cross-module instances, aliases, union, disabled branches, shorthand choice and augment. Snapshots include order, shared identity, provenance, statement parents and site ancestors. All 46 core references matched. Synthetic tests also renamed files on cache hits.
- A [registry test](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/parser/RepositoryConcurrencyTest.java) changes registration after file attachment. Previously the repository retained 1 stale plan. Publication now checks the starting generation, leaving zero stale plans, plan bytes or in-flight tasks. Subsequent builds hit the new generation. Existing file entries follow normal eviction.

#### Core model rerun

Using §9.12 settings and five independent JVMs per mode, all 15 runs returned 28,951 SchemaNodes, 26,267 DataNodes, 2,515 uses and ten-pass digest `c982884389a3aa38`. Medians include repository retention for full hits and exclude priming from build time.

| Metric | Original | Read-only without repository | Read-only full hit |
|---|---:|---:|---:|
| T2 all nodes retained, MiB | 47.88 | 2.89 | 3.26 |
| T3 after ten more passes, MiB | 47.88 | 2.89 | 3.26 |
| T4 additional metadata, MiB | 63.94 | 11.31 | 11.69 |
| T5 released and repository cleared, MiB | −0.02 | −0.13 | 0.10 |
| Build, ms | 492.67 | 125.68 | 41.12 |
| First pass, ms | 58.98 | 15.50 | 14.19 |
| Mean per subsequent pass over ten traversals, ms | 52.82 | 10.19 | 10.10 |

Full-hit T3 fell about 93.2% versus the original entry point and matched M5 at 3.26 MiB in all five runs. T4 remained above 10 MiB. Full-hit build times of 36.73–44.42 ms overlapped M5's 39.14–45.94 ms.

#### Verification

- Enhanced regression passed 718 of 719 with one IETFCasesTest skip. Default packaging without Javadoc passed 708 and skipped 11. No failures or errors.
- Separate builds against main at `1dfb9338` found no incompatibility across 12 JARs, 601 existing types and 4,226 members. Baseline tests recompiled. Running 78 baseline class files directly passed 625 and skipped one. Signature and behavior comparisons ran separately.
- The [migration guide](schema-memory-migration.md) now exports a specific commit, builds in isolation and records the soak exit code. A 20-second core sample rerun exited with code 0 after 604 swaps and 35 invalid candidate rejections. At the end 597 retired contexts had been collected and 7 awaited GC.
- The candidate soak began at 10:07 Singapore time on 2026-12-17 using 35 frozen classpath entries from an isolated build, G1, 128–256 MiB heap and a two-second interval. It ran independently of the M5 baseline in §9.12. See §9.15.

### 9.14 M5.2 wire format and registry compatibility (2026-12-17)

Candidate `bacf9647` includes registry fix `3f2f279c`. This round used main at `1dfb9338` as the baseline. Sharing remains opt-in on the separate development branch.

#### Protobuf

- [ProtoFields](../../yangkit-data-proto-codec/src/main/java/org/yangcentral/yangkit/data/codec/proto/ProtoFields.java) uses one order and naming scheme for generation, encoding and decoding. SIMPLE assigns list keys, direct fields and cases expanded from choices in legacy order. Inactive historical fields keep their numbers. Append other active fields sorted by namespace URI and local name. On collision, keep the direct field name and suffix new ones with the module and, if needed, an ordinal. YGOT retains path hashing.
- [ProtoDescriptorManager](../../yangkit-data-proto-codec/src/main/java/org/yangcentral/yangkit/data/codec/proto/ProtoDescriptorManager.java) caches file descriptors per convention by owning main module identity. Weak keys allow context collection and later lookups remove queued keys. Resolve nested messages along the actual parent chain. Concurrent builds of one module share a descriptor. Identical paths in different contexts build independently.
- [Wire compatibility tests](../../yangkit-data-proto-codec/src/test/java/org/yangcentral/yangkit/data/codec/proto/test/ProtoCompatibilityTest.java) cover both modes, fixed legacy bytes, new messages read by old descriptors, inactive fields, keys, choices, RPCs, four interleaved reader threads, same-name nested messages, leaf and container name collisions across modules, reversed loading order and retired contexts. Enable explicit reclamation tests with `-Dschema.release=true`.
- Compatibility applies to existing fields with identical model inputs. SIMPLE keeps no permanent number table. Recheck descriptors after changing models, plugins, device module sets or fields. Use the writer's descriptor for data written with shifted field numbers on interim builds. See the [migration guide](schema-memory-migration.md).

#### Registry changes and invalidation

[Registry tests](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/RegistryMutationTest.java) verify that retained collection views remain mutable. Removing parser policies or unknown extensions through collections invokes deregistration. Old iterators cannot remove replacements registered later. A registered policy's `getPhases()` supports list, iterator and sublist edits that advance the generation. Repository generations stay isolated and old entries follow normal eviction.

In separate JVMs, both warm and fresh repositories threw YangParserException after LEAF policy removal. Removing GRAMMAR from TYPE left 1 reference in each. The warm repository had previously returned 3. Removing an extension via its collection also unregistered the factory. Each test isolates or restores registry state.

#### Cross-version and repository-wide verification

| Check | Result |
|---|---|
| Java API | No incompatibility across 12 JARs, 601 existing types and 4,226 members. Baseline test sources recompiled. |
| Baseline bytecode | Verified 78 class files byte for byte. 625 passed and 1 skipped. |
| Enhanced regression | 727 of 728 passed. IETFCasesTest skipped 1. No failures or errors. |
| Default packaging without Javadoc | 716 passed and 12 skipped. No failures or errors. |
| Protobuf SIMPLE | Separate JVMs exchanged the same model's data. `original` retained field 1 and `added` used 2. Both wrote `0a03616263` for `original` equal to `abc` and decoded each other's fields and values correctly. |
| JSON, XML, CBOR | Separate JVMs exchanged existing fields in a model containing uses and direct leaves. Both read `original` as `abc` in each direction. Coverage is limited to this example. |

#### Memory and performance

Using the core sample and §9.12 JVM settings with five independent JVMs per mode, all 15 runs produced 28,951 SchemaNodes, 26,267 DataNodes, 2,515 uses and digest `c982884389a3aa38`. Values are medians.

| Metric | Original | Read-only without repository | Read-only full hit |
|---|---:|---:|---:|
| T2 all nodes retained, MiB | 47.86 | 2.89 | 3.26 |
| T3 after ten more passes, MiB | 47.86 | 2.89 | 3.26 |
| T4 additional metadata, MiB | 63.92 | 11.31 | 11.69 |
| T5 released and repository cleared, MiB | −0.02 | −0.13 | 0.10 |
| Build, ms | 541.10 | 126.95 | 41.86 |
| First pass, ms | 64.38 | 15.91 | 16.56 |
| Mean per subsequent pass over ten traversals, ms | 55.26 | 10.37 | 10.25 |

Full-hit T3 includes repository cost and was about 93.2% below the original. T4 remained above 10 MiB. This model-only measurement excludes Protobuf descriptors and other application memory.

The first pass took 16.56 ms, about 16.7% above the 14.19 ms in §9.13, triggering review. Seven alternating full-hit rounds used frozen classpaths and one JVM per build per round. M5.1 and M5.2 median build times were 44.08 and 43.39 ms. First passes took 16.98 and 17.03 ms. The next ten averaged 9.53 and 9.76 ms per pass. The observed first-pass difference was about 0.3%. The slowdown above 10% did not recur.

A 20-second loop completed 622 swaps, rejected 36 invalid candidates and collected 621 retired contexts with 1 awaiting GC. An independent 24-hour SchemaSoakTest began at 17:25 Singapore time on 2026-12-17 with 35 frozen candidate classpath entries. It covered loading, swaps, caching and release. Separate tests cover Protobuf concurrency and collection. Section 9.15 gives final results for all three soaks.

### 9.15 Final 24-hour soak results (2026-12-24)

**M5, M5.1 and M5.2 all passed the stability checks.** Each accumulated 86,400 active seconds, reached `state=finished` and `finished24h=true` and exited with code 0. No OOM, failed assertions, inconsistent cross-version reads or sustained growth in post-GC heap or pending contexts occurred. Long GC pauses remain a risk in M5.2.

#### Workload and timing

Each [SchemaSoakTest](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaSoakTest.java) used a separate JVM with a frozen classpath for that build, JDK 17, G1 and 128–256 MiB heap. Each iteration read the old context concurrently with loading and swapping in a new one, checked both versions' markers and digests, then slept for 2 seconds. Every 17 iterations the test injected an invalid candidate and verified the live version stayed unchanged. Every 127 iterations it cleared the repository. It never forced GC.

Times are local to Singapore in December 2026. `activeSeconds` adds at most 10 seconds per iteration to limit the effect of host suspension. Each run accumulated 24 active hours over several calendar days.

| Version | Commit | Start | Finish | Successful swaps | Invalid candidates rejected as expected |
|---|---|---|---|---:|---:|
| M5 | `0d6f6ed3` | 12-17 08:15:11 | 12-23 13:59:06 | 40,004 | 2,353 |
| M5.1 | `d60128ea` | 12-17 10:07:22 | 12-23 15:29:46 | 40,006 | 2,353 |
| M5.2 | `bacf9647` | 12-17 17:25:39 | 12-23 22:21:00 | 39,883 | 2,346 |

#### Context collection and repository capacity

| Version | Collected | Pending at finish | Max sampled pending | File hits | Grammar plan hits | Evictions | Max estimated cache bytes |
|---|---:|---:|---:|---:|---:|---:|---:|
| M5 | 39,996 | 8 | 34 | 380,371 | 23,161 | 18,567 | 1,080,406 |
| M5.1 | 40,000 | 6 | 38 | 380,380 | 23,161 | 18,567 | 1,096,054 |
| M5.2 | 39,869 | 14 | 22 | 379,210 | 23,089 | 18,511 | 1,096,054 |

Every sample satisfied `collected + pending = switches`. Each run sampled at most 11 file entries and 2 grammar plans. All per-iteration capacity and in-flight checks passed. Estimates cover only cached data. Over successive 6-hour active windows M5.2 had median pending counts of 4, 4, 5 and 6 and maxima of 21, 16, 22 and 16. At the final sample 14 retired context weak references had yet to clear. The test ended without waiting or forcing collection.

#### Heap and G1 pauses

Group readings by JVM uptime. For each complete hour take the median heap after G1 pauses. The table shows the range of those six hourly medians in each 6-hour window, in MiB. Maximum post-swap heap comes from Java heap samples after each swap. It excludes transient intra-iteration peaks and process RSS.

| Version | Max sampled post-swap heap | Hours 1–6 | Hours 7–12 | Hours 13–18 | Hours 19–24 |
|---|---:|---:|---:|---:|---:|
| M5 | 181.61 | 28–93 | 36.5–105 | 32–97 | 41–74 |
| M5.1 | 207.51 | 25–102 | 43–140 | 55–117 | 45–122 |
| M5.2 | 148.52 | 27–70 | 27–73 | 28–35 | 23–44 |

| Version | G1 pauses | P95 (ms) | P99 (ms) | Longest (ms) | Over 100 ms | Full GCs |
|---|---:|---:|---:|---:|---:|---:|
| M5 | 25,554 | 6.809 | 19.349 | 641.401 | 56 | 0 |
| M5.1 | 22,788 | 6.944 | 23.985 | 789.725 | 70 | 0 |
| M5.2 | 28,598 | 7.249 | 35.971 | 1,648.241 | 116 | 0 |

During the last 12 complete M5.2 hours, median post-GC heap varied between 23 and 44 MiB. The longest event was a G1 `Pause Remark` lasting 1,648.241 ms. Logs were insufficient to identify the cause. For latency-sensitive deployments, track GC pauses and request latency together under the target workload.

Recomputing the results with the [report script](../../yangkit-parser/src/test/scripts/schema-soak-report.py) from each run's progress and GC logs matched the saved reports. Process exit codes were checked separately. Counts include all GC log `Pause` records, including Remark. P99 uses the same ceiling-rank method as the script's P95. Counts over 100 ms and Full GC counts come from raw GC logs. See the [migration and rollback guide](schema-memory-migration.md) for reproduction steps.
