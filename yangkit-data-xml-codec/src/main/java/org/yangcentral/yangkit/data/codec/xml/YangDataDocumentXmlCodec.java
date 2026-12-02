package org.yangcentral.yangkit.data.codec.xml;

import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.codec.AnydataValidationContextResolver;
import org.yangcentral.yangkit.data.api.codec.AnydataValidationOptions;
import org.yangcentral.yangkit.data.api.codec.YangDataDocumentCodec;
import org.yangcentral.yangkit.data.api.model.YangData;
import org.yangcentral.yangkit.data.api.model.YangDataContainer;
import org.yangcentral.yangkit.data.api.model.YangDataDocument;
import org.yangcentral.yangkit.data.impl.model.YangDataDocumentImpl;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNodeContainer;
import org.yangcentral.yangkit.utils.xml.Converter;
import org.dom4j.Attribute;
import org.dom4j.Document;
import org.dom4j.DocumentHelper;
import org.dom4j.Element;
import java.util.List;

public class YangDataDocumentXmlCodec implements YangDataDocumentCodec<Element> {
    private YangSchemaContext schemaContext;
    private boolean onlyConfig; // Filter non-config data
    private AnydataValidationContextResolver anydataValidationContextResolver;
    /**
     * Whether unrecognized / inactive elements are reported as validator records. Turned off only for
     * opaque {@code anydata} payloads that are validated against the enclosing schema as a fallback.
     */
    private boolean reportUnknownElements = true;

    public YangDataDocumentXmlCodec(YangSchemaContext schemaContext) {
        this.schemaContext = schemaContext;
        this.onlyConfig = false; // Default: include all data
    }
    
    public YangDataDocumentXmlCodec(YangSchemaContext schemaContext, boolean onlyConfig) {
        this.schemaContext = schemaContext;
        this.onlyConfig = onlyConfig;
    }

    @Override
    public YangSchemaContext getSchemaContext() {
        return schemaContext;
    }

    protected ValidatorResult buildChildrenData(YangDataContainer yangDataContainer, Element element){
        return YangDataXmlCodec.buildChildrenData(
                yangDataContainer, element, onlyConfig, anydataValidationContextResolver, reportUnknownElements);
    }

    /**
     * Package-private, used by the {@code anydata} codec: an anydata payload that only falls back to
     * the enclosing schema must not report every one of its elements as unrecognized.
     */
    YangDataDocumentXmlCodec reportUnknownElements(boolean reportUnknownElements) {
        this.reportUnknownElements = reportUnknownElements;
        return this;
    }
    
    @Override
    public YangDataDocument deserialize(Element root, ValidatorResultBuilder validatorResultBuilder) {
        return deserialize(root, validatorResultBuilder, (AnydataValidationContextResolver) null);
    }

    @Override
    public YangDataDocument deserialize(Element root, ValidatorResultBuilder validatorResultBuilder,
                                        AnydataValidationContextResolver resolver) {
        if (null == root) {
            return null;
        }
        this.anydataValidationContextResolver = resolver;
        org.yangcentral.yangkit.common.api.QName docQName = Converter.convert(root.getQName());

        YangDataDocument yangDataDocument = new YangDataDocumentImpl(docQName, schemaContext);
        processAttributers(yangDataDocument, root);
        YangDataContainer yangDataContainer = yangDataDocument;
        validatorResultBuilder.merge(buildChildrenData(yangDataContainer,root));

        return yangDataDocument;
    }

    @Override
    public YangDataDocument deserialize(Element root, ValidatorResultBuilder validatorResultBuilder,
                                        AnydataValidationOptions options) {
        return deserialize(root, validatorResultBuilder, (AnydataValidationContextResolver) options);
    }

    /**
     * Deserializes an XML fragment into a YangData subtree anchored at an arbitrary (non top-level)
     * schema node.
     *
     * <p><b>Why this exists.</b> {@link #deserialize(Element, ValidatorResultBuilder)} is
     * document-level: the root element's QName becomes the document's QName (hence the requirement
     * that the payload be wrapped in a top-level element), and neither public codec interface has a
     * "mount point" parameter. So "parse this fragment with <i>this</i> node as the anchor" cannot be
     * expressed through the public API, and callers end up re-implementing
     * {@code buildChildrenData} by hand -- a second copy of the same semantics that silently rots
     * (and typically differs: it merges instead of adding, runs bottom-up so the {@code document}
     * link is null while the subtree is being built, and swallows failures without a
     * {@code ValidatorRecord}).</p>
     *
     * <p><b>Order is part of the contract.</b> A node is parsed, then <b>immediately mounted</b>
     * (establishing the parent/document links), and only then are its children parsed. Building the
     * subtree bottom-up, or keeping the anchor detached until the end, breaks three things:
     * {@code buildChildrenData} takes its schema anchor from the container it is given and re-reads
     * the child with {@code getDataChild}, so an unmounted node never recurses and the whole subtree
     * silently disappears; children mounted before their parent have a null {@code document} link;
     * and {@link YangData#getPath()} returns null or throws when the parent chain is broken -- while
     * it is the only source of an {@code AbsolutePath}.</p>
     *
     * <p>Every child is added with {@code addDataChild}, so a duplicate container or a duplicate list
     * key is recorded as {@code DATA_EXISTS} instead of being silently merged (last write wins).</p>
     *
     * @param anchorSchemaNode schema node the fragment is anchored at; may be any node, not only a
     *                         top-level one
     * @param element          XML fragment whose content matches {@code anchorSchemaNode}; its own
     *                         element name/namespace are not validated here
     * @param validatorResultBuilder destination for validation records; may be null
     * @return the anchored YangData node with its subtree, or {@code null} when the anchor cannot be
     *         resolved or the fragment does not represent the anchor node
     */
    public YangData<?> deserializeSubtree(SchemaNode anchorSchemaNode, Element element,
                                          ValidatorResultBuilder validatorResultBuilder) {
        if (null == anchorSchemaNode || null == element) {
            return null;
        }
        ValidatorResultBuilder resultBuilder =
                validatorResultBuilder == null ? new ValidatorResultBuilder() : validatorResultBuilder;

        YangDataXmlCodec<?, ?> xmlCodec = YangDataXmlCodec.getInstance(
                anchorSchemaNode, anydataValidationContextResolver, element.getUniquePath());
        if (null == xmlCodec) {
            return null;
        }
        // 1) Build the anchor node itself (without children).
        YangData<?> anchorData = xmlCodec.deserialize(element, resultBuilder);
        if (null == anchorData) {
            return null;
        }
        if (!(anchorData instanceof YangDataContainer) || !(anchorSchemaNode instanceof SchemaNodeContainer)) {
            return anchorData;
        }
        // 2) Recurse with the anchor node as the schema anchor: the anchor is mounted first, so the
        //    child lookups (and the document link of every descendant) resolve.
        ValidatorResult childrenResult = YangDataXmlCodec.buildChildrenData(
                (YangDataContainer) anchorData, element,
                onlyConfig, anydataValidationContextResolver, reportUnknownElements);
        resultBuilder.merge(childrenResult);
        return anchorData;
    }

    public YangDataDocument deserialize(Document element, ValidatorResultBuilder resultBuilder) {
        return deserialize(element, resultBuilder, (AnydataValidationContextResolver) null);
    }

    public YangDataDocument deserialize(Document element, ValidatorResultBuilder resultBuilder,
                                        AnydataValidationContextResolver resolver) {
        if (null == element) {
            return null;
        }
        Element root = element.getRootElement();
        return deserialize(root, resultBuilder, resolver);
    }

    public YangDataDocument deserialize(Document element, ValidatorResultBuilder resultBuilder,
                                        AnydataValidationOptions options) {
        return deserialize(element, resultBuilder, (AnydataValidationContextResolver) options);
    }



    public void processAttributers(YangDataDocument yangData, Element element) {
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



    private void buildAttributes(Element element, List<org.yangcentral.yangkit.common.api.Attribute> attributes) {
        if (null == attributes) {
            return;
        }
        List<Attribute> dom4jAttributes = Converter.convert2Dom4jAttr(element, attributes);
        element.setAttributes(dom4jAttributes);
    }

    @Override
    public Element serialize(YangDataDocument yangDataDocument) {
        if (null == yangDataDocument) {
            return null;
        }

        Element root = DocumentHelper.createElement(Converter.convert2Dom4jQName(yangDataDocument.getQName()));
        buildAttributes(root, yangDataDocument.getAttributes());
        // Document document = DocumentHelper.createDocument(root);

        List<YangData<?>> children = yangDataDocument.getDataChildren();
        if (null == children) {
            return root;
        }
        for (YangData child : children) {
            if (null == child || child.isDummyNode()) {
                continue;
            }
            
            // Filter non-config data during serialization if onlyConfig is true
            if (onlyConfig && !YangDataXmlCodec.isConfigTrue(child.getSchemaNode())) {
                continue; // Skip non-config data
            }
            
            Element childElement = YangDataXmlCodec
                    .getInstance(child.getSchemaNode())
                    .serialize(child);
            root.add(childElement);
        }
        return root;
    }
    
}
