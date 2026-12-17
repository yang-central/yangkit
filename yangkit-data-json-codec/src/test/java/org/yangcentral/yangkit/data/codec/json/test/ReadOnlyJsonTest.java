package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.Container;
import org.yangcentral.yangkit.model.api.stmt.Leaf;
import org.yangcentral.yangkit.parser.YangSourceRepository;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class ReadOnlyJsonTest {
    @Test
    void concurrentDocumentsUseLocalReferencesAndExpressions() throws Exception {
        String yang = "module sites {yang-version 1.1; namespace 'urn:sites'; prefix s;"
                + "grouping g {leaf id {type string;} leaf ref {type leafref {path '../id';}}"
                + "leaf-list tags {type string;} leaf count {type uint8; must '. > 0';}"
                + "leaf extra {type string;when \"../count = 1 or ../count = 2\";}}"
                + "container a {uses g;} container b {uses g {refine count {must '. > 1';}}}}";
        YangSchemaContext schema = YangYinParser.compileReadOnly(new ByteArrayInputStream(
                yang.getBytes(StandardCharsets.UTF_8)), "sites.yang");
        checkDocuments(schema);
        YangSourceRepository repo = new YangSourceRepository(1, 1 << 20);
        YangSchemaContext first = YangYinParser.compileReadOnly(new ByteArrayInputStream(
                yang.getBytes(StandardCharsets.UTF_8)), "first.yang", repo);
        YangSchemaContext second = YangYinParser.compileReadOnly(new ByteArrayInputStream(
                yang.getBytes(StandardCharsets.UTF_8)), "second.yang", repo);
        assertEquals(1, repo.stats().hits);
        repo.clear();
        checkDocuments(first, second);
    }

    private static void checkDocuments(YangSchemaContext... contexts) throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        String json = "{'ietf-restconf:data':{'sites:a':{'id':'a','ref':'a','tags':['x','y'],'count':1,'extra':'ok'},"
                + "'sites:b':{'id':'b','ref':'b','count':2}}}";
        String[] inputs = {json, json.replace("'ref':'b'", "'ref':'a'"),
                json.replace("'count':2", "'count':1"), json.replace("'count':1", "'count':3")};
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            List<Future<Boolean>> results = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                YangSchemaContext schema = contexts[(i + i / inputs.length) % contexts.length];
                String payload = inputs[i % inputs.length].replace('\'', '"');
                results.add(pool.submit(() -> {
                    YangDataDocumentJsonCodec codec = new YangDataDocumentJsonCodec(schema);
                    JsonNode input = mapper.readTree(payload);
                    ValidatorResultBuilder errors = new ValidatorResultBuilder();
                    YangDataDocument doc = codec.deserialize(input, errors);
                    assertTrue(errors.build().isOk(), errors.build().toString());
                    if (!doc.validate().isOk()) return false;
                    assertEquals(input, mapper.readTree(codec.serialize(doc).toString()));
                    return true;
                }));
            }
            for (int i = 0; i < results.size(); i++) {
                assertEquals(i % inputs.length == 0, results.get(i).get(10, TimeUnit.SECONDS), "input " + i);
            }
        } finally {
            pool.shutdownNow();
        }
    }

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

    private static List<String> urlFields(YangSchemaContext schema) {
        List<String> fields = new ArrayList<>();
        schema.getDataNodeChildren().forEach(site -> {
            Container request = (Container) ((Container) site).getDataNodeChildren().get(0);
            Leaf url = (Leaf) request.getDataNodeChildren().get(0);
            assertSame(url, schema.getSchemaNode(url.getSchemaPath()).get());
            assertSame(request, url.getParentSchemaNode());
            fields.add(site.getArgStr() + "/" + request.getArgStr() + "/" + url.getArgStr()
                    + " " + url.getType().getArgStr() + " " + url.getDescription().getArgStr()
                    + " required=" + url.isMandatory());
        });
        return fields;
    }

    @Test
    void refinedFormRetainsBothValuesAndReportsOnlyTheRequiredMount() throws Exception {
        String yang = "module sites {yang-version 1.1;namespace 'urn:sites';prefix s;"
                + "grouping adapter {container request {leaf url {type string; description 'Request URL';}"
                + "leaf enabled {type boolean;}}} container a {uses adapter;} "
                + "container b {uses adapter {refine request/url {mandatory true;}}}}";
        YangSourceRepository repo = new YangSourceRepository(2, 1 << 20);
        YangSchemaContext legacy = YangYinParser.parse(new ByteArrayInputStream(yang.getBytes(StandardCharsets.UTF_8)),
                "input.yang", null);
        assertTrue(legacy.validate().isOk());
        ObjectMapper mapper = new ObjectMapper();
        JsonNode payload = mapper.readTree(("{'ietf-restconf:data':{"
                + "'sites:a':{'request':{'url':'first','enabled':true}},"
                + "'sites:b':{'request':{'url':'second','enabled':false}}}}").replace('\'', '"'));
        List<String> expected = Arrays.asList("a/request/url string Request URL required=false",
                "b/request/url string Request URL required=true");
        for (YangSchemaContext schema : Arrays.asList(legacy,
                YangYinParser.compileReadOnly(Collections.singletonMap("cold.yang", yang), repo),
                YangYinParser.compileReadOnly(Collections.singletonMap("warm.yang", yang), repo))) {
            assertEquals(expected, urlFields(schema));
            YangDataDocumentJsonCodec codec = new YangDataDocumentJsonCodec(schema);
            ValidatorResultBuilder errors = new ValidatorResultBuilder();
            YangDataDocument document = codec.deserialize(payload.deepCopy(), errors);
            assertTrue(errors.build().isOk());
            assertTrue(document.validate().isOk());
            JsonNode saved = codec.serialize(document);
            assertEquals(payload, saved);
            YangDataDocument reopened = codec.deserialize(saved, new ValidatorResultBuilder());
            assertTrue(reopened.validate().isOk());
            assertEquals(payload, codec.serialize(reopened));
            assertEquals(expected, urlFields(schema));
            for (String site : new String[]{"a", "b"}) {
                JsonNode edited = payload.deepCopy();
                ((ObjectNode) edited.at("/ietf-restconf:data/sites:" + site
                        + "/request")).remove("url");
                ValidatorResultBuilder editErrors = new ValidatorResultBuilder();
                YangDataDocument change = codec.deserialize(edited, editErrors);
                assertTrue(editErrors.build().isOk());
                ValidatorResult result = change.validate();
                if ("a".equals(site)) {
                    assertTrue(result.isOk());
                } else {
                    assertFalse(result.isOk());
                    assertTrue(result.getRecords().stream().allMatch(record ->
                            String.valueOf(record.getErrorPath()).contains(":b/")), result.toString());
                }
            }
            assertEquals(payload, codec.serialize(reopened));
        }
        assertEquals(1, repo.stats().grammarHits);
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
