package org.yangcentral.yangkit.data.codec.json.test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.management.ThreadMXBean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.codec.json.YangDataDocumentJsonCodec;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.StringJoiner;

import static org.junit.jupiter.api.Assertions.*;

/** Run each mode in a fresh JVM. Exclude schema construction and decoding from timing. */
class XPathValidationBenchmarkTest {
    @Test
    @EnabledIfSystemProperty(named = "schema.xpath.mode", matches = "legacy|shared")
    void measure() throws Exception {
        String mode = System.getProperty("schema.xpath.mode");
        StringBuilder model = new StringBuilder("module sites {yang-version 1.1;namespace 'urn:sites';prefix s;"
                + "grouping g {leaf id {type string;} leaf ref {type leafref {path '../id';}}"
                + "leaf n {type uint8;must '. > 0';} leaf extra {type string;when \"../n = 1 or ../n = 2\";}}");
        StringJoiner json = new StringJoiner(",", "{'ietf-restconf:data':{", "}}");
        for (int i = 0; i < 100; i++) {
            model.append("container a").append(i).append(" {uses g;}");
            json.add("'sites:a" + i + "':{'id':'v" + i + "','ref':'v" + i + "','n':1,'extra':'abc'}");
        }
        ByteArrayInputStream source = new ByteArrayInputStream(model.append("}").toString().getBytes(StandardCharsets.UTF_8));
        YangSchemaContext schema = "shared".equals(mode)
                ? YangYinParser.compileReadOnly(source, "sites.yang")
                : YangYinParser.parse(source, "sites.yang", null);
        assertTrue(schema.validate().isOk());
        YangDataDocumentJsonCodec codec = new YangDataDocumentJsonCodec(schema);
        JsonNode input = new ObjectMapper().readTree(json.toString().replace('\'', '"'));
        java.lang.management.ThreadMXBean bean = ManagementFactory.getThreadMXBean();
        ThreadMXBean allocations = bean instanceof ThreadMXBean ? (ThreadMXBean) bean : null;
        boolean supported = allocations != null && allocations.isThreadAllocatedMemorySupported()
                && allocations.isThreadAllocatedMemoryEnabled();
        long thread = Thread.currentThread().getId();
        long[] nanos = new long[151];
        long[] bytes = new long[nanos.length];
        for (int i = -120; i < nanos.length; i++) {
            ValidatorResultBuilder errors = new ValidatorResultBuilder();
            YangDataDocument doc = codec.deserialize(input, errors);
            assertTrue(errors.build().isOk());
            assertEquals(100, doc.getDataChildren().size());
            long startBytes = supported ? allocations.getThreadAllocatedBytes(thread) : 0;
            long start = System.nanoTime();
            boolean ok = doc.validate().isOk();
            long elapsed = System.nanoTime() - start;
            if (i >= 0) {
                nanos[i] = elapsed;
                if (supported) bytes[i] = allocations.getThreadAllocatedBytes(thread) - startBytes;
            }
            assertTrue(ok);
        }
        Arrays.sort(nanos);
        Arrays.sort(bytes);
        System.out.printf(Locale.ROOT, "XPath validation %s median %.3f ms, thread allocation %s%n",
                mode, nanos[nanos.length / 2] / 1e6, supported
                        ? String.format(Locale.ROOT, "%.3f MiB", bytes[bytes.length / 2] / 1048576.0) : "unavailable");
    }
}
