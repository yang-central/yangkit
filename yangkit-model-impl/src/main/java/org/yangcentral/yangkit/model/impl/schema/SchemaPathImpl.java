package org.yangcentral.yangkit.model.impl.schema;

import org.yangcentral.yangkit.common.api.FName;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.common.api.exception.Severity;
import org.yangcentral.yangkit.model.api.schema.ModuleId;
import org.yangcentral.yangkit.model.api.schema.SchemaPath;
import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;
import org.yangcentral.yangkit.model.api.stmt.Import;
import org.yangcentral.yangkit.model.api.stmt.ModelException;
import org.yangcentral.yangkit.model.api.stmt.Module;
import org.yangcentral.yangkit.model.api.stmt.SchemaNode;
import org.yangcentral.yangkit.model.api.stmt.SchemaNodeContainer;
import org.yangcentral.yangkit.model.api.stmt.VirtualSchemaNode;
import org.yangcentral.yangkit.model.api.stmt.YangStatement;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EmptyStackException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

public abstract class SchemaPathImpl implements SchemaPath {
   // A child takes a snapshot of its parent's prefix. Appending to either path
   // replaces only that path's tail and never mutates the shared prefix.
   private static final class Step {
      final Step parent;
      final QName name;
      final int size;

      Step(Step parent, QName name) {
         this.parent = parent;
         this.name = name;
         this.size = parent == null ? 1 : parent.size + 1;
      }
   }

   private volatile Step tail;

   public SchemaPathImpl(List<QName> steps) {
      for (QName name : steps) {
         tail = new Step(tail, name);
      }
   }

   public SchemaPathImpl() {
   }

   SchemaPathImpl(SchemaPath parent, QName name) {
      if (parent instanceof SchemaPathImpl) {
         tail = ((SchemaPathImpl) parent).tail;
      } else {
         for (QName step : parent.getPath()) {
            tail = new Step(tail, step);
         }
      }
      tail = new Step(tail, name);
   }

   public synchronized void addStep(QName step) {
      tail = new Step(tail, step);
   }

   public QName getLast() {
      Step last = tail;
      if (last == null) {
         throw new EmptyStackException();
      }
      return last.name;
   }

   public List<QName> getPath() {
      Step last = tail;
      List<QName> result = new ArrayList<>(last == null ? 0 : last.size);
      for (Step step = last; step != null; step = step.parent) {
         result.add(step.name);
      }
      Collections.reverse(result);
      return result;
   }

   public String toString() {
      StringBuilder sb = new StringBuilder();
      if (this.isAbsolute()) {
         sb.append("/");
      }

      boolean first = true;
      for (QName step : getPath()) {
         if (!first) {
            sb.append("/");
         }
         sb.append(step.getQualifiedName());
         first = false;
      }

      return sb.toString();
   }


   public static SchemaPath from(SchemaNodeContainer contextNode, YangStatement yangStatement,String path) throws ModelException {
      boolean isAbsolute = path.startsWith("/");

      String[] steps = path.split("/");
      List<QName> stepList = new ArrayList<>();
      int length = steps.length;

      for(int i = 0; i < length; ++i) {
         String step = steps[i];
         step = step.trim();
         if (step.length() != 0) {
            FName fName = new FName(step);
            String prefix = fName.getPrefix();
            String localName = fName.getLocalName();
            URI namespace = null;
            if (prefix == null) {
               if(contextNode instanceof SchemaNode){
                  SchemaNode schemaNode = (SchemaNode) contextNode;
                  namespace = schemaNode.getContext().getNamespace().getUri();
               } else {
                  Module curModule = (Module) contextNode;
                  namespace = curModule.getMainModule().getNamespace().getUri();
               }
            } else {
               Module module = null;
               if(contextNode instanceof SchemaNode){
                  SchemaNode schemaNode = (SchemaNode) contextNode;
                  module = schemaNode.getContext().getCurModule();
               } else {
                  module = (Module) contextNode;
               }
               Import im = module.getImportByPrefix(prefix);
               if (im != null) {
                  im.addReference(yangStatement);
               }

               Optional<ModuleId> moduleIdOp = module.findModuleByPrefix(prefix);
               if (!moduleIdOp.isPresent()) {
                  throw new ModelException(Severity.ERROR, (isAbsolute ? module : (YangStatement)contextNode), "can't find the module which prefix:" + prefix + " points to");
               }

               Optional<Module> moduleOp = module.getContext().getSchemaContext().getModule(moduleIdOp.get());
               if (!moduleIdOp.isPresent()) {
                  throw new ModelException(Severity.ERROR, (isAbsolute ? module : (YangStatement)contextNode), "can't find the module which prefix:" + prefix + " points to");
               }

               Module sourceModule = moduleOp.get();
               namespace = sourceModule.getMainModule().getNamespace().getUri();
            }

            QName qName = new QName(namespace, prefix, localName);
            stepList.add(qName);
         }
      }

      if (isAbsolute) {
         return new AbsoluteSchemaPath(stepList);
      } else {
         return new DescendantSchemaPath(stepList, contextNode);
      }
   }

   private List<SchemaNode> match(List<SchemaNode> candidate, QName qName) {
      List<SchemaNode> matched = new ArrayList<>();

      for (SchemaNode schemaNode : candidate) {
         if (schemaNode instanceof VirtualSchemaNode) {
            VirtualSchemaNode virtualSchemaNode = (VirtualSchemaNode) schemaNode;
            matched.addAll(this.match(virtualSchemaNode.getSchemaNodeChildren(), qName));
         } else if (schemaNode.getIdentifier().equals(qName)) {
            matched.add(schemaNode);
         }
      }

      return matched;
   }

   public SchemaNode getSchemaNode(YangSchemaContext schemaContext) {
      List<QName> pathElements = this.getPath();
      List<SchemaNode> candidate = new ArrayList<>();
      if (this.isAbsolute()) {
         candidate.addAll(schemaContext.getSchemaNodeChildren());
      } else {
         SchemaPath.Descendant descendant = (SchemaPath.Descendant)this;
         candidate.addAll(descendant.getContext().getSchemaNodeChildren());
      }

      List<SchemaNode> matched = null;

      for (QName pathElement : pathElements) {
         matched = this.match(candidate, pathElement);
         if (matched.size() == 0) {
            return null;
         }

         candidate.clear();

         for (SchemaNode matchedNode : matched) {
            if (matchedNode instanceof SchemaNodeContainer) {
               candidate.addAll(((SchemaNodeContainer) matchedNode).getSchemaNodeChildren());
            }
         }
      }

      if (null == matched) {
         return null;
      } else {
         assert matched.size() == 1;

         return matched.get(0);
      }
   }

   public boolean equals(Object o) {
      if (this == o) {
         return true;
      } else if (!(o instanceof SchemaPathImpl)) {
         return false;
      } else {
         Step left = tail;
         Step right = ((SchemaPathImpl) o).tail;
         while (left != right) {
            if (left == null || right == null || left.size != right.size
                    || !Objects.equals(left.name, right.name)) {
               return false;
            }
            left = left.parent;
            right = right.parent;
         }
         return true;
      }
   }

   public int hashCode() {
      // Preserve the original Objects.hash(listOfSteps) contract.
      return Objects.hash(getPath());
   }
}
