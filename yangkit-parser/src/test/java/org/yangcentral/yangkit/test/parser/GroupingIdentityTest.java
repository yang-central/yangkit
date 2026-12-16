package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.restriction.LeafRef;
import org.yangcentral.yangkit.model.api.restriction.Restriction;
import org.yangcentral.yangkit.model.api.restriction.Union;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.util.ModelUtil;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class GroupingIdentityTest {
    @Test
    void repeatedMountsKeepDistinctParentsAndListBindings() throws Exception {
        checkListBindings(GroupingFixture.load(3, 2));
        checkListBindings(GroupingFixture.load(3, 2, true));
    }

    private void checkListBindings(YangSchemaContext schema) {
        YangList first = (YangList) child(schema, "site-0", "entry");
        YangList second = (YangList) child(schema, "site-1", "entry");
        assertNotSame(first, second);
        for (YangList list : new YangList[]{first, second}) {
            Leaf key = (Leaf) child(list, "id");
            assertTrue(key.isKey());
            assertSame(key, list.getKey().getkeyNodes().get(0));
            assertSame(child(list, "mode"), list.getUniques().get(0).getUniqueNodes().get(0));
            Leaf before = (Leaf) child(list, "create", "request", "before", "timeout");
            Leaf after = (Leaf) child(list, "create", "request", "after", "timeout");
            assertNotSame(before, after);
            assertSame(before, schema.getSchemaNode(before.getSchemaPath()).get());
            assertEquals("30", before.getEffectiveDefault().getArgStr());
            assertSame(list, child(list, "create").getClosestAncestorNode());
            DataNode parameter = child(list, "get", "request", "field-0");
            assertEquals("参数", parameter.getUnknowns().get(0).getUnknowns().get(0).getArgStr());
        }
        assertNotEquals(first.getSchemaPath(), second.getSchemaPath());
        assertTrue(((SchemaNodeContainer) child(schema, "site-2")).getDataNodeChildren().isEmpty());
    }

    @Test
    void emptyExtensionListsRemainLiveAndLocalToEachMount() throws Exception {
        YangSchemaContext schema = GroupingFixture.load(2, 2);
        DataNode first = child(schema, "site-0", "entry", "id");
        DataNode second = child(schema, "site-1", "entry", "id");
        YangUnknown label = child(schema, "site-0", "entry", "get", "request", "field-0")
                .getUnknowns().get(0);
        List<YangUnknown> extensions = first.getUnknowns();
        assertTrue(extensions.isEmpty());
        extensions.add(label);
        assertSame(label, first.getUnknown(label.getYangKeyword(), label.getArgStr()));
        assertTrue(second.getUnknowns().isEmpty());
        first.clear();
        assertSame(extensions, first.getUnknowns());
        assertTrue(extensions.isEmpty());
    }

    @Test
    void moduleBindingsAreLocalAndTrackDeclarationEdits() throws Exception {
        YangSchemaContext schema = GroupingFixture.load(2, 1);
        DataNode site = child(schema, "site-0");
        MainModule module = (MainModule) site.getContext().getCurModule();
        assertSame(site.getContext().getNamespace(), child(schema, "site-1").getContext().getNamespace());
        DataNode entry = child(schema, "site-0", "entry");
        Module definition = entry.getContext().getCurModule();
        assertNotSame(module, definition);
        assertEquals(GroupingFixture.NS, entry.getContext().getNamespace().getUri().toString());
        assertNotSame(ModelUtil.getNamespace(definition), entry.getContext().getNamespace());
        module.getNamespace().setArgStr("urn:example:edited");
        assertEquals("urn:example:edited", ModelUtil.getNamespace(module).getUri().toString());
        module.getPrefix().setArgStr("edited");
        assertEquals("edited", ModelUtil.getNamespace(module).getPrefix());
    }

    @Test
    void directDerivedAndUnionLeafrefsBindToTheirOwnMount() throws Exception {
        String source = "module sites { yang-version 1.1; namespace '" + GroupingFixture.NS + "'; prefix s;"
                + "typedef ref { type leafref { path '../mode'; } }"
                + "grouping g { leaf mode { type string; }"
                + " leaf direct { type leafref { path '../mode'; } }"
                + " leaf derived { type ref; }"
                + " leaf mixed { type union { type leafref { path '../mode'; } type string; } } }"
                + "container a { uses g; } container b { uses g { refine mode { mandatory true; } } } }";
        YangSchemaContext schema = GroupingFixture.parse("sites", source, null);
        assertTrue(schema.validate().isOk());
        for (String site : new String[]{"a", "b"}) {
            Leaf mode = (Leaf) child(schema, site, "mode");
            assertEquals(site.equals("b"), mode.isMandatory());
            for (String name : new String[]{"direct", "derived", "mixed"}) {
                Leaf leaf = (Leaf) child(schema, site, name);
                Restriction<?> restriction = leaf.getType().getRestriction();
                if (restriction instanceof Union) {
                    restriction = ((Union) restriction).getActualTypes().get(0).getRestriction();
                }
                assertSame(mode, ((LeafRef) restriction).getReferencedNode(), site + "/" + name);
            }
        }
    }

    static DataNode child(SchemaNodeContainer root, String... steps) {
        DataNode child = null;
        for (String step : steps) {
            SchemaNodeContainer parent = child == null ? root : (SchemaNodeContainer) child;
            child = parent.getDataNodeChild(new QName(GroupingFixture.NS, step));
            assertNotNull(child, step);
            DataNode match = child;
            assertTrue(parent.getDataNodeChildren().stream().anyMatch(node -> node == match), step);
        }
        return child;
    }
}
