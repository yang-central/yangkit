package org.yangcentral.yangkit.register;

import org.yangcentral.yangkit.base.BuildPhase;
import org.yangcentral.yangkit.common.api.QName;
import org.yangcentral.yangkit.model.api.stmt.YangStatement;

import java.util.AbstractList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public class YangStatementParserPolicy {
   private QName keyword;
   private Class<? extends YangStatement> clazz;
   private final List<BuildPhase> phases;

   // Preserve the mutable List contract, including iterators, sublists and bulk
   // operations. Readers of contains() see a complete snapshot during writes.
   private final class PhaseList extends AbstractList<BuildPhase> {
      private final List<BuildPhase> values;
      PhaseList(List<BuildPhase> initial) {
         values = new CopyOnWriteArrayList<>(initial);
      }
      @Override public BuildPhase get(int index) { return values.get(index); }
      @Override public int size() { return values.size(); }
      @Override public boolean contains(Object value) { return values.contains(value); }

      @Override public BuildPhase set(int index, BuildPhase value) {
         BuildPhase previous = values.set(index, value);
         if (previous != value) changed();
         return previous;
      }
      @Override public void add(int index, BuildPhase value) {
         values.add(index, value);
         modCount++;
         changed();
      }
      @Override public BuildPhase remove(int index) {
         BuildPhase previous = values.remove(index);
         modCount++;
         changed();
         return previous;
      }
      private void changed() {
         YangStatementRegister.getInstance().phasesChanged(YangStatementParserPolicy.this);
      }
   }

   public YangStatementParserPolicy(QName keyword, Class<? extends YangStatement> clazz, List<BuildPhase> phases) {
      this.keyword = keyword;
      this.clazz = clazz;
      this.phases = new PhaseList(phases);
   }

   public YangStatementParserPolicy(QName keyword, Class<? extends YangStatement> clazz) {
      this(keyword, clazz, Collections.emptyList());
   }

   public QName getKeyword() {
      return this.keyword;
   }

   public List<BuildPhase> getPhases() {
      return this.phases;
   }

   public Class<? extends YangStatement> getClazz() {
      return this.clazz;
   }

   public boolean isLastPhase(BuildPhase phase) {
      if (phase == null) {
         return false;
      } else {
         return this.phases.lastIndexOf(phase) == this.phases.size() - 1;
      }
   }
}
