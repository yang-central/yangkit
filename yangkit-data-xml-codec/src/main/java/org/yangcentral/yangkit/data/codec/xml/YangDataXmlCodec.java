package org.yangcentral.yangkit.data.codec.xml;

import org.yangcentral.yangkit.common.api.exception.ErrorMessage;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.exception.Severity;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecordBuilder;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.codec.AnydataValidationContextResolver;
import org.yangcentral.yangkit.data.api.exception.YangDataException;
import org.yangcentral.yangkit.data.api.model.LeafData;
import org.yangcentral.yangkit.data.api.model.ListData;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.data.api.model.YangDataContainer;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.api.codec.YangDataCodec;
import org.yangcentral.yangkit.data.impl.util.YangDataUtil;
import org.yangcentral.yangkit.model.api.LenientValidationOptions;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.utils.xml.Converter;
import org.dom4j.Attribute;
import org.dom4j.DocumentHelper;
import org.dom4j.Element;
import org.dom4j.Namespace;
import java.util.List;


public abstract class YangDataXmlCodec<S extends SchemaNode, D extends YangData<S>>
        implements YangDataCodec<S, D, Element> {
    private S schemaNode;
    private AnydataValidationContextResolver anydataValidationContextResolver;
    private String sourcePath;

    protected YangDataXmlCodec(S schemaNode) {
        this.schemaNode = schemaNode;
    }

    @Override
    public YangSchemaContext getSchemaContext() {
        return schemaNode.getContext().getSchemaContext();
    }
    @Override
    public S getSchemaNode() {
        return schemaNode;
    }

    public static YangDataXmlCodec<?, ?> getInstance(SchemaNode dataSchemaNode) {
        return getInstance(dataSchemaNode, null, null);
    }

    public static YangDataXmlCodec<?, ?> getInstance(SchemaNode dataSchemaNode,
                                                     AnydataValidationContextResolver resolver,
                                                     String sourcePath) {
        if (null == dataSchemaNode) {
            return null;
        }
        YangDataXmlCodec<?, ?> codec;
        if (dataSchemaNode instanceof Container) {
            codec = new ContainerDataXmlCodec((Container) dataSchemaNode);
        } else if (dataSchemaNode instanceof YangList) {
            codec = new ListDataXmlCodec((YangList) dataSchemaNode);
        } else if (dataSchemaNode instanceof Leaf) {
            codec = new LeafDataXmlCodec((Leaf) dataSchemaNode);
        } else if (dataSchemaNode instanceof LeafList) {
            codec = new LeafListDataXmlCodec( (LeafList) dataSchemaNode);
        } else if (dataSchemaNode instanceof Anydata) {
            codec = new AnyDataDataXmlCodec( (Anydata) dataSchemaNode);
        } else if (dataSchemaNode instanceof Anyxml) {
            codec = new AnyxmlDataXmlCodec( (Anyxml) dataSchemaNode);
        } else if (dataSchemaNode instanceof Notification){
            codec = new NotificationDataXmlCodec((Notification) dataSchemaNode);
        } else if (dataSchemaNode instanceof Rpc) {
            codec = new RpcDataXmlCodec((Rpc) dataSchemaNode);
        } else if (dataSchemaNode instanceof Action) {
            codec = new ActionDataXmlCodec((Action) dataSchemaNode);
        } else {
            throw new IllegalArgumentException("not-support data schema type");
        }
        codec.setAnydataValidationContextResolver(resolver);
        codec.setSourcePath(sourcePath);
        return codec;
    }

    protected AnydataValidationContextResolver getAnydataValidationContextResolver() {
        return anydataValidationContextResolver;
    }

    protected void setAnydataValidationContextResolver(AnydataValidationContextResolver anydataValidationContextResolver) {
        this.anydataValidationContextResolver = anydataValidationContextResolver;
    }

    protected String getSourcePath() {
        return sourcePath;
    }

    protected void setSourcePath(String sourcePath) {
        this.sourcePath = sourcePath;
    }

    static ValidatorResult buildChildrenData(YangDataContainer parent, Element element,
                                             boolean onlyConfig, AnydataValidationContextResolver resolver) {
        return buildChildrenData(parent, element, onlyConfig, resolver, true);
    }

    /**
     * @param reportUnknown whether unrecognized / inactive elements are reported as validator
     *                      records. Opaque {@code anydata} payloads that are validated against the
     *                      enclosing schema only as a fallback must pass {@code false}: their content
     *                      comes from another module, so an unknown element there is expected.
     */
    static ValidatorResult buildChildrenData(YangDataContainer parent, Element element,
                                             boolean onlyConfig, AnydataValidationContextResolver resolver,
                                             boolean reportUnknown) {
        ValidatorResultBuilder resultBuilder = new ValidatorResultBuilder();
        SchemaNodeContainer schema = parent instanceof YangDataDocument
                ? YangDataUtil.getSchemaNodeContainerForDocument((YangDataDocument) parent)
                : (SchemaNodeContainer) ((YangData<?>) parent).getSchemaNode();
        LenientValidationOptions validationOptions = getValidationOptions(parent);

        for (Element child : element.elements()) {
            SchemaNode childSchema = schema.getTreeNodeChild(
                    new org.yangcentral.yangkit.common.api.QName(child.getNamespaceURI(),
                            child.getNamespacePrefix(), child.getName()));
            if (childSchema == null) {
                // Strict (default): an element the schema does not know is an error, but it must not
                // abort the whole document -- the record makes it observable and isOk() reports it.
                // Lenient: the same record is downgraded to WARNING, because "device model newer than
                // controller model" is a normal condition for partial device data.
                if (reportUnknown) {
                    recordUnrecognizedElement(child, validationOptions, resultBuilder);
                }
                continue;
            }
            if (onlyConfig && !isConfigTrue(childSchema)) {
                continue;
            }
            if (!childSchema.isActive()) {
                // Disabled by if-feature/deviation. Lenient accepts it as-is (partial device data);
                // strict reports it, mirroring the JSON codec.
                if (reportUnknown && !validationOptions.isEnabled()) {
                    recordInactiveElement(child, resultBuilder);
                }
                continue;
            }

            if (addExistingListKey(parent, childSchema, child, resultBuilder)) {
                continue;
            }

            YangDataXmlCodec<?, ?> codec = getInstance(childSchema, resolver, child.getUniquePath());
            if (codec == null) {
                continue;
            }
            YangData<?> childData = codec.deserialize(child, resultBuilder);
            if (childData == null) {
                continue;
            }
            try {
                parent.addDataChild(childData);
                YangData<?> addedChild = parent.getDataChild(childData.getIdentifier());
                if (addedChild instanceof YangDataContainer) {
                    resultBuilder.merge(buildChildrenData((YangDataContainer) addedChild, child,
                            onlyConfig, resolver, reportUnknown));
                }
            } catch (YangDataException e) {
                recordAddChildFailure(e, child, resultBuilder);
            }
        }
        return resultBuilder.build();
    }

    /**
     * Per-schema validation policy, as configured on the schema context
     * ({@code YangSchemaContext#setValidationOptions}). Defaults to strict.
     */
    private static LenientValidationOptions getValidationOptions(YangDataContainer parent) {
        YangSchemaContext schemaContext = null;
        if (parent instanceof YangDataDocument) {
            schemaContext = ((YangDataDocument) parent).getSchemaContext();
        } else if (parent instanceof YangData) {
            SchemaNode schemaNode = ((YangData<?>) parent).getSchemaNode();
            if (schemaNode != null && schemaNode.getContext() != null) {
                schemaContext = schemaNode.getContext().getSchemaContext();
            }
        }
        return schemaContext == null ? LenientValidationOptions.STRICT : schemaContext.getValidationOptions();
    }

    private static void recordUnrecognizedElement(Element child, LenientValidationOptions validationOptions,
                                                  ValidatorResultBuilder resultBuilder) {
        boolean lenient = validationOptions != null && validationOptions.isEnabled();
        ValidatorRecordBuilder<String, Element> recordBuilder = new ValidatorRecordBuilder<>();
        recordBuilder.setErrorTag(ErrorTag.UNKNOWN_ELEMENT);
        recordBuilder.setSeverity(lenient ? Severity.WARNING : Severity.ERROR);
        recordBuilder.setErrorPath(child.getUniquePath());
        recordBuilder.setBadElement(child);
        recordBuilder.setErrorMessage(new ErrorMessage(lenient
                ? "unrecognized element (lenient validation, ignored):" + child.getName()
                : "unrecognized element:" + child.getName()));
        resultBuilder.addRecord(recordBuilder.build());
    }

    private static void recordInactiveElement(Element child, ValidatorResultBuilder resultBuilder) {
        ValidatorRecordBuilder<String, Element> recordBuilder = new ValidatorRecordBuilder<>();
        recordBuilder.setErrorTag(ErrorTag.UNKNOWN_ELEMENT);
        recordBuilder.setSeverity(Severity.ERROR);
        recordBuilder.setErrorPath(child.getUniquePath());
        recordBuilder.setBadElement(child);
        recordBuilder.setErrorMessage(new ErrorMessage(
                "inactive element (disabled by if-feature/deviation):" + child.getName()));
        resultBuilder.addRecord(recordBuilder.build());
    }

    private static boolean addExistingListKey(YangDataContainer parent, SchemaNode schemaNode,
                                              Element child, ValidatorResultBuilder resultBuilder) {
        if (!(parent instanceof ListData) || !(schemaNode instanceof Leaf)
                || !((Leaf) schemaNode).isKey()) {
            return false;
        }
        ListData listData = (ListData) parent;
        for (LeafData key : listData.getKeys()) {
            if (!key.getQName().equals(schemaNode.getIdentifier())) {
                continue;
            }
            if (listData.getDataChild(key.getIdentifier()) == null) {
                try {
                    listData.addDataChild(key);
                } catch (YangDataException e) {
                    recordAddChildFailure(e, child, resultBuilder);
                }
            }
            return true;
        }
        return false;
    }

    private static void recordAddChildFailure(YangDataException exception, Element child,
                                              ValidatorResultBuilder resultBuilder) {
        ValidatorRecordBuilder<String, Element> recordBuilder = new ValidatorRecordBuilder<>();
        recordBuilder.setErrorTag(exception.getErrorTag());
        recordBuilder.setErrorPath(child.getUniquePath());
        recordBuilder.setBadElement(child);
        recordBuilder.setErrorMessage(exception.getErrorMsg());
        resultBuilder.addRecord(recordBuilder.build());
    }

    static boolean isConfigTrue(SchemaNode schemaNode) {
        if (schemaNode == null) {
            return true;
        }
        SchemaNodeContainer parentContainer = schemaNode.getParentSchemaNode();
        if (parentContainer instanceof SchemaNode) {
            return isConfigTrue((SchemaNode) parentContainer);
        }
        return true;
    }

    public void processAttributers(YangData yangData, Element element) {
        if (null == element) {
            return;
        }
        if (null != element.attributes()) {
            for (Attribute attribute : element.attributes()) {
                if (null == attribute) {
                    continue;
                }
                yangData.addAttribute(Converter.convert(attribute));
            }
        }
    }




    abstract protected D buildData(Element element,ValidatorResultBuilder validatorResultBuilder);


    @Override
    public D deserialize(Element element, ValidatorResultBuilder validatorResultBuilder) {
        if (null == element) {
            return null;
        }
        if (!element.getQName()
                .equals(org.dom4j.QName.get(getSchemaNode().getIdentifier().getLocalName(),
                        Namespace.get(getSchemaNode().getIdentifier().getNamespace().toString())))) {
            ValidatorRecordBuilder<String, Element> recordBuilder = new ValidatorRecordBuilder<>();
            recordBuilder.setErrorTag(ErrorTag.BAD_ELEMENT);
            recordBuilder.setErrorPath(element.getUniquePath());
            recordBuilder.setBadElement(element);
            recordBuilder
                    .setErrorMessage(new ErrorMessage("incompatible element, schemaNode:"
                            + getSchemaNode().getIdentifier().getQualifiedName()));
            validatorResultBuilder.addRecord(recordBuilder.build());
            return null;
        }
        D data = buildData(element,validatorResultBuilder);
        processAttributers(data,element);
        // if(data instanceof YangDataContainer){
        //     YangDataContainer yangDataContainer = (YangDataContainer) data;
        //     ValidatorResult childrenResult = buildChildrenData(yangDataContainer,element);
        //     validatorResultBuilder.merge(childrenResult);
        // }
        return data;
    }
    abstract protected void buildElement(Element element,YangData<?> yangData);
    protected void serializeChildren(Element element,YangDataContainer yangDataContainer){
        SchemaNodeContainer schemaNodeContainer = (SchemaNodeContainer) (((YangData)yangDataContainer).getSchemaNode());
        List<SchemaNode> schemaChildren = schemaNodeContainer.getTreeNodeChildren();
        if(schemaChildren.isEmpty()){
            return;
        }
        for(SchemaNode dataChild:schemaChildren){
            List<YangData<?>> childData= yangDataContainer
                    .getDataChildren(dataChild.getIdentifier());
            for(YangData<?> childDatum:childData){
                if(childDatum.isDummyNode()){
                    continue;
                }
                YangDataXmlCodec xmlCodec = getInstance(childDatum.getSchemaNode());
                Element childElement = xmlCodec.serialize(childDatum);
                element.add(childElement);
            }
        }
    }
    @Override
    public Element serialize(YangData<?> yangData) {
        Element element = DocumentHelper.createElement(Converter.convert2Dom4jQName(yangData.getQName()));
        if (null != yangData.getAttributes()) {
            element.setAttributes(Converter.convert2Dom4jAttr(element, yangData.getAttributes()));
        }
        buildElement(element,yangData);
        if(yangData instanceof YangDataContainer){
            serializeChildren(element, (YangDataContainer) yangData);
        }

        return element;
    }

}
