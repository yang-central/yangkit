package org.yangcentral.yangkit.test.parser;

import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Optional local benchmark input. No files are extracted or model content printed. */
final class ArchiveFixture {
    private ArchiveFixture() {}

    static Map<String, String> sources() throws Exception {
        Map<String, String> sources = new LinkedHashMap<>();
        String path = System.getProperty("schema.archive");
        if (path == null) throw new IllegalArgumentException("Specify -Dschema.archive=<zip>");
        try (ZipFile archive = new ZipFile(path)) {
            java.util.Enumeration<? extends ZipEntry> entries = archive.entries();
            byte[] buffer = new byte[8192];
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (!name.endsWith(".yang") || name.startsWith("__MACOSX/")) continue;
                try (InputStream stream = archive.getInputStream(entry)) {
                    ByteArrayOutputStream text = new ByteArrayOutputStream();
                    int size;
                    while ((size = stream.read(buffer)) != -1) text.write(buffer, 0, size);
                    if (sources.put(name, text.toString("UTF-8")) != null) throw new IllegalArgumentException("Duplicate source");
                }
            }
        }
        return sources;
    }

    static YangSchemaContext load(boolean readOnly) throws Exception {
        Map<String, String> sources = sources();
        if (readOnly) return YangYinParser.compileReadOnly(sources);
        return legacy(sources);
    }

    static YangSchemaContext legacy(Map<String, String> sources) throws Exception {
        YangSchemaContext schema = null;
        for (Map.Entry<String, String> source : sources.entrySet()) {
            schema = YangYinParser.parse(new ByteArrayInputStream(source.getValue().getBytes(StandardCharsets.UTF_8)),
                    source.getKey(), schema);
        }
        if (schema == null || !schema.validate().isOk()) throw new AssertionError("Invalid modules");
        return schema;
    }
}
