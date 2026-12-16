package org.yangcentral.yangkit.model.impl.stmt;

import org.yangcentral.yangkit.base.YangBuiltinKeyword;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.stmt.Namespace;

import java.net.URI;

public class NamespaceImpl extends YangSimpleStatementImpl implements Namespace {
   private volatile URI uri;

   public NamespaceImpl(String argStr) {
      super(argStr);
   }

   public URI getUri() {
      String value = getArgStr();
      URI result = uri;
      if (result == null || !result.toString().equals(value)) {
         result = URI.create(value);
         uri = result;
      }
      return result;
   }

   public QName getYangKeyword() {
      return YangBuiltinKeyword.NAMESPACE.getQName();
   }
}
