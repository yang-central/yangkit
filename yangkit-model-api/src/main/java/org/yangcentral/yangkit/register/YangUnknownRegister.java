package org.yangcentral.yangkit.register;

import org.yangcentral.yangkit.base.YangSpecification;
import org.yangcentral.yangkit.base.YangStatementDef;
import org.yangcentral.yangkit.base.YangSubStatementInfo;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.stmt.YangUnknown;

import java.util.Collection;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class YangUnknownRegister {
   private static final YangUnknownRegister ourInstance = new YangUnknownRegister();
   private Map<QName, YangUnknownParserPolicy> unknownInfos = new ConcurrentHashMap();

   public static YangUnknownRegister getInstance() {
      return ourInstance;
   }

   private YangUnknownRegister() {
   }

   public synchronized boolean register(QName keyword, Class<? extends YangUnknown> clazz) {
      YangUnknownParserPolicy yangUnknownParserPolicy = new YangUnknownParserPolicy(keyword, clazz);
      return this.register(yangUnknownParserPolicy);
   }

   public synchronized boolean register(YangUnknownParserPolicy yangUnknownParserPolicy) {
      if (this.unknownInfos.containsKey(yangUnknownParserPolicy.getKeyword())) {
         return false;
      } else {
         this.unknownInfos.put(yangUnknownParserPolicy.getKeyword(), yangUnknownParserPolicy);
         YangStatementRegister.getInstance().register(yangUnknownParserPolicy.getKeyword(),yangUnknownParserPolicy);
         if (yangUnknownParserPolicy.getParentStatements().size() != 0) {
            Iterator parentStatementInfoIterator = yangUnknownParserPolicy.getParentStatements().iterator();

            while(parentStatementInfoIterator.hasNext()) {
               YangParentStatementInfo parentStatementInfo = (YangParentStatementInfo)parentStatementInfoIterator.next();
               YangSubStatementInfo yangSubStatementInfo = new YangSubStatementInfo(yangUnknownParserPolicy.getKeyword(),
                       parentStatementInfo.getCardinality(), parentStatementInfo.getChecker());
               YangStatementDef parentStatementDefVer11 = YangSpecification.getVersion11Spec().getStatementDef(parentStatementInfo.getParentYangKeyword());
               if (parentStatementDefVer11 != null) {
                  parentStatementDefVer11.addSubStatementInfo(yangSubStatementInfo);
               }

               YangStatementDef parentStatementDefVer1 = YangSpecification.getVersion1Spec().getStatementDef(parentStatementInfo.getParentYangKeyword());
               if (parentStatementDefVer1 != null) {
                  parentStatementDefVer1.addSubStatementInfo(yangSubStatementInfo);
               }
            }
         }
         if(yangUnknownParserPolicy.getStatementDef() != null){
            YangSpecification.getVersion11Spec().addStatementDef(yangUnknownParserPolicy.getStatementDef());
            YangSpecification.getVersion1Spec().addStatementDef(yangUnknownParserPolicy.getStatementDef());
         }

         return true;
      }
   }

   public synchronized void unRegister(QName keyword) {
      YangUnknownParserPolicy unknownParserPolicy = this.unknownInfos.remove(keyword);
      if (unknownParserPolicy == null) return;
      if (unknownParserPolicy.getParentStatements().size() != 0) {
         Iterator parentStatementInfoIterator = unknownParserPolicy.getParentStatements().iterator();

         while(parentStatementInfoIterator.hasNext()) {
            YangParentStatementInfo parentStatementInfo = (YangParentStatementInfo)parentStatementInfoIterator.next();
            YangSpecification specification11 = YangSpecification.getVersion11Spec();
            YangStatementDef parentStatementDef11 = specification11.getStatementDef(parentStatementInfo.getParentYangKeyword());
            if (null != parentStatementDef11) {
               parentStatementDef11.removeSubStatementInfo(keyword);
            }

            YangSpecification specification1 = YangSpecification.getVersion1Spec();
            YangStatementDef parentStatementDef1 = specification1.getStatementDef(parentStatementInfo.getParentYangKeyword());
            if (null != parentStatementDef1) {
               parentStatementDef1.removeSubStatementInfo(keyword);
            }
         }
      }
      if(unknownParserPolicy.getStatementDef() != null){
         YangSpecification.getVersion11Spec().removeStatementDef(unknownParserPolicy.getStatementDef().getKeyword());
         YangSpecification.getVersion1Spec().removeStatementDef(unknownParserPolicy.getStatementDef().getKeyword());
      }
      YangStatementRegister.getInstance().unRegister(keyword, unknownParserPolicy);
   }

   public Collection<YangUnknownParserPolicy> getUnknownInfos() {
      return new RegistryValues<>(unknownInfos, this::removeExpected);
   }

   private synchronized void removeExpected(QName keyword, YangUnknownParserPolicy expected) {
      if (unknownInfos.get(keyword) == expected) unRegister(keyword);
   }

   public YangUnknownParserPolicy getUnknownInfo(QName keyword) {
      return this.unknownInfos.get(keyword);
   }
}
