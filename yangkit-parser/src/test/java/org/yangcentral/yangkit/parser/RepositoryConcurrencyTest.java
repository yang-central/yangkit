package org.yangcentral.yangkit.parser;

import org.junit.jupiter.api.Test;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;

import java.io.IOException;
import java.util.Collections;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RepositoryConcurrencyTest {
    private static final String MODEL = "module test {namespace 'urn:test';prefix t;}";

    private static final class Gate {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicInteger attempts = new AtomicInteger();
        final YangSourceRepository repo = new YangSourceRepository(2, 1 << 20, (input, id, editable) -> {
            if (attempts.incrementAndGet() == 1) {
                entered.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) throw new IOException("Gate timeout");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException(e);
                }
            }
            return YangYinParser.parseDeclaration(input, id, editable);
        });

        YangSchemaContext load(String path, String model) throws Exception {
            return YangYinParser.compileReadOnly(Collections.singletonMap(path, model), repo);
        }
    }

    @Test
    void clearDetachesOldLoadWithoutOverwritingNewEntry() throws Exception {
        Gate gate = new Gate();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            Future<YangSchemaContext> old = executor.submit(() -> gate.load("old", MODEL));
            assertTrue(gate.entered.await(10, TimeUnit.SECONDS));
            assertEquals(1, gate.repo.stats().inFlight);
            gate.repo.clear();
            YangSchemaContext current = gate.load("new", MODEL);
            gate.resume.countDown();
            String text = current.getModules().get(0).getOriginalString();
            assertNotSame(text, old.get(10, TimeUnit.SECONDS).getModules().get(0).getOriginalString());
            assertSame(text, gate.load("again", MODEL).getModules().get(0).getOriginalString());
            assertEquals(2, gate.attempts.get());
            assertEquals(1, gate.repo.stats().entries);
        } finally {
            gate.resume.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void oneFailedParseServesBothPathsAndCanBeRetried() throws Exception {
        Gate gate = new Gate();
        String invalid = "module test { unknown-key value; }";
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<YangSchemaContext> first = executor.submit(() -> gate.load("first", invalid));
            assertTrue(gate.entered.await(10, TimeUnit.SECONDS));
            Future<YangSchemaContext> second = executor.submit(() -> gate.load("second", invalid));
            long start = System.nanoTime();
            while (gate.repo.stats().joins == 0 && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(5)) {
                Thread.sleep(1);
            }
            assertEquals(1, gate.repo.stats().joins);
            // A different key can complete while the owner and its waiter are blocked.
            assertTrue(gate.load("independent", MODEL).validate().isOk());
            gate.resume.countDown();
            assertSyntaxPath(first, "first");
            assertSyntaxPath(second, "second");
            assertEquals(1, gate.repo.stats().failures);
            assertEquals(0, gate.repo.stats().inFlight);
            assertThrows(YangParserException.class, () -> gate.load("retry", invalid));
            assertEquals(2, gate.repo.stats().failures);
            assertEquals(3, gate.attempts.get());
        } finally {
            gate.resume.countDown();
            executor.shutdownNow();
        }
    }

    private static void assertSyntaxPath(Future<?> result, String expected) {
        Throwable error = assertThrows(ExecutionException.class, () -> result.get(10, TimeUnit.SECONDS)).getCause();
        assertTrue(error instanceof YangParserException);
        assertEquals(expected, ((YangParserException) error).getPosition().getSource());
    }
}
