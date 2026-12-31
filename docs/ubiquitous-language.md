# 统一语言与课堂实验

先问一个能用测试回答的问题。用户说“没票就换文化馆”，系统把“特展”换成“文化馆”，总价仍是 640 元。这次执行正确吗？

## 哪些事实决定答案

| 业务用语 | 谁负责 | 含义与可观察证据 |
| --- | --- | --- |
| 提案 | 模型 | `IntentProposal` 表示模型理解的目标、候选值和原文引用。提案可能出错 |
| 授权 | 应用层 | 比对完整原文、引用、字段和值。提议 8 人时，“改成三人”只支持 3 人。无法核实时澄清 |
| 工具权限 | 应用层 | `ExecutionDecision` 限定本轮可调用的工具。允许试算仍要核对具体修改 |
| 首选与备选 | 旅行规划 | 首选先参与查询和试算。备选受条件约束，首选超预算或原票不足时才能采用对应备选 |
| 余票回执 | 旅行规划 | `TicketAvailability` 绑定产品、日期、场次和人数。可售不锁票。上轮的无票记录不能授权本轮换票 |
| 试算 | 旅行规划 | `TripEvaluation` 给出全员酒店与门票总价及预算可行性。饭店独立展示，试算成功不代表能够预订 |
| 持久偏好 | 会话与记忆 | `MemoryFact` 有主体、主题、值、身份和版本。“妈妈喜欢清淡”不能替代“我喜欢清淡” |
| 本轮口味条件 | 旅行规划 | `DiningPreference` 区分优先、只选与排除。“今天不吃素食”只约束本次推荐，不会成为长期喜好 |
| 可预订快照 | 规划向预订发布 | `BookableTripSnapshot` 冻结行程身份、业务版本、房票条款等必要事实，预订不读取行程内部对象 |
| 报价与审批 | 预订交易 | 报价有有效期。确认和取消都必须指向当前报价，审批结果通过后才有模拟订单 |
| 检查点与提交 | Agent 运行时 | 检查点保存可恢复的计算。只有联合提交成功，消息和业务变更才对下一轮生效 |

**版本号的含义不同。** 观察卡显示会话版本。仅查余票也可以产生新问答，此时会话版本前进，行程业务版本可能不变。仓储版本还保护同一行程版本下的试算、余票和推荐更新。

## 同价换票实验

使用 [RouteInvariantTest](../agent-runtime/trip-start/src/test/java/trip/RouteInvariantTest.java) 的固定样本。杭州两人三天，经济型酒店两晚 440 元，原票和替代票都是两人 200 元。保持原文不变，仅改变供给和模型提案。先独立写下预期，再读表中后两列。

| 原票 | 模型填法 | 应当保留的景点 | 需要检查的证据 |
| --- | --- | --- | --- |
| 可售 | 直接写入文化馆 | 特展 | 原票仍然可售，不能把条件当作立即指令 |
| 可售 | 提议按条件替换 | 特展 | 即使模型请求试算备选也要拒绝 |
| 不足 | 直接写入文化馆 | 文化馆 | 收窄为条件许可，先查原票，后查文化馆 |
| 不足 | 提议按条件替换 | 文化馆 | 备选来自已查目录，新回执必须匹配新产品 |
| 上轮不足，本轮未查 | 请求直接试算备选 | 特展 | 缺少本轮原票回执，不允许替换 |

前四行的模型都实际请求换票和补查。若模型没有执行完这些动作，授权本身不会自动把行程换成备选。直接说“第 2 天改看文化馆”则可以立即改计划，旧余票清空。

**判定方法**　只比较 640 元会漏掉所有同价误换。还要同时比较景点名称、原票依据、新回执与当前行程是否匹配。第 14 轮使用舒适型酒店，合计是 920 元，和这个隔离实验的住宿档次不同。

## 用同样的方法检查其他规则

| 只改一个条件 | 应当保持或改变的结果 | 可运行证据 |
| --- | --- | --- |
| 3 人、三人、３人、三位 | 都允许改为 3，模型填 8 时保留原人数并追问 | [跨路径测试](../agent-runtime/trip-start/src/test/java/trip/RouteInvariantTest.java) |
| 喜欢清淡、只吃清淡、不吃素食 | 分别检查排序、只保留清淡、排除素食。三种都不改变房票费用 | [推荐测试](../agent-runtime/trip-start/src/test/java/trip/RouteInvariantTest.java) |
| 只改变偏好主体，或用撤回前的版本重放 | 不能修改别人的偏好，也不能通过晚到的摘要恢复旧偏好 | [提案边界](../agent-runtime/trip-start/src/test/java/trip/ProposalBoundaryTest.java) |
| 运行中断，执行已完成但还未提交 | 证据有效时复用检查点，旧草稿无法证明授权时保留原会话 | [进程中断](../agent-runtime/trip-start/src/test/java/trip/GraphRecoveryTest.java) · [旧授权](../agent-runtime/trip-start/src/test/java/trip/SupplyRecoveryTest.java) |
| 只改变观察开关 | 业务结果和模型请求数相同，观察摘要不写入历史 | [HTTP 观察对照](../agent-runtime/trip-start/src/test/java/trip/RuntimeServerTest.java) |

在 `agent-runtime` 目录用 JDK 17 运行离线实验，使用模拟模型、模拟供给和临时数据库。

```bash
mvn -Dtrip.live=false -Dtest=RouteInvariantTest,SupplyRecoveryTest,ProposalBoundaryTest,GraphRecoveryTest,RuntimeServerTest,ColaTurnTest -Dsurefire.failIfNoSpecifiedTests=false test
```

这些实验能验证给定输入下的业务边界。它们没有测量真实模型识别任意表达的准确率。数值核验支持半角、全角数字及常用中文个位、十位数。出现含糊数量、多种冲突口味或无法确认的换票条件时，应先明确条件。

返回[领域模型与上下文地图](domain-model.md)或[杭州 18 轮回放](../agent-runtime/README.md#杭州三天两晚)。
