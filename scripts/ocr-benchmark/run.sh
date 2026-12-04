#!/usr/bin/env bash
# 照片核验评测：文本层必跑，图像层有真实照片才跑
# 用法：bash scripts/ocr-benchmark/run.sh
set -e

cd "$(dirname "$0")/../.."

MVN="./.deploy/tools/apache-maven-3.9.9/bin/mvn"
if [ ! -x "$MVN" ]; then
  MVN="mvn"
fi

echo "[1/3] 校验文本层评测集与代码是否一致（重新生成，diff 应无变化）"
python scripts/ocr-benchmark/build_set.py
git diff --stat -- src/main/resources/evaluation/ocr-verify-set.json || true

echo "[2/3] 文本层回归（100 例标注）"
"$MVN" -o -Dtest=OcrVerifyBenchmarkTest test 2>&1 | tr -d '\000' | grep -aE "\[OCR-CASE\]|Tests run:|FAIL"

echo "[3/3] 图像层评测（真实照片 -> OCR -> 判定）"
if [ -f scripts/ocr-benchmark/image-ocr-results.json ]; then
  "$MVN" -o -Dtest=OcrImageLayerBenchmarkTest test 2>&1 | tr -d '\000' | grep -aE "\[OCR-IMAGE\]|Tests run:|FAIL"
else
  python scripts/ocr-benchmark/image-layer.py
  if [ -f scripts/ocr-benchmark/image-ocr-results.json ]; then
    "$MVN" -o -Dtest=OcrImageLayerBenchmarkTest test 2>&1 | tr -d '\000' | grep -aE "\[OCR-IMAGE\]|Tests run:|FAIL"
  else
    echo "SKIP 图像层：还没有真实照片（或没有 OCR 引擎），本轮只出文本层指标。"
  fi
fi
