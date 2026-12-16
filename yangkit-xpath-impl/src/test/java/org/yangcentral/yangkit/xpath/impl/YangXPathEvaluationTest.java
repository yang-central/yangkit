package org.yangcentral.yangkit.xpath.impl;

import org.jaxen.Context;
import org.jaxen.JaxenException;
import org.jaxen.SimpleVariableContext;
import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.xpath.YangContextSupport;
import org.yangcentral.yangkit.xpath.YangContextSupport.EvaluateType;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class YangXPathEvaluationTest {
    @Test
    void compiledPlanNeverSharesDocumentOrCallerOverrides() throws Exception {
        CompiledXPath plan = new CompiledXPath("current()");
        CompiledXPath.Bindings bindings = new CompiledXPath.Bindings(Collections.emptyMap(), "1.1");
        CompiledXPath.Bound first = plan.bind(bindings, () -> null);
        CompiledXPath.Bound other = plan.bind(bindings, () -> null);
        assertEquals("one", first.evaluate("one", EvaluateType.NEST));
        assertEquals("two", other.evaluate("two"));
        assertNotSame(first.getRootExpr(), other.getRootExpr());
        first.addNamespace("local", "urn:private");
        assertNull(other.getNamespaceContext().translateNamespacePrefixToUri("local"));
        assertNull(first.getContextSupport().getContextData());
        assertEquals(EvaluateType.NORMAL, first.getContextSupport().getEvaluateType());
        assertEquals("three", first.evaluate("three"));
        assertNull(first.getContextSupport().getContextData());
    }

    @Test
    void everyEntryPointBindsItsOwnCurrentNode() throws Exception {
        YangXPathImpl xpath = new YangXPathImpl("current()");
        assertEquals("one", xpath.evaluate("one", EvaluateType.NEST));
        assertEquals("two", xpath.selectSingleNode("two"));
        assertEquals("three", xpath.stringValueOf("three"));
        assertEquals("four", xpath.valueOf("four"));
        assertEquals(5.0, xpath.numberValueOf(5.0).doubleValue());
        assertTrue(new YangXPathImpl("current() = 'yes'").booleanValueOf("yes"));
        assertNull(xpath.getContextSupport().getContextData());
        assertEquals(EvaluateType.NORMAL, xpath.getContextSupport().getEvaluateType());
    }

    @Test
    void failedEvaluationDoesNotRetainInputOrMode() throws Exception {
        YangXPathImpl xpath = new YangXPathImpl("missing-function()");
        assertThrows(JaxenException.class, () -> xpath.evaluate(new Object(), EvaluateType.NEST));
        assertNull(xpath.getContextSupport().getContextData());
        assertEquals(EvaluateType.NORMAL, xpath.getContextSupport().getEvaluateType());
    }

    @Test
    void overlappingEvaluationsUseIndependentState() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        YangXPathImpl xpath = new YangXPathImpl("current()") {
            @Override
            protected List selectNodesForContext(Context context) throws JaxenException {
                if ("first".equals(context.getNodeSet().get(0))) {
                    entered.countDown();
                    try {
                        assertTrue(resume.await(10, SECONDS));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                    assertEquals(EvaluateType.NEST,
                            ((YangContextSupport) context.getContextSupport()).getEvaluateType());
                }
                return super.selectNodesForContext(context);
            }
        };
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<Object> first = executor.submit(() -> xpath.evaluate("first", EvaluateType.NEST));
            assertTrue(entered.await(10, SECONDS));
            assertEquals("second", xpath.evaluate("second"));
            resume.countDown();
            assertEquals("first", first.get(10, SECONDS));
        } finally {
            resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void explicitContextKeepsItsOwnCurrentNodeAndBindings() throws Exception {
        YangXPathImpl xpath = new YangXPathImpl("concat(current(), $suffix)");
        SimpleVariableContext variables = new SimpleVariableContext();
        variables.setVariableValue("suffix", "!");
        xpath.setVariableContext(variables);
        assertEquals("normal!", xpath.evaluate("normal"));
        YangContextSupport support = new YangContextSupport(xpath.getNamespaceContext(),
                xpath.getFunctionContext(), variables, xpath.getNavigator());
        support.setContextData("caller");
        YangContext input = new YangContext(support);
        input.setNodeSet(Collections.singletonList("node"));
        assertEquals("caller!", xpath.evaluate(input));
        assertNull(xpath.getContextSupport().getContextData());
    }

    @Test
    void builtinFunctionsAreRegisteredOnlyOnce() throws Exception {
        for (String version : new String[]{"1", "1.1"}) {
            Object first = YangFunctionContext.getInstance(version).getFunction(null, null, "current");
            assertSame(first, YangFunctionContext.getInstance(version).getFunction(null, null, "current"));
        }
    }
}
