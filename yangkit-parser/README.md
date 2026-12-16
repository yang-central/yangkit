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
            <version>1.0.0</version>
        </dependency>
```
        
## How to use

### Experimental read-only compilation (M2)

On the schema-memory branch, use a single YANG file, a directory of YANG modules,
or a `Map<String, String>` from source names to YANG texts. Include all imports.
The returned schema has already been validated. Traverse it with the existing model interfaces.

```java
YangSchemaContext schema = YangYinParser.compileReadOnly(new File("models"));
List<DataNode> roots = schema.getDataNodeChildren();
```

M2 supports nested uses of module-level groupings, containers, keyed lists,
simple string, boolean, uint32 and enumeration leaves, and generic extension metadata.
A leaf's `when` may compare a sibling with a string literal.
Unsupported constructs, including registered extension handlers, raise
`SchemaCompilationException` with reason `UNSUPPORTED`. No automatic fallback occurs.
Use the existing `parse` methods for editable models and the full language.
See [section 9.6 of the design](../docs/design/schema-memory.md) for details and measurements.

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
[Javadoc](apidocs/index.html)