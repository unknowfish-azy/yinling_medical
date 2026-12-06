# H2 方案分组迁移：预生产库只读验证报告

> 状态：**未执行（BLOCKED）**
> 日期：2026-12-04
> 迁移脚本：[upgrade_medication_regimen_draft.sql](file:///e:/ICT/Medical/sql/upgrade_medication_regimen_draft.sql)
> 规则说明：[h2-regimen-migration-draft-2026-12-04.md](file:///e:/ICT/Medical/docs/h2-regimen-migration-draft-2026-12-04.md)
> 验证工具：[validate_h2_regimen_readonly.py](file:///e:/ICT/Medical/scripts/tools/validate_h2_regimen_readonly.py)

---

## 一、验证范围

计划验证 `medication_plan` 在迁移脚本定义下的分组结果：

- 分组键：`elder_id + normalized_name + COALESCE(dosage,'') + units_per_dose`
- 聚合字段：`frequency`、`status`、`plan_count`、`active_count`、`disabled_count`、`deleted_count`、`start_date`
- 边界检查：空药名、空提醒时间、空剂量、空每次用量、异常状态、逻辑删除
- 重复检查：同一老人 + 同一归一化药名 + 同一提醒时间的活跃计划
- 对比方式：迁移脚本 SQL 表达式结果 vs Python 复刻 `DrugCatalog.normalize` 的预期结果

---

## 二、执行步骤

1. 读取迁移脚本并计算 SHA256。
2. 以只读事务连接预生产 MySQL。
3. 读取 `information_schema.columns`，确认 `medication_plan` 字段。
4. 按迁移脚本的 SQL 归一化表达式执行分组聚合。
5. 用 Python 复刻 `DrugCatalog.normalize` 与聚合规则，独立复算。
6. 逐组比对频次、状态、计数、药名、剂量。
7. 检查重复活跃槽位与边界异常值。
8. 输出 Markdown 报告。

---

## 三、执行结果

| 项目 | 结果 |
| --- | --- |
| 数据库连接 | 未建立 |
| 读取 `medication_plan` | 0 行（未执行） |
| SQL 分组数 | 未计算 |
| Python 复算分组数 | 未计算 |
| 匹配成功项 | 未计算 |
| 异常差异项 | 未计算 |
| 重复活跃槽位 | 未检查 |
| 边界异常值 | 未检查 |
| 是否修改数据 | 否，未执行任何 SQL |

---

## 四、阻塞原因

1. **数据源类型与任务描述不一致**
   - 项目 `pom.xml` 只有 MySQL 驱动，没有 H2 依赖。
   - `application-prod.yml` 与 `docs/release/multi-env-deployment.md` 显示 staging 使用 MySQL `ylysh_db_staging`，不是 H2 数据库。
   - 当前迁移脚本是 MySQL 方言，不能直接在 H2 上原样执行。

2. **缺少预生产只读凭据**
   - `Medical/scripts/env.staging` 不存在。
   - `DB_HOST/DB_PORT/DB_NAME/DB_USERNAME/DB_PASSWORD` 环境变量均未设置。
   - 本机 3306 端口存在 MySQL，但无可用凭据，无法确认其为预生产库。

3. **未执行任何数据库操作**
   - 为满足“只读、不修改预生产数据”的要求，未尝试猜测密码，也未执行任何迁移或写入。

---

## 五、已完成的准备工作

验证工具已实现并通过 `--self-test`：

```bash
cd e:\ICT\Medical
python scripts\tools\validate_h2_regimen_readonly.py --self-test
# 输出：SELF_TEST_OK
```

工具内置的安全约束：

- 连接后执行 `SET SESSION TRANSACTION READ ONLY`
- 执行 `START TRANSACTION READ ONLY`
- 仅使用 `SHOW` / `SELECT` / `SET SESSION`
- 不执行 `INSERT` / `UPDATE` / `DELETE` / DDL
- 拒绝包含 `change-me`、`replace-with` 的占位符配置

---

## 六、下一步

请在 `e:\ICT\Medical\scripts\env.staging` 中填入预生产 MySQL 的**只读账号**，文件已被 `.gitignore` 忽略：

```ini
DB_HOST=<预生产主机>
DB_PORT=3306
DB_NAME=ylysh_db_staging
DB_USERNAME=<只读账号>
DB_PASSWORD=<密码>
DB_PARAMS=useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=true
```

然后执行：

```bash
cd e:\ICT\Medical
python scripts\tools\validate_h2_regimen_readonly.py --env-file scripts/env.staging
```

工具会输出：

- `docs/h2-preprod-readonly-validation-2026-12-04.md`
- 分组总数、差异项、重复槽位、边界异常数量

---

## 七、结论

本次未获得预生产库只读访问方式，因此无法产出“预生产实际执行结果”的匹配/差异数据。当前报告仅记录验证范围、执行步骤、阻塞原因和可复用的只读验证工具；在凭据就绪前，不应将本报告视为迁移验证通过。