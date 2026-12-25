package org.yangcentral.yangkit.xpath.impl.function;

import org.jaxen.Context;
import org.jaxen.Function;
import org.jaxen.FunctionCallException;
import org.yangcentral.yangkit.data.api.model.TypedData;
import org.yangcentral.yangkit.model.api.restriction.Enumeration;
import org.yangcentral.yangkit.model.api.restriction.Restriction;

import java.util.List;

public class EnumValueFunction implements Function {
   @Override
   public Object call(Context context, List args) throws FunctionCallException {
      if (args == null || args.size() != 1 || !(args.get(0) instanceof List)) {
         throw new FunctionCallException("enum-value requires one node-set argument.");
      }

      // RFC 7950 section 10.5.1 considers only the first node in document order.
      List<?> nodes = (List<?>) args.get(0);
      if (nodes.isEmpty() || !(nodes.get(0) instanceof TypedData)) {
         return Double.NaN;
      }
      TypedData<?, ?> node = (TypedData<?, ?>) nodes.get(0);
      Restriction<?> restriction = node.getSchemaNode().getType().getRestriction();
      if (!(restriction instanceof Enumeration)) {
         return Double.NaN;
      }
      return ((Enumeration) restriction).getEnumActualValue(node.getStringValue()).doubleValue();
   }
}
