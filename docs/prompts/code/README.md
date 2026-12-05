# 语音与冲突检测测试代码

## 文件

| 文件 | 用途 |
| --- | --- |
| `voice_preprocess_client.py` | 语音前置分类客户端；默认规则实现，可切真实 HTTP 服务 |
| `test_voice_e2e.py` | 34 条语音用例的参数化 pytest |
| `conflict_detection.py` | PC / CO / OF 三类冲突检测参考实现 |
| `test_conflict_detection.py` | 30 条冲突规则自动化测试 |
| `requirements.txt` | 测试依赖 |
| `pytest.ini` | pytest 配置 |

## 运行

```bash
cd docs/prompts/code
python -m pip install -r requirements.txt
python -m pytest -q
```

默认使用 `mock` 模式：规则分类器 + Mock 下游答复，不依赖任何外部服务，可直接跑通 238 条断言。

## 对接真实服务

```bash
VOICE_E2E_MODE=http \
VOICE_PREPROCESS_URL=http://localhost:8081/api/voice/preprocess \
VOICE_AGENT_URL=http://localhost:8081/api/agent/ask \
python -m pytest -q
```

真实模式要求：

1. `VOICE_PREPROCESS_URL` 接收 `{"text","page","lastIntent","pendingAction"}`，返回严格三字段 JSON。
2. `VOICE_AGENT_URL` 接收同一输入，返回 `{"answer":"..."}`。
3. 若服务不可用，测试会直接失败，不会静默退回 Mock。

## 与正式工程的对应关系

- `voice_preprocess_client.py` 对应 `VOICE-PRE-1.0.0` 的前置分类契约。
- `conflict_detection.py` 中的规则号与 `05-integration-verification-plan.md` 完全一致。
- Java 生产实现可参照 `08-code-implementation-examples.md` 的接口与配置片段。
- 测试数据来自 `../06-voice-e2e-mock-dataset.json`，用例说明见 `../06-voice-e2e-testcases.md`。