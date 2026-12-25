# YangKit developer guide

YangKit parses YANG and YIN, builds a schema, validates instance data and converts
data between Java objects and JSON, XML, Protocol Buffers or CBOR. This guide
targets **[YangKit 1.8.1](https://github.com/yang-central/yangkit/releases/tag/v1.8.1)**
on Maven Central. YangKit is distributed under the [Apache License 2.0](../LICENSE).

> **Working on schema memory?** The experimental read-only compiler and source
> repository live on `codex/schema-memory`. The branch shares the 1.8.1 POM
> version, but those APIs are absent from the published 1.8.1 JARs.
> See [Schema memory development](#schema-memory-development).

[Quick start](#quick-start) · [Architecture](#architecture) · [Development setup](#development-setup) · [Tests](#testing) · [Coding standards](#coding-standards) · [Troubleshooting](#troubleshooting) · [Contributing](#contributing) · [Releases](#releases) · [Version history](#version-history)

## Quick start

The example loads an inventory model, decodes a JSON document, checks an
absolute `leafref` and serializes the validated document. Use an empty directory
outside the YangKit checkout with JDK 17 and Maven 3.9.

### 1. Create a Maven project

Save this as `pom.xml`. The JSON codec pulls in the parser and data
implementation. For a schema-only application, use the
[`yangkit-parser` dependency](../README.md#yangkit-parser) on its own.

```xml
<project xmlns="http://maven.apache.org/POM/4.0.0">
    <modelVersion>4.0.0</modelVersion>
    <groupId>example</groupId>
    <artifactId>inventory-demo</artifactId>
    <version>1.0-SNAPSHOT</version>
    <properties>
        <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
        <maven.compiler.source>11</maven.compiler.source>
        <maven.compiler.target>11</maven.compiler.target>
        <yangkit.version>1.8.1</yangkit.version>
    </properties>
    <dependencies>
        <dependency>
            <groupId>io.github.yang-central.yangkit</groupId>
            <artifactId>yangkit-data-json-codec</artifactId>
            <version>${yangkit.version}</version>
        </dependency>
    </dependencies>
</project>
```

### 2. Define the model

Save `inventory.yang` next to the POM. A device can select only a port
that exists in its list.

```yang
module inventory {
  yang-version 1.1;
  namespace "urn:example:inventory";
  prefix inv;

  container device {
    list port {
      key "name";
      leaf name { type string; }
    }
    leaf selected {
      type leafref { path "/inv:device/inv:port/inv:name"; }
      mandatory true;
    }
  }
}
```

### 3. Parse, validate and serialize

Save this class as `src/main/java/InventoryDemo.java`. Check three results
separately. Schema validation checks the model, decoding reports malformed
input, and document validation evaluates constraints against actual data.

```java
import com.fasterxml.jackson.databind.ObjectMapper;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

public class InventoryDemo {
    private static void check(String stage, ValidatorResult result) {
        if (!result.isOk()) {
            throw new IllegalArgumentException(stage + " failed. " + result);
        }
    }

    public static void main(String[] args) throws Exception {
        YangSchemaContext schema = YangYinParser.parse("inventory.yang");
        check("Schema validation", schema.validate());

        ObjectMapper mapper = new ObjectMapper();
        String selected = args.length == 0 ? "eth0" : args[0];
        String json = "{\"inventory:device\":{\"port\":[{\"name\":\"eth0\"}],"
                + "\"selected\":" + mapper.writeValueAsString(selected) + "}}";
        YangDataDocumentJsonCodec codec = new YangDataDocumentJsonCodec(schema);
        ValidatorResultBuilder errors = new ValidatorResultBuilder();
        YangDataDocument document = codec.deserialize(mapper.readTree(json), errors);
        check("JSON decoding", errors.build());
        if (document == null) {
            throw new IllegalArgumentException("Expected one JSON root member");
        }
        check("Document validation", document.validate());
        System.out.println(codec.serialize(document));
    }
}
```

### 4. Run both cases

Run these commands in the directory containing the POM on macOS or Linux.

```sh
mvn -q compile dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
java -cp "target/classes:$(cat target/classpath.txt)" InventoryDemo
```

The serialized document has this content. Member order and whitespace may vary.

```json
{"ietf-restconf:data":{"inventory:device":{"port":[{"name":"eth0"}],"selected":"eth0"}}}
```

Now select a missing port. This command should exit with a validation error
at `/inv:device/inv:selected`.

```sh
java -cp "target/classes:$(cat target/classpath.txt)" InventoryDemo eth9
```

The JSON field uses the **module name** `inventory`. The YANG path uses the
declared **prefix** `inv`. In 1.8.1, decoding preserves the top-level
`device` in the data tree. A bare single member and the equivalent wrapped
document produce the same tree. For several top-level nodes, supply a single
`ietf-restconf:data` envelope. See [JSON document roots](../yangkit-data-json-codec/README.md#json-document-roots).

## Architecture

A schema describes what data may exist. A `YangDataDocument` holds the values
for a particular request or device. Keep those lifetimes separate. A schema
can outlive many documents, and a single request should use one schema version
from decoding through validation and serialization.

### Follow the data through the modules

| Task | Modules | Where to start |
| --- | --- | --- |
| Load models and resolve imports | [yangkit-parser](../yangkit-parser/README.md) | `YangYinParser.parse(...)` returns a `YangSchemaContext`. Validate it before walking the tree. |
| Inspect the schema | [yangkit-model-api](../yangkit-model-api/README.md) and [yangkit-model-impl](../yangkit-model-impl/README.md) | Use `Module`, `Container`, `YangList`, `Leaf`, `Choice` and `Case`. Read a leaf's `Type` and `getRestriction()` for type constraints. |
| Evaluate expressions | [yangkit-xpath-api](../yangkit-xpath-api/README.md) and [yangkit-xpath-impl](../yangkit-xpath-impl/README.md) | Trace `when`, `must` and `leafref` from the declaration to its context node. A relative path depends on the current instance. |
| Read or edit data | [yangkit-data-api](../yangkit-data-api/README.md) and [yangkit-data-impl](../yangkit-data-impl/README.md) | Start at `YangDataDocument`. Traverse containers and typed values through the public interfaces. Check validation after edits. |
| Run end-to-end examples | [yangkit-examples](../yangkit-examples) | Inspect the [App6 models](../yangkit-examples/src/main/resources/App6/yangs) for a multi-module input. |

Each module uses the Maven group `io.github.yang-central.yangkit`. Keep
YangKit modules on the same release. Maven resolves the build order from the
[parent POM](../pom.xml) and the module POMs.

### Choose a codec

| Format | Module | Behavior to check |
| --- | --- | --- |
| JSON | [yangkit-data-json-codec](../yangkit-data-json-codec/README.md) | Jackson `JsonNode` input, module-qualified root names, annotations and literal types. |
| XML | [yangkit-data-xml-codec](../yangkit-data-xml-codec/README.md) | Use `YangDataDocumentXmlCodec` with a dom4j document. Preserve namespace URIs and distinguish document and fragment parsing. |
| Protocol Buffers | [yangkit-data-proto-codec](../yangkit-data-proto-codec/README.md) | Match the descriptor and codec mode to the writer. SIMPLE uses primitive proto3 fields. YGOT uses wrapper types and hash-based field numbers. |
| CBOR | [yangkit-data-cbor-codec](../yangkit-data-cbor-codec/README.md) | Start with name-based encoding. Review the module's SID coverage before exchanging SID-based messages. |

Use [anydata validation options](../yangkit-data-api/README.md) when a payload
needs its own schema. Register a payload context or resolver for the enclosing
node. Test both missing mappings and invalid payloads. For JSON, embedded
`anydata` keeps its own document root.

### Traverse a schema

For a directory of models, pass the directory to `YangYinParser.parse` and
include all dependencies. After validation, use `schema.getModules()` for
declarations, `getSchemaNodeChildren()` for the schema structure including
virtual nodes, and `getDataNodeChildren()` for the data fields. The last
query traverses through constructs such as `uses` and `choice`.

For example, a UI displaying two instances of the same grouping may reuse
field descriptions. Its form bindings still need the instance path and a
schema version. Using a leaf's local name alone can bind two controls to the
same value. Check `isActive()` before rendering feature-dependent fields.

## Development setup

Use Git, a JDK and Maven. The module compiler settings target Java 8 bytecode.
The [Java CI workflow](../.github/workflows/maven.yml) runs on JDK 11 and the
[release workflow](../.github/workflows/maven-publish.yml) uses JDK 17. JDK 17
and Maven 3.9 are a convenient local combination. Check which Java installation
Maven uses with `mvn -version`.

```sh
git clone https://github.com/yang-central/yangkit.git
cd yangkit
git switch --detach v1.8.1
mvn -B -ntp clean verify
```

For development, create a branch from your intended base. In IntelliJ IDEA
or Eclipse, import the root POM as an existing Maven project. Match the IDE
JDK to Maven, reload the reactor after POM changes and keep source encoding at
UTF-8. Run the following commands from the checkout root.

| Goal | Command |
| --- | --- |
| Compile parser and dependencies | `mvn -pl yangkit-parser -am compile` |
| Run the full test suite | `mvn test` |
| Build, test and verify all modules | `mvn -B -ntp clean verify` |
| Package without generating Javadoc | `mvn package -Dmaven.javadoc.skip=true` |
| Install a release checkout for local consumers | `mvn clean install` |

### API documentation

A full build attaches a Javadoc JAR to each module. From the checkout root,
inspect the parser documentation locally with JDK 17 after `mvn clean verify`.

```sh
mkdir -p yangkit-parser/target/api-docs
(cd yangkit-parser/target/api-docs && jar xf ../yangkit-parser-1.8.1-javadoc.jar)
```

Open `yangkit-parser/target/api-docs/index.html` in a browser. For another
module or version, substitute the corresponding directory and JAR name.

### Schema memory development

Use the development branch to evaluate these APIs. It still declares version
1.8.1. Running `install` in this checkout could overwrite released artifacts
in your local Maven cache. Use `verify` for an isolated build, or choose a
separate local Maven repository if you need to install the branch.

```sh
git fetch origin codex/schema-memory
git switch codex/schema-memory
mvn -B -ntp clean verify
```

| Input and use case | Loading strategy |
| --- | --- |
| Published release, editable models, YIN, specialized loader options | Keep the existing `YangYinParser.parse(...)` or YANG Library path, then validate. |
| Large repeated groupings, read-only traversal, supported YANG subset | `YangYinParser.compileReadOnly(...)` returns a validated context. Rebuild to make changes. |
| Editable UTF-8 YANG with features or submodules | `YangYinParser.parseWithRepository(...)` reuses source information. Call `validate()` on each context. |

The two experimental loaders can take a caller-owned `YangSourceRepository`.
Scope it to a service or trust domain. Contexts retain their own bindings,
paths and diagnostics. Cache limits control repository retention, while the
application controls how many live contexts and documents it keeps.

Read the [design and measurements](design/schema-memory.md) for implementation
details and the [migration and rollback guide](design/schema-memory-migration.md)
for supported inputs, unsupported constructs, version swaps, API checks and
soak tests. Those measurements used the builds listed in the design document.

## Testing

The modules use JUnit Jupiter. Put Java tests under `src/test/java` in the
module that owns the behavior. Keep related YANG and data fixtures together
under `src/test/resources`. Use short descriptive names such as
`inventory.yang`, `valid.json` and `missing-port.json`. Synthetic fixtures make
tests reproducible without private device models.

### Run a focused test

Use `-am` to build prerequisite modules. The Surefire option lets those
modules finish even if they have no matching class. Check the report in the
target module to confirm that the requested test actually ran.

```sh
mvn -pl yangkit-data-json-codec -am test \
  -Dtest=JsonDataRootTest -Dsurefire.failIfNoSpecifiedTests=false

mvn -pl yangkit-data-xml-codec -am test \
  '-Dtest=XmlCodecDataTestString#invalidPattern' \
  -Dsurefire.failIfNoSpecifiedTests=false
```

Look under each module's `target/surefire-reports/` for text and XML reports.
Check skips as well as failures. Some memory, collection and soak workloads
require explicit system properties. Use the commands in the
[migration guide](design/schema-memory-migration.md#reproduce-rollback-and-soak-tests)
to run those checks separately.

### Design a regression test

1. Reduce the problem to a model and the smallest payload that shows it.
   Keep the module name, namespace, path and revisions that affect resolution.
2. Validate the schema first. Check decoder records separately from
   `document.validate()` so an earlier failure cannot satisfy a later assertion.
3. Pair each valid case with a failing one. Include boundaries such as an
   absent field, an empty container and the minimum and maximum cardinalities.
4. Assert the error tag, path and count where relevant. Round-trip valid data
   and verify values, ordering and namespace bindings.
5. If model sharing is involved, repeat at two sites and in independent
   contexts. Revalidate the first document after checking the second.

For working examples, see [absolute JSON leafrefs](../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/JsonDataRootTest.java),
[conditional mandatory nodes](../yangkit-data-xml-codec/src/test/java/org/yangcentral/yangkit/data/codec/xml/test/ConditionalMandatoryTest.java)
and [XML string constraints](../yangkit-data-xml-codec/src/test/java/org/yangcentral/yangkit/data/codec/xml/test/type/XmlCodecDataTestString.java).
The guide's coverage targets are 80% statement coverage and 70% branch
coverage. The current Java CI job runs Maven verification without a separate
percentage gate.

## Coding standards

- Follow the surrounding module's formatting. Use PascalCase for types,
  camelCase for methods and variables, and upper snake case for constants.
  Use descriptive names for interfaces and the existing `Impl` convention
  for implementation classes.
- Keep public contracts in the API modules. Use `instanceof Leaf` or
  `instanceof YangList` where behavior depends on node kind. A cast to a
  concrete implementation can break another valid view of the same interface.
- Group related fields, constructors, public entry points and private helpers.
  Document ownership, mutability, nullability, checked exceptions and any
  difference between declared and effective values in public Javadoc.
- Catch specific exceptions and preserve their causes. Include source or
  data paths where useful. Keep credentials, private payloads and device
  identifiers out of public test fixtures and diagnostic logs.
- Avoid process-wide caches of contexts or mutable codecs keyed by node name.
  Concurrent requests should use independent document and evaluation state.

## Troubleshooting

### Parsing succeeds but validation fails

Read the diagnostics from `schema.validate()`. Check the module's namespace,
revision, imports, includes and prefixes. Supply the complete dependency set.
For circular dependencies, trace the reported declarations and reduce the
cycle to a small test case. Preserve warnings as well as errors when comparing
two loaders. A successful result can have a null `getRecords()` value.

### A leafref target exists but the path fails

Start with the decoded data tree. Check for a missing top-level node, a
namespace mismatch or a relative path evaluated from the wrong parent.
Repeat the [quick start](#quick-start) with and without the target value.
For partial payloads, check the selected filter and whether the target is
present in the supplied data.

### A type constraint requires custom handling

Check the leaf's `getType().getRestriction()` and any inherited typedef first.
Prefer model constraints such as `range`, `length`, `pattern` and `must` for
portable validation. For a custom extension, test registration, diagnostics
and cleanup with the original loader before considering read-only compilation.

### Maven resolves the wrong implementation

Inspect `mvn dependency:tree` from the consuming project. Check the group,
version and local repository. Use a separate repository for experimental
builds that reuse a release version. For reactor compilation errors, run
`mvn -pl <module> -am clean verify` with the actual module name and inspect
the first failing module.

## Contributing

Fork the repository, create a topic branch from the intended base, run the
focused tests and verify the reactor before opening a pull request. Include
a minimal reproducer for fixes. Changes specific to the memory experiment
should target `codex/schema-memory` while it remains under evaluation.

Use a concise commit subject such as `fix(json): preserve the root of a leafref path`.
Common types include `feat`, `fix`, `docs`, `style`, `refactor`, `test` and `chore`.
Explain the reason for a change in the body and link related issues.

### Review checklist

- [ ] Tests cover the intended behavior, invalid inputs and boundary cases.
- [ ] Public signatures, caller-visible behavior and wire compatibility have been checked.
- [ ] New diagnostics preserve relevant source and data paths.
- [ ] The full Maven build passes and any skipped tests are explained.
- [ ] Examples, module documentation and migration notes agree with the code.

For questions or bug reports, use the [issue tracker](https://github.com/yang-central/yangkit/issues).
Include the YangKit and JDK versions, a minimal model, input data and the
expected and actual results.

## Releases

The [Maven Central workflow](../.github/workflows/maven-publish.yml) selects
the build steps according to the GitHub event.

| Event | Result |
| --- | --- |
| Push to a `release/**` branch | Rehearse signing with a temporary key, build the Central bundle with upload disabled and verify its signatures. |
| Publish a stable GitHub Release | Verify that the tag is `v` followed by the POM version. Sign and upload using repository secrets, then wait for Maven Central to report publication. |

For a new release, align the parent, modules, dependency examples and release
notes. Check the rehearsal and the merged build. Target the verified commit
when publishing the GitHub Release. Drafts and prereleases are excluded from
the publication path. A stable release triggers automatic publication, so
check the final workflow result and retrieve the artifacts from Central.
Keep signing keys and Central credentials in GitHub Actions secrets.

## Version history

| Release | Changes relevant to developers |
| --- | --- |
| [1.8.1](https://github.com/yang-central/yangkit/releases/tag/v1.8.1) | Preserves single JSON data roots and absolute leafrefs. Checks mandatory descendants only when applicable, isolates sibling XPath failures and returns numeric `enum-value()` results, including `NaN`. |
| [1.8.0](https://github.com/yang-central/yangkit/releases/tag/v1.8.0) | Loads advertised submodules, supports partial data and notification leafref validation, adds XML fragment handling and improves JSON annotations and literal types. |
| [1.7.0](https://github.com/yang-central/yangkit/releases/tag/v1.7.0) | YANG Library revision matching, strict and lenient validation, shared anydata options, XML list-key reuse, identity and unique fixes and structure JSON parsing. |
| 1.6.0 | XML validation and lookup improvements, shared anydata validation context and a developer guide. |
| 1.5.0 | CBOR support, Proto performance work and XML validation fixes. |
| 1.4.0 | Protocol Buffers codec and XPath improvements. |
| 1.0.0 | Initial release. |

## References

- [YANG 1.1 (RFC 7950)](https://www.rfc-editor.org/rfc/rfc7950) and [YANG 1.0 (RFC 6020)](https://www.rfc-editor.org/rfc/rfc6020)
- [JSON encoding (RFC 7951)](https://www.rfc-editor.org/rfc/rfc7951) and [metadata annotations (RFC 7952)](https://www.rfc-editor.org/rfc/rfc7952)
- [CBOR encoding (RFC 9254)](https://www.rfc-editor.org/rfc/rfc9254)
- [Protocol Buffers documentation](https://protobuf.dev/)
