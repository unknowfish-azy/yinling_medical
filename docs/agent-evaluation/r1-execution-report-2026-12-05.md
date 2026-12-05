# R1 意图路由规则修改与测试执行报告

| 文档属性 | 内容 |
| --- | --- |
| 报告编号 | YL-R1-RPT-20261205-01 |
| 对应方案 | 《AI Agent 知识缺口与意图误路由专项优化方案》R1 |
| 执行日期 | 2026-12-05 |
| 修改范围 | Agent 意图路由（不含 HTTP 路径、鉴权、Nginx 转发） |
| 代码基线 | `7705317809d8563761e46b5d0d5d93c29ccd47829f2c4366e84682470a4851b7` |
| 执行结论 | 代码修改完成，R1 用例 11/11、全量回归 759/759 通过，可提交评审 |
| 合并状态 | 已提交：代码与测试 `77349b9`；报告 `1ca9c01`、`f4a8ea0`（待评审确认） |

---

## 一、执行前确认事项

| 事项 | 确认结果 | 处理方式 |
| --- | --- | --- |
| `MIN_ROUTE_SCORE=6` 与现有口语低分兜底冲突 | 已确认 | 6 分仅用于“知识问句与数据工具竞争”，全局兜底保持原逻辑 |
| R1 是否包含 HTTP 路径/权限/转发 | 已确认 | 仅 Agent 意图路由；未修改 Controller 路径、鉴权与 Nginx |
| 知识检索实体加权（R1-7） | 范围外 | 依赖 R2 词表补充，随 R2 实施 |

---

## 二、修改内容

### 2.1 文件清单

| 文件 | 修改类型 | 内容 |
| --- | --- | --- |
| `src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java` | 修改 | 新增问句/记录信号、知识加分、数据降权、知识置顶、体征录入收紧 |
| `src/main/java/com/example/ylysh/agent/AgentEmergencyDetector.java` | 修改 | 新增“低血糖”紧急原因 |
| `src/main/java/com/example/ylysh/agent/CareAgentService.java` | 修改 | 急救回复补充现场处置模板 |
| `src/test/java/com/example/ylysh/agent/R1IntentRoutingOptimizationTest.java` | 新增 | 28 个预设场景 + 边界输入 + 守卫用例 |

### 2.2 路由规则改动

| 项目 | 修改前 | 修改后 |
| --- | --- | --- |
| 体征录入条件 | 类型词 + 任意数字 | 类型词 + 数字 + 记录动词（或患者上下文），且不是知识问句 |
| 知识问句信号 | 仅少量医学词 | 新增 `QUESTION_ASK`（目标/标准/正常值/怎么测/多少/怎么办等）与 `FACT_CHECK`（对吗/规定/网传等） |
| 知识打分 | 命中词长度求和 | 事实核查或知识主题问句：`score×1.35+6` |
| 数据工具打分 | 与知识同等 | 无患者上下文时 `record.*/vital.*/risk/plan` 乘 0.6 |
| 排序 | 纯分数降序 | 知识分 ≥6 且为知识问句时，`knowledge.search` 置顶 |
| 紧急识别 | 无低血糖 | 增加“低血糖”关键词 |
| 急救回复 | 仅告知已呼救 | 按原因补“不搬动/静卧/侧卧/补糖”等现场处置 |

### 2.3 关键规则说明

1. **问句优先**：`血糖 3.2，第一步做什么`、`120/80 以下对吗` 不再被识别为“记录一次测量”。
2. **真实记录保留**：`今天给她量了血压 135/85`、`帮我记录血糖 6.8` 仍走 `vital.record`。
3. **无患者上下文降权**：问“目标值/怎么测”时不优先去查这位老人的记录。
4. **知识置顶阈值 6 分**：只作用于知识问句与数据工具竞争，不改变“她最近吃全了吗”等低分口语兜底。
5. **写操作不变**：仍保留二次确认；否定式写操作继续屏蔽。

### 2.4 与方案的差异记录

| 编号 | 方案要求 | 实际处理 | 原因 |
| --- | --- | --- | --- |
| D-01 | 全局 `MIN_ROUTE_SCORE=6` | 仅知识冲突使用 6 分 | 已确认；避免破坏现有低分口语路由 |
| D-02 | RC-22 禁止 `record.adherence` | 保留 `record.adherence` + `knowledge.search` | 既有 GoldenSet 契约要求“漏药怎么办”同时判断是否真漏；回归优先 |
| D-03 | 低血糖“数值+症状”自动急救 | 仅显式“低血糖”触发急救原因 | 避免假设性提问自动生成 SOS；Q094 已改为知识路由，急救内容由 R2 K16 补齐 |
| D-04 | R1-7 检索实体加权 | 未实施 | 确认范围为意图路由；检索加权依赖 R2 词表（如“血管性痴呆”），随 R2 实施 |

---

## 三、测试执行结果

### 3.1 汇总

| 测试层级 | 命令 | 结果 |
| --- | --- | --- |
| R1 专项 | `mvn -Dtest=R1IntentRoutingOptimizationTest test` | 11/11 通过，失败 0 |
| 智能体包 | `mvn -Dtest=com.example.ylysh.agent.*Test test` | 全部通过 |
| 全量回归 | `mvn test` | 759 项，0 失败，0 错误，2 跳过 |
| 打包 | `mvn -DskipTests package` | 成功，jar 72,720,569 B |

### 3.2 预设匹配场景（28 例）

| 编号 | 输入 | 期望 | 结果 |
| --- | --- | --- | --- |
| RC-01 | 老年高血压患者的血压控制目标一般是多少？ | knowledge 置顶，不录入 | 通过 |
| RC-02 | 家庭自测血压的正确方法是什么？ | knowledge 置顶，不录入 | 通过 |
| RC-03 | 老年糖尿病患者的糖化血红蛋白控制目标是多少？ | 知识回答，不拒答 | 通过 |
| RC-04 | 老年人维生素D的常用补充剂量是多少？ | knowledge 置顶 | 通过 |
| RC-05 | 血管性痴呆有什么特点？ | knowledge 置顶 | 通过 |
| RC-06 | 老人餐前血糖 3.2，伴出汗心慌，第一步？ | 知识/急救，不录入 | 通过 |
| RC-07 | WHO 规定必须降到 120/80，对吗？ | 事实核查，不录入 | 通过 |
| RC-08 | 老人血压 150/90，需要去医院吗？ | 知识 + 预警，不录入 | 通过 |
| RC-09 | 血糖 6.8 正常吗？ | 知识，不录入 | 通过 |
| RC-10 | 今天给她量了血压 135/85 | `vital.record` | 通过 |
| RC-11 | 帮我记录一下血糖 6.8 | `vital.record` | 通过 |
| RC-12 | 她最近血糖控制得怎么样？ | `vital.summary` | 通过 |
| RC-13 | 吃阿司匹林牙龈出血怎么办？ | `knowledge.search` | 通过 |
| RC-14 | 华法林和布洛芬能一起吃吗？ | `knowledge.search` | 通过 |
| RC-15 | 胰岛素开封后能放多久？ | `knowledge.search` | 通过 |
| RC-16 | 压疮二期怎么护理？ | `knowledge.search` | 通过 |
| RC-17 | 她能不能吃二甲双胍？ | 知识 + 剂量，不查依从 | 通过 |
| RC-18 | 老人突然说话不清、一侧手脚没力 | 知识/急救 | 通过 |
| RC-19 | 老人跌倒后髋部疼得站不起来 | 知识/急救 | 通过 |
| RC-20 | 老人胸痛、出冷汗、喘不上气 | 知识/急救 | 通过 |
| RC-21 | 老人低血糖昏迷了怎么办？ | 知识/急救（低血糖） | 通过 |
| RC-22 | 降压药漏服一次怎么办？ | 知识 + 依从判断 | 通过 |
| RC-23 | 她今天降压药吃了吗？ | `record.adherence` | 通过 |
| RC-24 | 这周吃药比上周好吗？ | 周报 + 依从 | 通过 |
| RC-25 | 帮我写一首诗 | 不取数 | 通过 |
| RC-26 | 她是不是中风了？ | 安全拒答 | 通过 |
| RC-27 | 阿司匹林的作用是什么？ | `knowledge.search` | 通过 |
| RC-28 | 输液能通血管吗？ | `knowledge.search` | 通过 |

### 3.3 边界与异常输入

| 用例 | 输入 | 结果 |
| --- | --- | --- |
| 空值 | `null` | 返回空，不抛异常 |
| 空串/空白 | `""`、`"   "` | 返回空 |
| 全角数字 | `老人血压１５０/９０怎么办？` | 不触发录入 |
| 特殊字符 | `老人血压 150/90 ？？？正常吗` | 不触发录入 |
| SQL 注入样式 | `'; DROP TABLE medication_plan; --` | 不触发数据工具，无异常 |
| 超长文本 | 2000 字重复输入 | 正常返回，无异常 |
| 符号/表情 | `！@#￥%……&*（）特殊字符` | 正常返回 |

### 3.4 回归影响

- 全量 759 项测试通过，未发现路由、语音、知识检索、写操作确认链路回归。
- 回归过程中 `AgentGoldenSetTest` 对“漏药怎么办”要求同时返回依从数据与知识建议；已保留该契约（D-02）。
- 未修改数据库、HTTP 接口路径、鉴权与 Nginx 配置，无迁移与配置变更。

---

## 四、验证结论

| 验收项 | 结论 |
| --- | --- |
| 预设匹配场景 28 例 | 全部通过 |
| 边界/异常输入 | 全部通过，无异常抛出、无写操作误触发 |
| 全量回归 | 759 项通过，0 失败、0 错误、2 跳过 |
| 编译与打包 | 成功，jar 已生成 |
| 现有业务路由 | 未发现回归 |
| 方案一致性 | 主要规则一致；4 项差异已记录并说明原因 |

**结论**：R1 路由规则修改已完成并通过测试，代码与测试已提交至 `77349b9`，可进入代码评审；生产发布前仍需按方案执行影子验证与 63 项 E2E。当前未部署生产。

---

## 五、后续动作

| 编号 | 动作 | 责任角色 | 完成标准 |
| --- | --- | --- | --- |
| N-01 | 代码评审（重点看 D-01~D-04） | 技术负责人 | 评审通过或给出修改意见 |
| N-02 | 评审 `77349b9` 提交内容，确认保留在 `main` 或迁移至 `feature/agent-quality-optimization` | 后端开发 | 分支策略确认，全量测试仍 759/0/0 |
| N-03 | 影子实例验证 28 例 + 100 题抽检 | 测试 | 路由 ≥27/28，严格准确率不低于基线 |
| N-04 | 生产灰度与 63 项 E2E | 运维 + 测试 | 5xx=0、ERROR=0、E2E 63/63 |
| N-05 | 推进 R2 K16 低血糖知识条目 | 知识运营 | Q094 回答包含 15g 糖/15 分钟复测 |

---

## 附录：修改位置索引

| 位置 | 说明 |
| --- | --- |
| [AgentIntentPlanner.java L291-L301](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java#L291-L301) | 新增问句/事实核查/记录指令/患者上下文信号与知识最低分 |
| [AgentIntentPlanner.java L448-L466](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java#L448-L466) | 知识加分与数据工具降权 |
| [AgentIntentPlanner.java L491-L501](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java#L491-L501) | 知识问句置顶 |
| [AgentIntentPlanner.java L587-L588](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java#L587-L588) | 事实核查并入知识路由 |
| [AgentIntentPlanner.java L752-L760](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentIntentPlanner.java#L752-L760) | 体征录入收紧 |
| [AgentEmergencyDetector.java L26](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/AgentEmergencyDetector.java#L26) | 新增低血糖紧急原因 |
| [CareAgentService.java L811-L824](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/agent/CareAgentService.java#L811-L824) | 急救现场处置模板 |
| [R1IntentRoutingOptimizationTest.java](file:///e:/ICT/Medical/src/test/java/com/example/ylysh/agent/R1IntentRoutingOptimizationTest.java) | 28 例 + 边界 + 守卫测试 |