package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class JsonDataRootTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DEVICE = "{\"network:device\":{\"interface\":[{\"name\":\"eth0\"},"
            + "{\"name\":\"eth1\"}],\"connection\":{\"source\":\"eth0\",\"destination\":\"eth1\"}}}";
    private static YangSchemaContext context;

    @BeforeAll
    static void setUp() throws Exception {
        String model = "module network { yang-version 1.1; namespace 'urn:network'; prefix n;"
                + " container device { list interface { key name; leaf name { type string; } }"
                + "   container connection {"
                + "     leaf source { type leafref { path '/n:device/n:interface/n:name'; } }"
                + "     leaf destination { type leafref { path '/n:device/n:interface/n:name'; } }"
                + "   } }"
                + " list link { key id; leaf id { type string; } } leaf site { type string; } }";
        context = YangYinParser.parse(new ByteArrayInputStream(model.getBytes(StandardCharsets.UTF_8)),
                "network.yang", null);
        ValidatorResult result = context.validate();
        assertTrue(result.isOk(), result::toString);
    }

    private YangDataDocument parse(JsonNode input) {
        ValidatorResultBuilder errors = new ValidatorResultBuilder();
        YangDataDocument doc = new YangDataDocumentJsonCodec(context).deserialize(input, errors);
        assertTrue(errors.build().isOk(), () -> errors.build().toString());
        assertNotNull(doc);
        return doc;
    }

    @Test
    void bareAndWrappedDeviceResolveAbsoluteLeafrefs() throws Exception {
        JsonNode wrapped = MAPPER.readTree("{\"ietf-restconf:data\":" + DEVICE + "}");
        YangDataDocumentJsonCodec codec = new YangDataDocumentJsonCodec(context);
        for (JsonNode input : new JsonNode[]{MAPPER.readTree(DEVICE), wrapped}) {
            YangDataDocument doc = parse(input);
            ValidatorResult result = doc.validate();
            assertTrue(result.isOk(), result::toString);
            assertEquals(1, doc.getDataChildren("device").size());
            assertEquals(wrapped, codec.serialize(doc));
            assertTrue(parse(codec.serialize(doc)).validate().isOk());
        }
    }

    @Test
    void missingTargetIsStillReportedUnderDevice() throws Exception {
        JsonNode input = MAPPER.readTree(DEVICE.replace("\"destination\":\"eth1\"", "\"destination\":\"eth9\""));
        ValidatorResult result = parse(input).validate();
        assertFalse(result.isOk());
        assertEquals(1, result.getRecords().size(), result::toString);
        assertEquals("/n:device/n:connection/n:destination", result.getRecords().get(0).getErrorPath().toString());
    }

    @Test
    void bareListAndLeafKeepTheirValues() throws Exception {
        for (String json : new String[]{"{\"network:link\":[{\"id\":\"a\"}]}", "{\"network:site\":\"hq\"}"}) {
            JsonNode input = MAPPER.readTree(json);
            YangDataDocument doc = parse(input);
            assertEquals(input, new YangDataDocumentJsonCodec(context).serialize(doc).get("ietf-restconf:data"));
        }
    }
}
