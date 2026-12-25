package org.yangcentral.yangkit.data.codec.xml.test;

import org.dom4j.DocumentHelper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.xml.YangDataDocumentXmlCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class ConditionalMandatoryTest {
    private static YangSchemaContext context;

    @BeforeAll
    static void setUp() throws Exception {
        String model = "module routes { yang-version 1.1; namespace 'urn:routes'; prefix r;"
                + " grouping rules { container conditions { when \"../mode and ../mode != 'null'\";"
                + "   list condition { key 'mask'; min-elements 1; max-elements 4;"
                + "     leaf mask { type uint32; } } } }"
                + " grouping extra { container nested {"
                + "   leaf required { when \"../../mode = 'extended'\"; type string; mandatory true; }"
                + "   leaf other { when \"../../mode = 'other'\"; type string; mandatory true; } } }"
                + " list route { key 'name'; leaf name { type string; } leaf mode { type string; }"
                + "   uses rules;"
                + "   uses extra { when \"mode != 'disabled'\"; }"
                + "   container options { presence 'enabled'; leaf flag { type string; mandatory true; } }"
                + "   choice protocol { case custom { leaf id { type string; mandatory true; } } }"
                + " } }";
        context = YangYinParser.parse(new ByteArrayInputStream(model.getBytes(StandardCharsets.UTF_8)),
                "routes.yang", null);
        ValidatorResult result = context.validate();
        assertTrue(result.isOk(), result::toString);
    }

    private YangDataDocument parse(String content) throws Exception {
        String xml = "<data><route xmlns='urn:routes'><name>one</name>" + content + "</route></data>";
        ValidatorResultBuilder errors = new ValidatorResultBuilder();
        YangDataDocument doc = new YangDataDocumentXmlCodec(context)
                .deserialize(DocumentHelper.parseText(xml), errors);
        assertTrue(errors.build().isOk(), () -> errors.build().toString());
        return doc;
    }

    private void assertMissing(String content) throws Exception {
        ValidatorResult result = parse(content).validate();
        assertFalse(result.isOk());
        assertEquals(1, result.getRecords().size(), result::toString);
        assertEquals(ErrorTag.DATA_MISSING, result.getRecords().get(0).getErrorTag());
    }

    @Test
    void inactiveConditionsDoNotRequireTheGrouping() throws Exception {
        YangDataDocument doc = parse("");
        YangDataDocumentXmlCodec codec = new YangDataDocumentXmlCodec(context);
        String before = codec.serialize(doc).asXML();
        ValidatorResult result = doc.validate();
        assertTrue(result.isOk(), result::toString);
        assertTrue(doc.validate().isOk());
        assertEquals(before, codec.serialize(doc).asXML());
        assertTrue(parse("<mode>null</mode>").validate().isOk());
    }

    @Test
    void activeConditionsRequireAnEntryEvenWhenContainerIsAbsent() throws Exception {
        assertMissing("<mode>ipv4</mode>");
        assertMissing("<mode>ipv4</mode><conditions/>");
        assertTrue(parse("<mode>ipv4</mode><conditions><condition><mask>24</mask>"
                + "</condition></conditions>").validate().isOk());
    }

    @Test
    void explicitPresenceStillRequiresMandatoryChildren() throws Exception {
        assertMissing("<options/>");
    }

    @Test
    void guardedSiblingsUseTheCorrectParentAndCanIndependentlyRequireData() throws Exception {
        String conditions = "<conditions><condition><mask>24</mask></condition></conditions>";
        assertMissing("<mode>extended</mode>" + conditions);
        assertMissing("<mode>other</mode>" + conditions);
        assertTrue(parse("<mode>other</mode>" + conditions + "<nested><other>x</other></nested>")
                .validate().isOk());
    }

    @Test
    void partialSelectionExcludesConditions() throws Exception {
        YangDataDocument doc = parse("<mode>ipv4</mode>");
        doc.setPartialDataFilter("/r:route/r:mode");
        assertTrue(doc.validate().isOk());
        doc.setPartialDataFilter("/r:route/r:conditions");
        assertFalse(doc.validate().isOk());
    }
}
