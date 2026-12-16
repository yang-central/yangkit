package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecord;
import org.yangcentral.yangkit.model.api.restriction.*;
import org.yangcentral.yangkit.model.api.schema.SchemaCompilationException;
import org.yangcentral.yangkit.model.api.schema.SchemaTreeType;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.math.BigInteger;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.yangcentral.yangkit.test.parser.ReadOnlySchemaTest.*;

class MountedSchemaTest {
    private static DataNode child(SchemaNodeContainer parent, String name) {
        DataNode child = parent.getDataNodeChild(new QName("urn:sites", name));
        assertNotNull(child, name);
        return child;
    }

    @Test
    void externalReferenceAndRefinedMustBindAtEachMount() throws Exception {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("sites.yang", "module sites {yang-version 1.1; namespace 'urn:sites';prefix s;"
                + "import definitions {prefix def;} container a {uses def:g;}"
                + "container b {uses def:g {refine count {must '. > 1';}}}}");
        sources.put("definitions.yang", "module definitions {yang-version 1.1;namespace 'urn:defs';prefix d;"
                + "leaf id {type string;} grouping g {leaf ref {type leafref {path '/d:id';}}"
                + "leaf count {type uint8;must '. < 20';}}}");
        YangSchemaContext schema = YangYinParser.compileReadOnly(sources);
        DataNode external = schema.getDataNodeChild(new QName("urn:defs", "id"));
        assertNotNull(external);
        for (String name : Arrays.asList("a", "b")) {
            Container site = (Container) child(schema, name);
            Leaf ref = (Leaf) child(site, "ref");
            assertSame(external, ((LeafRef) ref.getType().getRestriction()).getReferencedNode());
            Leaf count = (Leaf) child(site, "count");
            assertEquals(name.equals("a") ? 1 : 2, count.getMusts().size());
            assertEquals(". < 20", count.getMust(0).getArgStr());
            if (name.equals("b")) {
                assertSame(count, count.getMust(1).getParentStatement());
                assertEquals("sites", count.getMust(1).getContext().getCurModule().getArgStr());
            }
        }
    }

    @Test
    void refinedConfigIsInheritedBeforeListValidation() throws Exception {
        YangSchemaContext schema = compile("grouping g {container state {list entry {leaf value {type string;}}}}"
                + "container a {uses g {refine state {config false;}}}");
        Container state = (Container) child((Container) child(schema, "a"), "state");
        YangList list = (YangList) child(state, "entry");
        assertNull(list.getKey());
        assertFalse(child(list, "value").isConfig());
    }

    @Test
    void shortAndExplicitCasesKeepPathsAndFlattenData() throws Exception {
        YangSchemaContext schema = compile("grouping g {choice transport {default raw;leaf raw {type string;}"
                + "case advanced {container settings {leaf timeout {type uint32;}}}}}"
                + "container a {uses g;} container b {uses g;}"
                + "augment /s:a/s:transport {leaf local {type string;}}");
        for (String name : Arrays.asList("a", "b")) {
            Container site = (Container) child(schema, name);
            DataNode raw = child(site, "raw");
            Case shortCase = (Case) raw.getParentSchemaNode();
            Choice choice = shortCase.getParent();
            assertTrue(shortCase.isShortCase());
            assertSame(shortCase, choice.getDefaultCase());
            assertSame(raw, schema.getSchemaNode(raw.getSchemaPath()).get());
            assertSame(site, raw.getClosestAncestorNode());
            assertSame(raw, site.getTreeNodeChild(raw.getIdentifier()));
            assertFalse(((Case) child(site, "settings").getParentSchemaNode()).isShortCase());
            assertEquals(name.equals("a") ? 3 : 2, site.getDataNodeChildren().size());
            assertEquals(site.getDataNodeChildren().size(), choice.getCases().size());
        }
    }

    @Test
    void refineAndLocalAugmentChangeOnlyOneMount() throws Exception {
        YangSchemaContext schema = compile("grouping g {container request {leaf url {type string;}}}"
                + "container a {uses g;} container b {uses g {refine request/url {mandatory true; description required;}"
                + "augment request {leaf method {type string;}}}}");
        Container a = (Container) child((Container) child(schema, "a"), "request");
        Container b = (Container) child((Container) child(schema, "b"), "request");
        Leaf x = (Leaf) child(a, "url");
        Leaf y = (Leaf) child(b, "url");
        assertSame(x.clonedBy(), y.clonedBy());
        assertFalse(x.isMandatory());
        assertTrue(y.isMandatory());
        assertSame(y, b.getMandatoryDescendant());
        assertNull(x.getDescription());
        assertEquals("required", y.getDescription().getArgStr());
        assertSame(y, ((Uses) b.getParentSchemaNode()).getRefines().get(0).getTarget());
        assertEquals(1, a.getDataNodeChildren().size());
        assertEquals(2, b.getDataNodeChildren().size());
        assertSame(b, child(b, "method").getClosestAncestorNode());
        assertSame(b, ((Augment) child(b, "method").getParentSchemaNode()).getTarget());
    }

    @Test
    void crossModuleAugmentAndDeviationsKeepSourceAndTargetSeparate() throws Exception {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("sites.yang", "module sites {yang-version 1.1;namespace 'urn:sites';prefix s;"
                + "grouping g {container c {leaf x {type string;default foo;} leaf z {type string;}}}"
                + "container a {uses g;} container b {uses g;}}");
        sources.put("delta.yang", "module delta {yang-version 1.1;namespace 'urn:delta';prefix d;"
                + "import sites {prefix st;} augment /st:a/st:c {leaf y {type string;}}"
                + "deviation /st:b/st:c/st:x {deviate delete {default foo;}}"
                + "deviation /st:b/st:c/st:z {deviate not-supported;}}");
        YangSchemaContext schema = YangYinParser.compileReadOnly(sources);
        Container a = (Container) child((Container) child(schema, "a"), "c");
        Container b = (Container) child((Container) child(schema, "b"), "c");
        Module delta = schema.getLatestModule("delta").get();
        assertSame(a, delta.getAugments().get(0).getTarget());
        DataNode y = a.getDataNodeChild(new QName("urn:delta", "y"));
        assertEquals("delta:y", y.getJsonIdentifier());
        assertSame(y, schema.getSchemaNode(y.getSchemaPath()).get());
        assertSame(a, y.getClosestAncestorNode());
        assertNull(b.getDataNodeChild(y.getIdentifier()));
        assertFalse(a.getEffectiveSchemaNodeChildren().contains(y));
        assertTrue(a.getEffectiveSchemaNodeChildren(true).contains(y));
        assertEquals("foo", ((Leaf) child(a, "x")).getDefault().getValue());
        assertNull(((Leaf) child(b, "x")).getDefault());
        assertTrue(child(b, "x").isDeviated());
        assertFalse(child(b, "z").isActive());
        assertTrue(child(a, "z").isActive());
        assertSame(child(b, "x"), delta.getDeviations().get(0).getTarget());
        assertEquals(1, b.getEffectiveSchemaNodeChildren().size());
    }

    @Test
    void derivedAndUnionLeafrefsBindToTheCurrentSite() throws Exception {
        YangSchemaContext schema = compile("typedef ref {type leafref {path '../id';}}"
                + "typedef mixed {type union {type ref;type uint32;}}"
                + "grouping g {leaf id {type string;} leaf direct {type leafref {path '../id';}}"
                + "leaf derived {type ref;} leaf m {type mixed;} leaf-list links {type ref;}}"
                + "container a {uses g;} container b {uses g;}");
        for (String name : Arrays.asList("a", "b")) {
            Container site = (Container) child(schema, name);
            for (String item : Arrays.asList("direct", "derived", "m", "links")) {
                Type type = ((TypedDataNode) child(site, item)).getType();
                if (type.getRestriction() instanceof Union) {
                    type = ((Union) type.getRestriction()).getActualTypes().get(0);
                }
                LeafRef ref = (LeafRef) type.getRestriction();
                assertSame(child(site, "id"), ref.getReferencedNode());
                assertThrows(UnsupportedOperationException.class, () -> ref.setReferencedNode(null));
            }
        }
    }

    @Test
    void inheritedUnitsDefaultsAndRestrictions() throws Exception {
        YangSchemaContext schema = compile("typedef port {type uint16 {range '1..100 | 443';} units number; default 80;}"
                + "typedef label {type string {length '1..6';pattern '[a-z]+';}}"
                + "leaf p {type port;} leaf n {type label;} leaf-list tags {type string;default foo;default bar;}"
                + "leaf large {type uint64;default 18446744073709551615;}");
        Leaf p = (Leaf) child(schema, "p");
        assertEquals(80, p.getEffectiveDefault().getValue());
        assertSame(p, p.getEffectiveDefault().getParentStatement());
        assertTrue(p.getEffectiveSubStatements().stream().anyMatch(Units.class::isInstance));
        UInt16 port = (UInt16) p.getType().getRestriction();
        assertFalse(port.evaluate(101));
        assertTrue(port.evaluate(443));
        assertEquals(2, port.getEffectiveRange().getSections().size());
        YangString label = (YangString) ((Leaf) child(schema, "n")).getType().getRestriction();
        assertFalse(label.evaluate("AA"));
        assertFalse(label.evaluate("toolong"));
        assertTrue(label.evaluate("abc"));
        assertEquals(2, ((LeafList) child(schema, "tags")).getEffectiveDefaults().size());
        assertEquals(new BigInteger("18446744073709551615"), ((Leaf) child(schema, "large")).getDefault().getValue());
    }

    @Test
    void nestedOperationsHaveSeparateTreesAndNoDataNodeEntries() throws Exception {
        YangSchemaContext schema = compile("grouping g {leaf x {type string;}"
                + "action run {input {leaf id {type string;}} output {leaf result {type boolean;}}}"
                + "notification done {leaf id {type string;}}}"
                + "container a {uses g;} container b {uses g;} rpc check;");
        assertNotNull(schema.getModules().get(0).getRpc("check").getOutput());
        assertEquals(2, schema.getDataNodeChildren().size());
        for (String site : Arrays.asList("a", "b")) {
            Container c = (Container) child(schema, site);
            assertEquals(1, c.getDataNodeChildren().size());
            Action action = (Action) c.getTreeNodeChild(new QName("urn:sites", "run"));
            Notification event = (Notification) c.getTreeNodeChild(new QName("urn:sites", "done"));
            assertSame(c, action.getClosestAncestorNode());
            assertSame(c, event.getClosestAncestorNode());
            assertFalse(child(action.getInput(), "id").isConfig());
            assertEquals(SchemaTreeType.INPUTTREE, child(action.getInput(), "id").getSchemaTreeType());
            assertEquals(SchemaTreeType.OUTPUTTREE, child(action.getOutput(), "result").getSchemaTreeType());
            assertEquals(SchemaTreeType.NOTIFICATIONTREE, child(event, "id").getSchemaTreeType());
            assertNotSame(child(event, "id"), child(action.getInput(), "id"));
        }
    }

    @Test
    void errorsAreReportedBeforePublication() {
        for (String body : Arrays.asList(
                "leaf a {type leafref {path '../b';}} leaf b {type leafref {path '../a';}}",
                "leaf a {type leafref {path '../missing';}}",
                "leaf x {type uint8 {range '1..4';}default 5;}",
                "leaf-list x {type uint8;default 300;}",
                "leaf-list x {type uint8;max-elements 0;}",
                "leaf x {type union;}",
                "leaf x {type string {length '5..1';}}",
                "leaf x {type uint8 {range '1..300';}}",
                "typedef t {type uint8 {range '1..4 | 8';}} leaf x {type t {range '1..8';}}",
                "grouping g {leaf x {type string;}} container a {uses g {refine missing {mandatory true;}}}",
                "grouping g {leaf x {type string;default foo;}} container a {uses g {refine x {mandatory true;}}}",
                "container x; augment /s:missing {leaf id {type string;}}",
                "container x {leaf id {type string;}} augment /s:x {leaf id {type string;}}")) {
            assertThrows(SchemaCompilationException.class, () -> compile(body), body);
        }
    }

    private static int schemaCount(SchemaNodeContainer parent) {
        int count = 0;
        for (SchemaNode node : parent.getSchemaNodeChildren()) {
            count++;
            if (node instanceof SchemaNodeContainer) count += schemaCount((SchemaNodeContainer) node);
        }
        return count;
    }

    @Test
    @EnabledIfSystemProperty(named = "schema.archive", matches = ".+")
    void archiveMatchesInEnumerationOrder() throws Exception {
        YangSchemaContext original = ArchiveFixture.load(false);
        YangSchemaContext compiled = ArchiveFixture.load(true);
        assertEquals(schemaCount(original), schemaCount(compiled));
        List<String> expected = snapshot(original);
        List<String> actual = snapshot(compiled);
        assertEquals(expected.size(), actual.size());
        for (int i = 0; i < expected.size(); i++) {
            assertTrue(expected.get(i).equals(actual.get(i)), "UI field mismatch at index " + i);
        }
        List<? extends ValidatorRecord<?, ?>> before = original.validate().getRecords();
        List<? extends ValidatorRecord<?, ?>> after = compiled.validate().getRecords();
        if (before == null) before = Collections.emptyList();
        if (after == null) after = Collections.emptyList();
        assertEquals(before.size(), after.size());
        for (int i = 0; i < before.size(); i++) {
            assertTrue(sameDiagnostic(before.get(i), after.get(i)), "Schema diagnostic mismatch at index " + i);
        }
    }

    private static boolean sameDiagnostic(ValidatorRecord<?, ?> expected, ValidatorRecord<?, ?> actual) {
        if (expected.getSeverity() != actual.getSeverity() || expected.getErrorTag() != actual.getErrorTag()
                || !Objects.equals(expected.getErrorAppTag(), actual.getErrorAppTag())
                || !Objects.equals(expected.getErrorMsg().getMessage(), actual.getErrorMsg().getMessage())) {
            return false;
        }
        if (String.valueOf(expected.getErrorPath()).equals(String.valueOf(actual.getErrorPath()))) return true;
        // A legacy clone can have only "module@revision" and no line. The view
        // must identify the corresponding declaration file with a real location.
        Position old = (Position) expected.getErrorPath();
        Position current = (Position) actual.getErrorPath();
        return old.getLocation().getLocation().toString().trim().isEmpty()
                && !current.getLocation().getLocation().toString().trim().isEmpty()
                && ("/" + current.getSource()).endsWith("/" + old.getSource() + ".yang");
    }
}
