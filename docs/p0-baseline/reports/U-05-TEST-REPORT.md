# U-05 无障碍门禁 测试报告

- 执行日期：2026-12-06
- 范围：axe-core 接入、WCAG 2.1 A/AA 自动检测、CI/CD 门禁
- 结论：**通过**，当前检测页面 serious/critical 违规为 0

## 1. 实现摘要

| 改造点 | 实现 |
|---|---|
| 依赖 | `axe-core` 4.14.x（devDependency） |
| 检测脚本 | `ylysh-web/scripts/a11y-check.mjs` |
| 检测范围 | `/home`、`/records`、`/elderly` |
| 规则集 | `wcag2a / wcag2aa / wcag21a / wcag21aa` |
| 门禁标准 | `serious` 与 `critical` 违规必须为 0 |
| 报告 | `docs/p0-baseline/a11y-report.json` |
| CI | `.github/workflows/ci.yml` 新增 `a11y` 任务，构建后执行并上传报告 |
| 本地命令 | `npm run a11y:check` |

## 2. 本次修复的无障碍问题

| 页面 | 问题 | 修复 |
|---|---|---|
| 记录列表 | 成功态标签文字对比度 2.07:1 | 加深绿色文字至 `#1f6b23` |
| 记录列表 | 状态筛选、分页每页条数选择器无无障碍名称 | 运行时为 Element Plus 内部 input 补充 `aria-label` |
| 老人确认页 | 多处青色文字/按钮对比度 3.1–3.7:1 | 主色调整为 `#0f766e`，辅助文字调整为 `#5f6b76` |
| 老人确认页 | 一键打卡按钮 `aria-label` 与可见文本不一致 | 移除冲突的 `aria-label`，使用可见文本作为名称 |
| 老人确认页 | 位置提示文字对比度 3.18:1 | 调整为 `#5f6b76` |

## 3. 验证结果

命令：`npm run build && npm run a11y:check`

| 页面 | 违规总数 | serious/critical |
|---|---|---|
| family-home | 0 | 0 |
| family-records | 0 | 0 |
| elder-confirm | 0 | 0 |

门禁结果：**PASS**，报告已生成 `docs/p0-baseline/a11y-report.json`。

前端回归：`npm test` → **29 个测试文件、214 个用例全部通过**。

## 4. 未覆盖项

1. 本次自动检测覆盖 3 个核心页面，未覆盖管理端、社区端全部页面。
2. 屏幕阅读器人工验收（NVDA / TalkBack）尚未执行。
3. 320px 窄屏与 200% 浏览器缩放的人工走查尚未执行。
4. CI 中的浏览器安装与门禁任务需在远端流水线首次运行后确认耗时与稳定性。