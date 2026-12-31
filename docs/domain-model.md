# Trip Agent 领域模型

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
