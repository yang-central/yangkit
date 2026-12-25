# yangkit-data-api

## Overview

`yangkit-data-api` provides the core APIs for reading, building, validating, and manipulating YANG data trees.

## Features

- Access YANG data nodes and documents
- Create, delete, merge, replace, and update YANG data
- Work with typed nodes such as container, list, leaf, leaf-list, anydata, and anyxml
- Share common codec-facing abstractions across XML, JSON, CBOR, and Protocol Buffers modules
- Provide document-level anydata validation context APIs

## Installation

Add the dependency to your `pom.xml`:

```xml
<dependency>
    <groupId>io.github.yang-central.yangkit</groupId>
    <artifactId>yangkit-data-api</artifactId>
    <version>1.8.1</version>
</dependency>
```

## Anydata Validation Context API

This module defines the common API used by the XML, JSON, CBOR, and Protocol Buffers codecs to resolve the payload schema of `anydata` nodes during deserialization.

### Main Types

- `AnydataValidationContext`
  - Represents the validation context for one `anydata` payload
  - Usually wraps a `YangSchemaContext`
- `DefaultAnydataValidationContext`
  - Default implementation backed by a `YangSchemaContext`
- `AnydataValidationRequest`
  - Carries runtime matching information for one `anydata` node
  - Includes:
    - schema node
    - schema node identifier
    - source path
    - document schema context
- `AnydataValidationContextResolver`
  - Strategy interface used by codecs to resolve the payload validation context
- `AnydataValidationOptions`
  - Built-in resolver implementation with common matching rules

### Matching Order in `AnydataValidationOptions`

When codecs resolve an `anydata` payload schema with `AnydataValidationOptions`, the matching order is:

1. `addRule(...)`
2. `registerSchemaContext(...)` / `registerContext(...)`
3. `defaultSchemaContext(...)` / `defaultContext(...)`

That means a rule-based match has higher priority than a schema-node-identifier match.

### Typical Usage

```java
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.data.api.codec.AnydataValidationOptions;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;

YangSchemaContext outerSchemaContext = ...;
YangSchemaContext payloadSchemaContext = ...;

AnydataValidationOptions options = new AnydataValidationOptions()
        .registerSchemaContext(
                new QName("urn:test:outer-anydata", "payload-holder"),
                payloadSchemaContext)
        .addRule(
                request -> request != null
                        && request.getSourcePath() != null
                        && request.getSourcePath().contains("payload-holder"),
                payloadSchemaContext)
        .defaultSchemaContext(outerSchemaContext);
```

### Complete Minimal Example

The following example shows the smallest complete setup pattern used by the codec modules.
It loads an outer schema, loads an embedded payload schema, validates both, and prepares one reusable `AnydataValidationOptions` instance.

```java
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.data.api.codec.AnydataValidationOptions;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

public class AnydataOptionsExample {
    public static void main(String[] args) throws Exception {
        YangSchemaContext outerSchemaContext = YangYinParser.parse("src/test/resources/anydata-validation/outer/yang");
        YangSchemaContext payloadSchemaContext = YangYinParser.parse("src/test/resources/anydata-validation/payload/yang");

        if (!outerSchemaContext.validate().isOk() || !payloadSchemaContext.validate().isOk()) {
            throw new IllegalStateException("schema validation failed");
        }

        AnydataValidationOptions options = new AnydataValidationOptions()
                .registerSchemaContext(
                        new QName("urn:test:outer-anydata", "payload-holder"),
                        payloadSchemaContext)
                .addRule(
                        request -> request != null
                                && request.getSourcePath() != null
                                && request.getSourcePath().contains("payload-holder"),
                        payloadSchemaContext)
                .defaultSchemaContext(outerSchemaContext);

        System.out.println("Anydata validation options prepared: " + options);
    }
}
```

Expected test YANG files:

```yang
module outer-anydata {
  yang-version 1.1;
  namespace "urn:test:outer-anydata";
  prefix outer;

  container anydata-wrapper {
    anydata payload-holder;
  }
}
```

```yang
module payload-anydata {
  yang-version 1.1;
  namespace "urn:test:payload-anydata";
  prefix payload;

  container payload-root {
    leaf value {
      type string;
    }
  }
}
```

### Expected Behavior Without a Matching Context

By default, if no payload schema matches, codecs parse non-empty `anydata` with the enclosing document schema
context, preserving the previous behavior. Nodes unknown to that schema cannot be interpreted and are not preserved
as opaque content. To require an explicit match, use `new AnydataValidationOptions().requirePayloadSchema(true)`.
In strict mode, a missing match creates the outer `anydata` node without a payload value and records an
`operation-failed` error; re-serializing that node does not recover the original payload. A configured payload
schema always takes precedence over the enclosing document schema.

After successful schema-aware deserialization, validating the enclosing document also validates the nested payload
document. Standard Yangkit validation records for `mandatory`, `must`, cardinality, type, and `leafref`
constraints are returned with paths rooted beneath the enclosing `anydata` node.
Validation of `unique` constraints on payload lists without schema paths requires a separate fix.

Opaque libyang-style preservation and `anyxml` validation are not provided by this API.

### Anydata Content Shapes

| Format | Accepted empty/structured form | Rejected primitive forms |
|---|---|---|
| JSON | object, including `{}` | string, number, boolean, `null`, array |
| XML | child elements or an empty element | non-whitespace text-only content |
| CBOR | map, including an empty map | text string, integer/number, boolean, null, array |
| Protocol Buffers | wrapper `value` containing a JSON object or an empty string | wrapper `value` containing JSON string, number, boolean, null, or array |

Primitive `anydata` values produce `ErrorTag.BAD_ELEMENT` records. RFC 7951 section 5.5 encodes JSON `anydata`
like a container (a name/object pair); this is a behavior change from accepting primitive input in earlier versions.

## Related Codec Modules

- `../yangkit-data-xml-codec/README.md`
- `../yangkit-data-json-codec/README.md`
- `../yangkit-data-cbor-codec/README.md`
- `../yangkit-data-proto-codec/README.md`

## Documentation

[Build and read the API documentation](../docs/DEVELOPER_GUIDE.md#api-documentation)
