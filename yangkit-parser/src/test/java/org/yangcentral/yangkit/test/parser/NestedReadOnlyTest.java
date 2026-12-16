package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.restriction.Enumeration;
import org.yangcentral.yangkit.model.api.restriction.UInt32;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.type.YangEnum;
import org.yangcentral.yangkit.model.impl.readonly.DeclarationContext;
import org.yangcentral.yangkit.model.impl.stmt.DefaultYangUnknown;
import org.yangcentral.yangkit.parser.YangYinParser;
import org.yangcentral.yangkit.register.YangUnknownRegister;
import org.yangcentral.yangkit.register.YangStatementRegister;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.yangcentral.yangkit.model.api.schema.SchemaCompilationException.Reason.*;
import static org.yangcentral.yangkit.test.parser.GroupingIdentityTest.child;
import static org.yangcentral.yangkit.test.parser.ReadOnlySchemaTest.*;

class NestedReadOnlyTest {
    @Test
    void compilerAndPublishedGroupingDeclarationsKeepOnlySourceUses() throws Exception {
        Map<String, String> sources = GroupingFixture.sources(3, 3);
        DeclarationContext builder = new DeclarationContext();
        GroupingFixture.parse("definitions", sources.get("definitions.yang"), builder);
        GroupingFixture.parse("sites", sources.get("sites.yang"), builder);
        YangSchemaContext schema = builder.compile();
        assertEquals(3, builder.getDataNodeChildren().size());
        assertEquals(3, checkNoExpansion(builder.getLatestModule("sites").get()));
        for (YangSchemaContext context : Arrays.asList(builder, schema)) {
            int uses = 0;
            for (Grouping group : context.getLatestModule("definitions").get().getGroupings()) {
                uses += checkNoExpansion(group);
            }
            assertEquals(8, uses);
        }
        assertEquals(3, schema.getDataNodeChildren().size());
        assertNotNull(child(schema, "site-2", "entry", "get", "request", "before", "timeout"));
    }

    private int checkNoExpansion(DataDefContainer parent) {
        int count = 0;
        for (DataDefinition node : parent.getDataDefChildren()) {
            if (node instanceof Uses) {
                assertTrue(((Uses) node).getSchemaNodeChildren().isEmpty());
                count++;
            } else if (node instanceof DataDefContainer) {
                count += checkNoExpansion((DataDefContainer) node);
            }
        }
        return count;
    }

    @Test
    void registeredExtensionIsNeverReplacedByGenericMetadata() {
        QName name = new QName("urn:sites", "m2-special");
        YangUnknownRegister registry = YangUnknownRegister.getInstance();
        assertTrue(registry.register(name, DefaultYangUnknown.class));
        try {
            assertEquals(UNSUPPORTED, assertThrows(SchemaCompilationException.class,
                    () -> compile("extension m2-special; container c {s:m2-special;}")).getReason());
        } finally {
            registry.unRegister(name);
            YangStatementRegister.getInstance().unRegister(name);
        }
    }

    @Test
    void sameUiFieldsAndIndependentBindings() throws Exception {
        int mounts = Integer.getInteger("schema.compareMounts", 2);
        int sites = mounts;
        YangSchemaContext schema = GroupingFixture.load(sites, mounts, true);
        YangSchemaContext baseline = GroupingFixture.load(sites, mounts);
        List<String> legacy = snapshot(baseline);
        List<String> shared = snapshot(schema);
        assertEquals(legacy.size(), shared.size());
        for (int i = 0; i < legacy.size(); i++) assertEquals(legacy.get(i), shared.get(i));
        Module definitions = schema.getLatestModule("definitions").get();
        for (Grouping grouping : baseline.getLatestModule("definitions").get().getGroupings()) {
            assertEquals(grouping.getReferencedBy().size(),
                    definitions.getGrouping(grouping.getArgStr()).getReferencedBy().size(), grouping.getArgStr());
        }
        Module sitesModule = schema.getLatestModule("sites").get();
        assertSame(definitions, sitesModule.getImportByPrefix("d").getImport().get());
        assertSame(definitions, schema.getModule(sitesModule.findModuleByPrefix("d").get()).get());
        assertSame(definitions, schema.resolvesImportOrder().get(0).get(0));
        assertSame(sitesModule, schema.getParseResult().get("sites.yang").get(0));
        Leaf first = null;
        for (int i = 0; i < mounts; i++) {
            String site = "site-" + i;
            YangList list = (YangList) child(schema, site, "entry");
            Container request = (Container) child(list, "create", "request");
            Leaf field = (Leaf) child(request, "field-0");
            assertSame(request, field.getParentStatement());
            assertSame(request, field.getParentSchemaNode());
            assertSame(definitions, field.getContext().getCurModule());
            assertEquals(GroupingFixture.NS, field.getContext().getNamespace().getUri().toString());
            assertEquals("sites:field-0", field.getJsonIdentifier());
            assertSame(field, schema.getSchemaNode(field.getSchemaPath()).get());
            assertTrue(field.isAncestorNode(list));
            YangUnknown lang = field.getUnknowns().get(0);
            assertSame(field, lang.getParentStatement());
            assertFalse(lang instanceof YangBuiltinStatement);
            assertSame(definitions.getExtension("lang"), lang.getExtension());
            assertEquals("language", lang.getExtension().getArgument().getArgStr());
            assertEquals("zh", field.getUnknown(lang.getYangKeyword(), "zh").getArgStr());
            assertEquals("参数", lang.getUnknowns().get(0).getArgStr());
            assertSame(lang, lang.getUnknowns().get(0).getParentStatement());
            assertSame(field.clonedBy(), lang.clonedBy().getParentStatement());
            assertThrows(UnsupportedOperationException.class, () -> lang.setExtension(null));
            assertThrows(UnsupportedOperationException.class, () -> list.getKey().removeKeyNodes());
            assertThrows(UnsupportedOperationException.class, () -> list.getUnique("mode").getUniqueNodes().clear());

            Leaf method = (Leaf) child(request, "method");
            Enumeration values = (Enumeration) method.getType().getRestriction();
            assertEquals("get", method.getDefault().getValue());
            assertEquals(1, values.getEnumActualValue("post"));
            YangEnum post = values.getEffectiveEnums().get(1);
            assertSame(method, post.getParentStatement().getParentStatement());
            Leaf timeout = (Leaf) child(request, "before", "timeout");
            assertEquals(30L, timeout.getDefault().getValue());
            assertTrue(timeout.getType().getRestriction() instanceof UInt32);
            assertSame(timeout, timeout.getDefault().getParentStatement());
            Leaf body = (Leaf) child(request, "body");
            assertSame(body, body.getWhen().getParentStatement());
            assertNotSame(body.getWhen().getXPathExpression(), body.getWhen().getXPathExpression());
            if (first != null) {
                assertSame(first.clonedBy(), field.clonedBy());
                assertNotSame(first.getParentSchemaNode(), request);
                assertFalse(first.isAncestorNode(list));
            }
            first = field;
        }
    }

    @Test
    void keysAreBoundAtTheUseSiteOnly() throws Exception {
        YangSchemaContext schema = compile("grouping fields {uses identifier; container options {leaf tag {type string;}}}"
                + "grouping identifier {leaf id {type string;}}"
                + "list entries {key id; unique options/tag; min-elements 1; max-elements 3; ordered-by user; uses fields;}"
                + "container copy {uses fields;}");
        YangList list = (YangList) schema.getDataNodeChildren().get(0);
        Leaf key = list.getKey().getkeyNodes().get(0);
        Leaf other = (Leaf) ((Container) schema.getDataNodeChildren().get(1)).getDataNodeChildren().get(0);
        assertSame(key.clonedBy(), other.clonedBy());
        assertTrue(key.isKey());
        assertFalse(other.isKey());
        assertTrue(list.isMandatory());
        assertEquals(OrderBy.USER, list.getOrderedBy().getOrderedBy());
        assertEquals(3, list.getMaxElements().getValue());
        assertSame(list, schema.getMandatoryDescendant());
        Container options = (Container) list.getDataNodeChildren().get(1);
        assertSame(list, options.getClosestAncestorNode());
        assertSame(options.getDataNodeChildren().get(0), list.getUnique("options/tag").getUniqueNodes().get(0));
    }

    @Test
    void moduleOrderAndAliasesDoNotChangeMountedNames(@TempDir Path dir) throws Exception {
        String defs = "module z {yang-version 1.1; namespace 'urn:z';prefix z;"
                + "extension hint {argument text;} grouping fields {leaf field {type string;}}}";
        String model = "module a {yang-version 1.1;namespace 'urn:a';prefix a; import z {prefix alias;}"
                + "container root {alias:hint test; uses alias:fields;}}";
        Files.write(dir.resolve("a.yang"), model.getBytes(StandardCharsets.UTF_8));
        Files.write(dir.resolve("z.yang"), defs.getBytes(StandardCharsets.UTF_8));
        YangSchemaContext schema = YangYinParser.compileReadOnly(dir.toFile());
        Container root = (Container) schema.getDataNodeChildren().get(0);
        assertEquals("a:field", root.getDataNodeChildren().get(0).getJsonIdentifier());
        assertEquals("urn:z", root.getUnknowns().get(0).getYangKeyword().getNamespace().toString());
        assertEquals("alias:hint", root.getUnknowns().get(0).getKeyword());
        assertSame(schema.getLatestModule("z").get(), root.getDataNodeChildren().get(0).getContext().getCurModule());
    }

    @Test
    void explicitAndImplicitEnumNumbersAndBounds() throws Exception {
        Leaf leaf = (Leaf) compile("leaf x {type enumeration {enum low {value -4;} enum middle; "
                + "enum high {value 8;} enum last;} default middle;}").getDataNodeChildren().get(0);
        Enumeration values = (Enumeration) leaf.getType().getRestriction();
        assertEquals(-3, values.getEnumActualValue("middle"));
        assertEquals(9, values.getHighestValue());
        assertEquals("9", values.getEnums().get(3).getEffectiveSubStatements().get(0).getArgStr());
        assertTrue(values.evaluate("low"));
        assertFalse(values.evaluate("missing"));
        assertThrows(UnsupportedOperationException.class, () -> values.getEnums().clear());
    }

    @Test
    void rejectsCyclesAndInvalidBindingsAtCompileTime() {
        for (String body : new String[]{
                "grouping a {uses b;} grouping b {uses a;} container c {uses a;}",
                "grouping a {leaf id {type string;}} grouping b {uses a;} container c {uses b;leaf id {type string;}}",
                "grouping g {list bad {key missing;leaf id {type string;}}} container c {uses g;}",
                "list a {key id;unique missing;leaf id {type string;}}",
                "list a {key id;leaf id {type string; config false;}}",
                "leaf x {type enumeration {enum a;enum b {value 0;}}}",
                "leaf x {type enumeration {enum a;} default b;}",
                "leaf x {type uint32; default 4294967296;}",
                "leaf x {type string;when \"../missing = 'yes'\";}",
                "leaf x {type string;when \"../y = 'yes'\";} leaf y {type string;when \"../x = 'yes'\";}"}) {
            assertEquals(INVALID_MODEL, assertThrows(SchemaCompilationException.class,
                    () -> compile(body), body).getReason(), body);
        }
    }
}
