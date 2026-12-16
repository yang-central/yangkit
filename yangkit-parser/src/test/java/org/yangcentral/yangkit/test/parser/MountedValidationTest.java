package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.exception.Severity;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.impl.schema.SchemaPathImpl;
import org.yangcentral.yangkit.parser.YangYinParser;
import org.yangcentral.yangkit.xpath.YangXPath;
import org.yangcentral.yangkit.xpath.impl.YangLocationPathImpl;
import org.yangcentral.yangkit.xpath.impl.YangXPathImpl;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.yangcentral.yangkit.model.api.schema.SchemaCompilationException.Reason.*;
import static org.yangcentral.yangkit.test.parser.ReadOnlySchemaTest.compile;

class MountedValidationTest {
    private static final String ID = "leaf id {type string;}";
    private static final String ACTION = "grouping g {action execute;}";
    private static final String EVENT = "grouping g {notification done;}";

    private static YangSchemaContext pair(String base, String delta) throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("base.yang", "module base {yang-version 1.1;namespace 'urn:b';prefix b;" + base + "}");
        files.put("delta.yang", "module delta {yang-version 1.1;namespace 'urn:d';prefix d;"
                + "import base {prefix b;}" + delta + "}");
        return YangYinParser.compileReadOnly(files);
    }

    private static void invalid(String body) {
        assertEquals(INVALID_MODEL, assertThrows(SchemaCompilationException.class,
                () -> compile(body), body).getReason(), body);
    }

    @Test
    void choiceAugmentRequiresExplicitCaseForUses() throws Exception {
        String prefix = "grouping g {" + ID + "} container x {choice c {leaf a {type string;}}} "
                + "augment /s:x/s:c {";
        invalid(prefix + "uses g;}");
        assertTrue(compile(prefix + "case custom {uses g;}}").validate().isOk());
    }

    @Test
    void selfPrefixedModifiersFollowTheNestedMount() throws Exception {
        String base = "grouping g {container req {leaf url {type string;}}}"
                + "grouping h {uses g {refine b:req/b:url {mandatory true;}"
                + "augment b:req {leaf extra {type string;}}}}";
        YangSchemaContext context = pair(base, "container site {uses b:h;}");
        Container site = (Container) context.getDataNodeChildren().get(0);
        Container req = (Container) site.getDataNodeChildren().get(0);
        assertTrue(req.getDataNodeChildren().get(0).isMandatory());
        assertEquals("extra", req.getDataNodeChildren().get(1).getArgStr());
        assertEquals(site.getIdentifier().getNamespace(), req.getDataNodeChildren().get(1).getIdentifier().getNamespace());
    }

    @Test
    void disabledSubtreeKeepsDeclarationReferences() throws Exception {
        YangSchemaContext schema = pair("typedef t {type string;} container x {leaf id {type union {type t;type int8;}}}",
                "deviation /b:x {deviate not-supported;}");
        Typedef type = schema.getModules().get(0).getTypedef("t");
        assertEquals(1, type.getReferencedBy().size());
        assertEquals("t", type.getReferencedBy().get(0).getArgStr());
        assertTrue(schema.validate().getRecords() == null || schema.validate().getRecords().isEmpty());
    }

    @Test
    void inspectingAndRebindingAnExpressionCannotChangeOtherMounts() throws Exception {
        YangSchemaContext schema = compile("grouping g {leaf x {type string;must '../id';}" + ID
                + "} container a {uses g;} container b {uses g;}");
        Leaf a = (Leaf) ((Container) schema.getDataNodeChildren().get(0)).getDataNodeChildren().get(0);
        Leaf b = (Leaf) ((Container) schema.getDataNodeChildren().get(1)).getDataNodeChildren().get(0);
        YangXPath first = a.getMust(0).getXPathExpression();
        YangXPath second = b.getMust(0).getXPathExpression();
        YangLocationPathImpl inspected = (YangLocationPathImpl) first.getRootExpr();
        inspected.setStrictPath(false);
        inspected.getSteps().clear();
        first.addNamespace("private", "urn:private");
        org.jaxen.SimpleVariableContext variables = new org.jaxen.SimpleVariableContext();
        variables.setVariableValue("private", "one");
        first.setVariableContext(variables);
        assertEquals("one", first.getVariableContext().getVariableValue(null, null, "private"));
        assertThrows(org.jaxen.UnresolvableException.class,
                () -> second.getVariableContext().getVariableValue(null, null, "private"));
        assertNull(second.getNamespaceContext().translateNamespacePrefixToUri("private"));
        assertTrue(((YangLocationPathImpl) second.getRootExpr()).isStrictPath());
        assertEquals(2, ((YangLocationPathImpl) a.getMust(0).getXPathExpression().getRootExpr()).getSteps().size());
        assertSame(a, ((YangXPathImpl) first).getXPathContext().getDefineNode());
        assertSame(b, ((YangXPathImpl) second).getXPathContext().getDefineNode());

        YangXPathImpl rebound = new YangXPathImpl("../id");
        assertNull(rebound.getNamespaceContext().translateNamespacePrefixToUri("s"));
        rebound.setXPathContext(second.getXPathContext());
        assertEquals("urn:sites", rebound.getNamespaceContext().translateNamespacePrefixToUri("s"));
        first.setXPathContext(second.getXPathContext());
        assertNull(first.getNamespaceContext().translateNamespacePrefixToUri("private"));
        assertSame(b, ((YangXPathImpl) first).getXPathContext().getDefineNode());
    }

    @Test
    void knownPrefixWithRemovedModuleReportsModelException() throws Exception {
        String base = "module base {yang-version 1.1;namespace 'urn:b';prefix b;" + ID + "}";
        String delta = "module delta {yang-version 1.1;namespace 'urn:d';prefix d;import base {prefix b;}}";
        YangSchemaContext schema = YangYinParser.parse(new ByteArrayInputStream(base.getBytes(StandardCharsets.UTF_8)),
                "base.yang", null);
        YangYinParser.parse(new ByteArrayInputStream(delta.getBytes(StandardCharsets.UTF_8)), "delta.yang", schema);
        assertTrue(schema.validate().isOk());
        MainModule module = (MainModule) schema.getLatestModule("delta").get();
        schema.removeModule(schema.getLatestModule("base").get().getModuleId());
        assertTrue(module.findModuleByPrefix("b").isPresent());
        assertThrows(ModelException.class, () -> SchemaPathImpl.from(module, module, "/b:id"));
    }

    @Test
    void placementChecksVirtualAndIndirectAncestors() {
        invalid(ACTION + "uses g;");
        for (String group : Arrays.asList(ACTION, EVENT)) {
            for (String site : Arrays.asList("rpc r {input {uses g;}}", "rpc r {output {uses g;}}",
                    "notification n {uses g;}", "choice c {case a {uses g;}}",
                    "list l {config false;container child {uses g;}}",
                    "container x {action a {input {uses g;}}}")) {
                invalid(group + site);
            }
        }
        invalid("grouping g {choice c {config true;" + ID + "}} container x {config false;uses g;}");
        invalid("grouping g {choice c {" + ID + "}} container x {config false;uses g {refine c {config true;}}}");
        invalid("rpc r {input {choice c {config true;" + ID + "}}}");
    }

    @Test
    void effectiveNamesShareTheDataNamespace() throws Exception {
        invalid("grouping g {choice c {case a {" + ID + "}}} container x {" + ID + "uses g;}");
        invalid("grouping g {" + ID + "} container x {choice c {case a {uses g;} case b {uses g;}}}");
        invalid("container x {" + ID + "choice c {case a {leaf z {type string;}}}}"
                + "augment /s:x/s:c/s:a {" + ID + "}");
        YangSchemaContext schema = pair("container x {" + ID + "}", "augment /b:x {" + ID + "}");
        assertEquals(2, ((Container) schema.getDataNodeChildren().get(0)).getDataNodeChildren().size());
    }

    @Test
    void propagateDisabledFlagsBeforeValidatingActiveReferences() throws Exception {
        String remove = "deviation /b:c {deviate not-supported;}";
        YangSchemaContext schema = pair("container c {leaf link {type leafref {path '../missing';}}}", remove);
        Container c = (Container) schema.getDataNodeChildren().get(0);
        assertFalse(c.isActive());
        assertFalse(c.getDataNodeChildren().get(0).isActive());
        assertTrue(schema.getEffectiveSchemaNodeChildren().isEmpty());
        for (String key : Arrays.asList("key id;", "key name;unique id;")) {
            assertThrows(SchemaCompilationException.class, () -> pair("list c {" + key + ID
                    + "leaf name {type string;}}", "deviation /b:c/b:id {deviate not-supported;}"));
        }
        assertThrows(SchemaCompilationException.class, () -> pair("choice c {default a;case a {" + ID
                + "}}", "deviation /b:c/b:a {deviate not-supported;}"));
        assertThrows(SchemaCompilationException.class, () -> pair(ID + "leaf ref {type leafref {path '../id';}}",
                "deviation /b:id {deviate not-supported;}"));
        assertFalse(pair("container c {leaf id {type string;default x;}}",
                "deviation /b:c/b:id {deviate not-supported;}").getDataNodeChildren().get(0).hasDefault());
    }

    @Test
    void replaceImplicitConfigButRejectAddAndDelete() throws Exception {
        YangSchemaContext schema = pair(ID, "deviation /b:id {deviate replace {config false;}}");
        assertFalse(schema.getDataNodeChildren().get(0).isConfig());
        assertThrows(SchemaCompilationException.class, () -> pair(ID, "deviation /b:id {deviate add {config false;}}"));
        assertThrows(SchemaCompilationException.class, () -> pair("leaf id {type string;config true;}",
                "deviation /b:id {deviate delete {config true;}}"));
    }

    @Test
    void distinguishUnsupportedNarrowingFromInvalidEnums() {
        String type = "typedef color {type enumeration {enum red;enum blue;}}";
        assertEquals(UNSUPPORTED, assertThrows(SchemaCompilationException.class,
                () -> compile(type + "leaf x {type color {enum red;}}")).getReason());
        invalid(type + "leaf x {type color {enum other;}}");
        invalid(type + "leaf x {type color {enum blue {value 0;}}}");
        invalid("leaf x {type string {enum red;}}");
    }

    @Test
    void importReferencesAreCompleteBeforePublicationAndStableOnRead() throws Exception {
        for (String delta : Arrays.asList("augment /b:c {" + ID + "}", "deviation /b:id {deviate not-supported;}",
                "leaf value {type b:t;}", "leaf ref {type leafref {path '/b:id';}}",
                "leaf flag {type boolean;when \"/b:id = 'x'\";}")) {
            YangSchemaContext schema = pair("container c;" + ID + "typedef t {type string;} leaf v {type t;}", delta);
            Import link = schema.getLatestModule("delta").get().getImports().get(0);
            assertEquals(1, link.getReferencedBy().size(), delta);
            assertTrue(schema.validate().getRecords() == null || schema.validate().getRecords().isEmpty(), delta);
            for (int i = 0; i < 3; i++) {
                for (Augment a : schema.getLatestModule("delta").get().getAugments()) a.getTargetPath();
                for (DataNode n : schema.getDataNodeChildren()) n.getEffectiveSubStatements();
                schema.validate();
            }
            assertEquals(1, link.getReferencedBy().size());
        }
        assertEquals(1, pair(ID, "").validate().getRecords().size());
    }

    @Test
    void shorthandAndWhenDiagnosticsUseRealParentsAndSourcePositions() throws Exception {
        for (String op : Arrays.asList("=", "!=")) {
            YangSchemaContext schema = compile("container c {leaf x {type string;when \"../missing " + op + " 'a'\";}}");
            assertEquals(1, schema.validate().getRecords().size());
            assertEquals(Severity.WARNING, schema.validate().getRecords().get(0).getSeverity());
        }
        YangSchemaContext schema = compile("choice c { /* before */ leaf x {type string;mandatory true;}}");
        Choice choice = (Choice) schema.getModules().get(0).getDataDefChild("c");
        DataNode x = schema.getDataNodeChildren().get(0);
        assertTrue(((Case) x.getParentStatement()).isShortCase());
        assertSame(x, choice.getSubElements().get(choice.getChildIndex(x)));
        assertNull(choice.getMandatoryDescendant());
    }
}
