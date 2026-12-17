package org.yangcentral.yangkit.data.codec.proto.test;

import com.google.protobuf.DescriptorProtos;
import com.google.protobuf.Descriptors;
import com.google.protobuf.DynamicMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.model.ContainerData;
import org.yangcentral.yangkit.data.api.model.LeafData;
import org.yangcentral.yangkit.data.codec.proto.*;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.parser.YangYinParser;

import java.io.ByteArrayInputStream;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class ProtoCompatibilityTest {
    private static final ProtoDescriptorManager SIMPLE = ProtoDescriptorManager.getInstance("simple");
    private static final String GROUP = "grouping g {leaf added {type string;}}";
    private static final String BODY = GROUP + "container c {uses g;leaf original {type string;}}";

    @BeforeEach
    void clearDescriptorCache() { SIMPLE.clearCache(); }

    private YangSchemaContext load(boolean readOnly, String body, String... extensions) throws Exception {
        Map<String, String> sources = new LinkedHashMap<>();
        sources.put("m.yang", "module m {yang-version 1.1;namespace 'urn:m';prefix m;" + body + "}");
        for (String ext : extensions) {
            sources.put(ext + ".yang", "module " + ext + " {yang-version 1.1;namespace 'urn:" + ext
                    + "';prefix " + ext + ";import m {prefix m;}augment '/m:c' {leaf same {type string;}"
                    + "container item {leaf id {type string;}}}}");
        }
        if (readOnly) return YangYinParser.compileReadOnly(sources);
        YangSchemaContext schema = null;
        for (Map.Entry<String, String> e : sources.entrySet()) {
            schema = YangYinParser.parse(new ByteArrayInputStream(e.getValue().getBytes(StandardCharsets.UTF_8)),
                    e.getKey(), schema);
        }
        assertTrue(schema.validate().isOk());
        return schema;
    }

    private Container root(boolean readOnly, String body, String... extensions) throws Exception {
        return (Container) load(readOnly, body, extensions).getLatestModule("m").get().getDataDefChild("c");
    }

    @Test
    void originalWireDataKeepsItsMeaningInBothDirections() throws Exception {
        // Encoded by main 1dfb9338, independent of the generator under test.
        byte[] wire = {0x0a, 3, 'a', 'b', 'c'};
        Descriptors.Descriptor legacy = Descriptors.FileDescriptor.buildFrom(
                DescriptorProtos.FileDescriptorProto.newBuilder().setName("legacy.proto").setSyntax("proto3")
                        .addMessageType(DescriptorProtos.DescriptorProto.newBuilder().setName("C")
                                .addField(DescriptorProtos.FieldDescriptorProto.newBuilder().setName("original")
                                        .setType(DescriptorProtos.FieldDescriptorProto.Type.TYPE_STRING).setNumber(1)))
                        .build(), new Descriptors.FileDescriptor[0]).findMessageTypeByName("C");
        for (boolean ro : new boolean[]{false, true}) {
            Container c = root(ro, BODY);
            Descriptors.Descriptor desc = SIMPLE.getDescriptor(c);
            assertEquals("original", desc.findFieldByNumber(1).getName());
            assertEquals("added", desc.findFieldByNumber(2).getName());
            DynamicMessage msg = DynamicMessage.parseFrom(desc, wire);
            YangDataProtoCodec<?, ?> codec = YangDataProtoCodec.getInstance(c, "simple");
            ContainerData value = (ContainerData) codec.deserialize(msg, new ValidatorResultBuilder());
            assertEquals("original", value.getDataChildren().get(0).getSchemaNode().getArgStr());
            assertArrayEquals(wire, codec.serialize(value).toByteArray());
            DynamicMessage extended = msg.toBuilder().setField(desc.findFieldByName("added"), "new").build();
            ContainerData updated = (ContainerData) codec.deserialize(extended, new ValidatorResultBuilder());
            DynamicMessage oldReader = DynamicMessage.parseFrom(legacy, codec.serialize(updated).toByteArray());
            assertEquals("abc", oldReader.getField(legacy.findFieldByName("original")));
            assertTrue(oldReader.getUnknownFields().hasField(2));
        }
    }

    @Test
    void inactiveSlotsKeysChoiceAndRpcKeepLegacyNumbers() throws Exception {
        for (boolean ro : new boolean[]{false, true}) {
            YangSchemaContext schema = load(ro, GROUP + "container c {uses g;leaf disabled {type string;}"
                    + "choice opts {case one {leaf kept {type string;}}}}"
                    + "deviation '/c/disabled' {deviate not-supported;}"
                    + "list l {key id;uses g;leaf value {type string;}leaf id {type string;}}"
                    + "rpc call {input {uses g;leaf original {type string;}}}");
            org.yangcentral.yangkit.model.api.stmt.Module m = schema.getLatestModule("m").get();
            Descriptors.Descriptor c = SIMPLE.getDescriptor(m.getDataDefChild("c"));
            assertNull(c.findFieldByNumber(1));
            assertTrue(c.isReservedNumber(1));
            assertEquals("kept", c.findFieldByNumber(2).getName());
            assertEquals("added", c.findFieldByNumber(3).getName());
            Descriptors.Descriptor list = SIMPLE.getDescriptor(m.getDataDefChild("l"));
            assertEquals("id", list.findFieldByNumber(1).getName());
            assertEquals("value", list.findFieldByNumber(2).getName());
            assertEquals("added", list.findFieldByNumber(3).getName());
            assertEquals("original", SIMPLE.getDescriptor(m.getRpc("call").getInput()).findFieldByNumber(1).getName());
        }
    }

    @Test
    void descriptorsAreLocalToTheirModuleInstanceAndPath() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            for (boolean ro : new boolean[]{false, true}) {
                Container a = root(ro, BODY);
                Container b = root(ro, "container c {leaf replacement {type string;}}");
                List<Future<Descriptors.Descriptor>> futures = new ArrayList<>();
                for (int i = 0; i < 40; i++) {
                    Container selected = i % 2 == 0 ? a : b;
                    futures.add(pool.submit(() -> SIMPLE.getDescriptor(selected)));
                }
                for (int i = 0; i < futures.size(); i++) {
                    Descriptors.Descriptor desc = futures.get(i).get(10, TimeUnit.SECONDS);
                    assertSame(SIMPLE.getDescriptor(i % 2 == 0 ? a : b), desc);
                    assertNotNull(desc.findFieldByName(i % 2 == 0 ? "original" : "replacement"));
                }
                Container parent = root(ro, "container c {container left {container item {leaf a {type string;}}}"
                        + "container right {container item {leaf b {type string;}}}}");
                for (DataNode branch : parent.getDataNodeChildren()) {
                    DataNode child = ((Container) branch).getDataNodeChildren().get(0);
                    assertNotNull(SIMPLE.getDescriptor(child).findFieldByName(branch.getArgStr().equals("left") ? "a" : "b"));
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sameLocalNamesRoundTripByNamespace() throws Exception {
        for (boolean ro : new boolean[]{false, true}) {
            Container c = root(ro, "container c {leaf original {type string;}}", "x", "y");
            Descriptors.Descriptor desc = SIMPLE.getDescriptor(c);
            assertNotNull(desc);
            assertEquals(5, desc.getFields().size());
            Container reversed = root(ro, "container c {leaf original {type string;}}", "y", "x");
            assertEquals(desc.toProto(), SIMPLE.getDescriptor(reversed).toProto());
            for (DataNode child : c.getDataNodeChildren()) {
                if (!(child instanceof Container)) continue;
                String module = child.getContext().getCurModule().getArgStr();
                assertSame(desc.findFieldByName("item__" + module).getMessageType(), SIMPLE.getDescriptor(child));
            }
            DynamicMessage.Builder builder = DynamicMessage.newBuilder(desc);
            for (Descriptors.FieldDescriptor f : desc.getFields()) {
                if (f.getNumber() == 1) continue;
                if (f.getJavaType() == Descriptors.FieldDescriptor.JavaType.MESSAGE) {
                    Descriptors.Descriptor nested = f.getMessageType();
                    builder.setField(f, DynamicMessage.newBuilder(nested).setField(nested.findFieldByName("id"), f.getName()).build());
                } else {
                    builder.setField(f, f.getName());
                }
            }
            YangDataProtoCodec<?, ?> codec = YangDataProtoCodec.getInstance(c, "simple");
            DynamicMessage wire = builder.build();
            ContainerData data = (ContainerData) codec.deserialize(wire, new ValidatorResultBuilder());
            assertEquals(4, data.getDataChildren().size());
            for (String ns : Arrays.asList("urn:x", "urn:y")) {
                assertEquals(1, data.getDataChildren("same", ns).size());
                assertEquals(1, data.getDataChildren("item", ns).size());
            }
            assertEquals(wire, codec.serialize(data));
            // Check the namespace independently of the reverse mapping.
            for (String ext : Arrays.asList("x", "y")) {
                assertEquals("same__" + ext, ((LeafData<?>)
                        data.getDataChildren("same", "urn:" + ext).get(0)).getValue().getStringValue());
            }
        }
    }

    private WeakReference<YangSchemaContext> prime() throws Exception {
        YangSchemaContext schema = load(true, BODY);
        assertNotNull(SIMPLE.getDescriptor(schema.getDataNodeChildren().get(0)));
        return new WeakReference<>(schema);
    }

    @Test
    @EnabledIfSystemProperty(named = "schema.release", matches = "true")
    void descriptorDoesNotKeepContextAlive() throws Exception {
        WeakReference<YangSchemaContext> ref = prime();
        for (int i = 0; i < 20 && ref.get() != null; i++) {
            System.gc();
            Thread.sleep(100);
        }
        assertNull(ref.get());
    }
}
