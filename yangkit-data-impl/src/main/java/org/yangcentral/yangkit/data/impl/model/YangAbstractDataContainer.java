package org.yangcentral.yangkit.data.impl.model;

import com.google.common.collect.Lists;
import org.jaxen.JaxenException;
import org.jaxen.expr.LocationPath;
import org.jaxen.expr.NameStep;
import org.yangcentral.yangkit.xpath.impl.YangXPathImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.yangcentral.yangkit.common.api.AbsolutePath;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.exception.ErrorAppTag;
import org.yangcentral.yangkit.common.api.exception.ErrorMessage;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecordBuilder;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.data.api.exception.YangDataException;
import org.yangcentral.yangkit.data.api.model.*;
import org.yangcentral.yangkit.data.impl.util.NetconfEditUtil;
import org.yangcentral.yangkit.data.impl.builder.YangDataBuilder;
import org.yangcentral.yangkit.data.impl.util.YangDataUtil;
import org.yangcentral.yangkit.model.api.schema.SchemaPath;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.*;
import org.yangcentral.yangkit.model.api.stmt.ext.YangStructure;
import org.yangcentral.yangkit.model.impl.schema.DescendantSchemaPath;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public class YangAbstractDataContainer implements YangDataContainer {
    private static final Logger logger = LoggerFactory.getLogger(YangAbstractDataContainer.class);
    private YangDataContainer self;
    private SchemaNodeContainer schemaNodeContainer;
    private Map<DataIdentifier,YangData<?>> children = new ConcurrentHashMap<>();

    private List<YangData<?>> childrenList = new ArrayList<>();
    private static final Map<String, List<FilterPathStep>> FILTER_PATH_CACHE = new ConcurrentHashMap<>();

    private static final class FilterPathStep {
        private final String prefix;
        private final String localName;

        private FilterPathStep(String prefix, String localName) {
            this.prefix = prefix;
            this.localName = localName;
        }
    }


    public YangAbstractDataContainer(YangDataContainer yangDataContainer) {
        this.self = yangDataContainer;
        if(self instanceof YangDataDocument){
            YangDataDocument doc = (YangDataDocument) self;
            schemaNodeContainer = YangDataUtil.getSchemaNodeContainerForDocument(doc);
        } else if ( self instanceof YangData){
            schemaNodeContainer = (SchemaNodeContainer) ((YangData<?>) self).getSchemaNode();
        }
    }

    public YangAbstractDataContainer(SchemaNodeContainer schemaNodeContainer) {
        this.schemaNodeContainer = schemaNodeContainer;
    }

    public void setSelf(YangDataContainer self) {
        this.self = self;
    }

    @Override
    public List<YangData<?>> getChildren() {
        return Lists.newArrayList(childrenList);
    }

    @Override
    public YangData<?> getChild(DataIdentifier identifier) {
        if (identifier instanceof PositionalListIdentifier) {
            return getDirectChildByPosition((PositionalListIdentifier) identifier);
        }
        return children.get(identifier);
    }

    @Override
    public List<YangData<?>> getChildren(QName qName) {
        List<YangData<?>> matched = new ArrayList<>();
        for (YangData<?> child : childrenList) {
            if (child.getIdentifier().getQName().equals(qName)) {
                matched.add(child);
            }
        }
        return matched;
    }

    @Override
    public List<YangData<?>> getDataChildren() {
        List<YangData<?>> list = new ArrayList<>();
        for(YangData<?> value: childrenList){
            if(value.isVirtual()){
                if(value instanceof YangDataContainer){
                    list.addAll(((YangDataContainer) value).getDataChildren());
                }
            } else {
                list.add(value);
            }
        }
        return list;
    }

    @Override
    public YangData<?> getDataChild(DataIdentifier identifier) {
        if (identifier instanceof PositionalListIdentifier) {
            return getDataChildByPosition((PositionalListIdentifier) identifier);
        }
        YangData<?> value = children.get(identifier);
        if(value != null && !value.isVirtual()){
            return value;
        }

        Iterator<Map.Entry<DataIdentifier,YangData<?>>> entries = children.entrySet().iterator();
        while(entries.hasNext()){
            Map.Entry<DataIdentifier,YangData<?>> entry = entries.next();
            value = entry.getValue();
            if(value.isVirtual()){
                if(value instanceof YangDataContainer){
                    YangData<?> dataChild = ((YangDataContainer) value).getDataChild(identifier);
                    if(dataChild != null){
                        return dataChild;
                    }
                }
            }
        }

        return null;
    }

    @Override
    public List<YangData<?>> getDataChildren(QName qName) {
        List<YangData<?>> list = new ArrayList<>();
        for(YangData<?> child:childrenList){
            if(child.isVirtual()){
                if(child instanceof YangDataContainer){
                    list.addAll(((YangDataContainer) child).getDataChildren(qName));
                }
            } else if (child.getIdentifier().getQName().equals(qName)){
                list.add(child);
            }
        }
        return list;
    }

    @Override
    public List<YangData<?>> getDataChildren(String name) {
        List<YangData<?>> list = new ArrayList<>();
        for(YangData<?> value:childrenList){
            if(value.isVirtual()){
                if(value instanceof YangDataContainer){
                    list.addAll(((YangDataContainer) value).getDataChildren(name));
                }
            } else if (value.getIdentifier().getQName().getLocalName().equals(name)){
                list.add(value);
            }
        }

        return list;
    }

    @Override
    public List<YangData<?>> getDataChildren(String name, String namespace) {
        return getDataChildren(new QName(namespace,name));
    }

    @Override
    public YangData<?> removeChild(DataIdentifier identifier) {
        YangData<?> child;
        if (identifier instanceof PositionalListIdentifier) {
            child = getDirectChildByPosition((PositionalListIdentifier) identifier);
        } else {
            child = children.remove(identifier);
        }
        if (child == null) {
            return null;
        }
        childrenList.remove(child);
        if (isKeylessList(child)) {
            refreshKeylessListIdentifiers(child.getQName());
        }
        return child;
    }

    @Override
    public void addDataChild(YangData child, boolean autoDelete) throws YangDataException {
        if (!isKeylessList(child)) {
            YangData<?> original = getDataChild(child.getIdentifier());
            if(original != null){
                if(!original.isDummyNode()){
                    throw new YangDataException(ErrorTag.DATA_EXISTS,original.getPath(),
                            new ErrorMessage("the child:"+child.getIdentifier() + " is exists."));
                }
            }
        }

        SchemaNode childSchema = schemaNodeContainer.getTreeNodeChild(child.getSchemaNode().getIdentifier());
        if(null == childSchema){
            AbsolutePath errorPath = new AbsolutePath();
            if(self instanceof YangData){
                errorPath = ((YangData<?>) self).getPath();
            }
            throw new YangDataException(ErrorTag.BAD_ELEMENT, errorPath,
                    new ErrorMessage("unknown data child:"+ child.getSchemaNode().toString()));
        }

        Stack<SchemaNode> descendants = new Stack();
        SchemaNode childParentSchemaNode = childSchema;
        while(childParentSchemaNode != schemaNodeContainer){
            descendants.push(childParentSchemaNode);
            SchemaNodeContainer parentContainer = childParentSchemaNode.getParentSchemaNode();
            if(!(parentContainer instanceof SchemaNode)){
                break;
            }
            childParentSchemaNode = (SchemaNode) parentContainer;
        }

        YangDataContainer yangDataContainer = this.self;

        while( !descendants.isEmpty()) {
            SchemaNode descendant = descendants.pop();
            YangData<?> descendantData = null;
            if(descendant.equals(child.getSchemaNode())){
                yangDataContainer.addChild(child,autoDelete);
                break;
            } else {
                descendantData = yangDataContainer.getChild(
                        new SingleInstanceDataIdentifier(descendant.getIdentifier()));
                if(null == descendantData){
                    descendantData = new YangDataBuilder().getYangData(descendant,null);
                    yangDataContainer.addChild(descendantData,autoDelete);
                }
            }
            yangDataContainer = (YangDataContainer) descendantData;

        }

    }

    @Override
    public void addChild(YangData child, boolean autoDelete) throws YangDataException {
        if( schemaNodeContainer == null){
            return;
        }
        SchemaNode childSchemaNode = schemaNodeContainer.getSchemaNodeChild(child.getSchemaNode().getIdentifier());
        if (childSchemaNode == null){
            AbsolutePath path = new AbsolutePath();
            if (self instanceof YangData){
                path = ((YangData<?>) self).getPath();
            }
            throw new YangDataException(ErrorTag.BAD_ELEMENT,path,
                    new ErrorMessage("Incompatible child occurs. The child's schema node:"
                            + child.getSchemaNode().toString()
                            + " is not the data child of this schema node:"
                            + ((schemaNodeContainer instanceof YangSchemaContext)?"root":schemaNodeContainer.toString())));
        }

        boolean keylessList = isKeylessList(child);
        YangData<?> oldChild = keylessList ? null : getChild(child.getIdentifier());
        if(oldChild != null) {
//            if(oldChild.isDummyNode()){
//                self.removeChild(child.getIdentifier());
//                children.put(child.getIdentifier(),child);
//                return;
//            }
            throw new YangDataException(ErrorTag.DATA_EXISTS,oldChild.getPath(),
                    new ErrorMessage("the child:"+child.getIdentifier() + " is exists."));
        }
        addChildToChildrenList(child);
        child.getContext().setParent(self);
        if(self instanceof YangDataDocument){
            child.getContext().setDocument((YangDataDocument) self);
        } else {
            YangData<?> yangData = (YangData<?>) self;
            child.getContext().setDocument(yangData.getContext().getDocument());
        }
        if (keylessList) {
            refreshKeylessListIdentifiers(child.getQName());
        } else {
            children.put(child.getIdentifier(),child);
        }
    }

    private boolean isKeylessList(YangData<?> child) {
        if (!(child instanceof ListData) || !(child.getSchemaNode() instanceof YangList)) {
            return false;
        }
        YangList list = (YangList) child.getSchemaNode();
        return list.getKey() == null || list.getKey().getkeyNodes().isEmpty();
    }

    private YangData<?> getDirectChildByPosition(PositionalListIdentifier identifier) {
        int currentPosition = 0;
        for (YangData<?> child : childrenList) {
            if (isKeylessList(child) && child.getQName().equals(identifier.getQName())) {
                currentPosition++;
                if (currentPosition == identifier.getPosition()) {
                    return child;
                }
            }
        }
        return null;
    }

    private YangData<?> getDataChildByPosition(PositionalListIdentifier identifier) {
        List<YangData<?>> matched = getDataChildren(identifier.getQName());
        int index = identifier.getPosition() - 1;
        if (index < 0 || index >= matched.size()) {
            return null;
        }
        YangData<?> child = matched.get(index);
        return isKeylessList(child) ? child : null;
    }

    private void refreshKeylessListIdentifiers(QName qName) {
        int position = 0;
        for (YangData<?> child : childrenList) {
            if (!isKeylessList(child) || !child.getQName().equals(qName)) {
                continue;
            }
            position++;
            ((YangDataImpl<?>) child).setIdentifier(
                    new PositionalListIdentifierImpl(qName, position));
            clearPathRecursively(child);
        }
    }

    private void clearPathRecursively(YangData<?> data) {
        data.setPath(null);
        if (data instanceof YangDataContainer) {
            for (YangData<?> child : ((YangDataContainer) data).getChildren()) {
                clearPathRecursively(child);
            }
        }
    }

    private void addChildToChildrenList(YangData<?> child) throws YangDataException {
        String insert = NetconfEditUtil.getInsert(child);
        if (insert == null || !NetconfEditUtil.isUserOrdered(child)) {
            childrenList.add(child);
            return;
        }

        int insertIndex;
        switch (insert) {
            case "first":
                insertIndex = findFirstSiblingIndex(child);
                break;
            case "last":
                insertIndex = findLastSiblingIndex(child) + 1;
                break;
            case "before":
                insertIndex = findRelativeInsertIndex(child, true);
                break;
            case "after":
                insertIndex = findRelativeInsertIndex(child, false);
                break;
            default:
                throw new YangDataException(ErrorTag.BAD_ELEMENT, resolveErrorPath(),
                        new ErrorMessage("unsupported insert attribute value:" + insert));
        }
        childrenList.add(insertIndex, child);
    }

    private int findFirstSiblingIndex(YangData<?> child) {
        for (int i = 0; i < childrenList.size(); i++) {
            YangData<?> sibling = childrenList.get(i);
            if (isSameSchemaSibling(child, sibling)) {
                return i;
            }
        }
        return childrenList.size();
    }

    private int findLastSiblingIndex(YangData<?> child) {
        for (int i = childrenList.size() - 1; i >= 0; i--) {
            YangData<?> sibling = childrenList.get(i);
            if (isSameSchemaSibling(child, sibling)) {
                return i;
            }
        }
        return childrenList.size() - 1;
    }

    private int findRelativeInsertIndex(YangData<?> child, boolean before) throws YangDataException {
        for (int i = 0; i < childrenList.size(); i++) {
            YangData<?> sibling = childrenList.get(i);
            if (!isSameSchemaSibling(child, sibling)) {
                continue;
            }
            if (!matchesInsertReference(child, sibling)) {
                continue;
            }
            return before ? i : i + 1;
        }
        throw new YangDataException(ErrorTag.DATA_MISSING, resolveErrorPath(),
                new ErrorMessage("can not find the reference node for insert="
                        + NetconfEditUtil.getInsert(child)));
    }

    private boolean matchesInsertReference(YangData<?> child, YangData<?> sibling) throws YangDataException {
        if (child instanceof ListData) {
            String keyPredicate = NetconfEditUtil.getKey(child);
            if (keyPredicate == null) {
                throw new YangDataException(ErrorTag.BAD_ELEMENT, resolveErrorPath(),
                        new ErrorMessage("insert before/after for list requires key attribute."));
            }
            return sibling instanceof ListData
                    && NetconfEditUtil.matchesListReference((ListData) sibling, keyPredicate);
        }
        if (child instanceof LeafListData) {
            String value = NetconfEditUtil.getValue(child);
            if (value == null) {
                throw new YangDataException(ErrorTag.BAD_ELEMENT, resolveErrorPath(),
                        new ErrorMessage("insert before/after for leaf-list requires value attribute."));
            }
            return NetconfEditUtil.matchesLeafListReference(sibling, value);
        }
        return false;
    }

    private boolean isSameSchemaSibling(YangData<?> child, YangData<?> sibling) {
        return sibling != null && child.getQName().equals(sibling.getQName());
    }

    private AbsolutePath resolveErrorPath() {
        if (self instanceof YangData) {
            return ((YangData<?>) self).getPath();
        }
        return new AbsolutePath();
    }


    @Override
    public YangData<?> removeDataChild(DataIdentifier identifier) {

        YangData<?> dataChild = getDataChild(identifier);
        if(dataChild == null){
            return null;
        }
        YangDataContainer parent = dataChild.getContext().getParent();
        parent.removeChild(identifier);
        return dataChild;
    }

    private boolean matchUnique(Unique unique,List<YangData<?>> uniqueData,ListData listData,
                                ValidatorResultBuilder validatorResultBuilder){
        List<YangData<?>> matchedUniqueData = new ArrayList<>();
        List<SchemaPath.Descendant> descendants = new ArrayList<>();
        for(Leaf leaf:unique.getUniqueNodes()){
            SchemaPath.Absolute listSchemaPath = listData.getSchemaNode().getSchemaPath();
            List<QName> steps = listSchemaPath == null ? null
                    : listSchemaPath.getRelativeSchemaPath(leaf.getSchemaPath());
            if (steps == null || steps.isEmpty()) {
                ValidatorRecordBuilder<AbsolutePath, YangData<?>> recordBuilder = new ValidatorRecordBuilder<>();
                recordBuilder.setErrorTag(ErrorTag.OPERATION_FAILED);
                recordBuilder.setErrorPath(listData.getPath());
                recordBuilder.setBadElement(listData);
                recordBuilder.setErrorMessage(new ErrorMessage("Cannot resolve unique constraint '"
                        + unique.getArgStr() + "' leaf " + leaf.getIdentifier().getQualifiedName()
                        + " beneath list " + listData.getSchemaNode().getIdentifier().getQualifiedName()
                        + ": missing schema path or invalid ancestry."));
                validatorResultBuilder.addRecord(recordBuilder.build());
                return false;
            }
            descendants.add(new DescendantSchemaPath(steps,listData.getSchemaNode()));
        }
        for (SchemaPath.Descendant descendant : descendants) {
            List<YangData<?>> matched = YangDataUtil.search(listData,descendant);
            if(matched.isEmpty()){
                return false;
            }
            if(matched.size() > 1){
                return false;
            }
            matchedUniqueData.add(matched.get(0));
        }
        if(uniqueData.isEmpty()){
            uniqueData.addAll(matchedUniqueData);
        } else {
            if(!YangDataUtil.equals(uniqueData,matchedUniqueData)){
                return false;
            }
        }
        return true;
    }

    private ValidatorResult checkUniques(YangList list, List<YangData<?>> matchedData){
        ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
        if(list.getUniques().isEmpty() || matchedData.isEmpty()){
            return validatorResultBuilder.build();
        }
        List<Unique> uniques = list.getUniques();
        for(Unique unique:uniques){
            List<YangData<?>> uniqueData = new ArrayList<>();
            int matchCount = 0;
            YangData<?> previous = null;
            for( YangData<?> dataItem:matchedData){
                if(dataItem instanceof ListData){
                    if(matchUnique(unique,uniqueData, (ListData) dataItem, validatorResultBuilder)){
                        matchCount++;
                    }
                    if(matchCount == 1){
                        previous = dataItem;
                    }
                    if(matchCount >1){
                        ValidatorRecordBuilder<AbsolutePath,YangData> validatorRecordBuilder =
                                new ValidatorRecordBuilder<>();
                        validatorRecordBuilder.setErrorTag(ErrorTag.OPERATION_FAILED);
                        validatorRecordBuilder.setErrorAppTag(ErrorAppTag.DATA_NOT_UNIQUE.getName());
                        validatorRecordBuilder.setErrorPath(dataItem.getPath());
                        validatorRecordBuilder.setErrorMessage(new ErrorMessage("data is not unique."+
                                " previous:"+ previous.getPath()));
                        validatorResultBuilder.addRecord(validatorRecordBuilder.build());
                        break;
                    }
                }
            }
            if(matchCount > 1){
                break;
            }
        }
        return validatorResultBuilder.build();
    }
    public boolean isActiveMandatory(SchemaNode schemaNode) {
        if (schemaNode instanceof MandatorySupport) {
            MandatorySupport mandatorySupport = (MandatorySupport)schemaNode;
            if (mandatorySupport.getMandatory() != null) {
                return mandatorySupport.getMandatory().getValue();
            } else {
                return false;
            }
        } else if (schemaNode instanceof MultiInstancesDataNode) {
            MultiInstancesDataNode multiInstancesDataNode = (MultiInstancesDataNode)schemaNode;
            if (multiInstancesDataNode.getMinElements() != null) {
                return multiInstancesDataNode.getMinElements().getValue() > 0;
            } else {
                return false;
            }
        } else {
            if (schemaNode instanceof Container) {
                Container container = (Container)schemaNode;
                if (container.getPresence() != null) {
                    return false;
                }
            }
 
            if (schemaNode instanceof VirtualSchemaNode || schemaNode instanceof Container) {
                SchemaNodeContainer schemaNodeContainer = (SchemaNodeContainer)schemaNode;
 
                for (SchemaNode childNode : schemaNodeContainer.getSchemaNodeChildren()) {
                    if (isActiveMandatory(childNode) && hasNoWhen(childNode)) {
                        return true;
                    }
                }
            }
 
            return false;
        }
    }
 
    private boolean hasNoWhen(SchemaNode schemaNode) {
        if(!(schemaNode instanceof WhenSupport)){
            return true;
        }
        When when = ((WhenSupport)schemaNode).getWhen();
        if(when == null){
            return true;
        }
        return false;
    }

    private ValidatorResult checkMandatory(SchemaNode schemaNode, List<YangData<?>> matchedData) {
        ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
        if(schemaNode.isMandatory()){
            if(matchedData.isEmpty()){
                String partialDataFilter = getPartialDataFilter();
                if (partialDataFilter != null
                        && !isWithinPartialSelection(schemaNode, partialDataFilter)) {
                    return validatorResultBuilder.build();
                }
                //if have when condition, valuate this when condition,if true, report error
                YangData<?> dummyNode = new YangDataBuilder().getYangData(schemaNode,null);
                dummyNode.setDummyNode(true);
                try {
                    self.addChild(dummyNode);
                    boolean result = dummyNode.checkWhen();
                    if(result && isActiveMandatory(schemaNode)){
                        ValidatorRecordBuilder<AbsolutePath,YangData<?>> validatorRecordBuilder =
                                new ValidatorRecordBuilder<>();
                        validatorRecordBuilder.setErrorTag(ErrorTag.DATA_MISSING);
                        validatorRecordBuilder.setErrorPath((self instanceof YangDataDocument)?new AbsolutePath():
                                ((YangData)self).getPath());
                        validatorRecordBuilder.setErrorMessage(new ErrorMessage("missing mandatory schema node:"
                                + schemaNode.getIdentifier().getQualifiedName()));
                        validatorResultBuilder.addRecord(validatorRecordBuilder.build());
                    }
                    self.removeChild(dummyNode.getIdentifier());
                } catch (YangDataException | JaxenException e) {
                    self.removeChild(dummyNode.getIdentifier());
                    logger.warn("Failed to check when condition for mandatory node {}: {}", schemaNode.getIdentifier().getQualifiedName(), e.getMessage());
                }
            }
            else {
                //check whether match the min-elements and max-elements for multi-instance schema node
                if(schemaNode instanceof MultiInstancesDataNode){
                    MultiInstancesDataNode multiInstancesDataNode = (MultiInstancesDataNode) schemaNode;
                    int minElements =0;
                    int maxElements = Integer.MAX_VALUE;
                    if(multiInstancesDataNode.getMinElements() != null){
                        minElements = multiInstancesDataNode.getMinElements().getValue();
                    }

                    if(multiInstancesDataNode.getMaxElements() != null
                            && !multiInstancesDataNode.getMaxElements().isUnbounded()){
                        maxElements = multiInstancesDataNode.getMaxElements().getValue();
                    }

                    int size = matchedData.size();
                    String partialDataFilter = getPartialDataFilter();
                    boolean minimumApplies =
                            partialDataFilter == null
                                    || isWithinPartialSelection(schemaNode, partialDataFilter);
                    if((minimumApplies && size < minElements) || size > maxElements){
                        ValidatorRecordBuilder<AbsolutePath,YangData<?>> validatorRecordBuilder =
                                new ValidatorRecordBuilder<>();
                        validatorRecordBuilder.setErrorTag(ErrorTag.OPERATION_FAILED);
                        validatorRecordBuilder.setErrorPath((self instanceof YangDataDocument)?new AbsolutePath():
                                ((YangData)self).getPath());
                        if(size < minElements){
                            validatorRecordBuilder.setErrorAppTag(ErrorAppTag.TOO_FEW_ELEMENTS.getName());
                            validatorRecordBuilder.setErrorMessage(new ErrorMessage("too few elements for node:"
                            + schemaNode.getIdentifier().getQualifiedName() + " min-elements:"+ minElements));
                        } else {
                            validatorRecordBuilder.setErrorAppTag(ErrorAppTag.TOO_MANY_ELEMENTS.getName());
                            validatorRecordBuilder.setErrorMessage(new ErrorMessage("too many elements for node:"
                                    + schemaNode.getIdentifier().getQualifiedName() + " max-elements:"+ maxElements));
                        }
                        validatorResultBuilder.addRecord(validatorRecordBuilder.build());
                    }

                }
            }
        }
        return validatorResultBuilder.build();
    }

    private String getPartialDataFilter() {
        YangDataDocument document =
                self instanceof YangDataDocument
                        ? (YangDataDocument) self
                        : self instanceof YangData
                                ? ((YangData<?>) self).getContext().getDocument()
                                : null;
        return document == null ? null : document.getPartialDataFilter();
    }

    static boolean isWithinPartialSelection(SchemaNode schemaNode, String filter) {
        if (schemaNode == null) {
            return true;
        }
        org.yangcentral.yangkit.model.api.schema.YangSchemaContext schemaContext =
                schemaNode.getContext().getSchemaContext();
        if (!isValidPartialDataFilter(filter, schemaContext)) {
            return true;
        }
        List<FilterPathStep> filterSteps =
                FILTER_PATH_CACHE.computeIfAbsent(filter, YangAbstractDataContainer::parseFilterPath);
        List<QName> schemaPath = getEffectiveSchemaPath(schemaNode);
        if (schemaPath.isEmpty()) {
            return false;
        }
        List<String> namespaces = new ArrayList<>();
        String currentNamespace = null;
        for (FilterPathStep step : filterSteps) {
            if (step.prefix != null && !step.prefix.isEmpty()) {
                currentNamespace = resolvePrefixNamespace(step.prefix, schemaContext);
            }
            if (currentNamespace == null) {
                return false;
            }
            namespaces.add(currentNamespace);
        }
        for (int offset = 0; offset + filterSteps.size() <= schemaPath.size(); offset++) {
            boolean matches = true;
            for (int index = 0; index < filterSteps.size(); index++) {
                QName qName = schemaPath.get(offset + index);
                if (!filterSteps.get(index).localName.equals(qName.getLocalName())
                        || !namespaces.get(index).equals(qName.getNamespace().toString())) {
                    matches = false;
                    break;
                }
            }
            if (matches) {
                return true;
            }
        }
        return false;
    }

    static boolean isValidPartialDataFilter(
            String filter, org.yangcentral.yangkit.model.api.schema.YangSchemaContext schemaContext) {
        if (filter == null || schemaContext == null) {
            return false;
        }
        List<FilterPathStep> filterSteps =
                FILTER_PATH_CACHE.computeIfAbsent(filter, YangAbstractDataContainer::parseFilterPath);
        if (filterSteps.isEmpty()) {
            return false;
        }
        String currentNamespace = null;
        for (FilterPathStep step : filterSteps) {
            if (step.prefix != null && !step.prefix.isEmpty()) {
                currentNamespace = resolvePrefixNamespace(step.prefix, schemaContext);
            }
            if (currentNamespace == null) {
                return false;
            }
        }
        return true;
    }

    private static List<QName> getEffectiveSchemaPath(SchemaNode schemaNode) {
        if (schemaNode instanceof Augment) {
            SchemaPath targetPath = ((Augment) schemaNode).getTargetPath();
            return targetPath != null && targetPath.isAbsolute()
                    ? targetPath.getPath()
                    : Collections.emptyList();
        }
        try {
            SchemaPath.Absolute schemaPath = schemaNode.getSchemaPath();
            if (schemaPath != null) {
                return schemaPath.getPath();
            }
        } catch (IllegalArgumentException e) {
            if (!"un-support".equals(e.getMessage())) {
                throw e;
            }
        }

        SchemaNodeContainer parent = schemaNode.getParentSchemaNode();
        List<QName> parentPath;
        if (parent instanceof Augment) {
            SchemaPath targetPath = ((Augment) parent).getTargetPath();
            if (targetPath == null || !targetPath.isAbsolute()) {
                return Collections.emptyList();
            }
            parentPath = targetPath.getPath();
        } else if (parent instanceof SchemaNode) {
            parentPath = getEffectiveSchemaPath((SchemaNode) parent);
        } else {
            return Collections.emptyList();
        }
        if (parentPath.isEmpty()) {
            return Collections.emptyList();
        }
        List<QName> effectivePath = new ArrayList<>(parentPath);
        effectivePath.add(schemaNode.getIdentifier());
        return effectivePath;
    }

    private static List<FilterPathStep> parseFilterPath(String filter) {
        try {
            Object expression = new YangXPathImpl(filter).getRootExpr();
            if (!(expression instanceof LocationPath)
                    || !((LocationPath) expression).isAbsolute()) {
                return Collections.emptyList();
            }
            List<FilterPathStep> steps = new ArrayList<>();
            for (Object step : ((LocationPath) expression).getSteps()) {
                if (!(step instanceof NameStep)
                        || ((NameStep) step).getAxis() != org.jaxen.saxpath.Axis.CHILD) {
                    return Collections.emptyList();
                }
                NameStep nameStep = (NameStep) step;
                steps.add(new FilterPathStep(nameStep.getPrefix(), nameStep.getLocalName()));
            }
            return steps;
        } catch (JaxenException e) {
            return Collections.emptyList();
        }
    }

    private static String resolvePrefixNamespace(
            String prefix, org.yangcentral.yangkit.model.api.schema.YangSchemaContext schemaContext) {
        for (org.yangcentral.yangkit.model.api.stmt.Module module : schemaContext.getModules()) {
            if (prefix.equals(module.getModuleId().getModuleName())) {
                return module.getMainModule().getNamespace().getUri().toString();
            }
            org.yangcentral.yangkit.model.api.schema.ModuleId imported = module.getPrefixes().get(prefix);
            if (imported != null) {
                org.yangcentral.yangkit.model.api.stmt.Module importedModule =
                    schemaContext.getModule(imported).orElse(null);
                if (importedModule != null && importedModule.getMainModule() != null) {
                    return importedModule.getMainModule().getNamespace().getUri().toString();
                }
            }
        }
        return null;
    }

    @Override
    public ValidatorResult validateChildren() {
        ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
        //build schema children match record map
        Map<QName,List<YangData<?>>> matchRecord = new ConcurrentHashMap<>();
        for(SchemaNode schemaNode: schemaNodeContainer.getSchemaNodeChildren()){
            if(YangDataUtil.onlyConfig(self)){
                if(!schemaNode.isConfig()){
                    continue;
                }
            }
            matchRecord.put(schemaNode.getIdentifier(),new ArrayList<YangData<?>>());
        }
        for(YangData<?> child:self.getChildren()){
            SchemaNode schemaNode = child.getSchemaNode();
            // Strict by default: unknown schema nodes and inactive nodes (if-feature disabled or
            // deviated not-supported) are errors. In lenient mode (partial YANG Library schemas)
            // inactive nodes are accepted as-is; constraint checks are still skipped for them.
            if(!matchRecord.containsKey(schemaNode.getIdentifier())
                    || (!schemaNode.isActive() && !getValidationOptions().isEnabled())){
                //inactive or unknown schema node, report error
                ValidatorRecordBuilder<AbsolutePath,YangData<?>> validatorRecordBuilder =
                        new ValidatorRecordBuilder<>();
                validatorRecordBuilder.setErrorTag(ErrorTag.UNKNOWN_ELEMENT);
                validatorRecordBuilder.setErrorPath((self instanceof YangDataDocument)?new AbsolutePath():
                        ((YangData)self).getPath());
                validatorRecordBuilder.setErrorMessage(new ErrorMessage("unknown schema node:"
                        + schemaNode.getArgStr()));
                validatorResultBuilder.addRecord(validatorRecordBuilder.build());
                continue;
            }
            if(!schemaNode.isActive()){
                // inactive node accepted (lenient mode) — skip constraint validation below
                continue;
            }
            List<YangData<?>> matchedData = matchRecord.get(schemaNode.getIdentifier());
            matchedData.add(child);
        }

        for(Map.Entry<QName,List<YangData<?>>> entry :matchRecord.entrySet()){
            SchemaNode schemaNode = schemaNodeContainer.getSchemaNodeChild(entry.getKey());
            if (!schemaNode.isActive()) {
                continue;
            }
            //check mandatory
            validatorResultBuilder.merge(checkMandatory(schemaNode,entry.getValue()));
            //check unique
            if(schemaNode instanceof YangList){
                validatorResultBuilder.merge(checkUniques((YangList) schemaNode,entry.getValue()));
            }
        }
        for(YangData<?> child:self.getChildren()){
            validatorResultBuilder.merge(child.validate());
        }
        return validatorResultBuilder.build();
    }

    private org.yangcentral.yangkit.model.api.LenientValidationOptions getValidationOptions() {
        if (self instanceof YangDataDocument) {
            return ((YangDataDocument) self).getSchemaContext().getValidationOptions();
        }
        YangData data = (YangData) self;
        return data.getSchemaNode().getContext().getSchemaContext().getValidationOptions();
    }

    @Override
    public List<YangDataCompareResult> compareChildren(YangDataContainer another) {
        List<YangDataCompareResult> results = new ArrayList<>();
        List<YangData<?>> children = self.getDataChildren();
        List<YangData<?>> oChildren = another.getDataChildren();
        Map<DataIdentifier,YangData<?>> map = new ConcurrentHashMap<>();
        AbsolutePath path = new AbsolutePath();
        if(!(self instanceof YangDataDocument)){
            path = ((YangData)self).getPath();
        }
        for(YangData<?> child: children){
            YangData<?> oChild = another.getDataChild(child.getIdentifier());
            if(oChild == null){
                //delete
                results.add(new YangCompareResultImpl(path,DifferenceType.NONE,null,child));
            } else {
                //change?
                results.addAll(child.compare(oChild));
                map.put(child.getIdentifier(),oChild);
            }
        }
        for(YangData<?> oChild:another.getDataChildren()){
            if(map.get(oChild.getIdentifier())== null){
                //new
                results.add(new YangCompareResultImpl(path,DifferenceType.NEW,oChild,null));
            }
        }
        return results;
    }


}
