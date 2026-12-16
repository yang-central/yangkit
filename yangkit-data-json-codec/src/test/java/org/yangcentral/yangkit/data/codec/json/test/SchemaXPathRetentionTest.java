package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.DataNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNodeContainer;
import org.yangcentral.yangkit.parser.YangYinParser;
import org.yangcentral.yangkit.xpath.impl.YangXPathImpl;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class SchemaXPathRetentionTest {
    @Test
    void mountedMustExpressionsDoNotKeepLastDocument() throws Exception {
        String source = "module sample { yang-version 1.1; namespace 'urn:sample'; prefix s;"
                + " grouping g { leaf mode { type string; must 'string-length(.) > 0'; } }"
                + " container a { uses g; } container b { uses g; } }";
        YangSchemaContext schema = YangYinParser.parse(new ByteArrayInputStream(
                source.getBytes(StandardCharsets.UTF_8)), "sample.yang", null);
        assertTrue(schema.validate().isOk());
        ObjectMapper mapper = new ObjectMapper();
        for (String site : new String[]{"a", "b"}) {
            ObjectNode json = mapper.createObjectNode();
            json.putObject("ietf-restconf:data").putObject("sample:" + site).put("mode", site);
            ValidatorResultBuilder result = new ValidatorResultBuilder();
            YangDataDocument document = new YangDataDocumentJsonCodec(schema).deserialize(json, result);
            assertTrue(result.build().isOk());
            assertTrue(document.validate().isOk());
        }
        // Assert on the actual retention edge instead of relying on a GC request.
        for (DataNode site : schema.getDataNodeChildren()) {
            DataNode leaf = ((SchemaNodeContainer) site).getDataNodeChildren().get(0);
            YangXPathImpl xpath = (YangXPathImpl) leaf.getMust(0).getXPathExpression();
            assertNull(xpath.getContextSupport().getContextData(), site.getArgStr());
        }
    }
}
