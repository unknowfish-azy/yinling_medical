# 2026-12-04 发布执行报告（源码归档 + 前端上线）

> 报告编号：EXEC-20261204-02
> 执行时间：2026-12-04 16:00 — 16:18（Asia/Shanghai）
> 执行依据：上一轮核查结论中确认的后续方案
> 执行结论：**全部节点执行成功，验收通过**

---

## 一、执行概述

| 节点 | 内容 | 状态 |
| --- | --- | --- |
| 1 | 提交前安全审计 | 通过 |
| 2 | 源码提交并打版本标签 | 完成 |
| 3 | 生产前端 `dist` 备份与部署 | 完成 |
| 4 | 前后端与 AG 业务链路回归 | 通过 |
| 5 | 浏览器端页面验收 | 通过 |
| 6 | 最终状态采集与报告 | 完成 |

本次未重启后端容器，`yinling-api` 保持上一轮部署的运行状态；前端为静态资源原地替换，Nginx 无需重启。

---

## 二、节点执行明细

### 2.1 提交前安全审计

| 检查项 | 结果 |
| --- | --- |
| 暂存文件数 | 912（首次误暂存 7156，已重置后重新精确添加） |
| 敏感文件 | 未发现私钥、`.env`、真实密钥、服务器密码 |
| 排除目录 | `release/`、`.shots/`、`.trae/`、`.workbuddy/`、`yinling-medguard/`、`ylysh-web/dist-*`、各类 zip |
| 最大单文件 | 0.93 MB（`element-plus` 前端依赖） |
| 忽略规则补充 | `ylysh-web/.gitignore` 新增 `dist-*`，防止构建副本再次误入库 |

### 2.2 源码提交与打标

```text
commit 0496583
date   2026-12-04 16:13:39 +0800
msg    feat(release): 2026-12-04 AG 智能体升级与 P0/P1 修复
tag    release-2026.12.04-ag（附注含 jar SHA256 与服务器地址）
```

提交内容概要：

- AG 智能体核心链路：工作流、意图规划、证据链、缓存、推理校验
- P0 知识库扩充至 172 条、检索置信度提升、SSE `evidence`
- P1 依从率口径、缓存证据链、知识复核滚动加载
- 用药计划重复校验与安全视图、离线 SOS 幂等（V31）
- 前端源码、测试、文档与部署脚本

> 未执行 `git push`，提交与标签仅保存在本地仓库，等待人工确认后推送。

### 2.3 前端部署

| 项目 | 内容 |
| --- | --- |
| 本地来源 | `src/main/resources/static`（与 `ylysh-web/dist` 构建一致） |
| 文件数 | 132 |
| 大小 | 约 4.4 MB |
| 上传方式 | paramiko SFTP 至 `/opt/yinling/web/dist.new` |
| 备份 | `/opt/yinling/web/dist.bak-20261204-161426` |
| 替换方式 | 原地清空并复制内容，保留 bind mount 目录 inode，未重启 Nginx |
| 索引校验 | 本地 / 主机 / 容器内 `index.html` SHA256 完全一致：`7186e22e...1d6d92` |
| 新资源校验 | `/assets/AgentAssistant-aFN3hz3u.js` SHA256 一致，HTTP 200 |

部署日志：[frontend-deploy-20261204.log](file:///e:/ICT/Medical/.tmp/frontend-deploy-20261204.log)

### 2.4 部署后接口回归

| 验证项 | HTTP | 耗时 | 结果 |
| --- | --- | --- | --- |
| 首页 `/` | 200 | 0.001s | 返回新构建 `index.html` |
| 新前端资源 `/assets/AgentAssistant-aFN3hz3u.js` | 200 | 0.001s | 内容哈希一致 |
| `/backend/actuator/health` | 200 | 0.028s | `status=UP`，db/disk/ping 均 UP |
| `/backend/api/auth/login` | 200 | — | `wang` 登录成功，返回 token 与老人列表 |
| `/backend/api/agent/roles` | 200 | 0.008s | `code=0`，角色目录正常 |
| `/backend/api/agent/llm/status` | 200 | 0.007s | `enabled=true`，`qwen-plus` |
| `/backend/api/medication-plan/safety-view?elderId=1` | 200 | 0.263s | 新增安全视图接口正常返回 |
| `/backend/api/agent/chat` | 200 | 2.933s | `code=0`，工具数据 + 自检修正正常 |

### 2.5 浏览器端验收

| 验收项 | 结果 |
| --- | --- |
| 家属登录 | 通过：跳转 `/home`，显示“下午好，王女士（大女儿）” |
| 首页仪表盘 | 通过：今日剂次 7、已服 0、待处理 5 |
| Agent 页面 `/agent` | 通过：完整渲染，无空白屏 |
| 控制台错误 | 无错误或警告 |
| 智能体入口 | 通过：用药安全、依从复盘、沟通话术、今日简报 |
| 主动关怀内容 | 通过：风险分提醒与快捷操作按钮正常展示 |

---

## 三、执行过程异常记录

| 序号 | 异常 | 影响 | 处理 | 结果 |
| --- | --- | --- | --- | --- |
| 1 | `git add ylysh-web` 误将 `dist-run*` 等 6244 个构建副本加入暂存区 | 无生产影响 | `git reset` 重置，改为精确路径添加，并在 `ylysh-web/.gitignore` 增加 `dist-*` | 最终 912 个文件入库 |
| 2 | 回归脚本字符串格式化错误导致首次执行中断 | 无生产影响 | 修正命令拼接后重跑 | 全部回归通过 |
| 3 | 前端首次 curl 状态码模板未转义，输出字面量 | 无业务影响 | 重新执行正确的 curl 命令 | 首页 200、哈希一致 |

> 生产环境无异常告警，`yinling-api` 近 30 分钟 ERROR 计数为 0。

---

## 四、最终状态

```
yinling-web     Up 5 days
yinling-api     Up 23 minutes
yinling-mysql   Up 3 weeks (healthy)

app.jar SHA256        46e7405d642cd8a456dd89ae65ce5308ddfa9eb0ce3810e5ccac0b29d598afa5
dist/index.html SHA256 7186e22e56490ca16bd070d66e539278b48b415651785dbc17b6544e151d6d92
health                {"status":"UP"}
API ERROR 计数（30 分钟） 0
```

---

## 五、回滚方案

| 对象 | 回滚方式 |
| --- | --- |
| 前端 | `rm -rf /opt/yinling/web/dist/* && cp -a /opt/yinling/web/dist.bak-20261204-161426/. /opt/yinling/web/dist/` |
| 后端 | `cp -a /opt/yinling/app/app.jar.bak-20261204-154642 /opt/yinling/app/app.jar && docker restart yinling-api` |
| 源码 | `git revert 0496583` 或切回 `c7d0658` |

---

## 六、残余事项

1. 提交与标签尚未推送到远程仓库（atomgit），需人工确认后执行 `git push` 与 `git push origin release-2026.12.04-ag`。
2. 工作区仍有 21 项本地目录/压缩包未纳入版本库（`release/`、`.shots/`、发布材料、便携版 zip 等），属预期排除。
3. H1 用药生命周期、H2 方案分组仍为设计稿/草案，未实施、未上线。
4. `AGENT_LLM_REASONING_EFFORT` 未配置，推理模型通道代码已上线但未启用。
5. 浏览器可能缓存旧的 `index.html`，验收或演示前建议强制刷新；静态资源带内容哈希，不受影响。

---

## 七、结论

本次执行严格按已确认方案完成：源码完成安全审计并提交打标，最新前端构建已备份后上线，前后端接口、AG 业务链路与浏览器页面均验证通过。**执行成功，满足验收条件。**

**报告结束**