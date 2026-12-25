# Migrating and rolling back device schema contexts

This guide covers the experimental APIs on `codex/schema-memory`. The [schema memory design](schema-memory.md) records the implementation and measurements. For published YangKit 1.8.1 APIs, see the [developer guide](../DEVELOPER_GUIDE.md). Choose a loading mode per device model set, compare results offline and pilot with a few devices. Keep the service YANG, adapter groupings and device data unchanged.

## Choose an entry point

| Model requirements | Entry point | Caller responsibilities |
|---|---|---|
| Repeated uses, read-only UI queries and supported syntax | `YangYinParser.compileReadOnly(source, repository)` | Include all dependencies. A successful return includes validation. |
| Editable tree, features or submodules in UTF-8 YANG | `YangYinParser.parseWithRepository(directory, repository)` | Call `validate()`. Each context still expands uses. |
| YIN, existing YANG Library selection, leniency, custom factories or rollback | Keep the application's original loader and settings | Preserve charset, dependencies, features, revisions, validation options and plugin registration. |

Share one repository within a trust domain. Files match by content. Full grammar reuse also requires matching input order and statement factory generation. This benefits vendors sharing base modules. Read-only compilation never falls back automatically. Review `UNSUPPORTED` and select the original loader only if the caller allows it. For `INVALID_MODEL`, syntax or decoding errors, keep the active version and investigate the input.

## Upgrade Protobuf SIMPLE

For an unchanged model, compare message field numbers, types, repetition and nested paths against the previous descriptors. The historical comparison used main at `1dfb9338`. Existing fields keep their numbers, inactive fields reserve theirs and new fields introduced through groupings follow them. Module suffixes distinguish collisions across modules. The bundled codecs use one QName mapping.

- Keep the writer version and descriptor for data written by interim builds such as M5.1. An interim build may have assigned 1 to `added` and 2 to `original`, whereas main and M5.2 assigned 1 to `original`. When both fields have the same type, bytes alone cannot identify the writer. Decode with its descriptor, verify field semantics and re-encode with the target build.
- SIMPLE numbers depend on model contents. Retain descriptors or a version index with data when declarations, sites or device module sets change. Older readers cannot display new fields after rollback. Preserve the original message before writing back, since rebuilding data can discard unknown fields.
- A fresh context isolates descriptors for a new version. If you edit a module in place after generating descriptors, stop concurrent access, call `clearCache()` on each `ProtoDescriptorManager` in use and reacquire descriptors. This clears all modules cached by that manager.

## Publish a model version

Maintain an independent active version per model set. Freeze the input directory and dependencies for each publication. Keep candidates private until validation and comparison finish. This example assumes strict parsing of one UTF-8 directory with a fresh context per version. For YANG Library or device-specific settings, call your existing loader in the rollback path.

```java
final YangSourceRepository sources = new YangSourceRepository(128, 64L << 20);
final AtomicReference<YangSchemaContext> active = new AtomicReference<>();

boolean publish(File revision, boolean useReadOnly) throws Exception {
    YangSchemaContext previous = active.get();
    YangSchemaContext candidate;
    if (useReadOnly) {
        candidate = YangYinParser.compileReadOnly(revision, sources);
    } else {
        candidate = YangYinParser.parse(revision);
        if (!candidate.validate().isOk()) return false;
    }
    // Compare field snapshots, critical paths and required operations here.
    return active.compareAndSet(previous, candidate);
}
```

- For queued device updates, capture the expected version when enqueueing so stale jobs cannot replace a newer publication. The atomic comparison above protects overlapping calls after publication starts. Discard failed or cancelled candidates. Background tasks should never mutate the active version directly.
- Call `active.get()` once per request. Use that context for forms, documents, XPath and codecs, then release references when the request ends. To locate a node later, save the full instance path and version ID and resolve it within that version.
- Prefer retaining DataNode references and reading contexts, paths and effective substatements on demand. Limit concurrent builds, live versions and UI cache lifetimes. Repository limits cover only objects it retains.
- Use `stats()` for file hits and evictions, grammar hits and builds, estimated bytes and in-flight work. Separately record requested and actual modes, rejection reasons, validation, build duration, post-GC live heap, allocation and peak usage. Exclude device IDs, source text, real paths and field values from metric labels.

## Rehearse rollback

1. Pause publication for the device and cancel queued updates. Record the last accepted inputs and options. Leave open forms on their existing version.
2. Prefer the last valid version if it is still available. Otherwise, rebuild from its frozen inputs using the original loader and validator. Use a separate process if both versions cannot fit in memory. Leave read-only nodes untouched.
3. After validation and field comparison, atomically switch new requests. Verify that existing requests finish and stale candidates cannot overwrite the rollback. Release strong references to UI state, documents and contexts as requests drain.
4. If the repository may be compromised by stale entries, stop sending it new builds and call `sources.clear()`. Other devices sharing it will lose cache hits. Active requests retain their models and running tasks can still finish.
5. Compare field order, paths, types, defaults, constraints and diagnostics before and after rollback. In a test environment, round-trip distinct values at sites A and B before resuming publication.

## Check existing APIs

Run from the repository root with the same JDK 17, Maven and Python 3 for both versions. The example exports the M5 baseline and current commit to a temporary directory and leaves the working tree alone. Replace `1dfb9338` with `v1.8.1` to compare with the published release. The historical baseline may require its original snapshot dependencies.

```sh
(
  set -eu
  work=$(mktemp -d)
  echo "$work"
  mkdir "$work/base" "$work/current"
  git archive 1dfb9338 | tar -x -C "$work/base"
  git archive HEAD | tar -x -C "$work/current"
  (cd "$work/base" && mvn package -DskipTests -Dmaven.javadoc.skip=true)
  for module in "$work"/base/yangkit-*; do
    [ -f "$module/pom.xml" ] || continue
    dest="$work/current/$(basename "$module")/src"
    if [ -d "$dest/test" ]; then mv "$dest/test" "$dest/test-current"; fi
    if [ -d "$module/src/test" ]; then cp -R "$module/src/test" "$dest/test"; fi
  done
  (cd "$work/current" && mvn package -DskipTests -Dmaven.javadoc.skip=true)
  python3 tools/check-schema-api.py "$work/base" "$work/current"
  for tests in "$work"/base/yangkit-*/target/test-classes; do
    dest="$work/current/$(basename "$(dirname "$(dirname "$tests")")")/target"
    mv "$dest/test-classes" "$dest/compiled-again"
    cp -R "$tests" "$dest/test-classes"
  done
  (cd "$work/current" && mvn compile org.apache.maven.plugins:maven-surefire-plugin:3.2.5:test)
)
```

- The second package command recompiles baseline test sources against candidate production code to check source compatibility.
- The [signature check](../../tools/check-schema-api.py) uses `javap -protected -s -constants` to compare existing types, member declarations and JVM descriptors. Missing or changed declarations and new abstract methods on existing types fail the check. Ordinary additions appear separately. The synchronized modifier is ignored.
- The final Maven command skips `test-compile` and runs baseline bytecode directly against the candidate to check linking and behavior. These checks cannot cover every downstream overload, reflection or serialization scenario.

The [JSON round-trip test](../../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/ReadOnlyJsonTest.java) compares field order, effective properties, paths, independent URL values at two sites and local validation failures across original, cold read-only and full-hit loads. It runs without the external UI.

## Reproduce rollback and soak tests

Run from the repository root. Synthetic models are the default. Add `-Dschema.archive=/absolute/path/to/sample.zip` for a compatible local model. Keep the sample and logs outside the repository. Avoid printing business models to shared logs. Run explicit GC checks separately from the soak.

```sh
mvn -pl yangkit-parser -am test -Dtest=SchemaRolloutTest,RepositoryConcurrencyTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dschema.release=true \
  -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"

mvn -pl yangkit-data-json-codec -am test -Dtest=ReadOnlyJsonTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

Use JDK 17 for the soak. Export the current commit from the repository root and build it in isolation so the original workspace remains available for cleaning and recompilation. Uncommitted edits are excluded. The temporary directory holds sources, logs and exit code. To use a local sample, set `SCHEMA_ARCHIVE` to its absolute ZIP path. For a short run, set `SOAK_SECONDS=20` and `SOAK_PAUSE_MS=0`. The soak never forces GC.

```sh
(
  set -eu
  umask 077
  run_dir=$(mktemp -d)
  echo "$run_dir"
  mkdir "$run_dir/src"
  git rev-parse HEAD >"$run_dir/commit"
  git archive --format=tar -o "$run_dir/source.tar" "$(cat "$run_dir/commit")"
  tar -xf "$run_dir/source.tar" -C "$run_dir/src"
  cd "$run_dir/src"
  set --
  if [ -n "${SCHEMA_ARCHIVE:-}" ]; then set -- "-Dschema.archive=$SCHEMA_ARCHIVE"; fi
  rc=0
  mvn -pl yangkit-parser -am test -Dtest=SchemaSoakTest \
    -Dsurefire.failIfNoSpecifiedTests=false "-Dschema.soak.seconds=${SOAK_SECONDS:-86400}" \
    "-Dschema.soak.pauseMillis=${SOAK_PAUSE_MS:-2000}" "$@" \
    -DargLine="-Xms128m -Xmx256m -XX:ActiveProcessorCount=2 -XX:+UseG1GC -Xlog:gc:file=$run_dir/gc.log:uptime,level,tags:filecount=4,filesize=4m" \
    >"$run_dir/soak.log" 2>&1 || rc=$?
  echo "$rc" >"$run_dir/exit-code"
  if [ "$rc" -ne 0 ]; then exit "$rc"; fi
  python3 yangkit-parser/src/test/scripts/schema-soak-report.py "$run_dir/soak.log" --gc-log "$run_dir/gc.log"
)
```

Each iteration combines the base model with a separate marker module whose default rotates among three values while the name and revision stay fixed. A background reader uses the old model until the validated candidate is swapped in atomically. Every 17 iterations the test injects an invalid model. Every 127 iterations it clears the repository. Minute samples report swaps, rejections, collected and pending retired contexts, heap and cache counters. Each iteration contributes at most 10 seconds of active time, so host suspension delays completion.

`finished24h` means only that the log has a terminal record and at least 86,400 accumulated seconds. Check the process exit code, assertions, invalid candidate and collection counts, and hourly post-GC heap lows and medians. Preserve logs and stop rollout if retired contexts accumulate, post-GC heap rises steadily or reads cross versions. An interrupted process may leave a final `running` record. Verify process status as well.
