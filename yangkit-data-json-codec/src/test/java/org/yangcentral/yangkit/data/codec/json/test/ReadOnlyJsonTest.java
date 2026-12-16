package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReadOnlyJsonTest {
    @Test
    void nestedListValuesAndWhenAreLocalToEachMount() throws Exception {
        Map<String, String> modules = new LinkedHashMap<>();
        modules.put("definitions.yang", "module definitions {yang-version 1.1; namespace 'urn:defs'; prefix d;"
                + "grouping fields {leaf id {type string;} leaf method {type enumeration {enum get; enum post;}}"
                + "leaf payload {type string;when \"../method = 'post'\";} leaf timeout {type uint32;}}"
                + "grouping adapter {list entry {key id;uses fields;}}}");
        modules.put("sites.yang", "module sites {yang-version 1.1;namespace 'urn:sites';prefix s;"
                + "import definitions {prefix d;} container a {uses d:adapter;} container b {uses d:adapter;} }");
        YangSchemaContext schema = YangYinParser.compileReadOnly(modules);
        YangDataDocumentJsonCodec codec = new YangDataDocumentJsonCodec(schema);
        ObjectMapper mapper = new ObjectMapper();
        String json = "{\"ietf-restconf:data\":{"
                + "\"sites:a\":{\"entry\":[{\"id\":\"1\",\"method\":\"post\",\"payload\":\"test\",\"timeout\":4294967295}]},"
                + "\"sites:b\":{\"entry\":[{\"id\":\"1\",\"method\":\"get\"}]}}}";
        JsonNode input = mapper.readTree(json);
        ValidatorResultBuilder errors = new ValidatorResultBuilder();
        YangDataDocument document = codec.deserialize(input, errors);
        assertTrue(errors.build().isOk(), errors.build().toString());
        assertTrue(document.validate().isOk());
        assertEquals(input, codec.serialize(document));
        JsonNode invalid = mapper.readTree(json.replace("post", "get"));
        YangDataDocument bad = codec.deserialize(invalid, new ValidatorResultBuilder());
        assertFalse(bad.validate().isOk());
        assertTrue(document.validate().isOk());
    }

    @Test
    void twoUsesKeepSeparateValuesDuringRoundTrip() throws Exception {
        String yang = "module sites { yang-version 1.1; namespace 'urn:sites'; prefix s;"
                + "grouping adapter {container request {leaf url {type string;mandatory true;}"
                + "leaf enabled {type boolean;}}} container a {uses adapter;} container b {uses adapter;} }";
        YangSchemaContext schema = YangYinParser.compileReadOnly(new ByteArrayInputStream(
                yang.getBytes(StandardCharsets.UTF_8)), "sites.yang");
        YangDataDocumentJsonCodec codec = new YangDataDocumentJsonCodec(schema);
        JsonNode input = new ObjectMapper().readTree("{\"ietf-restconf:data\":{"
                + "\"sites:a\":{\"request\":{\"url\":\"first\",\"enabled\":true}},"
                + "\"sites:b\":{\"request\":{\"url\":\"second\",\"enabled\":false}}}}");
        ValidatorResultBuilder errors = new ValidatorResultBuilder();
        YangDataDocument doc = codec.deserialize(input, errors);
        assertTrue(errors.build().isOk());
        assertTrue(doc.validate().isOk());
        assertEquals(input, codec.serialize(doc));
    }
}
