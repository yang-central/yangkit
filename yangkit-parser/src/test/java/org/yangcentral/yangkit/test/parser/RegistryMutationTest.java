package org.yangcentral.yangkit.test.parser;

import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.base.BuildPhase;
import org.yangcentral.yangkit.base.YangBuiltinKeyword;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.impl.stmt.DefaultYangUnknown;
import org.yangcentral.yangkit.parser.*;
import org.yangcentral.yangkit.register.*;

import java.net.URI;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class RegistryMutationTest {
    private final YangStatementRegister registry = YangStatementRegister.getInstance();
    private final Map<String, String> model = Collections.singletonMap("m.yang",
            "module m {namespace 'urn:m';prefix m;typedef t {type string;} leaf a {type t;}}");

    private YangSourceRepository repo() { return new YangSourceRepository(8, 1 << 20); }

    private int references(YangSourceRepository repo) throws Exception {
        return YangYinParser.compileReadOnly(model, repo).getLatestModule("m").get()
                .getTypedef("t").getReferencedBy().size();
    }

    @Test
    void removingThroughValuesInvalidatesWarmFilesAndPlans() throws Exception {
        YangSourceRepository warm = repo();
        assertEquals(1, references(warm));
        YangStatementParserPolicy leaf = registry.getStatementParserPolicy(YangBuiltinKeyword.LEAF.getQName());
        long version = registry.getGeneration();
        try {
            assertTrue(registry.getStatementParserPolicys().remove(leaf));
            assertTrue(registry.getGeneration() > version);
            assertThrows(YangParserException.class, () -> references(warm));
            assertThrows(YangParserException.class, () -> references(repo()));
        } finally {
            registry.register(leaf.getKeyword(), leaf);
        }
        assertEquals(1, references(warm));
        assertEquals(0, warm.stats().grammarHits);
    }

    @Test
    void phaseMutationsInvalidateCachedGrammar() throws Exception {
        YangSourceRepository warm = repo();
        assertEquals(1, references(warm));
        List<BuildPhase> phases = registry.getStatementParserPolicy(YangBuiltinKeyword.TYPE.getQName()).getPhases();
        List<BuildPhase> saved = new ArrayList<>(phases);
        long version = registry.getGeneration();
        try {
            phases.subList(0, phases.size()).clear();
            assertTrue(registry.getGeneration() > version);
            assertEquals(references(repo()), references(warm));
        } finally {
            phases.clear();
            phases.addAll(saved);
        }
        assertEquals(1, references(warm));
        assertEquals(0, warm.stats().grammarHits);
    }

    @Test
    void staleIteratorCannotRemoveReplacement() {
        YangUnknownRegister extensions = YangUnknownRegister.getInstance();
        QName name = new QName(URI.create("urn:mutation-test"), "replacement");
        assertTrue(extensions.register(name, DefaultYangUnknown.class));
        try {
            Iterator<YangStatementParserPolicy> it = registry.getStatementParserPolicys().iterator();
            while (it.hasNext()) {
                if (!it.next().getKeyword().equals(name)) continue;
                extensions.unRegister(name);
                assertTrue(extensions.register(name, DefaultYangUnknown.class));
                it.remove();
                assertSame(extensions.getUnknownInfo(name), registry.getStatementParserPolicy(name));
                return;
            }
            fail("Missing registered extension");
        } finally {
            extensions.unRegister(name);
        }
    }

    @Test
    void removingAnExtensionAlsoUnregistersItsFactory() {
        YangUnknownRegister extensions = YangUnknownRegister.getInstance();
        QName name = new QName(URI.create("urn:mutation-test"), "tag");
        assertTrue(extensions.register(name, DefaultYangUnknown.class));
        long version = registry.getGeneration();
        try {
            assertTrue(extensions.getUnknownInfos().removeIf(p -> name.equals(p.getKeyword())));
            assertNull(extensions.getUnknownInfo(name));
            assertNull(registry.getStatementParserPolicy(name));
            assertTrue(registry.getGeneration() > version);
        } finally {
            extensions.unRegister(name);
            registry.unRegister(name);
        }
    }
}
