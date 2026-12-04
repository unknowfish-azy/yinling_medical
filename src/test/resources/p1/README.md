# P1 测试夹具说明

本目录只服务单元测试，不进入生产构建，不参与运行时评测。评测集在
`src/main/resources/evaluation/`，两者不要混用。

## 文件

| 文件 | 用途 | 期望 |
| --- | --- | --- |
| `long-session-12x800.json` | P1-1 长会话压缩触发与摘要保真 | 12 轮，单轮答复 780–900 字，总字符 ≥9600，4 条关键事实 |
| `tool-repeat-5-calls.json` | P1-3 同签名重复调用提醒 | 前 5 次同签名，另 2 个对照；提醒点第 3/5 次 |
| `invalid-inputs.json` | P1-7 前置拦截拒绝码 | 空、501 字、纯注入、65 字 sessionId 共 4 例 |

## 修改规则

1. 任何字段或条数变化都必须递增 `version`。
2. 不得写入真实姓名、手机号、身份证号、银行卡号。
3. 不得加入时间戳、随机数、绝对路径，保证重复读取结果一致。
4. 长会话的 `mustRetain` 必须真实出现在对应轮次的 `answer` 中。
5. 修改后必须重新运行：

```powershell
cd e:\ICT\Medical
& ".\.deploy\tools\apache-maven-3.9.9\bin\mvn.cmd" "-o" "-Dtest=P1FixtureTest" "test"
```

## 与其他任务的关系

- T02 使用 `tool-repeat-5-calls.json` 验证重复提醒。
- T06–T08 使用 `long-session-12x800.json` 验证压缩与摘要。
- T09 使用 `invalid-inputs.json` 验证 preflight 拒绝码。
- T12 的评测用例在 `src/main/resources/evaluation/`，不引用本目录。