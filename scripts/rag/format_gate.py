#!/usr/bin/env python3
"""RAG 知识库入库前的格式门禁校验。

在文档进入切片与向量库之前拦截污染数据，校验项：
1. 扩展名白名单（默认 .pdf/.docx/.md/.txt）；
2. 文件完整性：空文件、超大文件、PDF 缺少 %%EOF、ZIP 结构损坏；
3. 可读取性：PDF/DOCX 能否提取文本，Markdown/TXT 能否按 UTF-8/GB18030 解码；
4. 加密/损坏识别：PDF /Encrypt、OOXML 加密包、OLE 二进制（旧版 .doc）、坏 ZIP 条目；
5. 页数/大小阈值：PDF 与 DOCX 页数上限、文件体积上限；
6. 乱码与不可解析识别：替换符与控制字符比例、无二级标题导致整篇退化；
7. 敏感内容初筛：身份证号、手机号、银行卡号等正则，按配置告警或拦截（报告中只记条数与位置，不回显原值）。

支持目录递归扫描与增量校验（清单记录 size/mtime/sha256，未变更文件跳过），输出结构化 JSON 报告。
仅依赖 Python 标准库。

用法：
    python scripts/rag/format_gate.py --input knowledge/inbox
    python scripts/rag/format_gate.py --input a.pdf --config scripts/rag/format_gate_config.json
    python scripts/rag/format_gate.py --input knowledge/inbox --force --no-fail-on-reject

退出码：0 = 无拦截；1 = 有文件被拦截；2 = 参数、配置或 IO 错误。
"""

from __future__ import annotations

import argparse
import hashlib
import json
import logging
import re
import sys
import zipfile
import zlib
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from typing import Any
from xml.etree import ElementTree as ET

SCRIPT_DIR = Path(__file__).resolve().parent
DEFAULT_CONFIG = SCRIPT_DIR / "format_gate_config.json"
MANIFEST_NAME = ".rag_gate_manifest.json"
WORD_NS = "{http://schemas.openxmlformats.org/wordprocessingml/2006/main}"
HEADING = re.compile(r"(?m)^##\s+")
CONTROL_CHARS = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]")
REPLACEMENT = "\ufffd"


@dataclass
class GateConfig:
    """门禁阈值与规则，可由 JSON 覆盖。"""

    allowed_extensions: list[str] = field(default_factory=lambda: [".pdf", ".docx", ".md", ".txt"])
    max_size_mb: float = 50.0
    max_pdf_pages: int = 500
    max_docx_pages: int = 500
    min_text_chars: int = 30
    max_replacement_ratio: float = 0.02
    max_control_char_ratio: float = 0.01
    require_pdf_eof: bool = True
    require_markdown_heading: bool = True
    reject_unparsable_pdf: bool = False
    sensitive_action: str = "warn"
    sensitive_patterns: list[dict[str, str]] = field(default_factory=lambda: [
        {"name": "身份证号", "regex": r"(?<!\d)\d{17}[\dXx](?!\d)"},
        {"name": "手机号", "regex": r"(?<!\d)1[3-9]\d{9}(?!\d)"},
        {"name": "银行卡号", "regex": r"(?<!\d)\d{16,19}(?!\d)"},
    ])

    @classmethod
    def load(cls, path: Path | None) -> "GateConfig":
        config = cls()
        if path is None or not path.exists():
            return config
        raw = json.loads(path.read_text(encoding="utf-8"))
        for key, value in raw.items():
            if not hasattr(config, key):
                raise ValueError(f"未知配置项：{key}")
            setattr(config, key, value)
        config.allowed_extensions = [item.lower() for item in config.allowed_extensions]
        return config


@dataclass
class FileResult:
    path: Path
    status: str = "pass"
    reasons: list[str] = field(default_factory=list)
    warnings: list[str] = field(default_factory=list)
    meta: dict[str, Any] = field(default_factory=dict)

    def reject(self, reason: str) -> None:
        self.status = "reject"
        self.reasons.append(reason)

    def warn(self, message: str) -> None:
        self.warnings.append(message)

    def to_dict(self, root: Path) -> dict[str, Any]:
        try:
            relative = str(self.path.relative_to(root))
        except ValueError:
            relative = self.path.name
        return {
            "file": relative,
            "status": self.status,
            "reasons": self.reasons,
            "warnings": self.warnings,
            "meta": self.meta,
        }


def build_logger(log_file: Path) -> logging.Logger:
    logger = logging.getLogger("format_gate")
    logger.setLevel(logging.INFO)
    logger.handlers.clear()
    formatter = logging.Formatter("%(asctime)s [%(levelname)s] %(message)s", "%Y-%m-%d %H:%M:%S")
    stream = logging.StreamHandler(sys.stdout)
    stream.setFormatter(formatter)
    logger.addHandler(stream)
    log_file.parent.mkdir(parents=True, exist_ok=True)
    handler = logging.FileHandler(log_file, encoding="utf-8")
    handler.setFormatter(formatter)
    logger.addHandler(handler)
    return logger


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def ratio_checks(result: FileResult, text: str, cfg: GateConfig, source: str) -> None:
    """乱码与不可见字符比例检查。"""
    if not text:
        return
    replacement_ratio = text.count(REPLACEMENT) / len(text)
    if replacement_ratio > cfg.max_replacement_ratio:
        result.reject(f"{source} 乱码比例 {replacement_ratio:.2%} 超过 {cfg.max_replacement_ratio:.2%}")
    control_ratio = len(CONTROL_CHARS.findall(text)) / len(text)
    if control_ratio > cfg.max_control_char_ratio:
        result.reject(f"{source} 控制字符比例 {control_ratio:.2%} 超过 {cfg.max_control_char_ratio:.2%}")


def extract_pdf_text(data: bytes) -> tuple[str, int]:
    """尽力提取 PDF 文本与页数：FlateDecode 流解压后取 Tj/TJ 字面量。

    无法覆盖 CID 编码与扫描件，因此提取为空只作为「不可解析」告警，不直接判定损坏。
    """
    pages = len(re.findall(rb"/Type\s*/Page(?!s)", data))
    chunks: list[str] = []
    for match in re.finditer(rb"stream\r?\n(.*?)endstream", data, re.S):
        raw = match.group(1)
        try:
            decoded = zlib.decompress(raw)
        except zlib.error:
            decoded = raw
        for literal in re.findall(rb"\(((?:\\.|[^\\)])*)\)\s*(?:Tj|TJ|')", decoded, re.S):
            chunks.append(literal.decode("latin-1", errors="ignore"))
    return "".join(chunks), pages


def check_pdf(path: Path, data: bytes, cfg: GateConfig, result: FileResult) -> str:
    if not data.startswith(b"%PDF-"):
        result.reject("文件头不是 %PDF-，可能已损坏或只是改了扩展名")
        return ""
    if b"/Encrypt" in data:
        result.reject("PDF 已加密，无法解析，请先解密")
        return ""
    tail = data[-2048:] if len(data) > 2048 else data
    if cfg.require_pdf_eof and b"%%EOF" not in tail:
        result.reject("PDF 结构不完整（文件尾部缺少 %%EOF），可能传输中断或被截断")
        return ""

    text, pages = extract_pdf_text(data)
    result.meta["pages"] = pages
    if pages and pages > cfg.max_pdf_pages:
        result.reject(f"PDF 页数 {pages} 超过上限 {cfg.max_pdf_pages}")
    elif pages == 0:
        result.warn("未能识别页数（可能使用对象流或文件不完整）")

    if len(text.strip()) < cfg.min_text_chars:
        message = "未提取到可读文本，可能是扫描件或字体编码不可解析，需 OCR 后再入库"
        if cfg.reject_unparsable_pdf:
            result.reject(message)
        else:
            result.warn(message)
        return ""
    ratio_checks(result, text, cfg, "PDF")
    return text


def check_docx(path: Path, data: bytes, cfg: GateConfig, result: FileResult) -> str:
    if data.startswith(b"\xD0\xCF\x11\xE0"):
        result.reject("文件为 OLE 复合文档（旧版 .doc 或已加密的 .docx），请另存为未加密 .docx")
        return ""
    if not data.startswith(b"PK\x03\x04"):
        result.reject("文件不是有效的 DOCX（ZIP 头缺失）")
        return ""
    try:
        with zipfile.ZipFile(path) as archive:
            names = set(archive.namelist())
            if any(name.startswith("EncryptedPackage") for name in names):
                result.reject("DOCX 已加密（EncryptedPackage），无法读取正文")
                return ""
            broken = archive.testzip()
            if broken is not None:
                result.reject(f"压缩包内文件损坏：{broken}")
                return ""
            required = {"[Content_Types].xml", "word/document.xml"}
            missing = sorted(required - names)
            if missing:
                result.reject(f"DOCX 缺少必需部件：{', '.join(missing)}")
                return ""
            document = archive.read("word/document.xml")
            if "docProps/app.xml" in names:
                app = archive.read("docProps/app.xml")
                match = re.search(rb"<Pages>(\d+)</Pages>", app)
                if match:
                    pages = int(match.group(1))
                    result.meta["pages"] = pages
                    if pages > cfg.max_docx_pages:
                        result.reject(f"DOCX 页数 {pages} 超过上限 {cfg.max_docx_pages}")
    except zipfile.BadZipFile:
        result.reject("DOCX 压缩结构损坏（BadZipFile）")
        return ""
    except (KeyError, OSError) as exc:
        result.reject(f"DOCX 读取失败：{exc}")
        return ""

    try:
        root = ET.fromstring(document)
        text = "".join(node.text or "" for node in root.iter(f"{WORD_NS}t"))
    except ET.ParseError as exc:
        result.reject(f"DOCX 正文 XML 解析失败：{exc}")
        return ""

    if len(text.strip()) < cfg.min_text_chars:
        result.reject(f"DOCX 提取文本仅 {len(text.strip())} 字，低于 {cfg.min_text_chars}，疑似空文档")
        return ""
    ratio_checks(result, text, cfg, "DOCX")
    return text


def check_text(path: Path, data: bytes, cfg: GateConfig, result: FileResult) -> str:
    text = ""
    for encoding in ("utf-8-sig", "gb18030"):
        try:
            text = data.decode(encoding)
            result.meta["encoding"] = encoding
            break
        except UnicodeDecodeError:
            continue
    if not text:
        result.reject("无法按 UTF-8/GB18030 解码，文件可能已损坏或为二进制")
        return ""

    stripped = text.strip()
    if len(stripped) < cfg.min_text_chars:
        result.reject(f"文本仅 {len(stripped)} 字，低于 {cfg.min_text_chars}，疑似空文档")
        return ""
    ratio_checks(result, text, cfg, path.suffix.upper().lstrip("."))
    if cfg.require_markdown_heading and not HEADING.search(text):
        result.reject("缺少二级标题（## ），入库会整篇退化为一条，请先按规范整理标题")
    return text


def scan_sensitive(text: str, cfg: GateConfig, result: FileResult) -> None:
    """敏感内容初筛：只记录规则名、命中次数与字符位置，不回显原值。"""
    for rule in cfg.sensitive_patterns:
        name = str(rule.get("name", "敏感内容"))
        pattern = str(rule.get("regex", ""))
        action = str(rule.get("action", cfg.sensitive_action)).lower()
        if not pattern:
            continue
        try:
            hits = list(re.finditer(pattern, text))
        except re.error as exc:
            result.warn(f"敏感规则 {name} 正则无效，已跳过：{exc}")
            continue
        if not hits:
            continue
        positions = [hit.start() for hit in hits[:5]]
        message = f"命中敏感规则「{name}」{len(hits)} 次（位置 {positions}），请人工复核"
        if action == "reject":
            result.reject(message)
        else:
            result.warn(message)


def check_file(path: Path, cfg: GateConfig) -> FileResult:
    """单个文件的完整门禁校验；任何异常都转为 reject，保证批量扫描不中断。"""
    result = FileResult(path=path)
    try:
        extension = path.suffix.lower()
        result.meta["extension"] = extension or "(无扩展名)"
        if extension not in cfg.allowed_extensions:
            result.reject(f"非法扩展名 {extension or '(无)'}，仅允许 {', '.join(cfg.allowed_extensions)}")
            return result

        size = path.stat().st_size
        result.meta["size_kb"] = round(size / 1024, 1)
        if size == 0:
            result.reject("文件为空（0 字节）")
            return result
        if size > cfg.max_size_mb * 1024 * 1024:
            result.reject(f"文件大小 {size / 1024 / 1024:.1f} MB 超过上限 {cfg.max_size_mb} MB")
            return result

        result.meta["sha256"] = sha256_of(path)
        data = path.read_bytes()
        if extension == ".pdf":
            text = check_pdf(path, data, cfg, result)
        elif extension == ".docx":
            text = check_docx(path, data, cfg, result)
        else:
            text = check_text(path, data, cfg, result)
        result.meta["text_chars"] = len(text.strip())
        if text:
            scan_sensitive(text, cfg, result)
    except OSError as exc:
        result.reject(f"文件读取失败：{exc}")
    except Exception as exc:  # 兜底：未知异常不能拖垮整批扫描
        result.reject(f"校验异常：{exc!r}")
    return result


def collect_files(target: Path, excludes: set[Path] | None = None) -> list[Path]:
    excluded = excludes or set()
    if target.is_file():
        return [target]
    if not target.is_dir():
        raise FileNotFoundError(f"输入路径不存在：{target}")
    files: list[Path] = []
    for path in sorted(target.rglob("*")):
        if not path.is_file() or path.name == MANIFEST_NAME or path.name.startswith("."):
            continue
        if path.suffix.lower() == ".log" or path.resolve() in excluded:
            continue
        files.append(path)
    return files


def load_manifest(path: Path) -> dict[str, dict[str, Any]]:
    if not path.exists():
        return {}
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError:
        return {}


def save_manifest(path: Path, manifest: dict[str, dict[str, Any]]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    temp = path.with_suffix(path.suffix + ".tmp")
    temp.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    temp.replace(path)


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="RAG 入库格式门禁校验（PDF/DOCX/MD/TXT）")
    parser.add_argument("--input", type=Path, required=True, help="待校验文件或目录")
    parser.add_argument("--config", type=Path, default=DEFAULT_CONFIG, help="JSON 配置文件")
    parser.add_argument("--manifest", type=Path, default=None, help="增量清单路径，默认放在输入目录下")
    parser.add_argument("--out", type=Path, default=None, help="JSON 报告路径")
    parser.add_argument("--log-file", type=Path, default=None, help="日志文件路径")
    parser.add_argument("--force", action="store_true", help="忽略清单，全量重新校验")
    parser.add_argument("--fail-on-reject", dest="fail_on_reject", action="store_true", default=True)
    parser.add_argument("--no-fail-on-reject", dest="fail_on_reject", action="store_false")
    return parser.parse_args(argv)


def main(argv: list[str] | None = None) -> int:
    args = parse_args(argv)
    target = args.input.resolve()
    out_dir = target if target.is_dir() else target.parent
    out_dir.mkdir(parents=True, exist_ok=True)
    report_path = args.out or (out_dir / "format_gate_latest.json")
    log_path = args.log_file or (out_dir / "format_gate.log")
    logger = build_logger(log_path)

    try:
        cfg = GateConfig.load(args.config if args.config.exists() else None)
        if not args.config.exists():
            logger.info("未找到配置 %s，使用内置默认阈值", args.config)
        excludes = {log_path.resolve(), (out_dir / MANIFEST_NAME).resolve()}
        files = collect_files(target, excludes)
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        logger.error("初始化失败：%s", exc)
        return 2

    manifest_path = args.manifest or (out_dir / MANIFEST_NAME)
    manifest = {} if args.force else load_manifest(manifest_path)
    logger.info("开始校验：%s，共 %d 个文件，增量模式=%s", target, len(files), not args.force)

    results: list[dict[str, Any]] = []
    new_manifest: dict[str, dict[str, Any]] = {}
    counts = {"pass": 0, "reject": 0, "skipped": 0}
    warnings = 0
    reason_counts: dict[str, int] = {}

    for path in files:
        key = str(path)
        try:
            stat = path.stat()
            extension = path.suffix.lower()
            signature = {"size": stat.st_size, "mtime_ns": stat.st_mtime_ns}
            cached = manifest.get(key)
            if (cached and not args.force and cached.get("size") == signature["size"]
                    and cached.get("mtime_ns") == signature["mtime_ns"]):
                counts["skipped"] += 1
                results.append({"file": str(path.relative_to(target)) if target.is_dir() else path.name,
                                "status": "skipped", "reasons": [], "warnings": [],
                                "meta": {"last_status": cached.get("status", "unknown")}})
                new_manifest[key] = cached
                logger.info("跳过（未变更）：%s", path.name)
                continue
        except OSError as exc:
            result = FileResult(path=path)
            result.reject(f"无法读取文件属性：{exc}")
            counts["reject"] += 1
            results.append(result.to_dict(target))
            continue

        result = check_file(path, cfg)
        counts[result.status] += 1
        warnings += len(result.warnings)
        for reason in result.reasons:
            bucket = reason.split("，")[0].split("（")[0]
            reason_counts[bucket] = reason_counts.get(bucket, 0) + 1
        digest = result.meta.get("sha256")
        new_manifest[key] = {
            "size": signature["size"],
            "mtime_ns": signature["mtime_ns"],
            "sha256": digest,
            "status": result.status,
            "checked_at": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        }
        results.append(result.to_dict(target))
        level = logging.INFO if result.status == "pass" else logging.ERROR
        detail = "；".join(result.reasons) if result.reasons else "通过"
        logger.log(level, "[%s] %s — %s%s", result.status.upper(), path.name, detail,
                   "" if not result.warnings else "（告警：" + "；".join(result.warnings) + "）")

    report = {
        "generated_at": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "input": str(target),
        "config": {
            "allowed_extensions": cfg.allowed_extensions,
            "max_size_mb": cfg.max_size_mb,
            "max_pdf_pages": cfg.max_pdf_pages,
            "max_docx_pages": cfg.max_docx_pages,
            "min_text_chars": cfg.min_text_chars,
            "require_markdown_heading": cfg.require_markdown_heading,
            "sensitive_action": cfg.sensitive_action,
        },
        "summary": {
            "total": len(files),
            "checked": counts["pass"] + counts["reject"],
            "passed": counts["pass"],
            "rejected": counts["reject"],
            "skipped": counts["skipped"],
            "warnings": warnings,
            "pass_rate": round(counts["pass"] / max(counts["pass"] + counts["reject"], 1), 4),
        },
        "reject_reasons": dict(sorted(reason_counts.items(), key=lambda item: -item[1])),
        "files": results,
    }
    report_path.parent.mkdir(parents=True, exist_ok=True)
    report_path.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    save_manifest(manifest_path, new_manifest)

    logger.info("完成：共 %d，通过 %d，拦截 %d，跳过 %d，告警 %d；报告 %s",
                report["summary"]["total"], counts["pass"], counts["reject"], counts["skipped"],
                warnings, report_path)
    if counts["reject"] and args.fail_on_reject:
        logger.error("存在被拦截文件，门禁判定不通过")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())