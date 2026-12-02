package org.yangcentral.yangkit.data.codec.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.log4j.PropertyConfigurator;
import org.yangcentral.yangkit.common.api.AbsolutePath;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.model.api.stmt.MultiInstancesDataNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Properties;

public class YangDataJsonWriter {

    public YangDataJsonWriter() {
        initLog4j();
    }

    private void initLog4j() {
        Properties props = new Properties();
        try {
            props.load(YangDataJsonWriter.class.getResourceAsStream("/log4j.properties"));
            PropertyConfigurator.configure(props);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public JsonNode write(AbsolutePath path, YangData<?> yangData)  {
        YangDataJsonCodec<?,?> codec = YangDataJsonCodec.getInstance(yangData.getSchemaNode());
        JsonNode root = codec.serialize(yangData);
        // 复用共享 mapper 建空节点。原先每次 write 都 new ObjectMapper()（构造约 1 微秒，
        // 是复用空节点的 150 倍以上），而 write 按 op 次数调用，属于白付的固定开销；
        // 共享实例在 JsonCodecUtil 里，per-node 序列化路径早已这么用，这里补齐即可。
        // 顺带去掉了原先的 mapper.enable(INDENT_OUTPUT)：本方法只用 createObjectNode()，
        // 返回的是 JsonNode 并不经过序列化，该开关对返回值没有任何影响。
        ObjectNode objectNode = JsonCodecUtil.newObjectNode();
        SchemaNode schemaNode = yangData.getSchemaNode();
        if(schemaNode instanceof MultiInstancesDataNode){
            ArrayNode arrayNode = new ArrayNode(JsonNodeFactory.instance);
            arrayNode.add(root);
            objectNode.put(schemaNode.getJsonIdentifier(),arrayNode);
        } else {
            objectNode.put(schemaNode.getJsonIdentifier(),root);
        }
        return objectNode;
    }
}
