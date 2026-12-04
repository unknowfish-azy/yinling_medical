-- 沟通演练改为「数字人陪练」后，不再需要真人房间与消息表。
-- 两张表仅在本次开发中创建且无业务数据，这里直接回收，避免留下无引用的空表。
DROP TABLE IF EXISTS rehearsal_message;
DROP TABLE IF EXISTS rehearsal_room;
