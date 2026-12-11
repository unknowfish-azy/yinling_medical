# 多远程同步记录：2026-12-11（release-2026.12.11-rag-p2.0）

- 执行时间：2026-12-11 21:0x
- 执行人：后端开发（自动化执行）｜复核：待安全复核签署
- 计划依据：[rag-p2.0-n2b-repo-sync-plan.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n2b-repo-sync-plan.md)
- 结论：**三端一致，同步成功**；HEAD 未变，未产生新提交，未使用 force

## 一、同步内容

| 项 | 值 |
|---|---|
| 源提交 | `2bcf8c283f08f9873f5d8e8ad200a2eafe0a7780` |
| Tree | `929baadf7039671ed8a3ae5e8341373979cd2f27` |
| 标签对象 | `55fd583c0ad78a1a541381f1208376708302d38a` |
| 标签解引用 | `2bcf8c2` |

## 二、执行前基线

| 端 | main | 标签情况 |
|---|---|---|
| origin | `2bcf8c2` | 3 个（含本次新标签） |
| github | `b1c67f9`（落后 5 提交） | 仅 `release-2026.12.04-ag` |
| ssh-server | `2aba9f1`（落后 6 提交） | `12.04-ag`、`12.09-v1.2` |

快进判定：两端 `merge-base --is-ancestor` 退出码均为 0，确认可快进。

## 三、执行命令与结果

| 步骤 | 命令 | 结果 |
|---|---|---|
| S4 | `git push --dry-run github main` | `b1c67f9..2bcf8c2`，退出码 0 |
| S4 | `git push --dry-run ssh-server main` | `2aba9f1..2bcf8c2`，退出码 0 |
| S5 | `git push --atomic github main release-2026.12.09-v1.2 release-2026.12.11-rag-p2.0` | 成功，2 个新标签 |
| S7 | `git push --atomic ssh-server main release-2026.12.11-rag-p2.0` | **失败**：服务端不支持 `--atomic`（见异常 E7） |
| S7' | `git push ssh-server main` | `2aba9f1..2bcf8c2`，退出码 0 |
| S7'' | `git push ssh-server release-2026.12.11-rag-p2.0` | `[new tag]`，退出码 0 |

## 四、异常与处置

| 编号 | 现象 | 原因 | 处置 | 是否影响结果 |
|---|---|---|---|---|
| E7 | `fatal: the receiving end does not support --atomic push` | SSH 自建裸库的 git 版本较老，不支持原子推送协议 | 按预案改为分步推送（先 `main` 后标签），两次均成功；远程在失败时未被修改 | 无影响，最终一致 |

## 五、同步后校验（S9）

| 端 | main | 标签对象 | 解引用 | 判定 |
|---|---|---|---|---|
| origin | `2bcf8c2` | `55fd583` | `2bcf8c2` | OK |
| github | `2bcf8c2` | `55fd583` | `2bcf8c2` | OK |
| ssh-server | `2bcf8c2` | `55fd583` | `2bcf8c2` | OK |

既有标签核对：`release-2026.12.04-ag` = `4d39664`（三端一致）、`release-2026.12.09-v1.2` = `1409ef6`（三端一致）。

## 六、验收对照

| 项 | 结果 |
|---|---|
| V1 main 一致性 | 通过（三端 `2bcf8c2`） |
| V2 新标签一致性 | 通过（三端 `55fd583 → 2bcf8c2`） |
| V3 既有标签完整 | 通过（2 个既有标签两端齐全） |
| V4 本地完整性 | 通过（`git fsck` 仅有 dangling blob，属未引用对象，非错误） |
| V5 历史未改写 | 通过（HEAD 仍为 `2bcf8c2`，未产生新提交） |
| V6 可追溯 | 通过（本记录 + 基线文件 `.tmp/sync_base_*.txt`） |
| V7 无凭据残留 | 通过（未在命令/日志中出现令牌或密码） |

## 七、遗留与建议

1. SSH 裸库 git 版本较老，不支持 `--atomic`；建议运维评估升级，或在同步脚本中按端自动降级为分步推送。
2. 本记录文件与基线文件为工作区产物，**未提交**（同步窗口内不产生新提交）；如需入库，另起一次文档提交并同步三端。
3. 建议后续将同步步骤固化为 `scripts/ops/sync-remotes.ps1`，内建「原子能力探测 + 自动降级 + 三端对账」。