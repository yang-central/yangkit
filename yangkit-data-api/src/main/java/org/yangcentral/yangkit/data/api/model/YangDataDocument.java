package org.yangcentral.yangkit.data.api.model;

import org.yangcentral.yangkit.model.api.schema.YangSchemaContext;

public interface YangDataDocument extends YangDataContainer,YangDataEntity<YangDataDocument>{
   YangSchemaContext getSchemaContext();

   void setOnlyConfig(boolean onlyConfig);

   boolean onlyConfig();

   /**
    * Returns the absolute XPath-style path used to select data for partial validation,
    * or {@code null} when the entire document is validated.
    *
    * @return the partial-data filter, or {@code null} for full validation
    */
   default String getPartialDataFilter() {
      return null;
   }

   /**
    * Sets the absolute XPath-style path used to select data for partial validation.
    * A {@code null} filter keeps full-document validation enabled. Implementations
    * that do not support partial-data validation reject non-null filters.
    *
    * @param filter absolute path selecting the partial data, or {@code null} for full validation
    * @throws UnsupportedOperationException if this implementation does not support a non-null filter
    */
   default void setPartialDataFilter(String filter) {
      if (filter != null) {
         throw new UnsupportedOperationException("Filtered partial-data validation is not supported");
      }
   }

   String getDocString();

   String[] getModulesStrings();

}
