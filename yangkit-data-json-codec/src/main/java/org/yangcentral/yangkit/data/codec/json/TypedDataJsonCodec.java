package org.yangcentral.yangkit.data.codec.json;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.LongNode;
import com.fasterxml.jackson.databind.node.NullNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.data.api.model.TypedData;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.model.api.codec.StringValueCodec;
import org.yangcentral.yangkit.model.api.codec.YangCodecException;
import org.yangcentral.yangkit.model.api.restriction.*;
import org.yangcentral.yangkit.model.api.stmt.TypedDataNode;

abstract class TypedDataJsonCodec<S extends TypedDataNode, D extends TypedData<?,S>> extends YangDataJsonCodec<S, D> {
    protected TypedDataJsonCodec(S schemaNode) {
        super(schemaNode);
    }

    protected String getYangText(JsonNode element) throws YangDataJsonCodecException {
        TypedDataNode typedDataNode = getSchemaNode();
        if(typedDataNode.getType().getRestriction() instanceof Empty){
            if(element.isArray()){
                ArrayNode arrayNode = (ArrayNode) element;
                int size = arrayNode.size();
                if(size != 1){
                    throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                            "wrong format for empty type, it should be [null]");
                }
                JsonNode nullNode = arrayNode.get(0);
                if(!nullNode.isNull()){
                    throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                            "wrong format for empty type, it should be [null]");
                }
                return "";
            } else {
                throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                        "wrong format for empty type, it should be [null]");
            }
        }else if(element.toString().equals("[null]")){
            throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                    "empty type keyword used when expected another type");
        }
        if(typedDataNode.getType().getRestriction() instanceof YangInteger || typedDataNode.getType().getRestriction() instanceof Decimal64){
            boolean mustBeJsonString =  typedDataNode.getType().getRestriction() instanceof Decimal64
                                        || typedDataNode.getType().getRestriction() instanceof Int64
                                        || typedDataNode.getType().getRestriction() instanceof UInt64;

            if(mustBeJsonString){
                if(element.isNumber()){
                   throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                            "A value of the 'int64', 'uint64', or 'decimal64' type is represented as a JSON string");
                }
            }else if(element.isTextual()){
                throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                        "A value of the 'int8', 'int16', 'int32', 'uint8', 'uint16', or 'uint32' type is represented as a JSON number.");
            }
        }
        if(typedDataNode.getType().getRestriction() instanceof YangBoolean && !element.isBoolean()){
            throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                    "A 'boolean' value is represented as the corresponding JSON literal name 'true' or 'false'");
        }
        if(typedDataNode.getType().getRestriction() instanceof YangString && !element.isTextual()){
           throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                    "A 'string' value is represented as a JSON string, subject to JSON string encoding rules");
        }
        if(typedDataNode.getType().getRestriction() instanceof Binary && !element.isTextual()){
           throw new YangDataJsonCodecException(JsonCodecUtil.getJsonPath(element),element, ErrorTag.BAD_ELEMENT,
                    "A 'binary' value is represented as a JSON string -- base64 encoding of arbitrary binary data.");
        }
        String text = element.asText();
        return text;
    }

    @Override
    protected JsonNode buildElement(YangData<?> yangData) {
        TypedData typedData = (TypedData) yangData;
        TypedDataNode typedDataNode = (TypedDataNode) typedData.getSchemaNode();
        try {
            StringValueCodec codec = JsonStringValueCodecFactory.getInstance().getStringValueCodec(typedDataNode);
            return toJsonValue(typedDataNode, typedData.getStringValue(codec));
        } catch (YangCodecException e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * Emits the JSON representation required by RFC 7951 搂6.1, which is what
     * {@link #getYangText(JsonNode)} enforces on the way in. Emitting every value as a JSON string
     * (the previous behaviour) made serialize &rarr; parse round-trips fail for numbers and
     * booleans, and produced documents that are not valid JSON encoding of YANG data.
     */
    private static JsonNode toJsonValue(TypedDataNode typedDataNode, String text) {
        Restriction restriction = typedDataNode.getType().getRestriction();
        if (restriction instanceof Empty) {
            // RFC 7951 搂6.9: the 'empty' type is encoded as [null].
            ArrayNode emptyNode = JsonNodeFactory.instance.arrayNode();
            emptyNode.addNull();
            return emptyNode;
        }
        if (text == null) {
            return NullNode.getInstance();
        }
        if (restriction instanceof YangBoolean) {
            return BooleanNode.valueOf(Boolean.parseBoolean(text));
        }
        if (isJsonNumberInteger(restriction)) {
            try {
                return LongNode.valueOf(Long.parseLong(text.trim()));
            } catch (NumberFormatException e) {
                // Not a number: hand it back as text so the deserializer reports the type error with
                // a real value instead of the codec throwing from the serializer.
                return TextNode.valueOf(text);
            }
        }
        // int64 / uint64 / decimal64 are JSON strings; so are string, binary, enumeration, bits,
        // identityref, leafref and anything else that is textual in JSON encoding.
        return TextNode.valueOf(text);
    }

    /** int8/int16/int32/uint8/uint16/uint32: JSON numbers; int64/uint64 stay strings. */
    private static boolean isJsonNumberInteger(Restriction restriction) {
        if (restriction instanceof Int64 || restriction instanceof UInt64) {
            return false;
        }
        return restriction instanceof YangInteger;
    }

}
