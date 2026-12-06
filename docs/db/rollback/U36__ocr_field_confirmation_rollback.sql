-- U34 回滚：M-02 OCR 字段确认与药品标准化
-- 仅回滚本次新增的两张表，不触碰 V33 用药事实事件与历史业务数据。
-- 执行前提：已确认没有依赖 ocr_recognition / ocr_field_confirmation 的在线业务，
-- 且已完成数据导出备份。Flyway 社区版不支持 undo，需在维护窗口手工执行。

DROP TABLE IF EXISTS ocr_field_confirmation;
DROP TABLE IF EXISTS ocr_recognition;