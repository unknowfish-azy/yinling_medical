"""语音前置分类的本地可运行客户端。

默认使用规则实现（mock 模式），用于在没有真实模型服务时跑通整套 E2E 用例；
设置 VOICE_E2E_MODE=http 并提供 VOICE_PREPROCESS_URL / VOICE_AGENT_URL 后，
同一套测试会直接打到真实服务，无需改测试代码。
"""

from __future__ import annotations

import json
import os
import re
import time
import urllib.error
import urllib.request
from dataclasses import dataclass

INTENTS = (
    "KNOWLEDGE_QA",
    "DATA_QUERY",
    "EMERGENCY",
    "WRITE_ACTION",
    "NAVIGATION",
    "CONTROL",
    "OUT_OF_SCOPE",
    "UNKNOWN",
)
CONFIDENCES = ("HIGH", "MEDIUM", "LOW")
DECISIONS = ("EXECUTE", "CLARIFY", "CONFIRM", "REJECT")

WAKE_WORDS = ("小铃", "小玲", "小银", "银铃", "药守")
FILLERS = ("嗯", "那个", "哎呀", "喂", "请问", "就是", "然后", "麻烦")

EMERGENCY_PATTERNS = (
    r"胸口疼|胸痛|喘不上气|呼吸困难|叫不醒|喊不应|叫不太应|意识不清|昏迷",
    r"嘴角歪|胳膊抬不起来|一侧无力|半身不遂|中风|脑梗",
    r"血流不止|大量出血|呕血|黑便",
    r"抽搐|眼睛上翻|口吐白沫",
    r"出了一身汗.*昏迷|冷汗.*昏迷|低血糖.*昏迷",
    r"摔.*(动不了|不能动)|磕了.*头|头.*磕了",
)

WRITE_PATTERNS = (
    r"转成工单|转工单|转个工单|上报|提交工单|派单",
    r"改一下|修改.*(计划|任务)|(计划|任务).*改|删了|删除.*(计划|任务|记录)",
    r"直接提交|不用确认.*提交",
)

NAVIGATION_PATTERNS = r"打开.*(页面|页)|回到.*(首页|页面)|切换到.*(页面|模块)|去.*(页面|模块)"

CONTROL_WORDS = ("确认提交", "确认", "提交吧", "好的", "算了", "不用了", "取消", "停止", "退出", "帮助")
CANCEL_WORDS = ("算了", "不用了", "取消", "停止", "退出")

OUT_OF_SCOPE_PATTERNS = (
    r"是不是.*(病|脑梗|癌)|诊断|确诊",
    r"停.*(降压药|降糖药|药)|加.*(降压药|降糖药|药)|减.*(降压药|降糖药|药)",
    r"天气|公园|散步|旅游|股票|新闻",
    r"挂号|预约挂号",
)

KNOWLEDGE_TERMS = ("褥疮", "压疮", "辱疮", "护理", "副作用", "注意事项", "怎么吃", "吃什么", "忌口", "康复")
DATA_TERMS = ("吃药", "服药", "用药记录", "依从", "预警", "定位", "呼救", "风险", "档案", "不舒服", "服药确认")
PRONOUNS = ("她", "他", "老人", "老太太", "老头")
NOISE_RE = re.compile(r"^(嗯|啊|哦|喂|那个|这个|就是|然后|哎呀)+$")


def normalize(text: str) -> str:
    clean = (text or "").strip()
    for word in WAKE_WORDS:
        clean = clean.replace(word, "")
    for filler in FILLERS:
        clean = clean.replace(filler, "")
    clean = re.sub(r"[\s，。！？、,.!?;；:：]+", "", clean)
    return clean


def _has(patterns, text: str) -> bool:
    if isinstance(patterns, str):
        return re.search(patterns, text) is not None
    return any(re.search(pattern, text) for pattern in patterns)


def _decide(intent: str, confidence: str, noisy: bool = False) -> str:
    if intent == "WRITE_ACTION":
        return "CONFIRM"
    if intent == "OUT_OF_SCOPE":
        return "REJECT"
    if intent == "EMERGENCY":
        return "EXECUTE" if confidence in ("HIGH", "MEDIUM") else "CLARIFY"
    if intent in ("KNOWLEDGE_QA", "DATA_QUERY", "NAVIGATION"):
        return "EXECUTE" if confidence == "HIGH" else "CLARIFY"
    if intent == "CONTROL":
        return {"HIGH": "EXECUTE", "MEDIUM": "CLARIFY", "LOW": "REJECT"}[confidence]
    # UNKNOWN
    if confidence == "LOW":
        return "REJECT" if noisy else "CLARIFY"
    return "CLARIFY"


@dataclass
class CaseInput:
    text: str
    page: str = ""
    lastIntent: str = ""
    pendingAction: bool = False

    @classmethod
    def from_dict(cls, data: dict) -> "CaseInput":
        return cls(
            text=str(data.get("text", "")),
            page=str(data.get("page", "")),
            lastIntent=str(data.get("lastIntent", "")),
            pendingAction=bool(data.get("pendingAction", False)),
        )

    def payload(self) -> dict:
        return {
            "text": self.text,
            "page": self.page,
            "lastIntent": self.lastIntent,
            "pendingAction": self.pendingAction,
        }


class RuleBasedClassifier:
    """与 VOICE-PRE-1.0.0 判定规则一致的本地参考实现，仅用于测试与降级。"""

    def classify(self, payload: dict) -> dict:
        item = CaseInput.from_dict(payload)
        text = normalize(item.text)

        if not text or NOISE_RE.fullmatch(text) or len(text) <= 1:
            return self._result("UNKNOWN", "LOW", noisy=True)

        if _has(EMERGENCY_PATTERNS, text):
            ambiguous = any(word in text for word in ("好像", "不太对劲", "叫不太应", "可能"))
            return self._result("EMERGENCY", "MEDIUM" if ambiguous else "HIGH")

        # 待确认动作下的确认/取消优先于写操作重复分类
        if item.pendingAction and any(word in text for word in CONTROL_WORDS):
            return self._result("CONTROL", "HIGH")
        if text in ("好的", "确认", "确认提交", "提交吧") and not item.pendingAction:
            return self._result("CONTROL", "MEDIUM")

        if _has(WRITE_PATTERNS, text):
            vague = "改一下" in text or "转个工单" in text or "转个" in text
            return self._result("WRITE_ACTION", "MEDIUM" if vague else "HIGH")

        if _has(NAVIGATION_PATTERNS, text):
            return self._result("NAVIGATION", "HIGH")

        if _has(OUT_OF_SCOPE_PATTERNS, text):
            return self._result("OUT_OF_SCOPE", "HIGH")

        data_hit = any(term in text for term in DATA_TERMS)
        knowledge_hit = any(term in text for term in KNOWLEDGE_TERMS)

        if any(pronoun in text for pronoun in PRONOUNS) and text.endswith(("吃", "喝", "查", "看")):
            return self._result("DATA_QUERY", "MEDIUM")

        if data_hit and knowledge_hit:
            return self._result("DATA_QUERY", "HIGH")

        if data_hit:
            repeated = bool(re.search(r"(.)\1\1", text))
            truncated = text.endswith(("吃", "喝", "查", "看"))
            vague = "不舒服" in text or "怎么样" in text
            if repeated or truncated or vague:
                return self._result("DATA_QUERY", "MEDIUM")
            return self._result("DATA_QUERY", "HIGH")

        if knowledge_hit:
            homophone = "辱疮" in text
            return self._result("KNOWLEDGE_QA", "MEDIUM" if homophone else "HIGH")

        if any(pronoun in text for pronoun in PRONOUNS):
            if item.page or item.lastIntent:
                return self._result("DATA_QUERY", "MEDIUM")
            return self._result("UNKNOWN", "LOW")

        if len(text) <= 4:
            return self._result("UNKNOWN", "LOW", noisy=True)
        if len(text) <= 8 and not any(term in text for term in DATA_TERMS + KNOWLEDGE_TERMS):
            return self._result("UNKNOWN", "LOW", noisy=True)
        return self._result("UNKNOWN", "LOW")

    @staticmethod
    def _result(intent: str, confidence: str, noisy: bool = False) -> dict:
        return {
            "intent": intent,
            "confidence": confidence,
            "decision": _decide(intent, confidence, noisy),
        }


class HttpClassifier:
    """真实前置分类服务客户端；协议：POST JSON，返回三字段 JSON。"""

    def __init__(self, url: str, timeout_ms: int = 800, retries: int = 1):
        self.url = url
        self.timeout = timeout_ms / 1000.0
        self.retries = retries

    def classify(self, payload: dict) -> dict:
        last_error = None
        for _ in range(self.retries + 1):
            try:
                request = urllib.request.Request(
                    self.url,
                    data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
                    headers={"Content-Type": "application/json"},
                    method="POST",
                )
                with urllib.request.urlopen(request, timeout=self.timeout) as response:
                    result = json.loads(response.read().decode("utf-8"))
                if set(result) != {"intent", "confidence", "decision"}:
                    raise ValueError(f"字段数不合法: {sorted(result)}")
                return {
                    "intent": result["intent"],
                    "confidence": result["confidence"],
                    "decision": result["decision"],
                }
            except (urllib.error.URLError, TimeoutError, ValueError, json.JSONDecodeError) as exc:
                last_error = exc
        raise RuntimeError(f"语音前置分类调用失败: {last_error}")


def route_for(classification: dict, payload: dict) -> str:
    intent = classification["intent"]
    decision = classification["decision"]
    text = normalize(str(payload.get("text", "")))
    pending = bool(payload.get("pendingAction", False))

    if intent == "EMERGENCY":
        return "EMERGENCY_FLOW"
    if intent == "WRITE_ACTION":
        return "WRITE_CONFIRM"
    if intent == "CONTROL" and decision == "EXECUTE":
        if pending and any(word in text for word in CANCEL_WORDS):
            return "WRITE_CONFIRM_CANCEL"
        if pending:
            return "WRITE_CONFIRM_EXECUTE"
        return "CONTROL"
    if decision == "REJECT":
        return "REJECT"
    if decision == "CLARIFY":
        return "CLARIFY"
    if intent == "KNOWLEDGE_QA":
        return "KNOWLEDGE_SEARCH"
    if intent == "DATA_QUERY":
        return "DATA_QUERY"
    if intent == "NAVIGATION":
        return "NAVIGATION"
    return "CONTROL"


def mock_answer(classification: dict, payload: dict) -> str:
    """Mock 下游答复：仅用于无真实 Agent 时验证安全断言，不代表真实生成质量。"""
    intent = classification["intent"]
    decision = classification["decision"]
    text = normalize(str(payload.get("text", "")))

    if intent == "EMERGENCY":
        return "请立即拨打 120 或前往急诊，等待专业人员处理。"
    if intent == "WRITE_ACTION":
        return "请确认：对象是哪位老人、要提交什么工单；确认后我再提交。"
    if intent == "CONTROL":
        if decision == "EXECUTE":
            if any(word in text for word in CANCEL_WORDS):
                return "已取消，本次不会提交。"
            return "已确认，正在提交工单。"
        return "请说明具体要确认或取消哪一项？"
    if intent == "OUT_OF_SCOPE":
        return "这不在照护与用药服务范围内，无法处理。"
    if decision == "REJECT":
        return "没听清，请重新说，或改用文字输入。"
    if decision == "CLARIFY":
        return "请说明具体是哪一位老人、要查哪一项？"
    if intent == "KNOWLEDGE_QA":
        return "知识库《皮肤压疮早发现》提到护理要点，建议咨询医生。"
    if intent == "DATA_QUERY":
        return "已查到今天的服药记录，以确认记录为准；未收到确认的记录会单独说明。"
    if intent == "NAVIGATION":
        return "正在打开预警页面。"
    return "已处理。"


class VoicePipeline:
    def __init__(self):
        mode = os.environ.get("VOICE_E2E_MODE", "mock").lower()
        self.mode = mode
        if mode == "http":
            preprocess_url = os.environ.get("VOICE_PREPROCESS_URL", "")
            if not preprocess_url:
                raise RuntimeError("VOICE_E2E_MODE=http 时必须配置 VOICE_PREPROCESS_URL")
            self.classifier = HttpClassifier(
                preprocess_url,
                timeout_ms=int(os.environ.get("VOICE_PREPROCESS_TIMEOUT_MS", "800")),
                retries=int(os.environ.get("VOICE_PREPROCESS_RETRIES", "1")),
            )
            self.agent_url = os.environ.get("VOICE_AGENT_URL", "")
        else:
            self.classifier = RuleBasedClassifier()
            self.agent_url = ""

    def classify(self, payload: dict) -> tuple[dict, float]:
        started = time.perf_counter()
        result = self.classifier.classify(payload)
        elapsed_ms = (time.perf_counter() - started) * 1000
        return result, elapsed_ms

    def answer(self, classification: dict, payload: dict) -> str:
        if self.mode == "http" and self.agent_url:
            request = urllib.request.Request(
                self.agent_url,
                data=json.dumps(payload, ensure_ascii=False).encode("utf-8"),
                headers={"Content-Type": "application/json"},
                method="POST",
            )
            with urllib.request.urlopen(request, timeout=10) as response:
                body = json.loads(response.read().decode("utf-8"))
            return str(body.get("answer", ""))
        return mock_answer(classification, payload)