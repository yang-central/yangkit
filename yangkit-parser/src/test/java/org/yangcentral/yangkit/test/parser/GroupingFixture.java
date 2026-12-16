package org.yangcentral.yangkit.test.parser;

import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/** Synthetic two-module fixture. Each mount contributes 155 data nodes and 15 uses. */
final class GroupingFixture {
    static final String NS = "urn:example:sites";

    private GroupingFixture() {}

    static YangSchemaContext load(int sites, int mounts) throws Exception {
        return load(sites, mounts, false);
    }

    static Map<String, String> sources(int sites, int mounts) {
        if (mounts < 0 || mounts > sites) {
            throw new IllegalArgumentException("Expected 0 <= mounts <= sites");
        }
        StringBuilder definitions = new StringBuilder(
                "module definitions { yang-version 1.1; namespace 'urn:example:definitions'; prefix d;\n"
                + "extension lang { argument language; } extension text { argument label; }\n"
                + "grouping script { leaf timeout { type uint32; default 30; } }\n"
                + "grouping operation { container request {\n"
                + "leaf method { type enumeration { enum get; enum post; } default get; }\n"
                + "leaf body { when \"../method = 'post'\"; type string; }\n"
                + "container before { uses script; } container after { uses script; }\n");
        for (int i = 0; i < 29; i++) {
            definitions.append("leaf field-").append(i).append(" { type string; description 'Parameter'; ")
                    .append("d:lang zh { d:text '参数'; } }\n");
        }
        definitions.append("} }\n")
                .append("grouping attributes { leaf id { type string; } leaf mode { type string; } }\n")
                .append("grouping common { uses attributes; leaf label { type string; } ")
                .append("leaf target { type string; } leaf enabled { type boolean; } leaf url { type string; } }\n")
                .append("grouping adapter { list entry { key id; unique mode; uses common;\n");
        for (String name : new String[]{"create", "update", "delete", "get"}) {
            definitions.append("container ").append(name).append(" { uses operation; }\n");
        }
        definitions.append("} } }");
        StringBuilder service = new StringBuilder("module sites { yang-version 1.1; namespace '")
                .append(NS).append("'; prefix s; import definitions { prefix d; }\n");
        for (int i = 0; i < sites; i++) {
            service.append("container site-").append(i).append(i < mounts ? " { uses d:adapter; }\n" : " {}\n");
        }
        service.append("}");
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("definitions.yang", definitions.toString());
        sources.put("sites.yang", service.toString());
        return sources;
    }

    static YangSchemaContext load(int sites, int mounts, boolean readOnly) throws Exception {
        Map<String, String> input = sources(sites, mounts);
        if (readOnly) return YangYinParser.compileReadOnly(input);
        YangSchemaContext context = parse("definitions", input.get("definitions.yang"), null);
        parse("sites", input.get("sites.yang"), context);
        ValidatorResult result = context.validate();
        if (!result.isOk()) {
            throw new AssertionError(result.toString());
        }
        return context;
    }

    // Single-level subset for an apples-to-apples M1 comparison. 1 container + 154 leaves.
    static YangSchemaContext flat(int sites, int mounts, boolean readOnly) throws Exception {
        if (mounts < 0 || mounts > sites) {
            throw new IllegalArgumentException("Expected 0 <= mounts <= sites");
        }
        StringBuilder source = new StringBuilder("module sites { yang-version 1.1; namespace '")
                .append(NS).append("'; prefix s; grouping adapter { container request {\n");
        for (int i = 0; i < 154; i++) {
            source.append("leaf field-").append(i)
                    .append(" { type string; description 'Parameter'; default example; }\n");
        }
        source.append("} }\n");
        for (int i = 0; i < sites; i++) {
            source.append("container site-").append(i).append(i < mounts ? " { uses adapter; }\n" : " {}\n");
        }
        source.append("}");
        if (readOnly) {
            return YangYinParser.compileReadOnly(new ByteArrayInputStream(
                    source.toString().getBytes(StandardCharsets.UTF_8)), "sites.yang");
        }
        YangSchemaContext schema = parse("sites", source.toString(), null);
        ValidatorResult result = schema.validate();
        if (!result.isOk()) throw new AssertionError(result.toString());
        return schema;
    }

    static YangSchemaContext parse(String name, String source, YangSchemaContext context) throws Exception {
        return YangYinParser.parse(new ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8)),
                name + ".yang", context);
    }
}
