# Trip Agent 领域模型

[统一语言与课堂实验](ubiquitous-language.md) · [杭州 18 轮](../agent-runtime/README.md#杭州三天两晚)

## 三个限界上下文

教学场景的核心问题是用户允许 Agent 改什么，以及供给变化后哪些决定仍然成立。旅行规划拥有这些规则。会话与记忆提供偏好事实，预订交易负责冻结条款和审批。Agent 运行时负责协调，不能独立授予变更权限。

图中的实线表示业务信息流，虚线表示应用层编排或回传。三个上下文在同一 Java 进程中运行，图不表示独立部署或异步消息队列。

```mermaid
flowchart LR
    C["会话与记忆<br/>ChatSession"] -->|"有效偏好，按主体读取"| A["应用层<br/>意图校验与执行路由"]
    M["模型提案"] -.-> A
    A -->|"已核实的条件和本轮许可"| P["旅行规划<br/>Trip"]
    G["模拟供给"] -->|"酒店、景点、余票和饭店"| P
    P -->|"BookableTripSnapshot"| B["预订交易<br/>Booking"]
    U["用户明确确认或取消"] -->|"报价编号与决定"| B
    B -.->|"待确认或已确认时限制修改"| A
    A -.->|"问答与关联标识"| C
```

| 上下文 | 聚合根及标识 | 子实体 | 必须保持的规则 |
| --- | --- | --- | --- |
| 会话与记忆 | `ChatSession`，会话编号 | `MemoryFact` | 撤回只作用于指定主体的有效事实，历史提取不能恢复已撤回的事实 |
| 旅行规划 | `Trip`，行程编号 | 无 | 酒店和门票合计由程序计算，原票回执不能证明替代票可售 |
| 预订交易 | `Booking`，报价编号 | 无 | 同一报价只能处理一次，确认时复核行程、时效和条款 |

每个上下文各有一个聚合。三个根和一个子实体共四种实体。报价和审批结果没有独立于这次预订的生命周期，因此是值对象。应用层通过独立仓储组织本地联合提交，保留一次提交全部成功或全部回滚的语义。

## 领域模型树

本图按业务边界分组。第一层是限界上下文，聚合根下的缩进表示聚合内部的对象组成。与聚合根同级的是上下文内的协作对象。Java 包名和目录结构可能与分组不同。

```text
trip-domain
│
├── conversation                         会话与记忆上下文
│   │
│   ├── ChatSession                      会话聚合根
│   │   ├── Message                      值对象
│   │   │   └── Step                     值对象
│   │   ├── HistoryMessage               值对象
│   │   └── Summary                      值对象
│   │       └── MemorySnapshot           值对象
│   │           └── MemoryFact           子实体
│   │
│   ├── MemoryOperation                  偏好变更操作
│   ├── MemoryPatch                      偏好变更集
│   ├── PreferenceService                领域服务
│   └── ChatSessionRepository            聚合仓储
│
├── planning                             旅行规划上下文
│   │
│   ├── Trip                             行程聚合根
│   │   ├── TripRequirement              值对象
│   │   ├── DayPlan                      值对象
│   │   ├── TripEvaluation               值对象
│   │   ├── TicketAvailability           值对象
│   │   └── Restaurant                   值对象
│   │
│   ├── TripChanges                      行程变更参数
│   ├── TripChangePolicy                 本轮条件变更策略
│   ├── DiningPreference                 本轮饭店筛选条件
│   ├── TicketQuery                      票务查询参数
│   ├── HotelTier                        住宿档次枚举
│   ├── HotelOffer                       酒店候选值对象
│   ├── Attraction                       景点候选值对象
│   ├── TravelPolicy                     领域策略
│   │   └── Rate                         计价值对象
│   ├── TripEvaluationService            领域服务
│   ├── BookableTripSnapshot             跨上下文契约
│   ├── TravelGateway                    外部供给接口
│   └── TripRepository                   聚合仓储
│
└── booking                              预订交易上下文
    │
    ├── Booking                          预订聚合根
    │   ├── BookingQuote                 值对象
    │   └── BookingOrder                 值对象
    │       └── OrderStatus              状态枚举
    │
    ├── BookingDecision                  命令参数
    ├── BookingService                   领域服务
    └── BookingRepository                聚合仓储
```

## 一次条件换票

沿第 14 轮追问。假如模型把“没票就换文化馆”填进直接修改字段，程序在什么时候拦住它？

```mermaid
sequenceDiagram
    participant U as 用户
    participant M as 模型
    participant A as 应用层
    participant P as 旅行规划
    participant G as 模拟供给
    U->>A: 没票就换文化馆
    M-->>A: 提议直接修改或按条件替换
    A->>A: 对照完整原文和证据，保留首选并限制备选
    A->>M: 开放查询与试算工具
    M->>A: 请求查票
    A->>G: 原产品、日期、场次、人数
    G-->>A: 本轮余票回执
    M->>A: 请求换票并试算
    A->>P: 原行程、许可、回执、已查询的目标
    alt 可售、无本轮回执或目标不符
        P-->>A: 拒绝替换，保留首选
    else 原票不足且备选有效
        P-->>A: 替换并重算，清除旧余票
        A->>G: 按新产品重新查票
        G-->>A: 新回执
    end
    A-->>U: 返回执行结果和提交后的会话
```

这是一次可能的调用顺序。模型也可以先查酒店，或在可售时自行保留原票。工具权限、换票条件和提交校验在不同调用顺序下都有效。

## 报价的生命周期

```mermaid
stateDiagram-v2
    [*] --> Pending: 从可预订快照创建报价
    Pending --> Confirmed: 在有效期内确认且复核通过
    Pending --> Declined: 用户取消
    Pending --> Pending: 过期或复核失败，拒绝确认
    Confirmed --> [*]
    Declined --> [*]
```

`Pending` 表示有报价、无审批结果。过期由当前时间计算，仍可取消。取消后再次申请会创建新的报价编号。第 16 和 18 轮走独立审批入口。恢复出历史订单只能说明过去处理过，不能成为新的审批凭据。
