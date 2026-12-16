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

import static org.junit.jupiter.api.Assertions.*;

class ReadOnlyJsonTest {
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
