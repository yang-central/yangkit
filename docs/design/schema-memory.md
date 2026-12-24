# YangKit Schema 内存重构设计

| 项目 | 内容 |
|---|---|
| 状态 | M5.2 兼容性修复已提交。API、数据协议、回归、内存和回退结果见第 9.12 至 9.14 节。M5、M5.1、M5.2 均通过 24 小时稳定性测试，结果与 GC 停顿风险见第 9.15 节。共享模式继续显式启用 |
| 基线 | YangKit 1.7.0，`main` 提交 `1dfb9338` |
| 开发分支 | `codex/schema-memory`，暂不合入 `main` |
| 适用范围 | YANG/YIN 解析、模型构建、Schema 查询、XPath、数据校验及各编码模块 |
| 首要场景 | 同一大型 grouping 挂载到数百个业务节点，界面生成器完整遍历并长期持有节点 |
| 第二场景 | 多厂商、多版本设备的独立 SchemaContext 包含大量相同的模块 |

[设计决策](#1-设计决策) · [测量基线](#2-现状与基线) · [对象所有权](#3-目标结构与对象所有权) · [构建算法](#4-构建与校验算法) · [界面兼容](#5-对外接口与界面生成) · [校验与并发](#6-校验与并发) · [跨上下文共享](#7-跨-schemacontext-的复用) · [验收](#8-验证计划与发布条件) · [实施与回退](#9-实施顺序与回退)

## 1. 设计决策

**保留完整的逻辑 Schema 树，让重复挂载的节点共享不可变定义，每个挂载位置只保留轻量实例及局部差异。** 先在单个 `YangSchemaContext` 内解决 `uses` 的深拷贝，再把无上下文依赖的声明共享到多个 Context。

界面生成器仍然可以从业务节点一路访问适配操作、请求、参数和枚举，读取多语言扩展、约束与默认值。两个挂载位置可以显示同一种输入控件，但必须有各自的路径、数据绑定和校验结果。既有 YANG 文件、JSON/XML 数据结构和界面遍历代码无需为了节省内存而改写。

首版为每个逻辑 Schema 节点分配稳定的轻量对象。即使界面保留所有这些对象，也不能因此恢复出所有深拷贝。延迟创建只用于可丢弃的派生信息。实现必须同时满足以下约束。

1. **结构完整。** 保留节点种类、顺序、可见性、虚拟节点、声明来源和各类子节点查询的差异。
2. **实例独立。** 一个挂载位置的 refine、augment、deviation、父链、特性和 XPath 绑定不会修改另一位置。
3. **校验及时。** 所有原本能在 Schema 校验期发现的问题仍在该阶段报告，即使业务从未访问出错节点。
4. **可回收。** 缓存不能通过父节点、错误记录、XPath 或插件反向持有已释放的 Context。
5. **可退出。** 在现有可变接口和插件尚未全部适配时，保留原构建模式。共享模式先显式启用，禁止在运行中悄悄改变对象语义。

### 1.1 方案取舍

| 方案 | 判断与原因 |
|---|---|
| 将适配子树改成 anydata | 外层 Schema 遍历到此结束，界面需要额外解析载荷 Schema。还会改变文档边界、路径和部分编码行为。排除 |
| 集中存储适配信息，业务节点引用模板 ID | 需要迁移现有数据和界面绑定，排除 |
| 首次访问时再执行原有 clone | 完整遍历会使全部克隆常驻，Schema 校验本身也可能触发展开，排除 |
| 跨位置共享现有 Module、Leaf 或 YangContext | 这些对象持有可变父链、构建状态和绑定结果，会串用上下文，排除 |
| 仅共享字符串、URI 和空集合 | 可独立实施和度量，无法消除重复构建的语句树 |
| 不可变定义、轻量实例、稀疏差异 | 保留模型可见性和路径，优先实施。代价是需要拆分当前混合在 Statement 中的职责 |

## 2. 现状与基线

### 2.1 从文件到堆对象

| 代码入口 | 当前行为 | 重构切入点 |
|---|---|---|
| [YangYinParser](../../yangkit-parser/src/main/java/org/yangcentral/yangkit/parser/YangYinParser.java) | 解析文件，将元素存入 parseResult，模块保留原始文本 | 将文件内容与本次加载的来源信息分开。parseResult 与 Module 可以引用同一对象，不能按两份深拷贝估算 |
| [YangSchemaContextImpl.validate](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/schema/YangSchemaContextImpl.java) | 构建依赖，清理变化模块，设置 Context，执行 init、build、validate、afterValidate | 保留阶段边界，分离可变构建过程与可发布结果 |
| [UsesImpl.buildSelf](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/stmt/UsesImpl.java) | GRAMMAR 解析 grouping，SCHEMA_BUILD 克隆数据定义、action 和 notification，重新初始化和构建，随后处理局部 augment 和 refine | 对符合条件的挂载创建实例，沿用现有目标解析和诊断顺序 |
| [YangStatementImpl.clone / initChildren](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/stmt/YangStatementImpl.java) | 递归构造子语句，记录 clonedBy，为子语句建立 YangContext | 共享声明内容，按位置解析所属语句、上下文和来源 |
| [SchemaNodeSupport](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/stmt/SchemaNodeSupport.java) | 保存父节点、树类型和支持状态，构造绝对路径时复制祖先路径 | 路径前缀共享，按需生成完整步骤 |
| [SchemaNodeContainerImpl](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/stmt/SchemaNodeContainerImpl.java) | 分别处理原始子节点、数据子节点、树节点及生效子节点 | 同一组实例支持多种遍历，保留顺序与过滤规则 |

### 2.2 重复挂载的放大效应

在本地九模块样本中，适配 grouping 内部还包含操作、检查、四种 API 操作及脚本等嵌套 grouping。外层 167 处挂载最终产生 668 处 API 内容挂载和 1,336 处脚本挂载。下表通过在临时副本中仅改变外层挂载数量测得。样本不随仓库分发。

| 外层挂载数 | SchemaNode | DataNode | Uses | 校验后堆增量 |
|---:|---:|---:|---:|---:|
| 0 | 394 | 382 | 10 | 1.49 MiB |
| 1 | 565 | 537 | 25 | 1.99 MiB |
| 167 | 28,951 | 26,267 | 2,515 | 55.63 MiB |

按 `getSchemaNodeChildren()` 递归，计入虚拟节点，分别用 DataNode、Uses 接口分类。每处挂载增加 171 个 Schema 节点，其中 155 个为数据节点。167 处共增加 25,885 个数据节点，占总数约 98.5%。这里统计的是模型节点，与设备实际填写了多少条适配数据无关。

完整样本的进程堆直方图中约有 14.6 万个 YangContext、45.7 万个 ArrayList、6.7 万个 DefaultYangUnknown 和 1.85 万个 TypeImpl。直方图包含进程其他对象，只适合定位分配热点。之前的临时实验中，复用模块命名空间和重复字符串后仍需约 55.09 MiB。相比之下，同样的两项实验让 App6 的 31 套相同 Context 从 172.57 MiB 降到 101.14 MiB。两个负载需要分别验收。

### 2.3 界面完整遍历基线

使用 JDK 17、G1、`-Xms256m -Xmx1g`，三个独立 JVM 各用单挂载版本预热三次。记录 GC 后已用堆相对预热基线的增量，取三个进程的中位数。此次实验与上表独立运行。

| 采样时刻 | 堆增量中位数 |
|---|---:|
| 解析并校验完毕 | 55.03 MiB |
| 首次完整遍历，保留全部 26,267 个 DataNode 引用 | 55.15 MiB |
| 再遍历十次，继续保留首次引用 | 55.15 MiB |

模拟程序从 Context 递归调用 `getDataNodeChildren()`，读取标识、路径步骤、config、mandatory、活跃状态、描述、两层扩展、类型、限制、有效默认值、must 和 when。当前开销在首次遍历前已基本发生。上述数字是实验性堆估算，不等同于独占保留大小、峰值或真实界面总内存。本阶段通过模型 API 和数据往返验证界面所需的字段与绑定，外部界面不在验收范围内。

## 3. 目标结构与对象所有权

```mermaid
flowchart TD
    Source["源文件内容"] --> Decl["不可变模块声明"]
    Decl --> Group["Grouping 定义及嵌套引用"]
    Group --> PlanA["Context A 的绑定模板"]
    Group --> PlanB["Context B 的绑定模板"]
    PlanA --> A1["挂载 A1"]
    PlanA --> A2["挂载 A2"]
    PlanB --> B1["挂载 B1"]
    A1 --> V1["A1 的类型化节点视图"]
    A2 --> V2["A2 的类型化节点视图"]
    B1 --> V3["B1 的类型化节点视图"]
    A2 --> Patch["仅 A2 的差异"]
```

图中箭头表示构建过程。运行时由实例持有模板引用，共享定义不保存使用者列表。**跨 Context 共享的上限是无绑定的不可变声明。** 首版的绑定模板只在一个 Context 的一次成功构建内复用。

| 拟议对象 | 作用域 | 保存的信息 | 禁止保存的信息 |
|---|---|---|---|
| SourceBlob | 有界源仓库 | 内容摘要、原始内容、编码信息 | 设备、业务会话、加载路径、Context |
| ModuleDefinition / StatementDefinition | 同一解析配置 | 关键字、参数、源位置偏移、顺序、子语句索引、扩展声明 | ModuleImpl、上下文、反向引用、校验记录 |
| GroupingTemplate | Context 构建版本 | 局部节点编号、声明引用、嵌套模板边、局部名称索引和位置无关的处理结果 | 具体挂载父节点、文档、可变 XPath 求值器 |
| GroupingInstance | 一次 uses 出现位置 | 模板、实际父节点、使用处命名空间、上级实例、独立覆盖表 | 其他位置的状态 |
| LeafView、ListView、ContainerView 等 | 一个逻辑出现位置 | 所属实例、局部编号、实际父链或父索引 | 深拷贝的声明子树、每节点完整路径数组 |
| BuildSession | 一次构建 | 阶段结果、依赖图、待处理修改、校验临时状态 | 发布后的长期反向引用 |
| EvaluationSession | 一次数据校验或求值 | 当前文档、上下文节点、变量、求值栈 | 进入共享模板或全局缓存的文档引用 |

### 3.1 身份、路径与嵌套挂载

声明身份由模块内容、解析配置和文件内声明编号确定。实例身份由 Context 构建版本、挂载链及模板内编号确定。相同 QName 或相同声明均不足以识别一个实例。编号仅在所属构建版本内有效，不能持久化为设备标识。

例如同一适配定义被挂到 `/service/a` 和 `/service/b`，每处又分别在 `create` 和 `update` 中引用同一个请求定义。四个 `request/url` 共用一份声明，但有四个实例。对其中一个实例的修改须精确定位到该次嵌套挂载。模板中保留嵌套 uses 边，不把子模板展开并复制到每个父模板中。

同一构建版本内，同一位置经枚举、QName 查找、路径查找获得同一 SchemaNode 对象。不同位置返回不同对象。保留原有 equals、hashCode 和祖先判断契约，禁止依据业务相等性合并实例。实现时使用按编号排列的实例数组或等价结构，避免为每个位置分配 HashMap。不同实例之间只共享不可变内容。

### 3.2 内存预算

设 G 为一个模板的声明及辅助语句总数，N 为其逻辑 Schema 节点数，K 为挂载次数，D 为全部实例的差异量。嵌套结构按最终出现次数计数。

- 旧实现的主要开销接近 `K × 完整语句树(G)`，外加每个节点的路径和绑定状态。
- 新实现预算为 `共享定义(G) + K × 轻量节点(N) + 差异(D) + 必需的绑定和索引`。
- 完整遍历的时间和稳定节点实例数仍随逻辑节点数增长。每个位置都存在独立修改时，D 也会增大。

以 26,267 个数据节点为例，若每个实例自身为 32～64 字节，合计约 0.8～1.6 MiB。这仅是预算假设，未含虚拟节点、索引、定义、诊断、路径和集合。实现后用堆直方图与对象引用分析验证，不将该估算当作整体内存承诺。

## 4. 构建与校验算法

### 4.1 沿用现有阶段

以 [BuildPhase](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/base/BuildPhase.java) 和现有调用点为准。尽管枚举中存在 SCHEMA_EXPAND，当前 uses 的主要克隆入口在 SCHEMA_BUILD。迁移时不根据阶段名称擅自调整执行顺序。

| 阶段 | 新实现职责 |
|---|---|
| 解析与 init | 建立声明顺序、源码映射、局部作用域和声明编号。跨 Context 共享尚未启用时，先从本 Context 的原始声明生成模板 |
| LINKAGE | 按本次模块集合解析 import、include、belongs-to 和 revision，区分实现模块与仅导入模块 |
| GRAMMAR | 按定义位置解析 grouping、typedef、扩展等引用，保留引用计数和未使用告警。用访问栈检测循环，区分重复引用与递归 |
| SCHEMA_BUILD | 对已支持的 uses 创建挂载实例，注册逻辑子节点并检查冲突。按现有顺序解析局部 augment、refine 的目标 |
| SCHEMA_EXPAND / SCHEMA_MODIFIER | 保持现有处理顺序和依赖关系，把影响具体目标的变更记入对应实例，检查外部 augment、deviation 和冲突 |
| SCHEMA_TREE | 完成树类型、父链、路径连接、可见性及位置相关索引。虚拟节点继续保留自身的特殊路径语义 |
| validate / afterValidate | 检查全部位置相关约束、引用与告警，按现有顺序收集结果。校验失败不发布新版本 |

上表描述阶段职责。现有 Context 逐模块调用 build，ImportImpl 还会在 LINKAGE 中递归推进被导入模块，IncludeImpl 的处理依赖 YANG 版本。首版保留调度方式。建立模板前检查所需声明及其词法依赖是否已就绪，使用构建中的访问栈识别循环。全局按阶段调度的提案需先验证循环依赖、子模块、不同模块输入顺序及诊断顺序。

### 4.2 模板构建和挂载

以下伪代码描述控制流，不是新增的公共 API。

```text
bindUses(uses, parent, session):
    grouping = resolveInDeclarationScope(uses)
    plan = session.templateFor(grouping, lexicalScope)
    instance = newInstance(plan, parent, uses, session)
    for entry in plan.entriesInSourceOrder:
        if entry is nestedUses:
            bindUses(entry, instance.virtualParentFor(entry), session)
        else:
            registerTypedView(instance, entry)
    resolveLocalTargetsInExistingOrder(instance, uses)
    return instance
```

模板只保存可证明与位置无关的计算。若处理结果依赖某项绑定，要么把依赖明确纳入本次模板键，要么留到挂载阶段。首版优先选择后者。遇到跨模块 uses 时，分别保留声明处的词法作用域与实际生效的节点命名空间。外层已提供的命名空间要传递给嵌套挂载，不能直接照搬 grouping 所属模块的命名空间。

模板禁止折叠挂载命名空间、SchemaTreeType、祖先 config 和 feature 活跃状态。按局部名称索引候选集合，在挂载时核对 QName。augment 指向 choice 时，简写 case 的合成、插入与冲突检查都在实例上进行。单文件解析阶段保留扩展的原始前缀和名称，由 Context 解析导入关系后再绑定扩展类型。

模板编译不产生具体父链。构建器按现有顺序注册节点，保留 uses、augment、choice、case 等边界。不能先把全部节点拍平成一个 QName 字典，否则会丢失同名冲突、顺序及路径信息。挂载期间发现错误，保留错误所指的源码声明和挂载链，清理未发布的临时状态。

### 4.3 差异覆盖与写入

局部处理按“共享的声明值 → 本位置按阶段应用的合法变更 → 继承及最终有效值”计算。原有校验规则决定变更是否合法，禁止以最后一次写入覆盖冲突。覆盖表以实例内局部编号索引，无差异时不分配。属性需要区分未覆盖、显式赋值和显式删除，子节点需要记录插入顺序与移除状态。

| 场景 | 实施方法 | 需要验证 |
|---|---|---|
| A、B 使用同一 grouping，只有 B refine mandatory | 仅 B 保存 mandatory 变更 | A 的声明、有效值和界面必填标志不变 |
| grouping 内部固定的 uses augment | 模板保存追加定义和相对目标，挂载时确认解析结果 | 每次挂载只追加一次，命名空间正确 |
| 外部模块仅 augment A | 在 A 的子节点差异中登记新增节点和来源模块 | B 不可见，原始、数据、生效子节点视图均符合旧行为 |
| deviation 删除默认值或标记不支持 | 在目标实例区分删除与继承，按现有规则处理可见性 | 不影响其他 Context，仍能追踪声明来源 |
| 嵌套 uses 中同一模板被引用两次 | 两个挂载实例各持有局部编号空间 | 修改 create 不改变 update |
| 修改影响大量子树且尚无等价实现 | 在构建前选择兼容模式，记录原因 | 不允许半套共享结果发布后再原地切换 |

仅构建器可写差异表。完成校验后冻结，变化通过下一次构建发布。首版不承诺对已发布共享视图进行任意的原地写入。

## 5. 对外接口与界面生成

### 5.1 类型与遍历契约

保留 [SchemaNode](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/model/api/stmt/SchemaNode.java)、[SchemaNodeContainer](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/model/api/stmt/SchemaNodeContainer.java) 和 [YangStatement](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/model/api/stmt/YangStatement.java) 的公共签名。视图按实际角色实现接口。叶子实现 Leaf，列表实现 YangList，uses 仍实现 Uses 和 VirtualSchemaNode。通用代理若改变 `instanceof` 结果，会让界面和编解码器选错分支。

| 调用 | 必须保留的行为 |
|---|---|
| `getSchemaNodeChildren()` | 枚举直接 Schema 子节点，保留 uses、augment 等虚拟节点以及原有顺序 |
| `getDataNodeChildren()` | 按现有规则穿过虚拟节点、choice 和 case，返回数据节点。对应单节点查询与枚举一致 |
| `getTreeNodeChildren()` | 按 TreeNode 的规则下钻，不直接复用数据子节点列表 |
| `getEffectiveSchemaNodeChildren(ignoreNamespace)` | 处理活跃状态、命名空间、虚拟节点以及参数的两种取值 |
| `getSubElements()`、`getEffectiveSubStatements()` | 区分声明结构与生效语句，保留各实现对默认值、扩展、子节点及顺序的处理 |
| `getParentStatement()`、`getParentSchemaNode()`、`getClosestAncestorNode()` | 分别体现语句所有权、Schema 父链和最近有效祖先，不能合并成同一个指针语义 |
| `getRefGrouping()`、`clonedBy()`、`getElementPosition()` | 按旧实现提供本 Context 中的来源对象和可用位置信息。内部额外保留声明与挂载来源用于诊断 |

视图直接实现模型接口，不继承 YangStatementImpl 的可变对象图。对稳定 SchemaNode 身份使用实例数组。内部按出现位置标识查找，不能用结构相等性替代。路径前缀优化仍使用原 SchemaPathImpl 类族，保持既有按步骤比较的行为，包括相同步骤的绝对和相对路径。对历史相等性缺陷单独测试和评审。

首版不新增必须由第三方实现的接口方法。直接强转到 LeafImpl 等具体类、通过反射访问字段或在读取时修改语句的插件需要单独盘点。无法证明兼容的插件使用原构建模式。面向 UI 的模板标识可在后续作为可选能力提供，模板标识本身不能用作表单数据的键。

### 5.2 如何共享非 Schema 语句

以 `Leaf.getType()` 为例，返回值 Type 也是 YangStatement。它能访问父语句、上下文和派生类型。直接把模板中的同一个 TypeImpl 返回给所有位置会暴露错误的父节点。采用以下分层。

1. 模板保存类型名、枚举顺序、范围、模式、描述和扩展等不可变数据。依赖 typedef、identity 或前缀解析的部分保留本 Context 的绑定。
2. 返回的 Type、Description、Default、YangUnknown 等使用带所属位置的轻量语句视图。子语句继续沿此位置导航，不能跳到模板的第一个实例。自定义扩展只有在解析和运行时行为已适配后才能走此路径。
3. 默认按需包装非 Schema 元数据，模型不缓存每次 UI 访问产生的包装对象。确需身份稳定的引用只能按实例和局部编号复用，并单列预算。隐含的 mandatory 和 require-instance 也应使用轻量默认值视图，避免每次访问重复 init 和 build。对按值返回的路径步骤和临时列表，不在模型中永久保存查询结果。单列统计元数据视图数量，避免一次 UI 扫描后重新常驻数万套上下文和集合。
4. `getContext()` 仍需返回具体的 [YangContext](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/base/YangContext.java)。在共享模式中为其增加只读实现或内部只读分支，按需取得 self、当前模块、grouping、命名空间和词法父作用域。查找共享作用域表，不能因调用空缓存 getter 而逐语句创建六张表。所有可达集合和嵌套对象一并审计。

声明内多语言信息可共用，界面计算有效标签时仍需检查当前位置的语言、有效描述和覆盖。若应用长期保留每个元数据视图，额外占用计入高负载测试，不能依赖垃圾回收掩盖。

**运行时类型绑定**还需穿透 Type 接口。模板中只保留以下各项的位置无关部分。

| 属性 | 共享模式绑定规则 |
|---|---|
| leafref、typedef 引用和 union 分支 | Type.getRestriction() 及 Union.getActualTypes() 返回本位置的绑定，LeafRef.getReferencedNode() 指向本实例目标。校验和各 Codec 查询同一结果 |
| key、unique | 按列表实例解析实际叶子和 isKey 状态。跨嵌套挂载的引用保留挂载链，不能仅凭单个模板编号查找 |
| 继承或显式 default | 保存原始参数。按当前类型和前缀环境解码，禁止将解码值写回共享 typedef 声明 |

### 5.3 一个可验收的界面场景

给定以下省略模块头的示例。

```yang
grouping adapter {
  container request {
    leaf url {
      type string;
      description "Request URL";
    }
  }
}

container a {
  uses adapter;
}

container b {
  uses adapter {
    refine "request/url" {
      mandatory true;
    }
  }
}
```

| 观察点 | A | B |
|---|---|---|
| 表单字段路径，省略命名空间 | `/a/request/url` | `/b/request/url` |
| 控件依据 | string、Request URL | string、Request URL |
| 必填 | 否 | 是 |
| 声明来源 | adapter 中的 url | 同一声明 |
| 当前位置的父节点 | A 的 request | B 的 request |

连续两次调用模型 API，字段顺序和路径必须一致。分别给 A、B 写入不同 URL 后，序列化、反序列化和重新读取都必须维持两个独立值。删除 B 的必填值应定位到 B。再以第二套 Context 禁用某一特性，第一套字段不得变化。特性场景使用另带 if-feature 的测试变体。

### 5.4 路径与可变 API

[SchemaPathImpl](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/schema/SchemaPathImpl.java) 使用步骤栈，当前子路径会复制父路径的步骤。共享模式内部用不可变的父路径引用和末级 QName 表示路径。获取步骤时按根到叶顺序生成结果，查找可直接沿父链或已有索引进行。维持虚拟节点的既有规则，包括 UsesImpl 不提供绝对路径的行为。路径构造、比较、哈希、相对路径和跨模块 QName 均需差分测试。

现有 `SchemaPath.addStep()`、`Leaf.setType()`、`YangStatement.addChild()`、`setContext()`、`clear()` 等允许修改。共享模式的内部路径不得通过对外返回值被修改。需要可变路径时返回脱离内部存储的副本。已发布节点的写方法须明示拒绝，不能静默忽略。只读集合还要覆盖迭代器删除、Map.Entry 写入等间接写入。需要编辑模型的调用者继续使用可变模式。

| 拟议模式 | 入口与生命周期 | 可变性 |
|---|---|---|
| LEGACY | 现有 parse、增删模块、validate、修改后再校验 | 保持当前契约，首版默认 |
| SHARED_READ_ONLY | 新增显式编译入口，输入源和选项，返回成功的只读 Context 或失败诊断 | 构建期内部可写，发布后仅查询。再次 validate 返回本版本的等价结果，编辑时构建新版本 |

共享模式中 getParseResult() 返回按原文件来源组织的只读映射，元素按需投影。getReferencedBy() 返回本版本中完整有序的引用视图，内部用紧凑的出现位置记录，不截断为代表节点。clearValidateResult() 抛出 UnsupportedOperationException。原模式的可变接口保持不变。

新入口与现有解析入口分开，避免提前返回尚未校验的半成品。构建失败时应区分模型无效和功能暂不支持，模型错误不触发自动降级。禁止通过开关改变已发布对象的可变性。若未实现既有写入契约，合入主线也不能把只读模式设为现有 API 的默认值。

## 6. 校验与并发

### 6.1 校验按依赖划分

| 层次 | 例子 | 结果保存与复用 |
|---|---|---|
| 声明与模板 | 局部关键字、参数格式、重复定义、可独立确定的约束 | 可复用无实例引用的检查结果。若旧实现为多个位置分别报告，按各位置重建诊断 |
| Context 绑定 | 导入版本、typedef、identity、扩展策略、特性集合 | 仅当前构建版本使用 |
| 每次挂载 | 命名冲突、继承 config、key、unique、leafref 目标、XPath 可达性、action 和 notification 的位置限制 | 在 Schema 校验完成前检查全部位置，保存必要的目标引用和差异 |
| 数据文档 | when、must、实际 leafref 值、基数、类型、默认值和跨节点约束 | 每份数据独立求值，禁止把数据对象放回模板 |

对于 `../mode`、`current()` 或指向外部祖先的路径，表达式文本相同也可能指向不同目标。只有无状态且不可变的语法表示可以共享。当前 [YangXPathImpl](../../yangkit-xpath-impl/src/main/java/org/yangcentral/yangkit/xpath/impl/YangXPathImpl.java) 可写入 XPath 上下文、变量和求值类型，[YangDataImpl](../../yangkit-data-impl/src/main/java/org/yangcentral/yangkit/data/impl/model/YangDataImpl.java) 也存在上下文传递。现有实现继续复用每个表达式已有的编译结果和静态绑定，每次普通求值单独创建 YangContextSupport。current() 使用本次输入，嵌套求值不覆盖外层模式。调用方显式传入的 YangContext 仍由调用方管理。函数按版本初始化一次。这个修复没有赋予任意扩展、变量表或运行中修改绑定的操作并发安全性。未来跨实例复用表达式前，还需验证语法树、前缀和求值器没有隐藏的可变状态。

错误记录保留 severity、error tag、业务错误码、目标、原始文件位置和可用路径。挂载链作为附加诊断，不能让每条警告长期持有整套构建会话。现有有效样本也会产生警告，因此测试应比较错误与警告的内容、次数和顺序，不能只比较 `isOk()`。

### 6.2 发布和回收

1. 使用独立 BuildSession 生成新版本。构建中的对象不得被查询线程看到，失败时释放临时图和失败缓存项。
2. 校验完成后冻结声明、差异、索引和对外可达的内部状态。每次成功构建生成全新的 Context，由持有方原子替换引用，旧节点通过 getContext() 反查仍回到旧 Context。每次请求固定持有一个版本，禁止在同一遍历中切换。
3. 查询仅访问已发布对象。懒计算若必须缓存，只能发布完整的不可变结果。避免按线程永久保存文档、插件或 Context。
4. 旧版本允许现有文档和界面继续读取。释放这些引用后，旧版实例、索引、诊断和求值器应可回收。共享声明的生命周期由仓库容量与活跃使用者决定。

不把只读 Schema 等同于线程安全的 Codec。并发测试须使用独立文档和求值会话，并审计每个 Codec 中的可变请求状态。首版不向多个线程承诺同一个可变编解码器实例可并发调用。

## 7. 跨 SchemaContext 的复用

### 7.1 缓存键和失效

| 缓存 | 键的组成 | 变更行为 |
|---|---|---|
| 文件内容 | 原始字节 SHA-256、字节长度，必要时核对内容 | 同名同 revision 但内容不同必须分开。路径不同但内容相同可复用，诊断沿用各自来源 |
| 不可变声明 | 文件内容键、YANG/YIN 格式、编码与实际影响解析的选项、解析器及扩展注册版本 | 扩展处理器无法给出稳定版本或依赖外部状态时，关闭相应声明共享 |
| 绑定模板 | 当前构建版本、声明编号、词法作用域、任何已折叠的绑定条件 | 随 Context 版本释放。位置相关结果不能仅按 grouping 名缓存 |
| 实例及诊断 | 当前版本和挂载身份 | 不进入跨 Context 仓库 |

模块名与 revision 用于依赖选择，单独使用它们无法区分厂商改写内容。YANG Library、子模块、导入解析结果、feature、deviation、实现状态和宽松校验选项均由各 Context 处理。若某个选项还影响了解析，必须同时加入声明键。变更任一依赖时，首版重新构建整个受影响的 Context，后续再评估增量构建。

### 7.2 容量与并发加载

仓库由调用方或服务实例拥有，按估算字节容量和条目数限制，支持关闭缓存及主动清理。首次加载同一键只安排一个解析任务。并发请求共享完成结果。失败移除占位项，等待者收到同一失败原因，后续允许重试。可以用 putIfAbsent 注册 CompletableFuture，在锁外解析，异常时按键和原任务对象有条件移除。任务只解析本文件，禁止在锁中递归解析 import 或等待依赖任务。缓存逐出只释放仓库引用，活跃实例仍然有效。容量上限无法限制仍被业务持有的活跃模型，需分别监控。

SourceBlob 优先持有原始字节，按确定的字符集和格式解码。单独验证 YANG 默认字符集、换行归一化和 YIN 原始文本的历史行为。原始文本通过 SourceBlob 复用，保留 `Module.getOriginalString()`、文档模块文本查询及源码定位。首版不建立全局 Module 或 SchemaContext 单例池，也不依赖全局字符串驻留。只有验证只读生命周期、插件和 XPath 并发安全后，才单独评估整套相同模型集合的复用。

## 8. 验证计划与发布条件

### 8.1 可公开复现的测试模型

仓库测试不能依赖私有文件。先在解析器测试资源中增加匿名模型生成器，保持声明数量、嵌套深度和重复率可控。固定输入与生成顺序，在旧实现保存结构快照，两个模式共用同一份输入。以下是生成器规格。

- 基础模块定义 `operation`，包含 1 个请求容器、31 个直接叶子，以及各引用一次 script 的 before、after 容器，每个 script 提供 1 个叶子。合计 36 个数据节点，覆盖枚举、默认值、相对 when 和两层多语言扩展。
- `adapter` 包含一个列表，列表内含键叶子、模式叶子和四个操作容器，每个容器 `uses operation`。另在列表内放 4 个普通叶子。合计 `1 + 2 + 4 × (1 + 36) + 4 = 155` 个数据节点。每处挂载有 15 个 uses，包括 adapter、common、attributes、4 个 operation 和 8 个 script。
- 使用模块默认声明 167 个业务容器，只改变其中前 K 个容器是否 `uses adapter`。K 取 0、1、10、50、167。额外生成 500、1,000 个容器的压力组，分别与自身无挂载版本比较。每组应恰好增加 `155 × K` 个数据节点。
- 另生成带跨模块嵌套、外部目标、refine、augment、deviation 和无效引用的变体。结构计数按每个变体单独计算。禁止把匿名模型的内存结果当作第 2 节样本的结果。

### 8.2 差分测试

在独立进程中为同一输入运行两个模式，输出有序快照。键包含模块、命名空间、声明位置和完整挂载链，虚拟节点没有绝对路径时使用父链与声明序号。避免按 QName 排序掩盖顺序错误。每个差异必须能定位到具体挂载、字段和两个取值。

| 测试组 | 最少覆盖项 | 通过条件 |
|---|---|---|
| 树与查询 | 四种子节点 API、两种命名空间过滤、路径反查、choice/case、RPC 输入输出、action、notification | 类型、顺序、可见性、父链、重复访问身份与基线一致 |
| UI 元数据 | 类型、派生类型、枚举、限制、有效默认值、key、mandatory、config、描述、未知扩展及语言 | 全量字段快照一致，两个位置的数据绑定互不影响 |
| 作用域与修改 | 局部 typedef 和 grouping 遮蔽、子模块、嵌套 uses、局部与外部 augment、refine、deviation | 变更只影响预期位置，冲突和无效目标在同一阶段报告 |
| XPath 和引用 | 内外部 leafref、相对路径、前缀、current()、when、must、循环引用 | 正反例与错误定位一致，未访问过的节点也完成 Schema 校验 |
| Context 隔离 | 同名同 revision 不同内容、同内容不同路径、不同导入版本、feature、宽松选项、仅导入模块 | 任何构建顺序下结果不串用，定位使用当前来源 |
| 数据和编解码 | JSON、XML、CBOR、Proto 各自现有支持范围，正反例、默认值和往返 | 与原模式的节点值、命名空间和诊断等价，保留原有测试 |
| 生命周期 | 重复 validate、失败后重试、并发加载、读时切换版本、释放及逐出、取消构建 | 无半成品、无跨文档状态污染，旧实例无意外强引用 |
| 插件与写入 | 已适配扩展、未适配插件、直接 setter、集合修改、clone 和 clear | 模式选择可见，明确允许或拒绝，任一对象均不能污染共享定义 |

对照测试用于发现行为变化。如果发现基线本身有缺陷，应另建问题并保留最小复现，不能在重构中静默更改预期。

### 8.3 内存与耗时测量

对每个模式使用相同 JDK、堆大小、GC、输入和预热方式。普通单元测试只断言确定性的数量及语义。内存门槛在固定环境的独立性能任务执行，至少五个独立 JVM，报告中位数和范围。计时与强制 GC 分开，记录构建峰值、分配量、GC 停顿以及首次和重复遍历的耗时。

| 时刻 | 操作 | 主要排查问题 |
|---|---|---|
| T0 | 预热后释放模型，仅保留必要运行环境，清空待测仓库 | 基线包含哪些缓存 |
| T1 | 完成解析、构建和全部 Schema 校验，保留 Context | 是否仍构建完整的克隆树 |
| T2 | 执行第 2.3 节扫描，保存全部 DataNode 引用 | 首次访问是否创建大批常驻对象 |
| T3 | 继续全量遍历十次，校验摘要一致，仍保留首次节点引用 | 遍历是否让缓存持续增长 |
| T4 | 额外读取所有元数据、Context、路径及扩展，并模拟 UI 长期持有这些结果 | 视图和兼容层的最坏成本，单独报告 |
| T5 | 释放界面、文档和 Context，分别记录仓库保留及清空后的内存 | 应用持有、仓库保留和泄漏的区别 |

每个时刻均采样 GC 后存活堆，使用 `Ti − T0` 表示增量。通过强引用或使用检查值确保必需对象存活。用 `jcmd <pid> GC.class_histogram` 对照对象数量，异常时在隔离测试机检查堆转储的支配树和 GC 根路径。另做不干预 GC 的长时间运行。堆转储可能包含业务数据，不纳入仓库。

多 Context 负载至少包括 App6 的 1、11、31 套相同模型，部分共享模块的厂商组合及完全不同的集合。分别测冷启动、热缓存和并发首次加载。报告新增每套的边际成本 `(H31 − H1) / 30`，其中 H 为相同采样时刻的堆增量。对缓存关闭、容量很小、正常容量三种配置分别检查逐出和重新加载。

### 8.4 验收门槛

以下为工程目标，各阶段的实测范围见第 9 节。发布评审必须附完整结果，不能把回退到 LEGACY 的测试当作共享模式通过。

| 类别 | 门槛 |
|---|---|
| 单 Context 核心样本 | 保持 28,951 个 SchemaNode、26,267 个 DataNode 及既有语义。T3 相对 T0 的堆增量目标 **≤ 10 MiB**，与同机约 55 MiB 的基线比较 |
| 全量遍历 | T2 到 T3 无随遍历次数持续增长的实例、上下文或路径缓存。T4 明确区分应用保留与库内部保留 |
| 共享程度 | 增加挂载数时，声明与位置无关的模板数量保持稳定。相同输入的多个 Context 只解析一次可共享声明，前提是缓存未逐出 |
| 正确性 | 现有 Maven 回归、双模式差分、负例及既有 Java API 兼容性检查全部通过。预期外差异为零 |
| 资源释放 | 重复加载和释放后旧版本可回收。缓存占用受配置约束，失败任务不残留。记录峰值以防构建时 OOM |
| 性能与并发 | 固定环境比较构建、首遍、热遍历和数据校验。任一项中位耗时回退超过 10% 需分析并复审。并发读、更新及至少 24 小时循环加载无串用或持续增长 |

## 9. 实施顺序与回退

### 9.1 里程碑

| 阶段 | 改动范围 | 交付及退出条件 |
|---|---|---|
| M0 基线 | yangkit-parser、模型和数据模块测试 | 匿名生成器、旧版快照、分阶段内存采样、可复现命令及环境记录。先证明能捕获错误共享 |
| M0.1 XPath | xpath-impl、JSON 集成测试 | 先消除求值状态滞留，验证正常、异常和交错求值不会互相覆盖 |
| M0.2 接口兼容 | model-impl、parser、xpath-impl | 盘点具体类强转、可变绑定和相等性契约，固定挂载和路径行为 |
| M1 单挂载原型 | yangkit-model-impl、yangkit-model-api | 只读编译入口、声明与实例分离、基本容器和叶子的类型化视图。通过第 5.3 节的无 refine 变体，测量每个实例成本 |
| M2 重复挂载 | 模型实现、扩展注册 | 嵌套 uses、列表、枚举、默认值、扩展和独立父链。完成 167 处挂载的全量 UI 扫描，确认不再递归克隆辅助语句 |
| M3 语义完整 | 模型、XPath、数据及 Codec | 覆盖差异、跨模块、动作、通知、诊断和数据求值。核心样本必须全程使用共享模式，验证字段与数据绑定 |
| M3.1 评审修复 | 模型、XPath、编解码测试及示例工程 | 固定挂载限制、修改语义和诊断契约，隔离本地样本，测量数据校验和模型堆增量 |
| M4 跨 Context | parser、模块声明、源仓库 | 有界缓存、并发加载、版本失效、同名异内容隔离。完成多 Context 测试 |
| M4.1 边界修复 | parser、语句注册、模型、XPath | 对齐编码、错误分类、扩展注销、引用关系与跨模块挂载 |
| M4.2 构建优化 | parser、模型 | 在同一组文件命中时复用语法检查结果，测量分配量、耗时和并发峰值 |
| M5 稳定性 | 全仓库及既有 API | 源码和二进制兼容性、完整回归、压力和回收报告、迁移说明、回退演练 |
| M5.1 评审修复 | 模型、加载仓库、验证脚本 | 对齐 typedef 反向引用，防止注册表变化后缓存失效计划，隔离长跑构建。保留独立分支 |
| M5.2 兼容性 | Protobuf、注册表 | 保持相同模型下的历史 SIMPLE 字段编号，隔离描述符，验证策略变更后的冷热一致性与跨版本读写 |

基础优化如命名空间复用、空集合延迟分配和路径压缩可单独提交并独立测量。对构建期峰值也要设置对照组。禁止先构造一整套深拷贝树再转换成共享树作为最终实现，这会在最需要节省内存时同时持有两份模型。

### 9.2 灰度与回退

- 每次构建报告请求模式、实际模式、未适配原因、模板数、挂载数、视图数、覆盖数量、声明缓存命中及逐出、构建时长和诊断数。监控标签避免使用设备标识和完整业务路径。
- 试用阶段先离线比对，再按模型集合启用。若预检发现不支持的插件或语句组合，默认返回明确的“不支持”诊断。仅在调用方允许时重新用 LEGACY 构建完整 Context。性能验收禁用自动回退。
- 发现路径错误、字段缺失、跨 Context 污染或严重内存回退时，停止新版本发布。优先继续使用上一个已验证版本。若需重建，关闭新入口，按原始源和相同选项重新走 LEGACY，校验成功后切换。内存不足以同时容纳两版时在独立进程构建。
- 回退不修改业务 YANG 和设备数据。已有请求排空后释放旧版本，按需清理有问题的仓库项。回退演练要覆盖旧界面仍持有节点的情况。

### 9.3 合入前需确认的事项

1. 与 main 比较既有 Java API，重新编译旧测试源码，并直接运行旧测试字节码。用字段快照、路径、校验及数据往返覆盖第 5.3 节的调用场景。
2. 用 M1、M2 的实例成本验证 10 MiB 预算。若超标，先按视图、路径、扩展、XPath、诊断和索引拆分保留大小，再决定是否压缩字段或改为按需派生。
3. 根据多厂商部署的工作集选择缓存容量及构建并发上限，验证热更新峰值和缓存击穿场景。没有生产工作集数据前不设全局无限缓存。
4. 单独评审将共享模式设为默认的条件。未完成写入兼容设计前，保留既有入口和迁移路径。

### 9.4 第一批实施记录（2026-12-16）

已建立单 Context 的基准与回归测试。已有入口仍按原方式构建，`uses` 仍会递归克隆。本阶段的测量使用原有入口。第 9.5 节单独记录只读入口的结果。

| 范围 | 已落地 | 后续验证 |
|---|---|---|
| M0 | [匿名生成器](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/GroupingFixture.java)、[遍历及堆测量](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaMemoryTest.java)、[挂载语义](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/GroupingIdentityTest.java) | 双模式逐字段快照、数据往返和多 Context 并发加载 |
| M0.1 | [求值状态隔离](../../yangkit-xpath-impl/src/test/java/org/yangcentral/yangkit/xpath/impl/YangXPathEvaluationTest.java)、[JSON 文档引用回归](../../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/SchemaXPathRetentionTest.java) | 嵌套 deref、扩展函数、请求间变量隔离及长期并发压力 |
| M0.2 | 子语句增删改和标识读取减少具体实现强转，保留原相等性与路径哈希语义。[路径快照测试](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaPathSharingTest.java) 固定父子独立追加及列表副本行为 | 引入新视图前处理 ChoiceImpl.removeCase 的具体类依赖、YangStatementImpl.equals 与 YangXPathImpl.equals 的类型假设。Referencable 按对象身份维护反向引用，不能依赖临时包装身份 |
| 独立降耗 | 路径共享前缀，模块复用匹配的 Namespace 和 URI，克隆预分配子语句容量，空扩展列表按需创建 | 不改变 QName 本身的可变性。共享只读模式仍需审计所有可达对象 |

在仓库根目录运行常规回归及独立基准。基准需显式打开，避免日常单元测试触发强制 GC。正式比较时独立运行基准至少五次。参数 `schema.sites` 和 `schema.mounts` 分别控制业务容器数和挂载数。

```sh
mvn test
mvn -pl yangkit-parser -am test -Dtest=SchemaMemoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dschema.memory=true \
  -Dschema.sites=167 -Dschema.mounts=167 \
  -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
```

在 JDK 17 上交替运行基线与首批改动各五个独立 JVM，按 T0 归零。比较基线时使用相同的测试代码和 `1dfb9338` 的生产实现。以下数字是本机采样结果。

| 负载 | 基线中位数（范围） | 首批改动中位数（范围） |
|---|---:|---:|
| 匿名模型 T3，26,052 个数据节点 | 38.76 MiB（38.46～38.81） | 32.74 MiB（32.68～33.05） |
| 匿名模型 T4，额外持有 Context、路径步骤和有效子语句 | 56.59 MiB（56.29～56.64） | 48.84 MiB（48.78～49.14） |
| 第 2.3 节本地样本 T3，26,267 个数据节点 | 55.18 MiB（55.15～55.21） | 47.52 MiB（47.52～47.61） |
| 匿名模型解析及校验 | 325.90 ms（290.26～348.07） | 294.20 ms（266.02～325.80） |
| 匿名模型首次遍历 | 20.64 ms（17.25～22.05） | 21.11 ms（20.19～23.09） |
| 匿名模型后十次遍历的单次均值 | 20.74 ms（18.19～22.25） | 16.74 ms（16.32～18.30） |

两个负载各自的遍历摘要和节点数量在改动前后一致。匿名模型每次包含 2,505 个 Uses。摘要仅用于快速发现变化，无法替代完整差分。T4 本轮只持有上表列出的对象，后续需扩展到全部间接元数据。另用 App6 的 31 套相同 Context 做了一次探索性对照，堆增量从 172.46 MiB 降至 122.91 MiB。此结果尚未经过五轮验收，且没有跨 Context 共享。

在独立的引用回收实验中，保持同一个 Schema 存活，分别用两份 JSON 文档触发两个挂载位置的 must，再仅保留文档的弱引用。基线下两份文档在 GC 后均存活，逐个清除表达式上的 contextData 后对应文档才可回收。修复后三个 JVM 均在第一次采样时观察到两份文档已回收。仓库回归测试直接检查引用边，以免依赖 GC 调度。

### 9.5 M1 单层 uses 只读原型（2026-12-16）

本节保留 M1 的历史范围。当前能力和用法见第 9.7 节。

**启用方式**　在重构分支使用 [YangYinParser](../../yangkit-parser/src/main/java/org/yangcentral/yangkit/parser/YangYinParser.java) 的显式入口。返回的 Context 已完成编译和校验。已有 `parse` 及其可变模型行为保持不变。

```java
YangSchemaContext schema = YangYinParser.compileReadOnly(new File("sites.yang"));
List<DataNode> sites = schema.getDataNodeChildren();
```

也可传入 YANG 输入流和来源名，例如 `compileReadOnly(input, "sites.yang")`。文件入口接受一个 .yang 文件或只包含一个模型文件的目录。流入口沿用原解析器的关闭行为。每次编译发布独立版本，重新调用 `validate()` 返回该版本的诊断。

- 支持单个主模块中定义在模块级的 grouping，可在不同位置重复使用。支持 container、leaf、无附加约束的内建 string 和 boolean，以及 description、reference、status、units、presence、config、mandatory、default 等基础元数据。
- YIN、多模块、局部 grouping、嵌套 uses、list、枚举、扩展、refine、augment、XPath 等暂未支持。编译器通过 [SchemaCompilationException](../../yangkit-model-api/src/main/java/org/yangcentral/yangkit/model/api/schema/SchemaCompilationException.java) 的 `getReason()` 区分 `UNSUPPORTED` 与 `INVALID_MODEL`。语法解析和文件读取仍有各自的异常。程序不会自动回退，也不会发布局部结果。
- [声明编译器](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/DeclarationContext.java) 在构建前捕获源声明。只有该入口的 UsesImpl 跳过递归克隆。原校验器检查声明，绑定时再检查挂载后的重名和 config 冲突。发布时把告警来源映射到只读语句，避免告警持有整个临时解析树。
- [节点视图](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/NodeView.java) 按位置保持稳定身份，同一 grouping 的挂载共享声明及本模块内的只读 QName。父链、有效 config、必填后代和路径前缀按位置绑定。Type、Description、Default 和 YangContext 按需返回，应用持有它们产生的额外开销计入 T4。查询语言规范会产生独立的内建规范副本，避免暴露可修改的全局注册表。
- [模型回归](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/ReadOnlySchemaTest.java) 覆盖第 5.3 节去掉 refine 后的字段和路径对照、不同 config、presence、只读保护、编译期无克隆、版本隔离和并发读取。[JSON 回归](../../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/ReadOnlyJsonTest.java) 验证两处挂载的独立数据可反序列化、校验并原样序列化。

#### 单层模型对照

[测试生成器](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/GroupingFixture.java) 创建 167 个业务容器，各挂载一次相同 grouping。每处挂载包含一个 request 容器和 154 个带描述及默认值的字符串叶子。两种模式均遍历 26,052 个数据节点、167 个 Uses，摘要均为 `62dffcf03cbafbf1`。M0 默认的嵌套模型仍使用 `NESTED`，避免混用结果。

```sh
for workload in FLAT_LEGACY FLAT_READ_ONLY
do
  mvn -pl yangkit-parser -am test -Dtest=SchemaMemoryTest#measure \
    -Dsurefire.failIfNoSpecifiedTests=false -Dschema.memory=true \
    -Dschema.workload="$workload" -Dschema.sites=167 -Dschema.mounts=167 \
    -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
done
```

本机使用 OpenJDK 17.0.20，按上面的堆与 GC 参数，交替启动每种模式各五个独立 JVM，直接执行 [SchemaMemoryTest.measure](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaMemoryTest.java)。每个进程预热三次后以 T0 归零。表内为中位数和范围，时间测量排除主动 GC，构建时间包含生成输入。

| 阶段 | 原有入口 | 只读入口 |
|---|---|---|
| T1 编译校验完成 | 26.44 MiB（26.43～26.53） | 0.72 MiB（0.72～0.72） |
| T2 首遍后保留全部节点 | 27.33 MiB（27.32～27.42） | 1.01 MiB（1.01～1.01） |
| T3 再完整遍历十次 | 27.33 MiB（27.32～27.42） | 1.01 MiB（1.01～1.01） |
| T4 额外持有各节点的 Context、路径步骤和有效子语句 | 42.37 MiB（42.37～42.47） | 8.54 MiB（8.54～8.54） |
| T5 释放引用后 | −0.30 MiB（−0.30～−0.30） | −0.25 MiB（−0.25～−0.25） |
| 构建 | 254.28 ms（245.51～290.75） | 18.60 ms（16.87～21.24） |
| 首次遍历 | 14.71 ms（13.70～15.46） | 9.83 ms（9.71～10.06） |
| 后十次遍历的单次均值 | 6.57 ms（6.42～7.27） | 5.07 ms（4.69～5.29） |

同一环境另用 `Instrumentation.getObjectSize` 测得 Uses 从 112 B 降至 40 B，Container 从 136 B 降至 48 B，Leaf 从 120 B 降至 32 B。这些是单对象浅大小，不含所引用的子数组、声明、路径及其他对象。

单层模型 T3 堆增量下降约 96.3%，T4 下降约 79.8%。采样精度为 0.01 MiB，T5 的负值表明预热基线有偏差。表中堆增量不能作为精确保留大小或峰值。这个模型不包含真实适配信息使用的嵌套挂载和扩展，尚不能据此认定第 8.4 节的 10 MiB 目标达标。第 9.6 节记录 M2 的嵌套负载验证。跨 Context 复用仍安排在 M4。

### 9.6 M2 嵌套 uses 和重复挂载（2026-12-16）

M2 在第 9.5 节的流和单文件入口上增加目录与内存源集合。只读编译接收 UTF-8 YANG 文件，模型集合须包含所有依赖，每个主模块只支持一个版本。也可以传入以来源名为键、YANG 文本为值的 `Map<String, String>`。调用方仍须显式选择入口。

```java
YangSchemaContext schema = YangYinParser.compileReadOnly(new File("models"));
List<DataNode> roots = schema.getDataNodeChildren();
```

**绑定与共享**

1. [编译入口](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/DeclarationContext.java) 检查模块、导入和扩展处理器。[模块视图](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/ModuleView.java) 先登记所有主模块与模块级 grouping，再解析引用。支持前向引用和导入别名。嵌套 uses 在声明中仅保存引用，检测到循环即停止编译。
2. 只有实际挂载才创建子节点视图。引用的分组可以来自其他模块。节点的当前模块用于解析声明里的前缀，数据节点的 QName、路径及 JSON 标识使用挂载位置的命名空间。相同声明在同一个有效模块内共享只读 QName，构建索引在绑定后释放。
3. [列表](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/ListView.java) 在子节点绑定后解析 key 和 unique。键节点、唯一约束引用、父链和配置属性属于当前实例。相同叶子声明挂到普通容器时不会继承列表键标志。支持 min-elements、max-elements、ordered-by。列表内叶子的默认值不会使列表自动创建条目。
4. [枚举](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/EnumValues.java) 按声明保存成员及其显式或自动分配的数值，成员视图指向当前位置的 Type。支持无附加约束的 string、boolean、uint32 和 enumeration 及其默认值。通用扩展保留关键字、参数、扩展定义和嵌套扩展。注册了专用处理器的扩展会在编译前被拒绝。
5. 为覆盖既有匿名模型，[when](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/SiblingWhen.java) 仅支持叶子与无前缀兄弟叶子的字符串相等比较，例如 `../method = 'post'`。编译时按挂载位置检查目标及循环依赖。查询表达式时创建本次求值使用的 XPath 对象。

**验证范围**

[嵌套回归](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/NestedReadOnlyTest.java) 检查编译中间树和发布后的 grouping 声明均未展开 uses。分别对照两种模式下的节点顺序、路径、JSON 标识、模块、类型、有效子语句、默认值、列表键、唯一约束、枚举和扩展。还检查了共享来源、挂载间父链隔离、反向引用数量、自定义扩展处理器拒绝和非法模型。[JSON 回归](../../yangkit-data-json-codec/src/test/java/org/yangcentral/yangkit/data/codec/json/test/ReadOnlyJsonTest.java) 使用两个模块，在两处挂载上重复使用相同列表键，验证独立数据往返、when 失败路径以及再次校验原文档。

全仓库回归中启用 167 处挂载的字段对照与只读内存采样，共 658 项，657 项通过，示例模块跳过 1 项。可用下列命令分别复现回归和两种模式的独立采样。

```sh
mvn test -Dschema.compareMounts=167 -Dschema.memory=true -Dschema.workload=NESTED_READ_ONLY \
  -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"

for workload in NESTED NESTED_READ_ONLY
do
  mvn -pl yangkit-parser -am test -Dtest=SchemaMemoryTest#measure \
    -Dsurefire.failIfNoSpecifiedTests=false -Dschema.memory=true \
    -Dschema.workload="$workload" -Dschema.sites=167 -Dschema.mounts=167 \
    -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
done
```

**匿名嵌套模型的测量结果**

沿用 M0 的双模块生成器。167 处挂载合计 2,505 个 Uses 和 26,052 个 DataNode。扫描摘要均为 `8a7ed4acac3581f4`。按第 9.5 节的 JVM 参数和预热方式，交替启动各五个独立 JVM，直接执行 `SchemaMemoryTest.measure()`。下表列出中位数及范围。

| 阶段 | 原有入口 | 只读入口 |
|---|---|---|
| T1 编译校验完成 | 32.24 MiB（32.22～32.55） | 1.06 MiB（1.06～1.06） |
| T2 首遍后保留全部数据节点 | 32.69 MiB（32.66～33.00） | 1.34 MiB（1.33～1.34） |
| T3 再完整遍历十次 | 32.69 MiB（32.66～33.00） | 1.34 MiB（1.33～1.34） |
| T4 额外持有各节点的 Context、路径步骤和有效子语句 | 48.78 MiB（48.76～49.09） | 9.70 MiB（9.70～9.70） |
| T5 释放引用后 | −0.30 MiB（−0.30～−0.29） | −0.26 MiB（−0.26～−0.26） |
| 构建 | 311.88 ms（275.07～325.11） | 32.62 ms（25.66～35.32） |
| 首次遍历 | 20.57 ms（19.57～21.65） | 10.91 ms（10.77～11.32） |
| 后十次遍历的单次均值 | 17.30 ms（16.88～20.50） | 12.37 ms（10.27～14.37） |

匿名模型的 T3 堆增量降低约 95.9%，T4 降低约 80.1%。T5 为负反映预热基线有偏差。另用上述 Maven 独立采样命令各跑一次，T3 为 33.21 和 1.74 MiB，T4 为 49.31 和 10.11 MiB。不同启动方式下采样值有波动，均为主动 GC 后的估算。

**M2 当时的限制**　验证覆盖匿名模型的模拟界面扫描。尚未支持 typedef、leafref、union、leaf-list、refine、augment、通用 XPath、子模块、多版本选择与自定义扩展处理器。第 8.4 节的 10 MiB 门槛适用于真实核心样本的 T3，仍需在 M3 补齐语义后验证。原有入口保持可用，多 Context 声明缓存留在 M4。

### 9.7 M3 核心样本和挂载语义（2026-12-16）

**本阶段结论**

单 Context 核心样本通过 `YangYinParser.compileReadOnly` 全程构建，无 LEGACY 回退。保留全部节点再遍历十次，堆增量中位数由 47.95 MiB 降到 3.01 MiB，下降约 93.7%，达到第 8.4 节的 T3 目标。若界面还长期保留每个节点的 Context、路径步骤和有效子语句，T4 会升至 11.44 MiB。建议界面持有节点引用，按需读取派生信息。这一测量不含实际生成器的缓存。

**实现范围**

- 声明阶段执行依赖解析、初始化、LINKAGE、GRAMMAR 和 SCHEMA_BUILD。在只读入口中跳过旧的 uses 克隆和依赖克隆的 refine 写入。保留解析器的根节点顺序，按原对象身份对应到各模块的挂载视图。
- `Modifiers` 按挂载位置解析相对目标和跨模块绝对目标，分轮接入 augment，再处理 refine 和 deviation。只有修改过的实例保存属性覆盖、must 变更或禁用标记。声明查询和有效属性查询保持分离。
- `Bindings` 先传播 config 和支持状态，计算 mandatory，绑定 key 和 unique，再检查 XPath、类型、leafref 循环及默认值。typedef 和 union 中的相对 leafref 以当前挂载点和声明共同查找目标。每次请求 XPath 都创建独立的求值对象。
- 支持模块级 typedef、整数、string、boolean、enumeration、union、leafref、范围与长度限制、pattern、leaf-list、choice 和显式或简写 case。Action、RPC 输入输出和 notification 保留独立的树。普通数据查询可穿过 uses、augment、choice 和 case。
- 局部 typedef、局部 grouping、子模块、多版本选择、feature、语义扩展处理器、部分内置类型以及修改 type、unique、leaf-list 默认值等变更仍超出当前范围。需要完整语言或写操作时继续使用原入口。跨 Context 声明复用、缓存上限和逐出属于 M4。

**对照和回归**

使用同一份本地 ZIP 的相同文件顺序，旧模式与只读模式均得到 28,951 个 SchemaNode，含 2,515 个 Uses，26,267 个 DataNode，遍历摘要均为 `c982884389a3aa38`。测试逐项比对数据节点的有序字段快照，包含路径、配置、键、类型、枚举、有效子语句与扩展。213 条告警按原顺序比较级别、标签、业务标签、消息和来源。旧模式中 168 条克隆相关告警仅有模块名和版本。对这一类位置，测试要求只读结果指向相符的源文件且带行列。其余位置按原值比较。

匿名用例覆盖修改隔离、跨模块引用、无效目标、循环引用、不同文档并发校验和 JSON、XML、CBOR、Proto 的针对性往返。另发现旧入口也会漏掉 uses 下的 CBOR 容器字段和 Proto RPC 输入字段。最小复现为两个容器或输入输出共用只含一个 id 叶子的 grouping。原 Codec 只遍历数据定义，无法在 uses 下找到 id。修正后读取挂载后的活动数据节点，CBOR 写回时按数据路径补齐虚拟父节点。两个入口共用回归用例。这一变更也会使以前缺少这些字段的 Proto 描述符发生变化，使用方应复核生成结果。

全仓 Maven 回归含核心样本和 167 处匿名挂载，共 672 项，671 项通过，IETFCasesTest 跳过 1 项。尚未接入真实界面生成器，也未完成第 8.2 节所有语言特性和生命周期组合。只读入口保持实验状态。

**单 Context 测量**

使用 OpenJDK 17.0.20、G1、`-Xms256m -Xmx1g`，交替启动各五个独立 JVM 直接执行 `SchemaMemoryTest.measure()`。每个进程用同模式的小型嵌套模型预热三轮，构建包含读取 ZIP。表中为中位数及范围，T1～T5 以主动 GC 后的 T0 为基线。峰值另起各五个进程，每 2 ms 采样已用堆并在构建结束时补一次采样，含临时对象，可能漏掉短暂峰值。

| 指标 | 原有入口 | 只读入口 |
|---|---|---|
| 构建期采样峰值增量 | 179.90 MiB（177.79～181.47） | 32.69 MiB（32.20～32.74） |
| T1 编译校验完成 | 47.05 MiB（46.99～47.06） | 2.77 MiB（2.77～2.77） |
| T2 首遍后保留全部数据节点 | 47.95 MiB（47.90～47.96） | 3.01 MiB（3.01～3.01） |
| T3 再完整遍历十次 | 47.95 MiB（47.90～47.96） | 3.01 MiB（3.01～3.01） |
| T4 额外持有元数据 | 64.02 MiB（63.96～64.03） | 11.44 MiB（11.44～11.44） |
| T5 释放引用后 | −0.03 MiB（−0.03～−0.02） | 0.02 MiB（0.02～0.02） |
| 构建 | 534.98 ms（463.54～574.15） | 144.15 ms（138.36～147.19） |
| 首次遍历 | 63.10 ms（62.15～63.35） | 15.42 ms（14.62～16.25） |
| 后十次遍历的单次均值 | 53.91 ms（53.33～54.25） | 10.71 ms（10.34～13.38） |

单独保留各入口的构建结果并执行 `jcmd <pid> GC.class_histogram`。原有入口存活 146,328 个 YangContext、18,406 个 LeafImpl、2,523 个 UsesImpl。只读入口存活 1,824 个 Declaration、18,406 个 LeafView、2,523 个 UsesView，未见上述三种旧对象或 DeclarationContext。直方图包含声明侧节点，和挂载树计数的统计范围不同。T5 的微小负值来自预热和采样误差。测量只覆盖模型堆，不能据此推算整个应用的峰值或多厂商并发加载的上限。

**复现**

在仓库根目录设置环境变量 `ARCHIVE` 为本地 ZIP 的绝对路径。测试按条目顺序读取其中的 UTF-8 YANG 文件，不解压到磁盘。仓库不包含业务文件。未指定样本时跳过专用差分。以下命令使用 Maven 测试进程，启动和预热差异会影响数值。

```sh
mvn test -Dschema.compareMounts=167 -Dschema.archive="$ARCHIVE"

for workload in ARCHIVE ARCHIVE_READ_ONLY; do
  for peak in false true; do
    mvn -pl yangkit-parser -am test -Dtest=SchemaMemoryTest#measure \
      -Dsurefire.failIfNoSpecifiedTests=false -Dschema.memory=true \
      -Dschema.archive="$ARCHIVE" -Dschema.workload="$workload" \
      -Dschema.peak="$peak" -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
  done
done
```

### 9.8 M3.1 评审修复和数据校验复测（2026-12-16）

**修复范围**

| 评审项 | 实现和验收 |
|---|---|
| P0-1、P0-3 挂载限制 | 在最终父链上检查 action、notification、无键列表祖先和 case，检查 choice 的 config 继承。按 QName 检查穿过 uses、augment、choice、case 后的同级名字冲突，允许其他命名空间使用同一局部名 |
| P0-2 禁用子树 | 先传播支持状态，再绑定活跃节点。跳过禁用分支内的约束，活跃 key、unique、默认 case 和 leafref 不得依赖被裁掉的目标。声明查询仍可找到禁用节点，展示时需检查 isActive() 或使用有效节点查询 |
| P0-4、P0-5 修改和分类 | config 可通过 deviate replace 替换隐式值，拒绝 add 和 delete。合法的 YANG 1.1 派生枚举收缩明确返回 UNSUPPORTED，未知枚举成员、变更数值等非法定义返回 INVALID_MODEL。保持显式入口和无自动回退 |
| P1-1、P1-5 引用与诊断 | 构建期保存原始语句身份和词法父链。补登记修改路径引用，再生成未使用导入告警。按声明身份定位反向引用和诊断，发布后释放源语句索引。覆盖仅通过 augment、deviation、类型或 XPath 引用的导入和真正未使用的导入 |
| P1-3、P1-4 接口一致性 | 移除 when 的兄弟节点正则，统一使用 XPath 校验器。简写 case 的叶子仍指向合成 Case，声明索引能沿 choice 查回原叶子。可选 choice 内部的必填叶不再使外层看起来必填 |
| P2 路径和样本 | SchemaPathImpl 在前缀已知但模块缺失时抛出 ModelException。私有 ZIP 移出仓库，含样本的旧产物单独隔离。示例模块的资源复制、主包和源码包均排除 ZIP，并用合成 ZIP 验证打包结果 |

评审中的 32 组匿名模型在两个入口分别执行。两个模式都曾接受跨 case 重名和无键列表下的 notification。只读入口现在拒绝这些模型，原入口的这两项行为保持不变。原入口也可能仅告警或保留禁用节点的默认标志。只读模式在活跃引用悬空时拒绝发布，禁用子节点的默认值不再向父节点传播。此处差异需在接入时关注。

**P1-2 XPath**

- 每个表达式声明持有私有的编译树。每个模块准备前缀和函数绑定，求值时单独创建文档状态。挂载位置的键谓词覆盖信息归校验器所有，避免改写共享语法树。
- 公开 XPath 包装对象仍可重绑，重绑时清除旧绑定。调用者通过 `getRootExpr()` 首次检查该包装对象时会解析一份独立的可变语法树。普通文档校验不走该路径。使用部分数据过滤的依赖检查仍可能产生这笔开销。
- 增加了语法树修改、命名空间覆盖、重绑、current() 及并发文档的隔离验证。错误的 leafref、must 和 when 三类输入在两种模式下均未通过数据校验。

**校验基准**

`XPathValidationBenchmarkTest` 使用 100 个挂载点，每处 4 个叶子和相对 leafref、must、when。每次解码新文档，计时只包含 `doc.validate().isOk()`。采用第 9.7 节的 JVM 参数，两种模式交替各启动 5 个独立 JVM，直接执行测试方法。每个进程预热 120 次、测量 151 次。表中为各进程中位数的中位数和范围。

| 指标 | 原有入口 | 只读入口 |
|---|---|---|
| 单份文档校验 | 0.368 ms（0.354～0.394） | 0.285 ms（0.278～0.299） |
| 单次调用线程分配量 | 0.990 MiB（0.966～0.999） | 0.646 MiB（0.641～0.657） |

在这组负载上，只读校验的中位耗时低约 22.6%，分配量低约 34.7%。评审阶段的临时程序曾测得只读模式 1.315 ms，表中两列使用相同的仓库基准重新对照。启动器、即时编译和机器负载会影响绝对数值。分配量包含短期对象，不能与 T3 相加。

单独复跑时可用以下命令。每条命令均启动独立的 Maven 测试进程。

```sh
for mode in legacy shared; do
  mvn -pl yangkit-data-json-codec -am test -Dtest=XPathValidationBenchmarkTest \
    -Dsurefire.failIfNoSpecifiedTests=false -Dschema.xpath.mode="$mode" \
    -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
done
```

**核心样本复测和发布范围**

按第 9.7 节复跑，两个入口各五个 JVM。28,951 个 SchemaNode、2,515 个 Uses、26,267 个 DataNode 和摘要 `c982884389a3aa38` 一致。有序元数据和 213 条告警仍满足第 9.7 节的比对规则。下表为本轮中位数，峰值由独立进程每 2 ms 采样。

| 指标 | 原有入口 | 只读入口 |
|---|---:|---:|
| 构建期采样峰值增量 | 177.12 MiB | 24.74 MiB |
| T1 编译校验后 | 47.29 MiB | 2.77 MiB |
| T2 首遍后保留全部数据节点 | 48.20 MiB | 2.88 MiB |
| T3 再遍历十次 | 48.20 MiB | 2.88 MiB |
| T4 额外保留 Context、路径步骤和有效子语句 | 64.26 MiB | 11.30 MiB |
| T5 释放引用后 | −0.02 MiB | −0.14 MiB |
| 构建 | 612.96 ms | 111.54 ms |
| 首遍 | 62.06 ms | 16.04 ms |
| 后十次遍历的单次均值 | 53.17 ms | 10.74 ms |

共享模式 T3 降低约 94.0%，达到 10 MiB 目标。T4 仍超过 10 MiB，界面应优先保留节点引用。T5 的负值反映采样基线误差。峰值采样可能漏掉短时分配。

启用核心样本、167 处匿名挂载、堆采样和 XPath 校验基准的全仓测试共 683 项，682 项通过，IETFCasesTest 跳过 1 项。另运行未指定样本的 Maven package，关闭 Javadoc 生成，679 项通过，4 项跳过，含 3 项按参数启用的测试。使用合成 ZIP 验证了资源和两种 JAR 的排除规则。此前发布物的外部分发情况未核实。

M3.1 的验证限于单 Context 和仓库内的模拟界面扫描。既有 API 兼容性、24 小时稳定性、跨 Context 复用和缓存逐出仍待验证。只读入口继续显式启用。

### 9.9 M4 跨 Context 声明复用（2026-12-16）

#### 入口与隔离

同一服务内需要加载多套相似设备模型时，由应用持有一个 [YangSourceRepository](../../yangkit-parser/src/main/java/org/yangcentral/yangkit/parser/YangSourceRepository.java)。示例容量为 128 份文件、估算 64 MiB，两者先达到者生效。原有入口保持独立加载。

```java
YangSourceRepository repository = new YangSourceRepository(128, 64L << 20);
YangSchemaContext a = YangYinParser.compileReadOnly(new File("vendor-a"), repository);
YangSchemaContext b = YangYinParser.compileReadOnly(new File("vendor-b"), repository);
YangSourceRepository.Stats stats = repository.stats();
```

- 只读入口支持文件、目录、源码 Map 和有来源名的输入流。命中后复用声明、规范化文本、枚举表、正则与封装的 XPath 表达式。继续按当前 Context 绑定依赖、路径、各个 uses 挂载和诊断。第 9.7 节的语义范围不变，未实现的构造仍显式拒绝。
- App6 使用了 feature。为覆盖这类设备模型，新增显式可编辑入口 `YangYinParser.parseWithRepository(directory, repository)`，返回后由调用方执行 `validate()`。复用源码和语法信息，每套模型仍有完整的可编辑语句和 uses 展开。需要减少大 grouping 展开的场景优先使用只读入口。两种入口没有自动回退，也不共用缓存条目。
- 仅支持 UTF-8 YANG，每文件一个模块。可编辑入口还接受子模块。使用 YIN、其他字符集、依赖外部状态的自定义工厂或需要其他解析选项时继续用原入口。应用应在加载前固定解析注册表。只读入口的 Position 按当前来源生成，按值比较。SchemaNode 身份仍在各自 Context 内稳定。

#### 缓存行为

每次加载都读取输入，按原始字节的 SHA-256、长度、逐字节核对、解析入口和语句工厂注册版本匹配。仓库只在当前 JVM 中存在，解析器实现、格式和字符集固定。文件路径、模块名和 revision 不参与判断。换行不同会产生两个条目，即使 `getOriginalString()` 归一化后相同。Map 输入按字符串的 UTF-8 编码计算。工厂注册或注销后旧条目不再命中，按容量逐出或主动清理。加载中检测到注册版本变化会拒绝发布结果。

[DeclarationFile](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/DeclarationFile.java) 使用内容标识保存行列位置。首次解析者直接使用自己创建的语句树，命中和并发等待者从声明生成各自的语法构建输入。共享结果只包含脱离语句树的文件声明。加载时重新映射来源，语法检查、依赖解析和校验仍在当前 Context 中执行。缺少 import 会导致本次构建失败，补齐依赖后可复用已解析的文件。

仓库用访问顺序维护 LRU，同时限制条目数和估算字节数。估算覆盖原始字节、文本、声明和表达式等，实际占用受对象布局与 JVM 影响。任一容量为零时不保留完成项，超大文件跳过保留。并发请求在锁外解析或等待，同一键只执行一次文件解析。解析失败移除对应任务，每个等待者得到自己的来源位置。清理会分离进行中的任务，旧请求仍可完成，但不能回填清理后的仓库。清理和逐出均不影响活跃模型。

`stats()` 提供当前条目数、估算字节和在途任务数，以及累计的解析次数、直接命中、合并等待、文件解析失败和容量逐出。计数在 `clear()` 后保留。部署时建议按服务或信任域共用仓库，按重复文件工作集设容量。如果持续没有命中，优先使用原入口。还需单独限制同时构建的 Context 数量及业务持有的活跃版本数。

#### 多 Context 实测

[MultiContextMemoryTest](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/MultiContextMemoryTest.java) 使用 OpenJDK 17.0.20、G1、256 MiB 初始堆和 1 GiB 最大堆。每组在独立 JVM 内预热三次，释放预热模型与仓库，再测 T0。下表为三轮中位数。H1、H11、H31 是第 8.3 节 T1 时刻保留相应套数和仓库的 GC 后堆增量，单位为 MiB。边际为每轮 (H31 − H1) / 30。构建时间包含读取和校验，首套指预热后仓库为空，后续取同轮另 30 套的平均值，单位为 ms。没有把界面持有全量元数据的 T4 纳入本表。

| 负载 | 入口与仓库 | H1 | H11 | H31 | 每新增一套 | 首套 | 后续每套 |
|---|---|---:|---:|---:|---:|---:|---:|
| App6 | 原可编辑 | 3.461 | 43.321 | 122.758 | 3.977 | 61.40 | 34.77 |
| App6 | 可编辑共享 | 4.735 | 32.351 | 87.366 | 2.754 | 62.71 | 27.66 |
| 核心样本 | 原只读 | 2.415 | 31.714 | 90.041 | 2.921 | 37.14 | 25.56 |
| 核心样本 | 只读共享 | 2.557 | 23.913 | 66.846 | 2.143 | 39.40 | 23.52 |
| 部分相同 | 原只读 | −0.258 | 1.595 | 5.273 | 0.184 | 9.27 | 4.19 |
| 部分相同 | 只读共享 | −0.248 | 1.106 | 3.783 | 0.134 | 8.83 | 3.28 |
| 全部不同 | 原只读 | −0.258 | 1.597 | 5.279 | 0.185 | 10.79 | 3.88 |
| 全部不同 | 只读共享 | −0.249 | 1.653 | 5.429 | 0.189 | 9.86 | 3.95 |

App6 的 30 份文件解析 30 次，后续命中 900 次，H31 降低约 28.8%。核心样本的 9 份文件解析 9 次，后续命中 270 次，H31 在 M3.1 只读基础上再降约 25.8%。首套需要保留缓存键和声明，均比原入口多用内存。首次实现会重复创建首个请求的语句树，复测前已消除这次重复构建。

合成负载每套有两个模块、12 处挂载。通过变化文件头注释保持语义和节点数相同。部分相同组共享定义文件，累计解析 32 次、命中 30 次。全部不同组解析 62 次、零命中，H31 增加约 0.15 MiB。小样本 H1 的负数来自预热基线和 GC 采样偏差，主要看边际变化。单轮补测容量为零和仅一个条目，两组均未命中。容量为零时无保留，容量为一时 App6 逐出 929 次，核心样本逐出 278 次。

每轮释放 31 套 Context 后，弱引用检查均为 0 个存活。以清理前后的存活堆差估算，App6 仓库保留约 2.43 MiB，核心样本约 0.87 MiB。仍由业务持有的模型可以继续引用被逐出的声明。该短时检查无法代替 24 小时循环加载。

独立 JVM 内同时冷加载 8 套，间隔 2 ms 采样已用堆，三轮中位数如下。共享组每份文件均只解析一次。峰值包含垃圾回收前的临时分配，也可能漏掉短时峰值。并发耗时缩短，但峰值没有明显降低，不能据此提高并发上限。

| 负载 | 原入口耗时 | 共享耗时 | 原入口峰值增量 | 共享峰值增量 |
|---|---:|---:|---:|---:|
| App6 | 493.57 ms | 226.13 ms | 168.34 MiB | 167.49 MiB |
| 核心样本 | 286.07 ms | 191.97 ms | 151.73 MiB | 151.50 MiB |

#### 复现与回归

从仓库根目录运行，每个组合使用独立进程。将 `schema.multi` 设为 `app6`、`archive`、`partial` 或 `distinct`。仅 `archive` 需要额外指定仓库外的 `-Dschema.archive=/absolute/path/to/sample.zip`。将 `schema.entries` 设为 −1 使用原入口，0 禁止保留，1 测频繁逐出，128 测正常容量。另加 `-Dschema.peak=true` 执行八套并发冷加载。不同启动方式和 JVM 预热情况会影响绝对数值。

```sh
mvn -pl yangkit-parser -am test -Dtest=MultiContextMemoryTest \
  -Dsurefire.failIfNoSpecifiedTests=false -Dschema.multi=app6 -Dschema.entries=128 \
  -Dschema.directory="$PWD/yangkit-examples/src/main/resources/App6/yangs" \
  -DargLine="-Xms256m -Xmx1g -XX:+UseG1GC"
```

- 自动测试覆盖同名同 revision 改写、依赖替换、路径与诊断隔离、注册版本、并发命中与失败重试、清理时的在途任务、逐出后活跃对象、可编辑模型隔离，以及跨 Context 的 JSON、leafref 和 XPath 并发校验。
- 使用 `schema.directory` 指向 App6，另启用核心样本、167 处匿名挂载、堆测量、跨 Context 测量和 XPath 校验基准。全仓 695 项，694 项通过，IETFCasesTest 跳过 1 项。默认 package 关闭 Javadoc 生成，688 项通过，7 项跳过。两次均无失败和错误。
- M5 计划验证既有 API 兼容性、长时间压力测试和回退演练。当前实现仅在显式传入仓库时启用。

### 9.10 M4.1 评审修复（2026-12-16）

- 通过 `YangUnknownRegister` 注销扩展时移除对应的语句工厂并更新注册版本。重复注销安全，独立替换的工厂不会被误删。
- 只读入口和使用仓库的可编辑入口严格解码 UTF-8。非法字节导致解码失败，失败文件不入库。原可编辑入口保留历史编码行为。仓库和输入参数在读取前检查。相同模块的重复副本统一按 `UNSUPPORTED` 处理。
- 对 choice 的 augment 拒绝直接使用 uses 作为简写分支，允许显式 case 内使用 uses。嵌套 grouping 的相对 refine 和 augment 将定义模块的自前缀映射到挂载命名空间。外部前缀和绝对目标保留词法绑定。
- 对 `deviate not-supported` 禁用的节点保留声明中的 typedef 引用，包括 union 成员，跳过这些节点的有效约束校验。旧入口按声明是否存在判断未使用告警。最小复现中旧入口仍有一条引用，两种入口均无告警，故修复引用缺失并保持告警行为。导入引用按对象身份去重，发布前释放去重索引。
- XPath 默认求值采用无变量的只读环境。公开 API 仍允许为单次绑定设置私有变量上下文。验证修改一个挂载的变量、命名空间或访问者语法树不会改变其他挂载。

### 9.11 M4.2 复用完整语法检查（2026-12-17）

#### 生效范围

M4 的文件命中可以省去 YANG 文本解析，但旧的只读构建仍从声明反射创建临时语句树。初始化临时树会再次解析 when、must、path，并执行 LINKAGE、GRAMMAR 和 SCHEMA_BUILD。M4.2 保留首次构建时的完整检查。对相同的有序输入，复用已经验证的 [GrammarPlan](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/GrammarPlan.java)，直接从声明构建本次 Context 的模型视图。

| 请求 | 处理方式 |
|---|---|
| 字节、注册版本、只读入口和文件顺序均相同 | 跳过临时语句树和相应的 XPath 重解析。文件改名时使用当前来源 |
| 增删或修改依赖、改变顺序、工厂注册版本变化 | 重新执行整套语法检查，仍能复用符合条件的单文件声明 |
| 无法确认告警文本与来源无关 | 只为当前请求绑定，后续请求重新执行检查 |
| 可编辑入口 | 每套都生成独立可写语句树，沿用第 9.9 节的文件复用 |

首个请求完成语法检查和实例绑定后才能发布。相同输入的并发请求共享完成结果，各自创建实例。失败时清除占位项，等待者自行检查以获得本地错误路径。仓库只保存有序文件身份、声明、根节点顺序、导入引用的声明路径及已知的未使用告警模板。每个 Context 重新创建路径、诊断记录、导入关系、挂载、修改覆盖、leafref 目标和 XPath 上下文。每次仍执行实例约束校验。

仓库将语法检查结果按访问顺序逐出。文件数和语法检查结果数各自不超过 `maxEntries`，共同使用 `maxEstimatedBytes`，优先保留文件。文件被逐出时同步移除所有依赖它的结果。`clear()` 同时分离在途文件解析和语法检查，旧请求可以完成，不能覆盖新条目。统计中的 `estimatedBytes` 包括 `planBytes`，`plans` 表示保留组数。`grammarBuilds`、`grammarHits`、`grammarJoins` 分别统计完整检查、直接复用和加入在途检查的次数。单文件命中率无法代表完整检查复用率。

#### 与 M4 的对照测量

将 M4 提交 `988f223f` 导出到临时目录重新编译，两个版本使用同一份 [MultiContextMemoryTest](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/MultiContextMemoryTest.java) 和仓库外核心样本。OpenJDK 17.0.20、G1、初始堆 256 MiB、最大堆 1 GiB，仓库容量为 128 项、64 MiB。每个版本和场景均在独立 JVM 运行五轮，轮流交换先后顺序，表中为中位数。每轮预热三次，每次使用新的空仓库，确保两个版本预热期间都执行三次完整语法检查。

| 核心样本，使用只读仓库 | M4 | M4.2 |
|---|---:|---:|
| 首套耗时 | 41.95 ms | 41.90 ms |
| 后续每套平均耗时 | 29.51 ms | 22.01 ms |
| 后续每套线程分配量 | 28.172 MiB | 17.576 MiB |
| 1 套存活堆增量 | 2.555 MiB | 2.560 MiB |
| 11 套存活堆增量 | 23.943 MiB | 23.874 MiB |
| 31 套存活堆增量 | 66.877 MiB | 66.607 MiB |
| 仓库估算字节 | 1,037,256 | 1,056,122 |
| 8 套并发冷加载峰值增量 | 144.93 MiB | 95.50 MiB |
| 8 套并发冷加载总分配量 | 236.081 MiB | 164.977 MiB |
| 8 套并发冷加载耗时 | 189.09 ms | 193.81 ms |
| 8 套并发热加载峰值增量 | 138.73 MiB | 95.50 MiB |
| 8 套并发热加载总分配量 | 229.627 MiB | 142.940 MiB |
| 8 套并发热加载耗时 | 183.58 ms | 141.34 ms |

完整命中时，后续每套分配量降低约 37.6%，平均耗时缩短约 25.4%。8 套并发冷加载和热加载的峰值增量分别降低约 34.1% 和 31.2%。冷加载等待首个请求完成检查和绑定，耗时增加约 2.5%。31 套存活堆基本持平。每轮释放后均未发现仍存活的 Context 弱引用目标。峰值每 2 ms 采样一次，可能漏峰且受 GC 时机影响。分配量取自 HotSpot 线程计数器，统计各加载线程在读取和校验期间累计分配的字节。它与 GC 后存活堆含义不同。

使用第 9.9 节的命令，将负载设为 `-Dschema.multi=archive`，指定本地样本和 `-Dschema.freshWarmup=true`。默认顺序加载 31 套。独立运行 `-Dschema.peak=true` 测 8 套并发冷加载。再增加 `-Dschema.prime=true` 会先加载一次，释放该 Context 后保留仓库，再测 8 套并发热加载。复测旧版时也需使用更新后的测试类，确保预热方式和计数口径一致。

单轮补测 App6 可编辑模式、部分共享和全部不同的负载，31 套存活堆增量分别为 87.41、3.80 和 5.44 MiB。部分共享仍能命中单文件，整组发生变化时需要重做语法检查。第 9.9 节的 CLI 和原入口继续可用。

#### 回归与限制

- 增强全仓回归启用 App6、仓库外核心样本、167 处挂载、内存测量和 XPath 校验，705 项中 704 项通过，IETFCasesTest 跳过 1 项。默认 package 关闭 Javadoc 生成，698 项通过，7 项跳过。均无错误或失败。
- 回归覆盖相同内容换路径、根节点顺序、依赖替换、引用与告警重新绑定、失败重试、按字节与数量逐出、检查进行中清理、8 个并发调用只执行一次整组检查、跨 Context 数据校验和可编辑模型对照。
- 仅对显式仓库的完整只读输入复用语法检查。对厂商组合高度分散或频繁变化的负载，应同时观察单文件和整组命中率。估算容量不约束活动 Context 或并发构建总量。既有 API 兼容性、24 小时循环和回退演练留在 M5。

### 9.12 M5 稳定性验收（2026-12-17）

M5 使用 M4.2 提交 `0d6f6ed3` 的生产代码。测试入口、发布示例、回退步骤和长跑报告读法见[迁移与回退指南](schema-memory-migration.md)。24 小时稳定性测试结果见第 9.15 节。共享模式继续显式启用，默认入口不变。

#### 对外 API 兼容性

以 main 的 `1dfb9338` 为基线，使用同一 JDK 17 分别打包并进行三项检查。验收范围为 YangKit 的既有对外接口与仓库内可复现的调用行为，不依赖外部界面工程。

1. [签名检查](../../tools/check-schema-api.py) 比较 12 个 JAR 中 601 个既有公开或受保护类型和 4,226 个成员。未发现删除、签名变化或新增必须实现的抽象方法。反向对照正确报告 21 处缺失。
2. 在隔离目录用候选版本生产代码重新编译基线测试源码，全部编译成功。
3. 将候选目录的测试类替换成基线编译的 78 个 class 文件，逐字节确认相同。跳过测试编译，直接用候选生产代码运行，626 项中 625 项通过，IETFCasesTest 跳过 1 项，无失败或错误。

相对 main，整个重构分支新增 11 个类型，并在既有类型上增加 10 个成员，包括 `compileReadOnly` 和 `parseWithRepository`。原有 `parse` 方法及默认加载方式不变。M5 本身只增加和调整测试、检查脚本与文档。上述检查不涵盖反射、序列化格式或第三方对实现细节的依赖。

#### 核心样本与压力组

核心样本分别用原入口、只读无仓库、只读完整命中，在独立的 OpenJDK 17 JVM 使用 G1 和 `-Xms256m -Xmx1g`，每组运行五轮。三组均有 28,951 个 SchemaNode、26,267 个 DataNode、2,515 处 uses，十次遍历摘要均为 `c982884389a3aa38`。另在三个独立进程比较原入口、只读仓库冷加载和完整命中，按顺序逐字段加入四字节长度与 UTF-8 内容所得 SHA-256 相同，诊断均为 213 条。全仓回归还逐项比较字段及诊断。这里使用模型 API 模拟界面读取。

| GC 后相对 T0 的堆增量，MiB | 原入口 | 只读无仓库 | 只读完整命中 |
|---|---:|---:|---:|
| T1 校验完成 | 47.28 | 2.77 | 3.15 |
| T2 持有全部节点 | 48.18 | 2.88 | 3.26 |
| T3 再遍历十次 | 48.18 | 2.88 | 3.26 |
| T3 五轮范围 | 48.15–48.22 | 2.88–2.88 | 3.26–3.26 |
| T4 额外持有 Context、路径和有效子语句 | 64.25 | 11.31 | 11.68 |
| T5 释放且清空仓库 | −0.02 | −0.13 | 0.10 |

完整命中组在 T0 之后预装仓库，随后的测量要求 `grammarHits == 1`，仓库保留成本已计入。T3 降低约 93.2%，达到 10 MiB 门槛，T2 到 T3 没有观察到持续增长。T4 超过 10 MiB，应用若长期保留派生对象仍需单独核算。T5 的小幅偏差属于采样噪声。计时以毫秒为单位，显示中位数和五轮范围。完整命中的构建计时不包含预装。

| 阶段 | 原入口 | 只读无仓库 | 只读完整命中 |
|---|---:|---:|---:|
| 构建 | 603.69（546.23–658.05） | 123.98（110.44–127.52） | 42.24（39.14–45.94） |
| 首次遍历 | 63.81（62.10–64.91） | 17.60（16.56–18.30） | 16.83（14.89–17.27） |
| 后十次遍历的单次均值 | 55.32（54.49–55.89） | 10.45（10.07–10.68） | 10.12（9.88–10.40） |

另执行匿名 `NESTED_READ_ONLY` 压力测试。167 个容器中挂载 0、1、10、50、167 处时，节点数均为 167 + 155 × 挂载数。500 和 1,000 个容器全部挂载的单轮压力组分别为 78,000 和 156,000 个 DataNode，T3 为 5.04 和 10.62 MiB，后者 T4 达 54.73 MiB。单轮压力组只用于检查规模变化。

#### 引用释放与回退

在独立进程使用 `jcmd GC.class_histogram` 检查核心样本，测量时未干预长跑 JVM。前两列共用同一仓库，随后释放所有业务 Context，最后清空仓库。

| 对象 | 1 套 | 8 套 | 仅保留仓库 | 清空仓库 |
|---|---:|---:|---:|---:|
| CompiledSchema | 1 | 8 | 0 | 0 |
| ModuleView | 9 | 72 | 0 | 0 |
| LeafView | 18,406 | 147,248 | 0 | 0 |
| Declaration | 1,824 | 1,824 | 1,824 | 10 |
| CompiledXPath | 27 | 27 | 27 | 0 |
| DeclarationFile | 9 | 9 | 9 | 0 |
| GrammarPlan | 1 | 1 | 1 | 0 |

清空后保留的 10 个 Declaration 对应隐式默认语句。[回退测试](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaRolloutTest.java) 还在保留语法检查结果及新版本时验证了 31 个旧 Context、模块和节点的弱引用均可回收。清空后源码文本也可回收。

- 真实样本与匿名样本均走过原入口、只读发布、失败候选拒绝、通过原入口重新构建并切回的过程。回退期间持有的旧字段及文档关联仍可读，过期候选无法覆盖回退结果。中断等待者不会取消同一文件的其他调用者。
- 原入口、只读冷加载和缓存命中均验证第 5.3 节的字段顺序与属性。JSON 往返后 A、B 两处 URL 值保持独立，删 A 的值仍有效，删 B 只在 B 上报错。feature 变体由原 YANG Library 入口验证启用与关闭的隔离，只读入口显式拒绝。
- 增强回归启用核心样本、App6、167 处挂载、多 Context、堆测量、回收、20 秒快速循环及 XPath 基准，共 712 项，711 项通过，IETFCasesTest 跳过 1 项。默认 package 关闭 Javadoc 生成，702 项通过，10 项跳过。均无失败和错误。

#### 快速循环与长测配置

快速循环 20 秒完成 518 次切换、30 次错误候选拦截、239 次逐出。结束采样时，513 个旧 Context 已被回收，5 个仍等待 GC。该测试没有主动触发 GC。

另于 2026-12-17 08:15（新加坡时间）启动独立的 24 小时测试，固定运行时 classpath，使用仓库外核心样本、三种同名同 revision 标记模块、G1、128–256 MiB 堆及两秒间隔。

### 9.13 M5.1 评审修复与复测（2026-12-17）

候选生产代码为 `d60128ea`，包含引用修复 `830795e5`。沿用原有 `parse` 入口和默认模式。此次验收范围为库的对外 API、数据往返和稳定性，不要求外部界面工程。

#### 引用与缓存

- [GrammarPlan](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/GrammarPlan.java) 按原语法阶段的顺序保存 typedef 引用坐标，计入计划容量。不同 typedef 指向同一条 type 时共用坐标，绑定时在本 Context 内恢复同一个 Type 对象。缓存不持有本次绑定的引用对象。
- [Bindings](../../yangkit-model-impl/src/main/java/org/yangcentral/yangkit/model/impl/readonly/Bindings.java) 按旧入口每个挂载根的构建顺序追加引用。先处理该根的显式 type，再处理内层 uses。沿派生链和 union 成员查找引用目标，对到达同一 typedef 的多条路径按身份去重。记录引用不需要解析未挂载或被禁用分支的 leafref 目标。挂载位置和原声明位置分别通过 `getElementPosition()` 和 `clonedBy()` 访问。
- [引用差分测试](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/TypedefReferencesTest.java) 对比原入口、只读无仓库、冷加载和完整命中。覆盖未挂载、单次、重复与嵌套挂载、跨模块、别名、union、禁用分支、choice 简写和 augment。快照包含顺序、对象共享关系、来源位置、语句父链及挂载祖先。核心样本的 46 条引用快照一致，匿名模型另验证缓存命中后文件改名。
- [注册表回归](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/parser/RepositoryConcurrencyTest.java) 在文件附加后更新注册表。修复前仓库仍保留 1 份旧计划，修复后发布缓存时核对本轮开始时的 generation，过期计划、计划字节数与进行中任务均为零。后续构建在新版本正常命中。已缓存文件仍按原容量策略逐出。

#### 核心模型复测

沿用第 9.12 节设置，每种模式在五个独立 JVM 中运行。15 次均得到 28,951 个 SchemaNode、26,267 个 DataNode、2,515 处 uses，十次遍历摘要为 `c982884389a3aa38`。下表为中位数。完整命中的堆增量包含仓库，构建时间不含预装。

| 指标 | 原入口 | 只读无仓库 | 只读完整命中 |
|---|---:|---:|---:|
| T2 保留节点，MiB | 47.88 | 2.89 | 3.26 |
| T3 再遍历十次，MiB | 47.88 | 2.89 | 3.26 |
| T4 额外持有元数据，MiB | 63.94 | 11.31 | 11.69 |
| T5 释放并清空仓库，MiB | −0.02 | −0.13 | 0.10 |
| 构建，ms | 492.67 | 125.68 | 41.12 |
| 首遍，ms | 58.98 | 15.50 | 14.19 |
| 后十次单遍均值，ms | 52.82 | 10.19 | 10.10 |

完整命中 T3 比原入口降低约 93.2%，五轮均为 3.26 MiB，和 M5 基线持平。T4 仍超过 10 MiB。完整命中构建时间范围为 36.73–44.42 ms，与 M5 的 39.14–45.94 ms 有重叠。

#### 验证状态

- 增强全仓回归 719 项，718 项通过，IETFCasesTest 跳过 1 项。默认打包关闭 Javadoc，708 项通过，11 项跳过。两次均无失败和错误。
- 与 main 的 `1dfb9338` 独立打包对比。12 个 JAR、601 个既有类型和 4,226 个成员未检出不兼容变更。基线测试源码可重新编译。另用基线编译的 78 个 class 文件直跑，625 项通过，1 项跳过。签名检查与行为差分分别执行。
- [迁移指南](schema-memory-migration.md) 中的长测命令已改为按提交导出、独立构建并记录退出码。用核心样本复跑 20 秒，退出码为 0，完成 604 次切换，拒绝 35 个无效候选。结束采样时有 597 个旧 Context 已回收，7 个等待 GC。
- 新加坡时间 2026-12-17 10:07 启动候选版本独立长跑。使用隔离构建的 35 个冻结 classpath 条目，G1、128–256 MiB 堆、两秒间隔。本组与第 9.12 节的 M5 基线独立计时，结果见第 9.15 节。

### 9.14 M5.2 数据协议与注册表兼容性（2026-12-17）

候选代码为 `bacf9647`，包含注册表修复 `3f2f279c`。本轮对比基线为 main 的 `1dfb9338`。共享模式仍需显式启用，保留独立开发分支。

#### Protobuf

- [ProtoFields](../../yangkit-data-proto-codec/src/main/java/org/yangcentral/yangkit/data/codec/proto/ProtoFields.java) 统一生成、编码、解码时的名称和顺序。SIMPLE 先按旧入口处理 list key、直接声明的字段和 choice 展开的各 case。失活的历史字段保留编号。其余活动字段按命名空间 URI 和本地名排序后追加。遇到同名字段时保留直接声明的原名，给冲突的新增字段追加模块名，必要时追加序号。YGOT 仍使用原有路径哈希策略。
- [ProtoDescriptorManager](../../yangkit-data-proto-codec/src/main/java/org/yangcentral/yangkit/data/codec/proto/ProtoDescriptorManager.java) 在每个约定内按所属主模块的对象身份缓存整个文件描述符。弱键不持有 SchemaContext，后续查询清理已入队的键。嵌套消息沿实际父链逐级定位。并发构建同一模块时共用描述符，不同 Context 中相同路径的节点分别构建。
- [协议回归](../../yangkit-data-proto-codec/src/test/java/org/yangcentral/yangkit/data/codec/proto/test/ProtoCompatibilityTest.java) 覆盖原入口和只读入口。包含旧版固定字节、新版消息交给旧描述符、失活字段、键、choice、RPC、四线程交错读取、同名嵌套消息、跨模块同名叶子与容器、反序加载、释放旧 Context。显式回收测试用 `-Dschema.release=true` 开启。
- 兼容边界是相同输入模型和既有字段。SIMPLE 不保存永久编号表。修改模型、插件、设备提供的模块集合或字段定义后应再次对照描述符。早期开发分支已经用错位编号写出的数据需要使用写入版本的描述符解读，参见[迁移指南](schema-memory-migration.md)。

#### 注册表与版本失效

[策略回归](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/RegistryMutationTest.java) 验证保留集合的修改能力。通过集合移除解析策略或未知扩展时执行对应的注销流程，旧迭代器不能删除后来注册的替代项。已注册策略的 `getPhases()` 支持列表、迭代器及子列表修改，更新后推进 generation。仓库继续按版本隔离，失效项按原容量策略逐出。

在独立 JVM 重放评审用例。删除 LEAF 策略后，预热仓库和新仓库均报 YangParserException。移除 TYPE 的 GRAMMAR 阶段后，两者均得到 1 条引用，预热仓库不再返回先前的 3 条。通过未知扩展集合删除后工厂同时注销。每次测试隔离或恢复全局注册状态。

#### 跨版本与全仓验证

| 检查 | 结果 |
|---|---|
| Java API | 12 个 JAR、601 个既有类型、4,226 个成员，未检出不兼容变更。基线测试源码重新编译成功 |
| 旧测试字节码 | 基线编译的 78 个 class 文件逐字节核对一致，625 项通过，1 项跳过 |
| 增强全仓回归 | 728 项中 727 项通过，IETFCasesTest 跳过 1 项，零失败或错误 |
| 默认打包，关闭 Javadoc | 716 项通过，12 项跳过，零失败或错误 |
| Protobuf SIMPLE | 独立 JVM 交换同一模型的数据。旧版字段 original 仍为 1，新增 added 为 2。两版写入 original 等于 abc 的字节均为 `0a03616263`，相互解码后字段和值一致 |
| JSON、XML、CBOR | 用包含 uses 和直接声明叶子的模型，在两版独立 JVM 中互换既有字段数据，双向读回 original 等于 abc。该结果仅覆盖此次样例 |

#### 内存与性能

沿用第 9.12 节的核心样本和 JVM 选项，每种模式五个独立 JVM。15 次均有 28,951 个 SchemaNode、26,267 个 DataNode、2,515 处 uses，遍历摘要为 `c982884389a3aa38`。下表为中位数。

| 指标 | 原入口 | 只读无仓库 | 只读完整命中 |
|---|---:|---:|---:|
| T2 持有全部节点，MiB | 47.86 | 2.89 | 3.26 |
| T3 再遍历十次，MiB | 47.86 | 2.89 | 3.26 |
| T4 额外持有元数据，MiB | 63.92 | 11.31 | 11.69 |
| T5 释放且清空仓库，MiB | −0.02 | −0.13 | 0.10 |
| 构建，ms | 541.10 | 126.95 | 41.86 |
| 首遍，ms | 64.38 | 15.91 | 16.56 |
| 后十次单遍均值，ms | 55.26 | 10.37 | 10.25 |

完整命中 T3 含仓库，堆增量比原入口低约 93.2%。T4 仍高于 10 MiB。此项测量未加载 Protobuf 描述符，不代表整个应用的堆占用。

首遍耗时 16.56 ms 相对第 9.13 节的 14.19 ms 高约 16.7%，触发复查。使用两版冻结 classpath 在同一时段交替运行七轮完整命中，每轮每版一个 JVM。M5.1 与 M5.2 的构建中位数分别为 44.08 和 43.39 ms，首遍为 16.98 和 17.03 ms，后十次单遍均值为 9.53 和 9.76 ms。首遍差异约 0.3%，未复现超过 10% 的回退。

20 秒快速循环完成 622 次切换，拒绝 36 个错误候选，621 个旧 Context 已回收，1 个等待 GC。新加坡时间 2026-12-17 17:25 启动独立的 24 小时 SchemaSoakTest，使用候选版本的 35 个冻结 classpath 条目。该测试覆盖模型加载、切换、缓存和释放，Protobuf 的并发与回收由独立定向测试覆盖。三组长测的最终结果见第 9.15 节。

### 9.15 24 小时稳定性测试最终结果（2026-12-24）

**M5、M5.1 和 M5.2 均通过本轮稳定性验收。** 每组独立累计 86,400 秒，终态均为 `state=finished`、`finished24h=true`，退出码均为 0。三组均未出现 OOM、断言失败或跨版本读取不一致，未观察到 GC 后堆占用或待回收 Context 持续增长。M5.2 的 GC 长尾停顿仍需关注。

#### 负载与计时

[SchemaSoakTest](../../yangkit-parser/src/test/java/org/yangcentral/yangkit/test/parser/SchemaSoakTest.java) 在独立 JVM 中使用各版本冻结的 classpath、JDK 17、G1 和 128–256 MiB 堆。每轮并发读取旧 Context、加载并切换新版本，校验新旧版本的标记和摘要，随后休眠 2 秒。每 17 轮额外注入一个无效候选并验证当前版本保持不变，每 127 轮清空仓库。全程未主动触发 GC。

下表为 2026 年 12 月的新加坡时间。`activeSeconds` 按轮累加，每轮最多计入 10 秒，以限制宿主机休眠对计时的影响。24 小时指每组累计的有效时间，实际起止时间跨越多个自然日。

| 版本 | 测试提交 | 开始 | 结束 | 成功切换 | 按预期拒绝无效候选 |
|---|---|---|---|---:|---:|
| M5 | `0d6f6ed3` | 12-17 08:15:11 | 12-23 13:59:06 | 40,004 | 2,353 |
| M5.1 | `d60128ea` | 12-17 10:07:22 | 12-23 15:29:46 | 40,006 | 2,353 |
| M5.2 | `bacf9647` | 12-17 17:25:39 | 12-23 22:21:00 | 39,883 | 2,346 |

#### Context 回收与仓库容量

| 版本 | 已回收 | 结束时待回收 | 待回收采样最大值 | 文件命中 | 语法计划命中 | 逐出 | 仓库估算最大值（字节） |
|---|---:|---:|---:|---:|---:|---:|---:|
| M5 | 39,996 | 8 | 34 | 380,371 | 23,161 | 18,567 | 1,080,406 |
| M5.1 | 40,000 | 6 | 38 | 380,380 | 23,161 | 18,567 | 1,096,054 |
| M5.2 | 39,869 | 14 | 22 | 379,210 | 23,089 | 18,511 | 1,096,054 |

所有进度采样均满足 `collected + pending = switches`。三组仓库采样最多各有 11 个文件条目、2 个语法计划，每轮容量和在途任务检查均通过。仓库估算值仅涵盖缓存。M5.2 每 6 个有效小时的待回收数量中位数依次为 4、4、5、6，最大值为 21、16、22、16。末次采样仍有 14 个旧 Context 的弱引用尚未观察到清除，测试结束前未再强制回收或等待这些引用清除。

#### 堆占用与 G1 停顿

按 JVM 运行时间分桶，先计算每个完整小时内 G1 暂停结束时堆占用的中位数，再列出每 6 小时内这 6 个中位数的范围。单位均为 MiB。切换后采样最大值来自每轮切换后的 Java 堆读数，无法反映轮内瞬时峰值或进程 RSS。

| 版本 | 切换后采样最大值 | 第 1–6 小时 | 第 7–12 小时 | 第 13–18 小时 | 第 19–24 小时 |
|---|---:|---:|---:|---:|---:|
| M5 | 181.61 | 28–93 | 36.5–105 | 32–97 | 41–74 |
| M5.1 | 207.51 | 25–102 | 43–140 | 55–117 | 45–122 |
| M5.2 | 148.52 | 27–70 | 27–73 | 28–35 | 23–44 |

| 版本 | G1 停顿次数 | P95（ms） | P99（ms） | 最长（ms） | 超过 100 ms 的次数 | Full GC 次数 |
|---|---:|---:|---:|---:|---:|---:|
| M5 | 25,554 | 6.809 | 19.349 | 641.401 | 56 | 0 |
| M5.1 | 22,788 | 6.944 | 23.985 | 789.725 | 70 | 0 |
| M5.2 | 28,598 | 7.249 | 35.971 | 1,648.241 | 116 | 0 |

M5.2 后 12 个完整小时的 GC 后堆占用中位数在 23–44 MiB 之间波动。最长一次停顿为 G1 `Pause Remark`，耗时 1,648.241 ms。现有日志不足以确定原因。对切换延迟敏感的部署，仍需在目标负载下同时观察 GC 停顿和请求延迟。

使用[汇总脚本](../../yangkit-parser/src/test/scripts/schema-soak-report.py)从各组进度日志和 GC 日志重新计算的结果与保存的报告一致，另核对了进程退出码。停顿次数按 GC 日志中的 `Pause` 记录统计，包含 Remark 等阶段。P99 沿用脚本计算 P95 的向上取整排名法，超过 100 ms 的次数和 Full GC 次数由原始 GC 日志补充统计。复测步骤见[迁移与回退指南](schema-memory-migration.md)。
