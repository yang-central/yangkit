package org.yangcentral.yangkit.xpath.impl;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

import org.jaxen.expr.AdditiveExpr;
import org.jaxen.expr.BinaryExpr;
import org.jaxen.expr.EqualityExpr;
import org.jaxen.expr.Expr;
import org.jaxen.expr.FunctionCallExpr;
import org.jaxen.expr.LocationPath;
import org.jaxen.expr.MultiplicativeExpr;
import org.jaxen.expr.PathExpr;
import org.jaxen.expr.Predicate;
import org.jaxen.expr.Predicated;
import org.jaxen.expr.RelationalExpr;
import org.jaxen.expr.Step;
import org.jaxen.saxpath.Axis;
import org.yangcentral.yangkit.base.ErrorCode;
import org.yangcentral.yangkit.base.Position;
import org.yangcentral.yangkit.common.api.Builder;
import org.yangcentral.yangkit.common.api.BuilderFactory;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.exception.ErrorMessage;
import org.yangcentral.yangkit.common.api.exception.ErrorTag;
import org.yangcentral.yangkit.common.api.exception.Severity;
import org.yangcentral.yangkit.common.api.validate.ValidatorRecordBuilder;
import org.yangcentral.yangkit.common.api.validate.ValidatorResult;
import org.yangcentral.yangkit.common.api.validate.ValidatorResultBuilder;
import org.yangcentral.yangkit.model.api.stmt.ModelException;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNodeContainer;
import org.yangcentral.yangkit.model.api.stmt.WhenSupport;
import org.yangcentral.yangkit.model.api.stmt.YangList;
import org.yangcentral.yangkit.model.api.stmt.YangStatement;
import org.yangcentral.yangkit.util.ModelUtil;
import org.yangcentral.yangkit.xpath.YangXPath;

public class YangXPathValidator extends YangXPathBaseVisitor<ValidatorResult, Object, YangXPathContext> {
   public static final int VALIDATE_TYPE_MUST = 0;
   public static final int VALIDATE_TYPE_WHEN = 1;
   public static final int VALIDATE_TYPE_LEAFREF = 2;
   public static final int VALIDATE_TYPE_INSTANCE_IDENTIFIER = 3;
   private int validateType = 0;
   // Key coverage depends on the mounted list. Never write it back to shared syntax.
   private Set<LocationPath> incompleteKeys;

   private boolean missingKeys(Expr expr) {
      if (!(expr instanceof LocationPath) || !((LocationPath) expr).isAbsolute()) return false;
      if (getYangXPath() instanceof CompiledXPath.Bound) {
         return incompleteKeys != null && incompleteKeys.contains(expr);
      }
      return expr instanceof YangLocationPathImpl && !((YangLocationPathImpl) expr).isStrictPath();
   }

   public YangXPathValidator(YangXPath yangXPath, YangXPathContext context, BuilderFactory<ValidatorResult> builderFactory) {
      super(yangXPath, context, builderFactory);
   }

   public YangXPathValidator(YangXPath yangXPath, YangXPathContext context, BuilderFactory<ValidatorResult> builderFactory, int validateType) {
      super(yangXPath, context, builderFactory);
      this.validateType = validateType;
   }

   private ValidatorResult checkPredicateForLeafref(Predicate predicate, Object context) {
      Builder<ValidatorResult> builder = this.getBuilderFactory().getBuilder();
      Expr exprLHS;
      ValidatorRecordBuilder validatorRecordBuilder;
      if (!(context instanceof YangList)) {
         validatorRecordBuilder = new ValidatorRecordBuilder();
         validatorRecordBuilder.setBadElement(this.getContext().getDefineNode());
         validatorRecordBuilder.setErrorPath(this.getContext().getDefineNode().getElementPosition());
         exprLHS = null;
         String nodeName;
         if (context instanceof SchemaNodeContainer && ((SchemaNodeContainer)context).isSchemaTreeRoot()) {
            nodeName = "/";
         } else {
            nodeName = ((SchemaNode)context).getIdentifier().getQualifiedName();
         }

         validatorRecordBuilder.setErrorMessage(new ErrorMessage(ErrorCode.INVALID_XPATH_LEAFREF_PREDICATE_ONLY_LIST.toString(new String[]{"xpath=" + this.getYangXPath().toString(), "predicate=" + predicate.getText(), "nodename=" + nodeName})));
         ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
         validatorResultBuilder.addRecord(validatorRecordBuilder.build());
         builder.merge(validatorResultBuilder.build());
         return builder.build();
      } else if (!(predicate.getExpr() instanceof EqualityExpr)) {
         validatorRecordBuilder = new ValidatorRecordBuilder();
         validatorRecordBuilder.setBadElement(this.getContext().getDefineNode());
         validatorRecordBuilder.setErrorPath(this.getContext().getDefineNode().getElementPosition());
         validatorRecordBuilder.setErrorMessage(new ErrorMessage(ErrorCode.INVALID_XPATH_LEAFREF_PREDICATE_MUST_EQUALITY.toString(new String[]{"xpath=" + this.getYangXPath().toString()})));
         ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
         validatorResultBuilder.addRecord(validatorRecordBuilder.build());
         builder.merge(validatorResultBuilder.build());
         return builder.build();
      } else {
         EqualityExpr equalityExpr = (EqualityExpr)predicate.getExpr();
         exprLHS = equalityExpr.getLHS();
         if (!(exprLHS instanceof LocationPath)) {
            validatorRecordBuilder = new ValidatorRecordBuilder();
            validatorRecordBuilder.setBadElement(this.getContext().getDefineNode());
            validatorRecordBuilder.setErrorPath(this.getContext().getDefineNode().getElementPosition());
            validatorRecordBuilder.setErrorMessage(new ErrorMessage(ErrorCode.INVALID_XPATH_LEAFREF_PREDICATE_MUST_KEY.toString(new String[]{"xpath=" + this.getYangXPath().toString(), "nodename=" + exprLHS.getText()})));
            ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
            validatorResultBuilder.addRecord(validatorRecordBuilder.build());
            builder.merge(validatorResultBuilder.build());
            return builder.build();
         } else {
            YangLocationPathImpl keyLocation = (YangLocationPathImpl)exprLHS;

            try {
               YangXPathContext keyXPathContext = this.getContext().newContext();
               keyXPathContext.setCurrentNode(context);
               SchemaNode keyNode = keyLocation.getTargetSchemaNode(keyXPathContext);
               if (((YangList)context).getKey().getKeyNode(keyNode.getIdentifier()) == null) {
                  validatorRecordBuilder = new ValidatorRecordBuilder();
                  validatorRecordBuilder.setBadElement(keyXPathContext.getDefineNode());
                  validatorRecordBuilder.setErrorPath(keyXPathContext.getDefineNode().getElementPosition());
                  validatorRecordBuilder.setErrorMessage(new ErrorMessage(ErrorCode.INVALID_XPATH_LEAFREF_PREDICATE_MUST_KEY.toString(new String[]{"xpath=" + this.getYangXPath().toString(), "nodename=" + ((SchemaNode)context).getIdentifier().getQualifiedName()})));
                  ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
                  validatorResultBuilder.addRecord(validatorRecordBuilder.build());
                  builder.merge(validatorResultBuilder.build());
               }
            } catch (ModelException e) {
//               validatorRecordBuilder = new ValidatorRecordBuilder();
//               validatorRecordBuilder.setBadElement(e.getElement());
//               validatorRecordBuilder.setErrorPath(e.getElement().getElementPosition());
//               validatorRecordBuilder.setSeverity(e.getSeverity());
//               validatorRecordBuilder.setErrorMessage(new ErrorMessage(e.getDescription()));
//               ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
//               validatorResultBuilder.addRecord(validatorRecordBuilder.build());
//               builder.merge(validatorResultBuilder.build());
               return builder.build();
            }

            return builder.build();
         }
      }
   }

   private ModelException invalidXPath(String message) {
      return new ModelException(Severity.WARNING, this.getContext().getDefineNode(),
              ErrorCode.INVALID_XPATH.getFieldName() + " xpath=" + this.getYangXPath().toString()
                      + (message == null || message.isEmpty() ? "" : " " + message));
   }

   private void addMissingPredicatesRecord(Builder<ValidatorResult> builder) {
      ValidatorRecordBuilder<Position, YangStatement> validatorRecordBuilder = new ValidatorRecordBuilder();
      validatorRecordBuilder.setBadElement(this.getContext().getDefineNode());
      validatorRecordBuilder.setSeverity(ErrorCode.MISSING_PREDICATES.getSeverity());
      validatorRecordBuilder.setErrorPath(this.getContext().getDefineNode().getElementPosition());
      validatorRecordBuilder.setErrorMessage(new ErrorMessage(ErrorCode.MISSING_PREDICATES.toString(new String[]{"xpath=" + this.getYangXPath().toString(), "listNode="})));
      ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
      validatorResultBuilder.addRecord(validatorRecordBuilder.build());
      builder.merge(validatorResultBuilder.build());
   }

   private QName resolveStepQName(YangNameStep nameStep) throws ModelException {
      String prefix = nameStep.getPrefix();
      String localName = nameStep.getLocalName();
      URI namespace;
      if (prefix != null && prefix.length() > 0) {
         Module module = ModelUtil.findModuleByPrefix(this.getContext().getYangContext(), prefix);
         if (null == module) {
            throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(),
                    ErrorCode.INVALID_PREFIX.toString(new String[]{"name=" + prefix}));
         }

         namespace = module.getMainModule().getNamespace().getUri();
      } else {
         Object contextNode = this.getContext().getContextNode();
         if (contextNode instanceof Module) {
            Module curModule = (Module) contextNode;
            namespace = curModule.getMainModule().getNamespace().getUri();
            prefix = curModule.getSelfPrefix();
         } else {
            namespace = ((SchemaNode) contextNode).getIdentifier().getNamespace();
            prefix = ((SchemaNode) contextNode).getIdentifier().getPrefix();
         }
      }

      return new QName(namespace, prefix, localName);
   }

   private void validateCandidateNode(SchemaNode child, Object currentNode) throws ModelException {
      if (this.getContext().getDefineNode().isActive() && !child.isActive()) {
         throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(),
                 ErrorCode.INVALID_XPATH_INACTIVE_CHILD.toString(new String[]{
                         "xpath=" + this.getYangXPath().toString(),
                         "nodename=" + (!(currentNode instanceof SchemaNodeContainer)
                                 || !((SchemaNodeContainer) currentNode).isSchemaTreeRoot()
                                 ? ((SchemaNode) currentNode).getIdentifier().getQualifiedName() : "/"),
                         "child=" + child.getIdentifier().getQualifiedName()}));
      }

      if (this.getContext().getContextNode() instanceof SchemaNode
              && ((SchemaNode) this.getContext().getContextNode()).isConfig()
              && !child.isConfig()) {
         throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(),
                 ErrorCode.INVALID_XPATH_UNCMPATIBLE_CHILD.toString(new String[]{
                         "xpath=" + this.getYangXPath().toString(),
                         "nodename=" + (!(currentNode instanceof SchemaNodeContainer)
                                 || !((SchemaNodeContainer) currentNode).isSchemaTreeRoot()
                                 ? ((SchemaNode) currentNode).getIdentifier().getQualifiedName() : "/"),
                         "context=" + ((SchemaNode) this.getContext().getContextNode()).getIdentifier().getQualifiedName()}));
      }

      if (child instanceof WhenSupport && this.validateType == VALIDATE_TYPE_WHEN) {
         WhenSupport whenSupport = (WhenSupport) child;
         if (whenSupport.getWhen() != null) {
            ValidatorResult whenResult = whenSupport.validateWhen();
            if (!whenResult.isOk()) {
               throw new ModelException(Severity.WARNING, child, whenResult.toString());
            }
         }
      }
   }

   private void collectDescendants(SchemaNodeContainer parent, List<SchemaNode> descendants) {
      for (SchemaNode child : parent.getTreeNodeChildren()) {
         descendants.add(child);
         if (child instanceof SchemaNodeContainer) {
            collectDescendants((SchemaNodeContainer) child, descendants);
         }
      }
   }

   private List<SchemaNode> matchAxisCandidates(List<SchemaNode> candidates, Step step, Object currentNode) throws ModelException {
      List<SchemaNode> matched = new ArrayList<>();
      if (!(step instanceof YangNameStep)) {
         for (SchemaNode candidate : candidates) {
            validateCandidateNode(candidate, currentNode);
            matched.add(candidate);
         }
         return matched;
      }

      YangNameStep nameStep = (YangNameStep) step;
      if (nameStep.isMatchesAnyName()) {
         for (SchemaNode candidate : candidates) {
            validateCandidateNode(candidate, currentNode);
            matched.add(candidate);
         }
         return matched;
      }

      QName candidateQName = resolveStepQName(nameStep);
      for (SchemaNode candidate : candidates) {
         if (candidate.getIdentifier().equals(candidateQName)) {
            validateCandidateNode(candidate, currentNode);
            matched.add(candidate);
         }
      }

      if (matched.isEmpty()) {
         throw invalidXPath("unrecognized step=" + step.getText());
      }
      return matched;
   }

   private List<SchemaNode> getAncestorCandidates(Object currentNode, boolean includeSelf) throws ModelException {
      if (!(currentNode instanceof SchemaNode)) {
         throw invalidXPath("ancestor axis requires schema node context");
      }

      List<SchemaNode> candidates = new ArrayList<>();
      SchemaNode current = (SchemaNode) currentNode;
      if (includeSelf) {
         candidates.add(current);
      }

      SchemaNodeContainer parent = current.getParentSchemaNode();
      while (parent instanceof SchemaNode) {
         candidates.add((SchemaNode) parent);
         parent = ((SchemaNode) parent).getParentSchemaNode();
      }
      return candidates;
   }

   private List<SchemaNode> getDescendantCandidates(Object currentNode, boolean includeSelf) throws ModelException {
      if (!(currentNode instanceof SchemaNodeContainer)) {
         throw invalidXPath("descendant axis requires schema node container context");
      }

      List<SchemaNode> candidates = new ArrayList<>();
      if (includeSelf && currentNode instanceof SchemaNode) {
         candidates.add((SchemaNode) currentNode);
      }
      collectDescendants((SchemaNodeContainer) currentNode, candidates);
      return candidates;
   }

   private List<SchemaNode> getSiblingCandidates(Object currentNode, boolean following) throws ModelException {
      if (!(currentNode instanceof SchemaNode)) {
         throw invalidXPath("sibling axis requires schema node context");
      }

      SchemaNode schemaNode = (SchemaNode) currentNode;
      SchemaNodeContainer parent = schemaNode.getParentSchemaNode();
      if (parent == null) {
         throw invalidXPath("sibling axis requires parent context");
      }

      List<SchemaNode> siblings = parent.getTreeNodeChildren();
      List<SchemaNode> candidates = new ArrayList<>();
      boolean foundCurrent = false;
      for (SchemaNode sibling : siblings) {
         if (sibling == schemaNode) {
            foundCurrent = true;
            continue;
         }
         if (following) {
            if (foundCurrent) {
               candidates.add(sibling);
            }
         } else if (!foundCurrent) {
            candidates.add(sibling);
         }
      }
      return candidates;
   }

   private boolean pointsToDefineNodeOrAncestor(Object currentNode) {
      if (currentNode instanceof List) {
         for (Object candidate : (List<?>) currentNode) {
            if (pointsToDefineNodeOrAncestor(candidate)) {
               return true;
            }
         }
         return false;
      }

      if (!(currentNode instanceof SchemaNode)) {
         return false;
      }

      SchemaNode schemaNode = (SchemaNode) currentNode;
      return schemaNode == this.getContext().getDefineNode()
              || schemaNode.isAncestorNode(this.getContext().getDefineNode());
   }

   private Object visitChildStep(Step step, Object context, Object currentNode) throws ModelException{
      if (step instanceof YangNameStep) {
         YangNameStep nameStep = (YangNameStep)step;
         if(nameStep.isMatchesAnyName()){
            SchemaNodeContainer schemaNodeContainer = (SchemaNodeContainer) currentNode;
            List<SchemaNode> children = new ArrayList<>();
            for (SchemaNode child : schemaNodeContainer.getTreeNodeChildren()) {
               validateCandidateNode(child, currentNode);
               children.add(child);
            }
            return children;
         }
         QName childQName = resolveStepQName(nameStep);
         if (!(currentNode instanceof SchemaNodeContainer)) {
            throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(), ErrorCode.INVALID_XPATH_TERMIANL_HAS_CHILD.toString(new String[]{"xpath=" + this.getYangXPath().toString(), "nodename=" + ((SchemaNode)currentNode).getIdentifier().getQualifiedName(), "keyword=" + ((SchemaNode)currentNode).getYangKeyword().getLocalName()}));
         }

         SchemaNodeContainer parent = (SchemaNodeContainer)currentNode;
         SchemaNode child = YangLocationPathImpl.getXPathSchemaChild(parent, childQName);
         if (child == null) {
            throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(), ErrorCode.INVALID_XPATH_UNRECOGNIZED_CHILD.toString(new String[]{"xpath=" + this.getYangXPath().toString(), "nodename=" + (!((SchemaNodeContainer)currentNode).isSchemaTreeRoot() ? ((SchemaNode)currentNode).getIdentifier().getQualifiedName() : "/"), "child=" + childQName.getQualifiedName()}));
         }
         validateCandidateNode(child, currentNode);

         currentNode = child;
      }
      return currentNode;
   }

   //AI_CREATE:CHAT:1722416336929:10:32
   private void validatePredicates (Step step, Object currentNode) throws ModelException {
      List<Predicate> predicates = step.getPredicates();
      if (!predicates.isEmpty()) {
         for (Predicate predicate : predicates) {
            validateSinglePredicate(predicate, currentNode);
         }
      }
   }

   private void validateSinglePredicateForInstanceIdentifier(Predicate predicate, Object currentNode) throws ModelException {
      if (!(currentNode instanceof YangList)) {
         throw invalidXPath("instance-identifier predicate only allowed on list predicate=" + predicate.getText());
      }
      if (!(predicate.getExpr() instanceof EqualityExpr)) {
         throw invalidXPath("instance-identifier predicate must be equality predicate=" + predicate.getText());
      }

      Expr exprLHS = ((EqualityExpr) predicate.getExpr()).getLHS();
      if (!(exprLHS instanceof LocationPath)) {
         throw invalidXPath("instance-identifier predicate must reference a key predicate=" + predicate.getText());
      }

      YangList list = (YangList) currentNode;
      if (list.getKey() == null) {
         throw invalidXPath("instance-identifier predicate requires keyed list predicate=" + predicate.getText());
      }

      YangLocationPathImpl keyLocation = (YangLocationPathImpl) exprLHS;
      YangXPathContext keyXPathContext = this.getContext().newContext();
      keyXPathContext.setCurrentNode(currentNode);
      try {
         SchemaNode keyNode = keyLocation.getTargetSchemaNode(keyXPathContext);
         if (keyNode == null || list.getKey().getKeyNode(keyNode.getIdentifier()) == null) {
            throw invalidXPath("instance-identifier predicate must reference a key predicate=" + predicate.getText());
         }
      } catch (ModelException e) {
         throw invalidXPath("instance-identifier predicate must reference a key predicate=" + predicate.getText());
      }
   }

   private void validateSinglePredicate (Predicate predicate, Object currentNode) throws ModelException {
      ValidatorResult predicateResult;
      if (this.validateType == VALIDATE_TYPE_LEAFREF) {
         predicateResult = this.checkPredicateForLeafref(predicate, currentNode);
         if (!predicateResult.isOk()) {
            throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(), predicateResult.toString());
         }
      } else if (this.validateType == VALIDATE_TYPE_INSTANCE_IDENTIFIER) {
         validateSinglePredicateForInstanceIdentifier(predicate, currentNode);
      }
      predicateResult = this.visit(predicate.getExpr(), currentNode);
      if (!predicateResult.isOk()) {
         throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(), predicateResult.toString());
      }
      if (isCurrentFunctionCall(predicate)) {
         throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(),
                 ErrorCode.PREDICATES_MUST_EXPRESSION.toString(new String[]{"xpath=" + this.getYangXPath().toString()})
         );
      }
   }

   private boolean isCurrentFunctionCall (Predicate predicate){
      return predicate.getExpr() instanceof FunctionCallExpr &&
              "current".equals(((FunctionCallExpr) predicate.getExpr()).getFunctionName());
   }


   //AI_CREATE:CHAT:1722416741533:62:62
   private Object visitStep(Step step, Object context, Object currentNode) throws ModelException {
      if (currentNode == null) {
         throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(),
                 ErrorCode.INVALID_XPATH.getFieldName() + " xpath=" + this.getYangXPath().toString());
      }

      if (currentNode instanceof List) {
         List<SchemaNode> currentNodes = (List<SchemaNode>) currentNode;
         List<SchemaNode> newCurrentNodes = new ArrayList<>();
         ModelException modelException = null;
         for (SchemaNode curNode : currentNodes) {
            try{
               Object curChildren = visitStep(step,context,curNode);
               if(curChildren instanceof List){
                  newCurrentNodes.addAll((List<? extends SchemaNode>) curChildren);
               } else {
                  newCurrentNodes.add((SchemaNode)curChildren );
               }

            }catch (ModelException e){
                if(null == modelException){
                  modelException = e;
               }
            }
         }
         if(newCurrentNodes.isEmpty()){
             if (modelException != null) {
                throw modelException;
             }
             throw invalidXPath(null);
         }
         return newCurrentNodes;
      } else {
         if (step.getAxis() == Axis.PARENT) {
            if (currentNode instanceof SchemaNodeContainer && ((SchemaNodeContainer) currentNode).isSchemaTreeRoot()) {
               throw new ModelException(Severity.WARNING, this.getContext().getDefineNode(),
                       ErrorCode.INVALID_XPATH.getFieldName() + " xpath=" + this.getYangXPath().toString());
            }
            SchemaNodeContainer parent = YangLocationPathImpl.getXPathSchemaParent((SchemaNode) currentNode);
            currentNode = parent;
         } else if (step.getAxis() == Axis.CHILD) {
            currentNode = visitChildStep(step, context, currentNode);
          } else if (step.getAxis() == Axis.ANCESTOR) {
             currentNode = matchAxisCandidates(getAncestorCandidates(currentNode, false), step, currentNode);
          } else if (step.getAxis() == Axis.ANCESTOR_OR_SELF) {
             currentNode = matchAxisCandidates(getAncestorCandidates(currentNode, true), step, currentNode);
          } else if (step.getAxis() == Axis.DESCENDANT) {
             currentNode = matchAxisCandidates(getDescendantCandidates(currentNode, false), step, currentNode);
          } else if (step.getAxis() == Axis.DESCENDANT_OR_SELF) {
             currentNode = matchAxisCandidates(getDescendantCandidates(currentNode, true), step, currentNode);
          } else if (step.getAxis() == Axis.FOLLOWING_SIBLING) {
             currentNode = matchAxisCandidates(getSiblingCandidates(currentNode, true), step, currentNode);
          } else if (step.getAxis() == Axis.PRECEDING_SIBLING) {
             currentNode = matchAxisCandidates(getSiblingCandidates(currentNode, false), step, currentNode);
         } else if (step.getAxis() == Axis.SELF) {
             if (step instanceof YangNameStep && currentNode instanceof SchemaNode) {
                currentNode = matchAxisCandidates(java.util.Collections.singletonList((SchemaNode) currentNode), step, currentNode);
             }
         } else {
             throw invalidXPath("unsupported axis=" + step.getAxis());
         }
         return currentNode;
      }
   }

   /**
    * validate the location expression
    * @param expr xpath expression
    * @param context the context module or schema node
    * @return
    */
   public ValidatorResult visitLocationExpr(LocationPath expr, Object context) {
      Builder<ValidatorResult> builder = this.getBuilderFactory().getBuilder();
      Object currentNode = context;
      if (expr.isAbsolute()) {
         if (context instanceof Module) {
            currentNode = new YangXPathRoot((Module)context);
         } else {
            currentNode = new YangXPathRoot((SchemaNode)context);
         }
      }

      List steps = expr.getSteps();

      for (Object o : steps) {
         Step step = (Step) o;

         try {
            currentNode = this.visitStep(step, context, currentNode);
            if(step instanceof Predicated){
               validatePredicates(step,currentNode);
            }
            if (currentNode instanceof YangList) {
               YangList listNode = (YangList) currentNode;
               if (listNode.getKey() != null) {
                  List keys = listNode.getKey().getkeyNodes();
                  List predicts = step.getPredicates();
                  if (keys.size() > predicts.size()) {
                     if (getYangXPath() instanceof CompiledXPath.Bound) {
                        if (incompleteKeys == null) {
                           incompleteKeys = Collections.newSetFromMap(new IdentityHashMap<>());
                        }
                        incompleteKeys.add(expr);
                     } else {
                        // Keep the public strict-path flag for editable legacy expressions.
                        ((YangLocationPathImpl) expr).setStrictPath(false);
                     }
                  }
               }

            }
         } catch (ModelException e) {
            ValidatorResultBuilder stepValidatorResultBuilder = new ValidatorResultBuilder();
            stepValidatorResultBuilder.addRecord(ModelUtil.reportError(e.getElement(),
                e.getSeverity(), ErrorTag.BAD_ELEMENT, e.getDescription()));
            builder.merge(stepValidatorResultBuilder.build());
            return builder.build();
         }
      }

      if (this.validateType == VALIDATE_TYPE_INSTANCE_IDENTIFIER
              && missingKeys(expr)) {
         addMissingPredicatesRecord(builder);
      }

      if (this.validateType == VALIDATE_TYPE_WHEN && pointsToDefineNodeOrAncestor(currentNode)) {
         ValidatorRecordBuilder<Position, YangStatement> validatorRecordBuilder = new ValidatorRecordBuilder();
         validatorRecordBuilder.setBadElement(this.getContext().getDefineNode());
         validatorRecordBuilder.setErrorPath(this.getContext().getDefineNode().getElementPosition());
         validatorRecordBuilder.setErrorMessage(new ErrorMessage(ErrorCode.INVALID_XPATH_WHEN_ACCESS_CHILD.toString(new String[]{"xpath=" + this.getYangXPath().toString()})));
         ValidatorResultBuilder validatorResultBuilder = new ValidatorResultBuilder();
         validatorResultBuilder.addRecord(validatorRecordBuilder.build());
         builder.merge(validatorResultBuilder.build());
      }

      return builder.build();
   }

   public ValidatorResult visitBinaryExpr(BinaryExpr expr, Object context) {
      ValidatorResult  father = super.visitBinaryExpr(expr,context);
      Builder<ValidatorResult> builder = this.getBuilderFactory().getBuilder();
      builder.merge(father);
      if(this.validateType == VALIDATE_TYPE_MUST || this.validateType == VALIDATE_TYPE_WHEN) {
         if (expr instanceof AdditiveExpr || expr instanceof EqualityExpr || expr instanceof MultiplicativeExpr || expr instanceof RelationalExpr) {
            if (missingKeys(expr.getLHS())) {
                addMissingPredicatesRecord(builder);
            }
            if (missingKeys(expr.getRHS())) {
                addMissingPredicatesRecord(builder);
            }
         }
      }
      return builder.build();
   }

   public ValidatorResult visitPathExpr(PathExpr expr, Object context) {
      Builder<ValidatorResult> builder = this.getBuilderFactory().getBuilder();
      Object locationContext = context;
      Expr filterExpr = expr.getFilterExpr();
      if (filterExpr instanceof FunctionCallExpr) {
         FunctionCallExpr functionCallExpr = (FunctionCallExpr)filterExpr;
         if (functionCallExpr.getFunctionName().equals("current")) {
            locationContext = (this.getContext()).getContextNode();
         } else {
            builder.merge(this.visit(functionCallExpr,context));
         }
      }

      Expr locationExpr = expr.getLocationPath();
      builder.merge(this.visit(filterExpr, context));
      builder.merge(this.visit(locationExpr, locationContext));
      return builder.build();
   }
}
