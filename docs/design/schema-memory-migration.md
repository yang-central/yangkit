# 多设备 SchemaContext 迁移与回退

本指南适用于 `codex/schema-memory` 上的试点。原有解析入口继续可用。将加载方式作为每套设备模型的显式配置，先在隔离环境对照，再选择少量设备试用。业务 YANG、适配 grouping 和设备数据都保持原样。

## 选择入口

| 模型要求 | 入口 | 调用方责任 |
|---|---|---|
| 多处 uses 展开、界面只读查询，语法已支持 | `YangYinParser.compileReadOnly(source, repository)` | 提供完整依赖。成功返回时已完成校验 |
| 完整可写语句树、feature 或子模块，输入是 UTF-8 YANG | `YangYinParser.parseWithRepository(directory, repository)` | 调用 `validate()` 检查结果。每套仍展开 uses |
| YIN、已有 YANG Library 选择策略、宽松选项、自定义工厂或回退 | 保持接入应用原来的解析方法及配置 | 保留原字符集、依赖、feature、revision、校验选项和插件注册 |

在同一信任域内复用一个仓库。逐文件匹配内容，完整语法检查还要求输入顺序与语句工厂版本相同。缓存适合多厂商共享基础模块的情况。只读入口不自动回退。对 `UNSUPPORTED` 做兼容性评审，确认调用方允许后另行选择旧入口。对 `INVALID_MODEL`、语法错误或解码错误，保留现网版本并定位输入问题。

## 升级 Protobuf SIMPLE

相同模型从 main 的 `1dfb9338` 升级时，先对比旧、新描述符中每个消息的字段编号、类型、是否重复及嵌套路径。旧字段保持历史编号，失活字段预留编号，新增的挂载字段追加在后。多模块扩展同名字段可能带有模块后缀。使用本模块的编解码器时由同一套 QName 映射处理。

- 如果曾用 M5.1 等中间版本写入数据，保留写入版本与描述符。中间版本可能将 `added` 编为 1、`original` 编为 2，而 main 和 M5.2 中 `original` 为 1。两个字段类型相同时，仅凭消息字节无法确定来自哪个版本。按来源版本解码，核对字段语义后再用目标版本重新编码。
- SIMPLE 顺序编号受模型内容影响。变更声明、挂载或设备模块集合时，应连同数据保留原描述符或版本索引。回退旧版时，旧读者无法呈现新增字段。若要回写，请先保留原消息，避免应用重建数据时丢弃未知字段。
- 新版本使用新 Context 即可隔离描述符。如果在原 Context 内直接改写已生成描述符的模块，需在停止相关并发读写后对使用的每个 `ProtoDescriptorManager` 调用 `clearCache()`，再重新取得描述符。这会清除该管理器下所有模块的缓存。

## 发布一套新模型

每套模型维护独立的当前版本。为一次发布冻结输入目录和依赖，校验并比对完成前不要对外可见。下面的示例假设原入口使用严格校验、全部模块位于同一 UTF-8 目录，并且一个版本对应一个新的 Context 对象。已有 YANG Library 或设备专用设置时，回退分支直接调用原有加载函数。

```java
final YangSourceRepository sources = new YangSourceRepository(128, 64L << 20);
final AtomicReference<YangSchemaContext> active = new AtomicReference<>();

boolean publish(File revision, boolean useReadOnly) throws Exception {
    YangSchemaContext previous = active.get();
    YangSchemaContext candidate;
    if (useReadOnly) {
        candidate = YangYinParser.compileReadOnly(revision, sources);
    } else {
        candidate = YangYinParser.parse(revision);
        if (!candidate.validate().isOk()) return false;
    }
    // 在此检查应用的字段快照、关键路径和必须具备的操作。
    return active.compareAndSet(previous, candidate);
}
```

- 同一设备的排队任务应在入队时记录期望版本，避免过期任务覆盖新发布。若发布动作已经开始，示例中的原子比较可以拦截并发提交。发布失败或取消就丢弃候选，避免在后台任务中直接写入当前版本。
- 一个请求只读取一次 `active.get()`，表单、数据文档、XPath 和编解码使用这同一套 Context。旧请求结束后解除引用。跨版本保存完整实例路径和版本标识，重新在对应版本查找节点。
- 优先保留 DataNode 引用，按需读取 Context、路径和有效子语句。限制加载并发、同时存活的版本数及 UI 缓存生命周期。仓库限额只能管理仓库持有的对象。
- 通过 `stats()` 观察文件命中与逐出、完整检查命中与构建、估算字节、在途任务。另记录请求与实际模式、拒绝原因、校验结果、构建耗时、GC 后存活堆、分配和峰值。监控标签不要包含设备标识、源码、实际路径或字段值。

## 演练回退

1. 暂停该设备的新发布并撤销排队任务。记录上一次通过验收的输入与选项。让已打开的表单继续持有原版本。
2. 优先使用仍可用的上一个有效版本。需要重建时，从该版本的冻结输入走原加载和校验路径。若堆预算容不下两版，转移至另一进程构建。不要原地修改只读节点。
3. 校验成功且应用字段比对通过后，原子切换新请求。检查旧请求能完成，失效候选不能覆盖回退结果。旧请求排空后释放 UI、文档和 Context 的强引用。
4. 如果怀疑仓库内容有问题，停止向该实例分派新构建，然后调用 `sources.clear()`。其他设备共享该仓库时也会失去缓存命中。此操作不会释放仍被请求持有的模型，也不会中断已在执行的任务。
5. 比较回退前后的字段顺序、路径、类型、默认值、约束与诊断。先在测试环境用不同值验证 A、B 两处挂载的往返，再决定是否恢复发布。

## 核对既有 API

在仓库根目录用同一 JDK 17、Maven 和 Python 3 比较两个版本。以下示例在临时目录展开 M5 的基线与当前提交，不修改工作区。复测其他基线时替换提交号。

```sh
(
  set -eu
  work=$(mktemp -d)
  echo "$work"
  mkdir "$work/base" "$work/current"
  git archive 1dfb9338 | tar -x -C "$work/base"
  git archive HEAD | tar -x -C "$work/current"
  (cd "$work/base" && mvn package -DskipTests -Dmaven.javadoc.skip=true)
  for module in "$work"/base/yangkit-*; do
    [ -f "$module/pom.xml" ] || continue
    dest="$work/current/$(basename "$module")/src"
    if [ -d "$dest/test" ]; then mv "$dest/test" "$dest/test-current"; fi
    if [ -d "$module/src/test" ]; then cp -R "$module/src/test" "$dest/test"; fi
  done
  (cd "$work/current" && mvn package -DskipTests -Dmaven.javadoc.skip=true)
  python3 tools/check-schema-api.py "$work/base" "$work/current"
  for tests in "$work"/base/yangkit-*/target/test-classes; do
    dest="$work/current/$(basename "$(dirname "$(dirname "$tests")")")/target"
    mv "$dest/test-classes" "$dest/compiled-again"
    cp -R "$tests" "$dest/test-classes"
  done
  (cd "$work/current" && mvn compile org.apache.maven.plugins:maven-surefire-plugin:3.2.5:test)
)
```

- 第二次打包用候选版本编译基线测试源码，验证已有调用能否继续编译。
- [签名检查](../../tools/check-schema-api.py) 用 `javap -protected -s -constants` 比较各模块既有类型、成员声明及 JVM 描述符。既有声明缺失或变化、在既有类型上增加抽象方法都会导致失败。普通新增成员单独列出。同步修饰符不参与比较。
- 最后一条 Maven 命令跳过 `test-compile`，用基线编译的测试类直接调用候选版本，检查旧字节码的链接和行为。以上检查不能保证所有下游重载调用、反射或序列化场景均兼容。

仓库内的 [JSON 往返测试](../../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/ReadOnlyJsonTest.java) 另行覆盖原入口、只读冷加载和完整命中下的字段顺序、有效属性、路径、两处独立的 URL 值及局部校验错误。无需外部界面工程。

## 复现回退和长跑

在仓库根目录执行。以下命令默认使用匿名模型，可增加 `-Dschema.archive=/absolute/path/to/sample.zip` 测本地业务样本。样本与输出日志放在仓库外，避免在共享日志中打印业务模型。显式 GC 回收测试与长跑分开运行。

```sh
mvn -pl yangkit-parser -am test -Dtest=SchemaRolloutTest,RepositoryConcurrencyTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dschema.release=true \
  -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"

mvn -pl yangkit-data-json-codec -am test -Dtest=ReadOnlyJsonTest \
  -Dsurefire.failIfNoSpecifiedTests=false
```

长期测试使用 JDK 17。从仓库根目录导出当前提交，在独立目录构建，运行期间可在原工作区清理或重新编译。导出不包含未提交的更新。日志和退出码与测试源码放在同一个临时目录下。默认使用匿名模型，测试本地样本可先设置环境变量 `SCHEMA_ARCHIVE` 为 ZIP 的绝对路径。短跑可先设置 `SOAK_SECONDS=20` 和 `SOAK_PAUSE_MS=0`。长跑不主动触发 GC。

```sh
(
  set -eu
  umask 077
  run_dir=$(mktemp -d)
  echo "$run_dir"
  mkdir "$run_dir/src"
  git rev-parse HEAD >"$run_dir/commit"
  git archive --format=tar -o "$run_dir/source.tar" "$(cat "$run_dir/commit")"
  tar -xf "$run_dir/source.tar" -C "$run_dir/src"
  cd "$run_dir/src"
  set --
  if [ -n "${SCHEMA_ARCHIVE:-}" ]; then set -- "-Dschema.archive=$SCHEMA_ARCHIVE"; fi
  rc=0
  mvn -pl yangkit-parser -am test -Dtest=SchemaSoakTest \
    -Dsurefire.failIfNoSpecifiedTests=false "-Dschema.soak.seconds=${SOAK_SECONDS:-86400}" \
    "-Dschema.soak.pauseMillis=${SOAK_PAUSE_MS:-2000}" "$@" \
    -DargLine="-Xms128m -Xmx256m -XX:ActiveProcessorCount=2 -XX:+UseG1GC -Xlog:gc:file=$run_dir/gc.log:uptime,level,tags:filecount=4,filesize=4m" \
    >"$run_dir/soak.log" 2>&1 || rc=$?
  echo "$rc" >"$run_dir/exit-code"
  if [ "$rc" -ne 0 ]; then exit "$rc"; fi
  python3 yangkit-parser/src/test/scripts/schema-soak-report.py "$run_dir/soak.log" --gc-log "$run_dir/gc.log"
)
```

每轮使用原始模型加一个独立的版本标记模块，轮换同名同 revision 的三个默认值。后台读取旧模型，新模型校验通过后原子切换。每 17 轮注入一次失败模型，每 127 轮清理仓库。每分钟记录切换次数、被拒绝的候选、已回收及尚未回收的旧 Context、堆采样和仓库计数。单轮计入的时长上限为 10 秒，长时间休眠会延迟完成。

`finished24h` 只表示日志出现终态且累计运行达到 86,400 秒。还应核对进程退出码、断言、失败候选与回收计数，以及每小时 GC 后堆的低点和中位数。若旧版本积压、GC 后堆持续上升或产生跨版本读错，保留日志并停止推广。进程中断时最后一条记录可能仍是 running，应结合进程状态检查。
