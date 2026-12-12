# -*- coding: utf-8 -*-
"""发布流水线自测（系统 Python 运行，仅依赖标准库）。

运行：
    python tools/tests/test_release_solution_b.py

覆盖：配置合并与占位符展开、配置校验拦截项、GLB 结构解析、
按名通道索引解析、固定下标通道索引解析（命中/错位/稀疏/作用域/严格模式）、
产物门禁（含缺通道/形态键法线）、发布回滚。
任一断言失败即以非 0 退出；本文件不触碰 Blender，也不写任何生产目录。
"""

from __future__ import annotations

import copy
import json
import struct
import sys
import tempfile
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS))

import release_solution_b as R  # noqa: E402

FAILURES: list[str] = []


def case(name: str, func) -> None:
    try:
        func()
        print(f"  [PASS] {name}")
    except AssertionError as error:
        FAILURES.append(f"{name}: {error}")
        print(f"  [FAIL] {name}: {error}")
    except Exception as error:
        FAILURES.append(f"{name}: {type(error).__name__}: {error}")
        print(f"  [FAIL] {name}: {type(error).__name__}: {error}")


def make_config(root: Path) -> dict:
    """以内置默认值为底、把路径全部指向临时目录的配置。"""
    config = R._deep_merge(R.DEFAULTS, {"schema": R.SCHEMA})
    config["paths"] = {
        "sourceModel": root / "avaturn.glb",
        "inputModel": root / "p1" / R.MODEL_NAME,
        "manifest": root / "out" / R.MANIFEST_NAME,
        "poseLibrary": root / "pose.json",
        "outDir": root / "out",
        "releaseDir": root / "out" / "releases",
        "publishDir": root / "public",
    }
    # 所有用例的发布目标都指向临时目录，杜绝测试触碰真实发布位置
    config["publish"] = {"enabled": False, "mode": "local", "target": str(root / "public"), "prefix": "", "timeoutSec": 5}
    return config


def make_context(config: dict) -> R.ReleaseContext:
    return R.ReleaseContext(config=config, version=str(config["version"]))


def build_glb(meshes: list[dict], animations: list[str]) -> bytes:
    """合成最小 GLB：只带结构信息（extras.targetNames / animations），不带真实几何。"""
    gltf = {
        "asset": {"version": "2.0"},
        "buffers": [{"byteLength": 0}],
        "bufferViews": [],
        "meshes": meshes,
        "animations": [{"name": name} for name in animations],
        "images": [],
    }
    json_bytes = json.dumps(gltf, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
    json_bytes += b" " * ((4 - len(json_bytes) % 4) % 4)
    total = 12 + 8 + len(json_bytes) + 8
    payload = struct.pack("<III", R.GLB_MAGIC, 2, total)
    payload += struct.pack("<II", len(json_bytes), R.CHUNK_JSON) + json_bytes
    payload += struct.pack("<II", 0, 0x004E4942)
    return payload


def write_artifacts(root: Path, meshes: list[dict], animations: list[str], *, with_morph_normal: bool = False) -> R.ReleaseContext:
    """在 outDir 落一份 GLB + manifest，返回可直接跑门禁的上下文。"""
    config = make_config(root)
    out_dir = config["paths"]["outDir"]
    out_dir.mkdir(parents=True, exist_ok=True)
    if with_morph_normal:
        for mesh in meshes:
            mesh["primitives"] = [{"targets": {"POSITION": 0, "NORMAL": 1}}]
    glb = out_dir / R.MODEL_NAME
    glb.write_bytes(build_glb(meshes, animations))
    morph_keys = sorted(
        {key for mesh in meshes for key in (mesh.get("extras") or {}).get("targetNames") or []}
    )
    manifest = out_dir / R.MANIFEST_NAME
    manifest.write_text(
        json.dumps(
            {
                "schema": "lingxi.guardianTwin.asset.v1",
                "model": R.MODEL_NAME,
                "stats": {"bytes": glb.stat().st_size, "clips": len(animations), "morphKeys": len(morph_keys)},
                "clips": [{"name": name} for name in animations],
                "morphKeys": morph_keys,
            },
            ensure_ascii=False,
        ),
        encoding="utf-8",
    )
    ctx = make_context(config)
    ctx.glb_info = R.describe_glb(glb)
    ctx.manifest = R.read_manifest(manifest)
    return ctx


FULL_MESHES = [
    {
        "name": "Body_Mesh",
        "extras": {"targetNames": ["Mouth_Open", "Smile", "Blink_Both"]},
        "primitives": [{"targets": [{"POSITION": 0}]}],
    },
    {
        "name": "Head_Mesh",
        "extras": {"targetNames": ["Brow_Raise_L", "Brow_Frown"]},
        "primitives": [{"targets": [{"POSITION": 0}]}],
    },
]


def test_config_load_and_expand() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        path = Path(tmp) / "c.json"
        path.write_text(
            json.dumps({"schema": R.SCHEMA, "version": "2.3.4", "publish": {"mode": "http", "target": "${WEB_ROOT}/dist"}}),
            encoding="utf-8",
        )
        config = R.load_config(path)
        assert config["version"] == "2.3.4", config["version"]
        assert str(config["publish"]["target"]) == str(R.WEB_ROOT / "dist"), config["publish"]["target"]
        assert isinstance(config["paths"]["outDir"], Path), "paths 应展开为 Path"


def test_config_validation() -> None:
    config = make_config(Path(tempfile.gettempdir()) / "x")
    config["channelIndex"]["status"] = "confirmed"

    bad_schema = copy.deepcopy(config)
    bad_schema["schema"] = "other.v1"
    assert R.validate_config(bad_schema), "错误 schema 必须被拦下"

    normals = copy.deepcopy(config)
    normals["channelIndex"]["status"] = "pending"
    normals["export"]["morphNormals"] = True
    assert any("morphNormals" in item for item in R.validate_config(normals)), "未确认时开形态键法线必须被拦下"

    resolver = copy.deepcopy(config)
    resolver["channelIndex"]["resolver"] = "unknown"
    assert any("resolver" in item for item in R.validate_config(resolver)), "未注册 resolver 必须被拦下"

    s3 = copy.deepcopy(config)
    s3["publish"]["mode"] = "s3"
    assert any("bucket" in item for item in R.validate_config(s3)), "s3 模式缺 bucket 必须被拦下"

    clean = copy.deepcopy(config)
    assert R.validate_config(clean) == [], f"干净配置不应报错：{R.validate_config(clean)}"


def test_describe_glb() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        ctx = write_artifacts(Path(tmp), FULL_MESHES, list(R.CLIP_NAMES))
        info = ctx.glb_info
        assert info["morphKeys"] == sorted(["Mouth_Open", "Smile", "Blink_Both", "Brow_Raise_L", "Brow_Frown"]), info["morphKeys"]
        assert info["animations"] == sorted(R.CLIP_NAMES), info["animations"][:3]
        assert info["primitiveTargetKeys"] == [["POSITION"], ["POSITION"]], info["primitiveTargetKeys"]


def test_resolve_by_name_hit_and_miss() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        ctx = write_artifacts(root, FULL_MESHES, list(R.CLIP_NAMES))
        report = R.resolve_by_name(ctx)
        assert report["missing"], f"契约清单应为 12 个必需键，实际必然缺：{report['missing'][:3]}"
        assert any("缺少必需形态键" in item for item in report["problems"])

        config = make_config(root)
        config["channelIndex"]["requiredMorphKeys"] = ["Mouth_Open", "Smile"]
        config["channelIndex"]["clips"] = ["Idle_Breathing"]
        hit = make_context(config)
        hit.glb_info = ctx.glb_info
        hit.manifest = ctx.manifest
        report = R.resolve_by_name(hit)
        assert report["missing"] == [] and report["problems"] == [], report["problems"]
        assert any("契约外动画通道" in item for item in report["warnings"]), report["warnings"]
        assert report["morphKeyCount"] == 5, report["morphKeyCount"]


def test_resolve_by_index_hit_and_miss() -> None:
    """固定下标解析器：下标来源、命中/错位、稀疏、作用域、严格模式。"""
    order = ["Mouth_Open", "Smile", "Blink_Both"]

    def ctx_with(root: Path, meshes: list[dict], config: dict) -> R.ReleaseContext:
        base = write_artifacts(root, meshes, ["Idle_Breathing"])
        config["channelIndex"]["requiredMorphKeys"] = order
        config["channelIndex"]["optionalMorphKeys"] = []
        config["channelIndex"]["clips"] = ["Idle_Breathing"]
        ctx = make_context(config)
        ctx.glb_info = base.glb_info
        ctx.manifest = base.manifest
        return ctx

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        config = make_config(root)
        config["channelIndex"]["order"] = order
        report = R.resolve_by_index(ctx_with(root, FULL_MESHES, config))
        assert report["missing"] == [] and report["problems"] == [], report["problems"]
        assert report["channels"] == [
            {"key": "Mouth_Open", "mesh": "Body_Mesh", "index": 0},
            {"key": "Smile", "mesh": "Body_Mesh", "index": 1},
            {"key": "Blink_Both", "mesh": "Body_Mesh", "index": 2},
        ], report["channels"]

        map_config = make_config(root)
        map_config["channelIndex"]["order"] = None
        map_config["channelIndex"]["map"] = {"Mouth_Open": 0, "Smile": 1, "Blink_Both": 2}
        map_report = R.resolve_by_index(ctx_with(root, FULL_MESHES, map_config))
        assert map_report["problems"] == [], map_report["problems"]

        shifted = make_config(root)
        shifted["channelIndex"]["order"] = ["Smile", "Mouth_Open", "Blink_Both"]
        shifted_report = R.resolve_by_index(ctx_with(root, FULL_MESHES, shifted))
        assert any("下标不符" in item for item in shifted_report["problems"]), shifted_report["problems"]

        both = make_config(root)
        both["channelIndex"]["order"] = order
        both["channelIndex"]["map"] = {"Mouth_Open": 0}
        try:
            R.resolve_by_index(ctx_with(root, FULL_MESHES, both))
            raise AssertionError("order 与 map 同时配置必须报错")
        except R.GateError as error:
            assert "互斥" in error.message, error.message

        empty = make_config(root)
        empty["channelIndex"]["order"] = None
        empty["channelIndex"]["map"] = None
        try:
            R.resolve_by_index(ctx_with(root, FULL_MESHES, empty))
            raise AssertionError("缺少下标来源必须报错")
        except R.GateError as error:
            assert "缺少" in error.message, error.message

        sparse = make_config(root)
        sparse["channelIndex"]["order"] = ["Mouth_Open", "Smile", "Blink_Both"]
        sparse["channelIndex"]["allowSparse"] = False
        sparse_meshes = [
            {
                "name": "Body_Mesh",
                "extras": {"targetNames": ["Mouth_Open", "Smile", "Blink_Both"]},
                "primitives": [{"targets": [{"POSITION": 0}]}],
            }
        ]
        sparse_report = R.resolve_by_index(ctx_with(root, sparse_meshes, sparse))
        assert sparse_report["problems"] == [], sparse_report["problems"]
        gap_meshes = [
            {
                "name": "Body_Mesh",
                "extras": {"targetNames": ["Mouth_Open", "Smile", "Blink_Both", "Cheek_Raise"]},
                "primitives": [{"targets": [{"POSITION": 0}]}],
            }
        ]
        gap_config = make_config(root)
        gap_config["channelIndex"]["order"] = None
        gap_config["channelIndex"]["map"] = {"Mouth_Open": 0, "Smile": 1, "Cheek_Raise": 3}
        gap_config["channelIndex"]["allowSparse"] = False
        gap = R.resolve_by_index(ctx_with(root, gap_meshes, gap_config))
        assert any("不连续" in item for item in gap["problems"]), gap["problems"]

        global_config = make_config(root)
        global_config["channelIndex"]["order"] = order
        global_config["channelIndex"]["scope"] = "global"
        global_meshes = [
            {
                "name": "Body_Mesh",
                "extras": {"targetNames": ["Mouth_Open", "Smile", "Blink_Both"]},
                "primitives": [{"targets": [{"POSITION": 0}]}],
            },
            {
                "name": "Head_Mesh",
                "extras": {"targetNames": ["Smile", "Mouth_Open", "Blink_Both"]},
                "primitives": [{"targets": [{"POSITION": 0}]}],
            },
        ]
        global_report = R.resolve_by_index(ctx_with(root, global_meshes, global_config))
        assert any("跨网格" in item for item in global_report["problems"]), global_report["problems"]

        loose = make_config(root)
        loose["channelIndex"]["order"] = ["Smile", "Mouth_Open", "Blink_Both"]
        loose["channelIndex"]["strict"] = False
        loose_report = R.resolve_by_index(ctx_with(root, FULL_MESHES, loose))
        assert loose_report["problems"] == [], loose_report["problems"]
        assert any("下标不符" in item for item in loose_report["warnings"]), loose_report["warnings"]


def test_channel_gate_accepts_index_resolver() -> None:
    """status=confirmed + resolver=index 时门禁应通过并留痕。"""
    order = ["Mouth_Open", "Smile", "Blink_Both"]
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        ctx = write_artifacts(root, FULL_MESHES, list(R.CLIP_NAMES))
        ctx.config["channelIndex"]["status"] = "confirmed"
        ctx.config["channelIndex"]["resolver"] = "index"
        ctx.config["channelIndex"]["order"] = order
        ctx.config["channelIndex"]["requiredMorphKeys"] = order
        ctx.config["channelIndex"]["optionalMorphKeys"] = []
        ctx.config["channelIndex"]["clips"] = list(R.CLIP_NAMES)
        report = R.run_channel_gate(ctx)
        assert report["resolver"] == "index", report["resolver"]
        assert report["missing"] == [] and report["problems"] == [], report["problems"]
        assert ctx.channel_report is report, "报告应写回上下文供记录留存"


def test_index_config_validation() -> None:
    config = make_config(Path(tempfile.gettempdir()) / "x")
    config["channelIndex"]["status"] = "confirmed"

    bad_scope = copy.deepcopy(config)
    bad_scope["channelIndex"]["scope"] = "everywhere"
    assert any("scope" in item for item in R.validate_config(bad_scope)), "非法 scope 必须被拦下"

    dup_order = copy.deepcopy(config)
    dup_order["channelIndex"]["order"] = ["Mouth_Open", "Mouth_Open"]
    assert any("重复" in item for item in R.validate_config(dup_order)), "order 重复键必须被拦下"

    bad_map = copy.deepcopy(config)
    bad_map["channelIndex"]["order"] = None
    bad_map["channelIndex"]["map"] = {"Mouth_Open": -1}
    assert any("非负整数" in item for item in R.validate_config(bad_map)), "非法下标必须被拦下"

    both = copy.deepcopy(config)
    both["channelIndex"]["map"] = {"Mouth_Open": 0}
    assert any("互斥" in item for item in R.validate_config(both)), "order 与 map 同配必须被拦下"

    clean = copy.deepcopy(config)
    assert R.validate_config(clean) == [], f"干净配置不应报错：{R.validate_config(clean)}"


def test_gates_pass_and_failures() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        config = make_config(root)
        config["channelIndex"]["requiredMorphKeys"] = ["Mouth_Open", "Smile", "Blink_Both"]
        config["channelIndex"]["clips"] = list(R.CLIP_NAMES)

        ctx = make_context(config)
        ctx.glb_info = R.describe_glb(write_artifacts(root, FULL_MESHES, list(R.CLIP_NAMES)).glb_path)
        out_dir = config["paths"]["outDir"]
        ctx.manifest = R.read_manifest(out_dir / R.MANIFEST_NAME)
        gates = R.run_gates(ctx)
        assert all(item["passed"] for item in gates), [item for item in gates if not item["passed"]]

        broken = write_artifacts(root, [FULL_MESHES[0]], ["Idle_Breathing"])
        config2 = make_config(root)
        config2["channelIndex"]["requiredMorphKeys"] = ["Mouth_Open", "Smile", "Blink_Both", "Brow_Raise_L"]
        config2["channelIndex"]["clips"] = list(R.CLIP_NAMES)
        ctx2 = make_context(config2)
        ctx2.glb_info = broken.glb_info
        ctx2.manifest = broken.manifest
        try:
            R.run_gates(ctx2)
            raise AssertionError("缺通道时必须失败")
        except R.GateError as error:
            assert "G2" in error.message or "G3" in error.message, error.message

        normal_ctx = write_artifacts(root, FULL_MESHES, list(R.CLIP_NAMES), with_morph_normal=True)
        normal_ctx.config["channelIndex"]["requiredMorphKeys"] = ["Mouth_Open", "Smile", "Blink_Both"]
        try:
            R.run_gates(normal_ctx)
            raise AssertionError("检出 NORMAL 形变通道时必须失败")
        except R.GateError as error:
            assert "G4" in error.message, error.message


def test_channel_gate_blocks_pending() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        ctx = write_artifacts(Path(tmp), FULL_MESHES, list(R.CLIP_NAMES))
        ctx.config["channelIndex"]["status"] = "pending"
        try:
            R.run_channel_gate(ctx)
            raise AssertionError("pending 状态必须被门禁拦下")
        except R.GateError as error:
            assert error.code == R.EXIT_GATE


def test_rollback_restores_and_removes() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        config = make_config(root)
        archive = config["paths"]["releaseDir"] / "1.0.0-20260101-000000"
        backup = archive / "backup"
        backup.mkdir(parents=True)
        (backup / R.MODEL_NAME).write_bytes(b"old-model")
        (archive / R.RECORD_NAME).write_text(
            json.dumps(
                {
                    "releaseId": archive.name,
                    "version": "1.0.0",
                    "previous": [{"name": R.MODEL_NAME}],
                    "outputs": [],
                }
            ),
            encoding="utf-8",
        )
        publish_dir = config["paths"]["publishDir"]
        publish_dir.mkdir(parents=True)
        (publish_dir / R.MODEL_NAME).write_bytes(b"new-model")
        (publish_dir / R.VERSION_FILE).write_text("1.0.0\n", encoding="utf-8")

        entry = R.rollback(archive.name, config)
        assert (publish_dir / R.MODEL_NAME).read_bytes() == b"old-model", "应恢复为发布前版本"
        assert not (publish_dir / R.VERSION_FILE).exists(), "此前未发布的文件应移除"
        assert (archive / "rollback-record.json").exists(), "必须留回滚记录"


def test_cli_list_and_usage() -> None:
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        config = make_config(root)
        config_path = root / "release.config.json"
        config_path.write_text(
            json.dumps(
                {
                    "schema": R.SCHEMA,
                    "paths": {key: str(value) for key, value in config["paths"].items()},
                }
            ),
            encoding="utf-8",
        )
        assert R.main(["--config", str(config_path), "--list"]) == R.EXIT_OK
        assert R.main(["--config", str(root / "missing.json"), "--preflight-only"]) == R.EXIT_USAGE


def main() -> int:
    tests = [
        ("配置合并与占位符展开", test_config_load_and_expand),
        ("配置校验拦截项", test_config_validation),
        ("GLB 结构解析", test_describe_glb),
        ("按名通道索引（命中/缺失）", test_resolve_by_name_hit_and_miss),
        ("固定下标通道索引（命中/错位/稀疏/作用域）", test_resolve_by_index_hit_and_miss),
        ("固定下标解析器通道门禁", test_channel_gate_accepts_index_resolver),
        ("固定下标配置校验", test_index_config_validation),
        ("产物门禁通过与失败", test_gates_pass_and_failures),
        ("通道索引未确认门禁", test_channel_gate_blocks_pending),
        ("发布回滚恢复与移除", test_rollback_restores_and_removes),
        ("CLI 列表与用法错误", test_cli_list_and_usage),
    ]
    print("发布流水线自测")
    for name, func in tests:
        case(name, func)
    if FAILURES:
        print(f"\nTESTS FAILED {len(FAILURES)}/{len(tests)}")
        return 1
    print(f"\nTESTS PASSED {len(tests)}/{len(tests)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
