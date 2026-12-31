# 从杭州 18 轮对话读懂 Agent

第一遍只看第 3 轮。模型的第一份舒适型方案超预算，执行器给出 920 元的事实，模型选择只把酒店换成经济型。程序再次试算出 640 元。如果省略第二次试算，验收器会给一次补充机会，仍缺结果就明确告知，不替模型自动切换档次。

## 从这里调试

在 `agent-runtime` 目录用 JDK 17 执行。源码采用 Java 8 语法，领域与客户端模块用 `--release 8`。完整服务保留 Spring Boot 3、LangChain4j 和 LangGraph4j。

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
mvn -Dtest=ColaTurnTest test
mvn -Dtest=PlanningLoopTest,GraphRecoveryTest test
```

在 IDEA 中运行 [ColaTurnTest](trip-start/src/test/java/trip/ColaTurnTest.java)，在循环里设条件断点 `n == 3`。模型由 [教学脚本](trip-start/src/test/resources/cola-hangzhou.json) 提供可复现的决定。实际 Java 路由、工具、算价、验收和仓储都参与运行。每轮都重新打开独立 SQLite 库。测试中查票使用内存供应商，[TicketMcpTest](trip-start/src/test/java/trip/infrastructure/mcp/TicketMcpTest.java) 单独验证真实的 MCP 子进程。

| 断点 | 重点观察 |
| --- | --- |
| [ExecutionRouter.route](trip-application/src/main/java/trip/application/routing/ExecutionRouter.java) | 区分 QUERY、WORKFLOW、AGENT、CLARIFY，核对 allowedTools |
| [AgentLoop.decide](trip-application/src/main/java/trip/application/agent/AgentLoop.java) | 模型收到的历史、当前候选、验收反馈和工具列表 |
| [ModelInvoker.invoke](trip-application/src/main/java/trip/application/agent/ModelInvoker.java) | 观察每次推理的输出上限、超时、瞬时失败重试和 Token 用量 |
| [ToolExecutor.executeBatchWithResults](trip-application/src/main/java/trip/application/tool/ToolExecutor.java) | 查询并发、重复请求去重、按原始顺序合并。写入型试算独占一个批次 |
| [TripTools.evaluateItinerary](trip-application/src/main/java/trip/application/tool/TripTools.java) | 校验候选是否来自工具、用户是否允许换档或换景点 |
| [TripEvaluationService](trip-domain/src/main/java/trip/domain/planning/TripEvaluationService.java) | 舒适型全员每晚 360 元，经济型 220 元，指定门票每人 100 元。未指定门票时只计住宿 |
| [ResultValidator](trip-application/src/main/java/trip/application/agent/ResultValidator.java) | 检查未完成要求。只根据已执行的工具结果交付，不采信模型声称的成交金额 |

## 用已配置的真实模型跑 18 轮

在 `agent-runtime` 内执行以下命令。该测试会产生真实模型用量，普通 `mvn test` 不触发它。

```bash
mvn -Dtest=HangzhouLiveIT -Dtrip.live=true -Dsurefire.failIfNoSpecifiedTests=false test
```

[HangzhouLiveIT](trip-start/src/test/java/trip/HangzhouLiveIT.java) 通过 online 配置调用模型。它在临时 SQLite 库上调用会话服务，经过实际的执行图、意图校验、工具和 MCP 子进程。酒店、票务和订单仍为模拟数据。使用默认模拟目录复测，模型凭据沿用本机配置。用例只取脚本中的用户原话、审批操作和预期路由，不向模型提供脚本答案。

对照每轮的模型提案与 Java 执行步骤。重点看第 3 轮是否先试算首选，超支后再换档，第 7 轮是否查票，第 9～10 轮修改预算和住宿时是否保留日程，第 14 轮是否先查到无票再换票、试算和复查，第 16 和 18 轮审批时是否完全绕过模型。模型可以选择不同的免费景点和工具调用顺序。

## 杭州三天两晚

| 轮次 | 用户动作 | 路由与观察点 |
| --- | --- | --- |
| 1 | 记录自己喜欢茶文化 | 工作流新增第一条记忆 |
| 2 | 记录妈妈喜欢清淡口味 | 不同主体分开保存 |
| 3 | 4 月 16 日出发，2 人 3 天，800 元，第 2 天看特展 | Agent 并行查景点、酒店和余票，试算 920 元，按授权降档至 640 元 |
| 4 | 查每天去哪 | 查询当前行程 |
| 5 | 推荐杭州特色饭店 | Agent 只开放 find_restaurants，推荐龙井虾仁等 |
| 6 | 问刚才推荐的招牌菜 | 查询已存结果，不重复搜索 |
| 7 | 问特展票是否锁定 | 查询余票，区分可售与已订 |
| 8 | 查总额和余额 | 640 元，剩余 160 元 |
| 9 | 预算改为 1000 元 | 工作流重新计算，剩余 360 元 |
| 10 | 改回舒适型 | 指定变更，保留景点，合计 920 元 |
| 11 | 更新妈妈的口味为素食 | UPDATE 使用原文、事实 ID 和版本 |
| 12 | 重新推荐 | Agent 推荐龙井豆腐，不改变日程和金额 |
| 13 | 忘掉妈妈的口味 | DELETE 留下删除记录，晚到摘要不能覆盖新版本 |
| 14 | 看热门特展，无票可换文化馆 | Agent 从模拟无票结果出发，换景点、重算、重新查票 |
| 15 | 申请报价 | 固定工作流生成五分钟报价 |
| 16 | 取消 | 独立审批接口，零模型调用 |
| 17 | 再次报价 | 生成新编号 |
| 18 | 确认 | Java 校验原价与有效期，最终模拟预订 920 元 |

第 3 轮的工具参数可直接在 [脚本](trip-start/src/test/resources/cola-hangzhou.json) 中查看。第 11、13 轮的 `$mother` 由回放器替换为本次真实的偏好 ID。第 14 轮的热门特展固定无票，其他票种在人数不超过 10 人时可售。所有库存、推荐和价格都为模拟值。

## Spring 组件和单轮状态

启动时 [AgentConfiguration](trip-start/src/main/java/trip/bootstrap/AgentConfiguration.java) 扫描应用层，装配模型、模拟供应商和执行额度。只有 Web 模式通过 [WebConfiguration](trip-start/src/main/java/trip/bootstrap/WebConfiguration.java) 装配会话服务、SQLite 存储和 HTTP 入口。模型和只读工具有独立的线程池，由 [AgentRuntimeConfiguration](trip-start/src/main/java/trip/bootstrap/AgentRuntimeConfiguration.java) 创建，容器关闭时一并关闭。

以第 3 轮为例，可以沿下列调用关系调试。

1. ChatCmdExe 将普通对话交给 TravelGraphRunner。ExecutionBudgetFactory 和 ContextManagerFactory 创建本轮额度和上下文，恢复时读取上一次保存的进度。
2. AgentLoop.decide 通过 CompletionPolicy 过滤工具。模型提出调用后，AgentLoop.execute 通过 ToolExecutorFactory 创建只绑定本轮的执行器。工具查询、缓存和执行结果保留在本轮上下文中。
3. ResultValidator 验收候选方案。AgentLoop.deliver 只输出已核验的价格和行程。第 16、18 轮审批从独立入口进入 BookingDecisionCmdExe，不进入模型循环。

应用层、适配层、基础设施层和启动配置统一用 `jakarta.annotation.Resource` 注入协作对象。AgentConfiguration 负责应用服务、模型网关和模拟旅行服务，WebConfiguration 只在 Servlet 环境扫描控制器、过滤器、会话存储及检查点。McpTicketLookup 由主进程装配，查票子进程独立运行。

会话库与检查点库都使用 Path 类型，按 `sessionDatabase` 和 `checkpointDatabase` 区分。SessionStore 按事务创建三个共享同一连接的仓储，提交或回滚后释放连接。领域模型与传输对象继续由普通 Java 构造器创建。

模型和工具线程池通过 Bean 名称区分。ExecutionBudgetFactory 在 `@PostConstruct` 阶段校验单工具额度。意图、规划和记忆提示词由 AgentRuntimeConfiguration 加载，封装为不可变的 AgentPrompts。测试也应通过 Spring 获取带注入字段的组件，直接调用无参构造器会跳过注入和初始化。

工厂按回合创建执行状态。只有可恢复数据进入检查点，线程池、网络连接和 Spring Bean 不参与序列化。摘要策略在应用层，模型请求适配在 [LlmMemoryGateway](trip-infrastructure/src/main/java/trip/infrastructure/llm/LlmMemoryGateway.java)。

## 执行图与恢复语义

```text
prepare → intent → route ┬→ query / workflow / clarify → finish
                       └→ model ⇄ tools
                             ↓
                           finish
```

[TravelGraphDefinition](trip-application/src/main/java/trip/application/graph/TravelGraphDefinition.java) 约束执行顺序，[TravelGraphRunner](trip-application/src/main/java/trip/application/graph/TravelGraphRunner.java) 在节点边界保存本轮草稿。默认配置下，意图提取与验收缺项各最多补一次。AgentLoop 上限 12 轮、24 次工具请求，连续两批没有新结果时停止搜索。[ExecutionBudget](trip-application/src/main/java/trip/application/agent/ExecutionBudget.java) 记录同一条用户消息累计消耗的时间、模型请求次数、输入输出 Token 和各工具调用次数。

意图识别、历史摘要和规划都经过 [ModelInvoker.invoke](trip-application/src/main/java/trip/application/agent/ModelInvoker.java)。它先申请本次请求额度，再向模型线程池提交任务。成功后优先记录服务端用量，缺少用量时按本地估算记录。只有瞬时错误且仍有时间时才重试，每次重试都会再次占用请求额度。

检查点中的 resources 保存已消耗额度和停止原因。节点执行失败时，已消耗额度另存到同一检查点的用量记录。继续执行时恢复这些计数，暂停期间不计时。旧快照的估算次数、缓存命中次数和拒绝次数只在读取时忽略。每轮只输出一条执行摘要，运行时不再按模型单价限制调用。

[ContextManager](trip-application/src/main/java/trip/application/agent/ContextManager.java) 负责上下文窗口，[HistoryConsolidator](trip-application/src/main/java/trip/application/memory/HistoryConsolidator.java) 处理旧消息。恢复时复用已保存的决定。尚未完成的只读批次可以重做，完整结果不重跑。主动断开 SSE 会取消当前回合。

## 领域模型与调用边界

[领域模型树](../docs/domain-model.md) 按业务上下文分组，缩进表示对象的组成关系。以 `Trip` 为例，`DayPlan` 和 `TripEvaluation` 属于聚合内部，`HotelOffer` 和 `Attraction` 是查询返回的候选。会话摘要在领域层对应 `ChatSession.Summary`，在客户端对应 `ConversationSummary`。

六个 COLA 模块保持原分层。三个限界上下文各有一个聚合，领域实体共四种，包含三个聚合根和一个偏好子实体。

| 限界上下文 | 聚合根及身份 | 业务规则与边界 |
| --- | --- | --- |
| 会话与记忆 | [ChatSession](trip-domain/src/main/java/trip/domain/conversation/ChatSession.java) · 会话编号 | 追加完整问答时接纳偏好。子实体 MemoryFact 用编号和版本延续身份，撤回后保留记录。对行程和预订只保存标识。 |
| 旅行规划 | [Trip](trip-domain/src/main/java/trip/domain/trip/Trip.java) · 行程编号 | TripRequirement 合并条件。Trip 维护日程、试算、余票和饭店推荐。只有条件或日程改变才推进业务版本。 |
| 预订交易 | [Booking](trip-domain/src/main/java/trip/domain/booking/Booking.java) · 报价编号 | 报价冻结后只能确认或取消一次。BookingQuote 是冻结的条款，BookingOrder 是处理结果，二者共用报价编号。 |

**会话中的两种消息**都按属性判断相等。`ChatSession.Message` 比较角色、正文、时间和有序执行步骤，`ChatSession.HistoryMessage` 比较角色、正文和 `skipMemory` 标记。[ConversationAggregateTest](trip-start/src/test/java/trip/ConversationAggregateTest.java) 验证两种消息经过 JSON 存取后仍按值相等，并能在 `HashSet` 中按值查找。

**从第 10 轮看跨上下文依赖**。同一行程从经济型换回舒适型时，行程编号与业务版本都可以不变，金额却从 640 元变为 920 元。旅行规划通过 [BookableTripSnapshot](trip-domain/src/main/java/trip/domain/planning/contract/BookableTripSnapshot.java) 发布核实后的条件和价格。预订只依赖这一份契约。确认时先核对编号和有效期，再按当前规则重新取得快照，逐项比较原报价。取消不触发重新试算。饭店推荐不改变报价。

**从第 11 至 13 轮看偏好变更**。当前原文和历史提取分别经过 ChatSession.Summary 的 proposePreferences 和 consolidatePreferences。PreferenceService 只在会话上下文内部按原文和版本校验变更。ChatSession.appendTurn 在接受整轮结果时检查偏好身份、版本和撤回记录。规划只使用经筛选的偏好。

**从第 18 轮看事务边界**。模型与供应商调用在事务外完成。SessionAssembly 使用只读快照加载会话，写入时只保存变更的聚合。[AggregateChanges](trip-application/src/main/java/trip/application/service/AggregateChanges.java) 在提交前检查锁定方案与报价关联。单独修改已关联的聚合会推进会话版本，联合提交只推进一次。如任一写入失败，问答、行程和订单一并回滚。

仓储按聚合写入。TripRepository.StoredTrip 只附加仓储版本，保护同一业务版本下更新的试算、余票和推荐。trip-client 继续按原协议平铺出行条件，试算、余票与推荐仍分别使用 `plan`、`ticket` 和 `restaurants`。SQLite 表和图检查点版本保持不变。启动和数据库配置见[根目录说明](../README.md)。

## 哪些判断交给模型

第 9 轮中，用户说“房票预算改成1000元，其他不变。” [意图提示词](trip-application/src/main/resources/prompts/intent.txt) 要求模型在同一次调用中给出变更和原文依据。

```json
{
  "type": "MODIFY_TRIP",
  "changes": {"budget": 1000},
  "evidence": [
    {"field": "BUDGET", "effect": "ALLOW", "value": "1000", "source": "房票预算改成1000元"}
  ]
}
```

[ChangeAuthorization](trip-application/src/main/java/trip/application/intent/ChangeAuthorization.java) 逐项比对新旧行程，检查本轮原文片段、授权范围和规范值。缺少依据、同一字段多次授权、KEEP 或 DENY 与请求冲突时，先要求模型修正，仍不合规则澄清。模型负责理解否定、相对日期与口语数字。Java 能检查原文和结构一致性，无法独立证明语义理解正确。报价申请只生成待确认报价，确认或取消必须由用户通过独立接口提交。

纯查询由路由写入历史标记。需要回顾偏好时，queries 中的 PREFERENCES 会触发待处理历史的提取。旧消息缺少标记时按待处理消息读取。本次领域重构保留了检查点结构版本。如果更早的草稿因结构版本不兼容而无法恢复，请放弃该草稿并重新发送这一轮。已完成的对话可继续使用。

## 在不改 Java 的情况下做实验

| 需要调整 | 配置入口 |
| --- | --- |
| 口语表达、记忆提取和自主规划规则 | [prompts](trip-application/src/main/resources/prompts) 中的 intent.txt、memory.txt、planning.txt |
| 城市别名、景点、餐厅、口味选项、房价、票价、库存、报价有效期 | [catalog.json](trip-infrastructure/src/main/resources/catalog.json) |
| 循环上限、重试、历史窗口、摘要、并发、超时和模型扩展参数 | [agent.properties](trip-application/src/main/resources/agent.properties) |
| 单轮执行与上下文额度 | [trip-defaults.properties](trip-application/src/main/resources/trip-defaults.properties)，服务启动时也可通过 Spring 的 `trip.execution.*` 和 `trip.budget.*` 覆盖 |

将前三项中需要调整的文件复制到同一个目录，保留 `prompts/` 子目录。启动前在进程环境中设置 `TRIP_CONFIG_DIR` 指向该目录，修改后重启。没有提供的文件使用内置资源，`agent.properties` 可以只写覆盖项。配置目录只放可信的本机文件，模型凭据仍走原有配置。

模拟库存依次按“城市 · 项目”全名、项目名、默认容量匹配。住宿按目录顺序列出，未指定档次且没有旧方案时，直接修改流程使用第一档。规划超预算时，验收器只从已查询的酒店中提示更便宜且尚未试算的选项。查票、试算和确认共用同一份计价依据。价格或库存变化后，请重新查票、试算并申请报价。

## 单独启动后端

```bash
mvn package
"$JAVA_HOME/bin/java" -Dfile.encoding=UTF-8 -jar target/agent-runtime.jar
```

默认仅监听本机 8766 端口。使用本地 `.env` 或环境变量配置 TRIP_BASE_URL、TRIP_API_KEY、TRIP_MODEL，勿将凭据写进源码。
