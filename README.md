# tripAgent

Trip Agent · Java Agent 教学版

先看 [杭州 18 轮回放与阅读路线](agent-runtime/README.md)。同一个案例串起意图识别、ReAct、工具调用、MCP、执行限额、记忆与人工确认。

## 领域模型

打开网页顶部的 **教学观察**，发送杭州规划请求。对照模型提案、程序授权、工具回执与已提交的变化。观察默认关闭，开启后仅展示当前页面新执行的轮次，关闭、切换会话或刷新即清除。原有历史执行记录仍保留。

建议先做[同价换票实验](docs/ubiquitous-language.md#同价换票实验)，再读[上下文地图、换票时序与预订状态图](docs/domain-model.md)。实验可以离线回放，网页自由对话沿用原有模型配置。

[领域模型树](docs/domain-model.md) 展示三个限界上下文及其聚合根。会话与记忆由 `ChatSession` 管理，旅行规划由 `Trip` 管理，预订交易由 `Booking` 管理。沿聚合根向下读，可以看到它管理的子实体和值对象。领域服务、仓储和跨上下文契约与聚合根并列。

[领域模型与调用边界](agent-runtime/README.md#领域模型与调用边界) 结合杭州 18 轮对话说明偏好更新、行程调整和报价确认如何协作。

## 本机启动

在项目根目录运行以下命令，会同时启动网页和 Agent 两个本机服务。终端显示就绪后访问 [本机旅行助手](http://127.0.0.1:8765/)，按 Ctrl+C 一起停止。

```bash
python3 start.py
```

Agent 运行时使用 Spring Boot 3.0.13、Java 17 和 Maven。网页代理使用独立的 `trip-app/.venv`，无需另装 Node。启动器会选取本机 JDK 17，源码有变更时重新打包。需要单独启动网页后端时，参见 [Java 运行时说明](agent-runtime/README.md)。

新机器先安装 JDK 17、Maven、Python 3.12，参照 `agent-runtime/.env.example` 填写本机配置，并单独准备网页环境。

```bash
python3.12 -m venv trip-app/.venv
trip-app/.venv/bin/python -m pip install -r trip-app/requirements.txt
```

## 选择 Spring Boot 环境

[application.yml](agent-runtime/trip-start/src/main/resources/application.yml) 包含公共设置和两个环境。默认使用 `online`，也支持 `prod` 别名。线上模型密钥通过 `TRIP_API_KEY` 或本机 `agent-runtime/.env` 提供。不要把真实密钥写进 YAML。

| 启动命令 | 环境 | 会话库 |
| --- | --- | --- |
| `python3 start.py` | online | `agent-runtime/.data/trips-learning.db` |
| `python3 start.py --profile test` | test | `agent-runtime/.data/trips-learning-test.db` |

也可以设置 `SPRING_PROFILES_ACTIVE=test`。测试环境不会读取线上 .env。测试对话默认访问本机 `http://127.0.0.1:11434/v1`，需要可用的 OpenAI 兼容模型。若使用其他测试网关，请配置 `TRIP_TEST_BASE_URL`、`TRIP_TEST_MODEL` 和 `TRIP_TEST_API_KEY`。Maven 离线回归使用模拟接口，无需安装模型。

## 中断后继续

网页会话使用 LangGraph4j 和本机 SQLite 保存执行进度。Java 服务意外退出时，重启服务、刷新并打开原对话，可选择“继续执行”或“放弃”。已完成的对话不需要恢复。继续执行从上一个完整检查点出发，中断时尚未保存的模型请求或查询批次可能重做并产生费用。发送其他内容会替换原草稿。

已检测到的浏览器断连属于主动取消，服务器会放弃该轮，避免继续提交。原会话和执行草稿分别保存在会话库与同目录的 `*.checkpoints.db`，两者都包含本机明文数据，禁止对外分享。在线、测试环境按各自的数据库路径隔离。详见[执行图与恢复语义](agent-runtime/README.md#执行图与恢复语义)。


## 教学版怎么用

1. 左侧新建对话，点击「杭州三天两晚」。也可以直接输入「2027-04-16 出发，2人去杭州3天，预算800元，第2天看特展，先试舒适型，超预算换经济型」。
2. 展开回复下方的执行记录。第一行显示意图与路由，后续各行显示工具名、模拟结果和试算金额。实际模型会自行选择调用顺序，固定脚本只在离线测试中使用。
3. 问「我喜欢清淡口味，推荐杭州特色饭店」。推荐只展示店名、招牌菜和口味。每日安排只放景点，预算只计算酒店与门票。
4. 需要预订时，点「申请模拟报价」。报价有效期 5 分钟，确认和取消由独立接口处理，不会发生真实扣款。

**数据隔离**　原 `trips.db`、旧报价和旧检查点保留在原路径，不自动迁入教学版。若自定义过 `TRIP_DB_PATH` 或 `TRIP_TEST_DB_PATH`，请为教学版指定新文件。新版遇到非教学库会拒绝写入。新旧版都使用 8765 端口，切换时先停止旧进程。

## 离线回归

```bash
export JAVA_HOME=$(/usr/libexec/java_home -v 17)
mvn -B test
(cd trip-app && .venv/bin/python -B -m unittest -q test_server.py)
```

在本机首次构建时，Maven 可能需要联网下载依赖。回归不调用付费模型。

