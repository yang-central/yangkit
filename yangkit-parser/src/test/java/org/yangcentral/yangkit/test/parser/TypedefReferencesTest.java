package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.parser.YangSourceRepository;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class TypedefReferencesTest {
    private static final String HEADER = "module refs {yang-version 1.1;namespace 'urn:refs';prefix r;\n"
            + "typedef t {type string;}\n";

    @Test
    void groupingAndEveryMountHaveDistinctReferences() throws Exception {
        String grouping = "grouping g {leaf x {type t;}}\n";
        for (String uses : Arrays.asList("", "container a {uses g;}",
                "container a {uses g;} container b {uses g;}",
                "grouping h {uses g;} container a {uses h;}",
                "grouping h {uses g; leaf y {type t;}} container a {uses h;}",
                "grouping h {container c {uses g; leaf y {type t;}}} container a {uses h;}",
                "container a {uses g;} leaf z {type t;}")) {
            compare(grouping + uses);
        }
    }

    @Test
    void derivedReferencesKeepTheUsingTypeIncludingThroughUnions() throws Exception {
        compare("typedef alias {type t;} typedef outer {type alias;} leaf z {type outer;}");
        compare("typedef alias {type union {type t;type int8;}} leaf z {type alias;}");
        compare("typedef a {type t;} typedef b {type t;} typedef both {type union {type a;type b;}}"
                + "grouping g {leaf x {type both;}} container a {uses g;} container b {uses g;}");
        compare("grouping g {leaf-list x {type union {type t;type int8;}}} container a {uses g;}");
    }

    @Test
    void disabledAndUnusedReferencesDoNotRequireLeafrefResolution() throws Exception {
        compare("grouping g {leaf sibling {type t;} leaf x {type leafref {path '../sibling';}}}");
        compare("typedef alias {type t;} grouping g {leaf x {type alias;}} container a {uses g;}"
                + "deviation /a {deviate not-supported;}");
    }

    @Test
    void importedGroupingAndTypeKeepSourceAndMountOrder() throws Exception {
        Map<String, String> modules = new LinkedHashMap<>();
        modules.put("refs.yang", HEADER + "grouping g {leaf x {type t;}}}");
        modules.put("other.yang", "module other {yang-version 1.1;namespace 'urn:other';prefix o;"
                + "import refs {prefix r;} container x {uses r:g;} leaf y {type r:t;}}");
        compare(modules);
    }

    @Test
    void groupingWithAugmentAndChoice() throws Exception {
        compare("choice ch {leaf x {type t;}}");
        compare("grouping g {choice ch {leaf x {type t;}}} container a {uses g;}");
        compare("grouping g {container c;} container a {uses g {augment c {leaf x {type t;}}}}");
        compare("grouping g {container c;} grouping h {uses g {augment c {leaf x {type t;}}}}"
                + "container a {uses h;} container b {uses h;}");
    }

    @Test
    @EnabledIfSystemProperty(named = "schema.archive", matches = ".+")
    void archiveReferencesAgreeAcrossModes() throws Exception {
        Map<String, String> files = ArchiveFixture.sources();
        List<String> expected = snapshot(ArchiveFixture.legacy(files));
        YangSourceRepository repo = new YangSourceRepository(128, 64L << 20);
        // Keep private names and source locations out of assertion reports.
        assertTrue(expected.equals(snapshot(YangYinParser.compileReadOnly(files))));
        assertTrue(expected.equals(snapshot(YangYinParser.compileReadOnly(files, repo))));
        assertTrue(expected.equals(snapshot(YangYinParser.compileReadOnly(files, repo))));
        assertEquals(1, repo.stats().grammarHits);
    }

    private static void compare(String body) throws Exception {
        compare(Collections.singletonMap("refs.yang", HEADER + body + "}"));
    }

    private static void compare(Map<String, String> files) throws Exception {
        YangSourceRepository repo = new YangSourceRepository(8, 1 << 20);
        Map<String, String> renamed = new LinkedHashMap<>();
        files.forEach((name, body) -> renamed.put("moved/" + name, body));
        List<String> expected = snapshot(ArchiveFixture.legacy(files));
        assertEquals(expected, snapshot(YangYinParser.compileReadOnly(files)), files::toString);
        assertEquals(expected, snapshot(YangYinParser.compileReadOnly(files, repo)), files::toString);
        assertEquals(snapshot(ArchiveFixture.legacy(renamed)), snapshot(YangYinParser.compileReadOnly(renamed, repo)));
        assertEquals(1, repo.stats().grammarHits);
    }

    private static List<String> snapshot(YangSchemaContext schema) {
        List<String> result = new ArrayList<>();
        Map<YangStatement, Integer> identities = new IdentityHashMap<>();
        for (Module module : schema.getModules()) {
            for (Typedef def : module.getTypedefs()) {
                Set<YangStatement> seen = Collections.newSetFromMap(new IdentityHashMap<>());
                for (YangStatement ref : def.getReferencedBy()) {
                    assertTrue(ref instanceof Type);
                    assertTrue(seen.add(ref));
                    assertSame(schema, ref.getContext().getSchemaContext());
                    StringBuilder row = new StringBuilder(def.getArgStr()).append('#')
                            .append(identities.computeIfAbsent(ref, key -> identities.size()))
                            .append(' ').append(ref.getElementPosition());
                    for (YangStatement s = ref; s != null; s = s.getParentStatement()) {
                        row.append('/').append(s.getArgStr());
                        if (s instanceof TypedDataNode) {
                            SchemaNodeContainer parent = ((TypedDataNode) s).getParentSchemaNode();
                            while (parent instanceof SchemaNode) {
                                row.append('@').append(((SchemaNode) parent).getArgStr());
                                parent = ((SchemaNode) parent).getParentSchemaNode();
                            }
                        }
                    }
                    result.add(row.toString());
                }
            }
        }
        return result;
    }
}
