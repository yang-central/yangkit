# Yangkit-parser
## overview
Yangkit-parser can be used to parse YANG files and generate YANG files from YANG model .

## Features
* parse single YANG file.
* parse directory contains YANG files.
* parse single YIN file.
* parse directory contains YIN files.
* parse YANG/YIN input stream.
* generate YANG files from YANG models.
* generate YIN files from YANG models.


## Installation
add the maven dependency to your pom.xml
```
<dependency>
            <groupId>io.github.yang-central.yangkit</groupId>
            <artifactId>yangkit-parser</artifactId>
            <version>1.8.1</version>
        </dependency>
```
        
## How to use

For the released 1.8.1 API, see the [developer guide](../docs/DEVELOPER_GUIDE.md#quick-start).
The read-only compiler and source repository below require a build of
`codex/schema-memory`.

### Experimental read-only compilation (M3.1)

On the schema-memory branch, use a single YANG file, a directory of YANG modules,
or a `Map<String, String>` from source names to YANG texts. Include all imports.
The returned schema has already been validated. Traverse it with the existing model interfaces.

```java
YangSchemaContext schema = YangYinParser.compileReadOnly(new File("models"));
List<DataNode> roots = schema.getDataNodeChildren();
```

The compiler binds nested module-level groupings at each use site. Supported models can
include containers, lists, leaf-lists, choices, RPCs, actions, notifications,
module-level typedefs, integers, strings, booleans, enumerations, unions and
leafrefs. Mounted views resolve relative paths, defaults, list keys, XPath
constraints, generic extension metadata and a subset of schema modifications.
Each compiled XPath declaration encapsulates its evaluation tree. Mounted
views bind it to the current node. Each evaluation has its own document state.
Callers may retain node references and obtain metadata on demand.

This API remains experimental. Local typedefs and groupings, submodules,
multiple revisions of a module, feature selection, custom extension handlers,
derived enumeration subsets, some built-in types and some changes (such as
replacing a type or changing unique constraints) are outside the supported subset. Unsupported constructs
raise `SchemaCompilationException` with reason `UNSUPPORTED`. No automatic
fallback occurs. Use the existing `parse` methods for editable models and the
full language. [Sections 9.7, 9.8 and 9.12 of the design](../docs/design/schema-memory.md)
describe coverage, measurements and compatibility checks for existing APIs.

### Reusing YANG sources across contexts (M4.2)

Create one `org.yangcentral.yangkit.parser.YangSourceRepository` per service or
trusted group of models. Pass the same instance to each load. For example,
these limits allow 128 retained files and an estimated 64 MiB.

```java
YangSourceRepository sources = new YangSourceRepository(128, 64L << 20);
YangSchemaContext a = YangYinParser.compileReadOnly(new File("vendor-a"), sources);
YangSchemaContext b = YangYinParser.compileReadOnly(new File("vendor-b"), sources);
YangSourceRepository.Stats stats = sources.stats();
```

The read-only overloads accept a file, directory, map, or a stream followed by a
source name and repository. The stream is closed. Use the editable API explicitly
when you need the ordinary model, including features and mutable statements.

```java
YangSchemaContext editable = YangYinParser.parseWithRepository(new File("models"), sources);
ValidatorResult result = editable.validate();
```

Both profiles accept UTF-8 YANG with one module per file and have separate
cache keys. The editable loader also accepts submodules. It still builds a full
mutable tree per context. Keep using the original parser for YIN, other encodings
and custom statement factories. Existing entry points do not use a repository.

Each request reads the input bytes. Matching contents share detached syntax and
normalized text across paths. The read-only profile also shares compiled
declarations. Each load binds imports, mounts, diagnostics and paths independently.
Malformed UTF-8 bytes fail with a decoding error on the read-only and repository
entry points. The original editable parser keeps its existing charset behavior.

For read-only loads, an exact match of the ordered files can also reuse a
successful grammar check. A hit skips the temporary mutable statement tree and
the XPath parsing done by its initialization. A different dependency, order or
factory generation requires a new check. Changing just a source path preserves
eligibility. Other file matches can still reuse individual declarations.
The editable loader always builds a fresh mutable tree.
Do not change parser registrations during a load.

Check `stats.hits`, `stats.loads`, `stats.joins`, `stats.failures` and
`stats.evictions` over time. A zero limit disables retention. `sources.clear()`
drops retained entries and detaches pending loads. Counters and live contexts
survive clearing. Neither capacity limit bounds live contexts or simultaneous
builds. Caching helps most when many devices use the same files.

`stats.grammarHits`, `stats.grammarBuilds` and `stats.grammarJoins` count complete
read-only sets. `stats.plans` counts retained grammar plans. Their estimated
size (`stats.planBytes`) is included in `stats.estimatedBytes`. Files have
priority within the shared byte budget. The entry count limits files and plans
separately. Evicting a file also invalidates every plan that uses it.
[Sections 9.9–9.11 of the design](../docs/design/schema-memory.md) include
sizing, supported cases and measurements.

For staged deployment, rollback, concurrent reader tests and a 24-hour
soak, see the [migration and verification guide](../docs/design/schema-memory-migration.md).
Run `SchemaMemoryTest` with `-Dschema.memory=true -Dschema.workload=ARCHIVE_SHARED`
and `-Dschema.archive=...` to measure a complete repository hit including the
retained repository. The benchmark verifies that the grammar plan was reused.

Keep benchmark ZIP files outside the checkout. Pass their absolute path using
`-Dschema.archive=...` when running the opt-in tests. The examples module
excludes ZIP files from resources, binary JARs and source JARs.

### parse yang files from directory
```
YangSchemaContext schemaContext = YangYinParser.parse(yang_dir);
ValidatorResult result = schemaContext.validate();
//do anything using schemaContext
...
```
### parse yang from input stream
```
YangSchemaContext schemaContext = YangYinParser.parse(inputstream1, "example1.yang",null);
schemaContext = YangYinParser.parse(inputstream2,"example2.yang",schemaContext);
ValidatorResult result = schemaContext.validate();
//do anything using schemaContext
```
## Documentation
[Build and read the API documentation](../docs/DEVELOPER_GUIDE.md#api-documentation)
