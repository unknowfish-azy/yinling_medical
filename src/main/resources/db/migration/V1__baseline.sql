/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `agent_alert` (
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `elder_id` bigint(20) NOT NULL,
  `elder_name` varchar(50) NOT NULL,
  `risk_score` int(11) NOT NULL,
  `risk_level` varchar(16) NOT NULL,
  `factors` varchar(500) DEFAULT NULL,
  `suggestion` varchar(500) DEFAULT NULL,
  `status` tinyint(4) NOT NULL DEFAULT '0',
  `work_order_id` bigint(20) DEFAULT NULL,
  `scan_date` date NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `handled_at` datetime DEFAULT NULL,
  `handled_by` bigint(20) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_alert_elder_date` (`elder_id`,`scan_date`),
  KEY `idx_alert_status` (`status`)
) ENGINE=InnoDB AUTO_INCREMENT=3 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `audit_log` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `user_id` bigint(20) unsigned DEFAULT NULL COMMENT '操作人ID',
  `username` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '操作人账号/姓名',
  `role` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '操作人角色：family/elder/community',
  `action` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '操作动作，如 record.photo.view',
  `target_type` varchar(32) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '对象类型，如 voice_record',
  `target_id` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '对象ID',
  `elder_id` bigint(20) unsigned DEFAULT NULL COMMENT '关联老人ID：用于家属行级数据隔离',
  `detail` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '操作详情',
  `ip` varchar(45) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '请求来源 IP',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '记录时间',
  PRIMARY KEY (`id`),
  KEY `idx_action_time` (`action`,`create_time`),
  KEY `idx_user_time` (`user_id`,`create_time`),
  KEY `idx_elder_time` (`elder_id`,`create_time`)
) ENGINE=InnoDB AUTO_INCREMENT=61 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='安全审计日志表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `community_user` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `username` varchar(50) COLLATE utf8mb4_general_ci NOT NULL COMMENT '登录账号',
  `password` varchar(100) COLLATE utf8mb4_general_ci NOT NULL COMMENT 'BCrypt 密码散列',
  `real_name` varchar(50) COLLATE utf8mb4_general_ci NOT NULL COMMENT '真实姓名',
  `role` varchar(20) COLLATE utf8mb4_general_ci NOT NULL COMMENT '角色：grid-网格员，doctor-社区医生',
  `community` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '所属社区',
  `phone` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '联系电话',
  `status` tinyint(4) NOT NULL DEFAULT '1' COMMENT '状态：0-停用，1-启用',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `deleted` tinyint(4) NOT NULL DEFAULT '0' COMMENT '逻辑删除：0-未删除，1-已删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_community_username` (`username`),
  KEY `idx_role` (`role`)
) ENGINE=InnoDB AUTO_INCREMENT=3 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='社区工作人员表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `community_work_order` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `order_no` varchar(32) COLLATE utf8mb4_general_ci NOT NULL COMMENT '工单号，如 WO202611100001',
  `elder_id` bigint(20) unsigned DEFAULT NULL COMMENT '老人ID',
  `elder_name` varchar(50) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '老人姓名（冗余，便于列表展示）',
  `elder_phone` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '老人联系电话',
  `source` varchar(20) COLLATE utf8mb4_general_ci NOT NULL COMMENT '来源：sos-呼救，missed-漏服，heart-心率异常，device-设备异常，manual-手动创建',
  `title` varchar(128) COLLATE utf8mb4_general_ci NOT NULL COMMENT '工单标题',
  `content` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '事件详情',
  `risk_level` varchar(10) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'medium' COMMENT '风险等级：high/medium/low',
  `assignee_id` bigint(20) unsigned DEFAULT NULL COMMENT '处理人ID（community_user.id）',
  `assignee_name` varchar(50) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '处理人姓名',
  `assignee_role` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '处理人角色：grid/doctor',
  `status` tinyint(4) NOT NULL DEFAULT '0' COMMENT '状态：0-待接单，1-处理中，2-已完成，3-已超时',
  `sla_minutes` int(11) NOT NULL DEFAULT '60' COMMENT 'SLA 时限（分钟）',
  `deadline` datetime DEFAULT NULL COMMENT 'SLA 截止时间',
  `accept_time` datetime DEFAULT NULL COMMENT '接单时间',
  `finish_time` datetime DEFAULT NULL COMMENT '完成时间',
  `finish_remark` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '处理结果备注',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_no` (`order_no`),
  KEY `idx_status_deadline` (`status`,`deadline`),
  KEY `idx_assignee_status` (`assignee_id`,`status`),
  KEY `idx_elder` (`elder_id`)
) ENGINE=InnoDB AUTO_INCREMENT=69 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='社区协同工单表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `elder` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT,
  `name` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `age` int(11) DEFAULT NULL,
  `phone` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `community` varchar(50) COLLATE utf8mb4_general_ci NOT NULL DEFAULT '朝阳社区',
  `home_lng` decimal(10,6) DEFAULT NULL COMMENT '家庭住址经度（GCJ-02）',
  `home_lat` decimal(10,6) DEFAULT NULL COMMENT '家庭住址纬度（GCJ-02）',
  `home_address` varchar(128) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '家庭住址文字描述',
  `username` varchar(50) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '老人端登录账号',
  `password` varchar(100) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '老人端登录密码（BCrypt 散列）',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` tinyint(4) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_elder_username` (`username`),
  KEY `idx_elder_community` (`community`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='老人信息表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `elder_geofence` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `elder_id` bigint(20) unsigned NOT NULL COMMENT '老人ID',
  `name` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '围栏名称，如「日常活动范围」',
  `center_lng` decimal(10,6) NOT NULL COMMENT '围栏中心经度',
  `center_lat` decimal(10,6) NOT NULL COMMENT '围栏中心纬度',
  `radius` int(11) NOT NULL DEFAULT '800' COMMENT '围栏半径（米）',
  `enabled` tinyint(4) NOT NULL DEFAULT '1' COMMENT '是否启用：0-否，1-是',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_elder` (`elder_id`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='老人电子围栏表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `elder_location_point` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `elder_id` bigint(20) unsigned NOT NULL COMMENT '老人ID',
  `device_sn` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '来源设备序列号',
  `lng` decimal(10,6) NOT NULL COMMENT '经度（GCJ-02）',
  `lat` decimal(10,6) NOT NULL COMMENT '纬度（GCJ-02）',
  `accuracy` int(11) DEFAULT NULL COMMENT '定位精度（米）',
  `speed` decimal(6,2) DEFAULT NULL COMMENT '速度（米/秒）',
  `source` varchar(16) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'gps' COMMENT '定位来源：gps/wifi/lbs/manual',
  `address` varchar(128) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '地址描述（逆地理编码或设备上报）',
  `battery` int(11) DEFAULT NULL COMMENT '上报时设备电量',
  `record_time` datetime NOT NULL COMMENT '定位时间',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '入库时间',
  PRIMARY KEY (`id`),
  KEY `idx_elder_time` (`elder_id`,`record_time`),
  KEY `idx_device_time` (`device_sn`,`record_time`)
) ENGINE=InnoDB AUTO_INCREMENT=1943 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='老人定位点流水表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `elder_location_setting` (
  `elder_id` bigint(20) unsigned NOT NULL COMMENT '老人ID（主键）',
  `enabled` tinyint(4) NOT NULL DEFAULT '1' COMMENT '是否允许定位上报：0-否，1-是',
  `retain_days` int(11) NOT NULL DEFAULT '30' COMMENT '定位点保留天数',
  `consent_by` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '授权人（家属/老人本人）',
  `consent_time` datetime DEFAULT NULL COMMENT '授权时间',
  `update_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`elder_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='老人定位隐私设置表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `emergency_event` (
  `id` int(11) NOT NULL AUTO_INCREMENT,
  `elder_id` bigint(20) DEFAULT NULL COMMENT '老人ID（历史数据可为空）',
  `elderly_name` varchar(50) DEFAULT NULL COMMENT '老人姓名',
  `event_type` varchar(64) DEFAULT 'SOS' COMMENT '事件类型',
  `status` tinyint(4) DEFAULT '0' COMMENT '处理状态',
  `create_time` datetime DEFAULT CURRENT_TIMESTAMP COMMENT '触发时间',
  `handle_time` datetime DEFAULT NULL COMMENT '处理时间',
  `handle_by` varchar(50) DEFAULT NULL COMMENT '处理人家属称呼',
  `handle_remark` varchar(255) DEFAULT NULL COMMENT '处理备注',
  `notify_level` tinyint(4) DEFAULT '1' COMMENT '通知级别：1-已通知家属，2-已升级第二联系人',
  `ack_time` datetime DEFAULT NULL COMMENT '家属已读时间',
  `ack_by` varchar(50) DEFAULT NULL COMMENT '点击我已知晓的家属称呼',
  `escalate_time` datetime DEFAULT NULL COMMENT '升级时间',
  `second_contact` varchar(64) DEFAULT NULL COMMENT '第二联系人',
  PRIMARY KEY (`id`),
  KEY `idx_elder_id` (`elder_id`)
) ENGINE=InnoDB AUTO_INCREMENT=57 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='紧急呼救事件记录';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `family_elder` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT,
  `user_id` bigint(20) unsigned NOT NULL,
  `elder_id` bigint(20) unsigned NOT NULL,
  `relation` varchar(20) COLLATE utf8mb4_general_ci DEFAULT '家属',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_elder` (`user_id`,`elder_id`),
  KEY `idx_elder` (`elder_id`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='家属与老人绑定关系表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `family_user` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT,
  `username` varchar(50) COLLATE utf8mb4_general_ci NOT NULL,
  `password` varchar(100) COLLATE utf8mb4_general_ci NOT NULL,
  `nickname` varchar(50) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `phone` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted` tinyint(4) NOT NULL DEFAULT '0',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_username` (`username`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='家属账号表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `iot_device` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `device_sn` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '设备序列号',
  `elder_id` bigint(20) unsigned DEFAULT NULL COMMENT '绑定老人ID',
  `device_type` varchar(20) COLLATE utf8mb4_general_ci NOT NULL COMMENT '设备类型：box-智能药盒，band-智能手环',
  `device_name` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '设备名称',
  `model` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '型号',
  `status` tinyint(4) NOT NULL DEFAULT '1' COMMENT '在线状态：0-离线，1-在线',
  `battery` int(11) DEFAULT '100' COMMENT '电量百分比',
  `firmware` varchar(32) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '固件版本',
  `device_secret` varchar(128) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '设备密钥：用于上报签名',
  `last_seen` datetime DEFAULT NULL COMMENT '最近一次上报时间',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_device_sn` (`device_sn`),
  KEY `idx_elder` (`elder_id`)
) ENGINE=InnoDB AUTO_INCREMENT=7 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='IoT 设备表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `iot_event` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `device_sn` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '设备序列号',
  `elder_id` bigint(20) unsigned DEFAULT NULL COMMENT '老人ID',
  `event_type` varchar(20) COLLATE utf8mb4_general_ci NOT NULL COMMENT '事件类型：box_open-开盒，heart_rate-心率，temp-体温，fall-跌倒，sos-呼救，offline-离线',
  `value_int` int(11) DEFAULT NULL COMMENT '数值型指标（心率/体温等）',
  `value_text` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '文本说明',
  `level` varchar(10) COLLATE utf8mb4_general_ci NOT NULL DEFAULT 'normal' COMMENT '事件级别：normal/warning/danger',
  `handled` tinyint(4) NOT NULL DEFAULT '0' COMMENT '是否已联动处理：0-否，1-是',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '上报时间',
  PRIMARY KEY (`id`),
  KEY `idx_device_time` (`device_sn`,`create_time`),
  KEY `idx_elder_type` (`elder_id`,`event_type`)
) ENGINE=InnoDB AUTO_INCREMENT=13 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='IoT 设备事件流水表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `iot_report_nonce` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `device_sn` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '设备序列号',
  `nonce` varchar(64) COLLATE utf8mb4_general_ci NOT NULL COMMENT '上报随机数',
  `create_time` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '登记时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_device_nonce` (`device_sn`,`nonce`),
  KEY `idx_create_time` (`create_time`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='IoT 上报 nonce 幂等表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `medication_plan` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `elder_id` bigint(20) unsigned NOT NULL COMMENT '老人ID（关联老人表，当前阶段仅存ID）',
  `medicine_name` varchar(128) COLLATE utf8mb4_general_ci NOT NULL COMMENT '药品名称',
  `dosage` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '单次剂量，如 1片 / 5ml',
  `remind_time` time NOT NULL COMMENT '每日提醒时间，如 08:00:00',
  `status` tinyint(4) NOT NULL DEFAULT '1' COMMENT '状态：0-停用，1-启用',
  `last_remind_date` date DEFAULT NULL COMMENT '最近一次提醒日期，用于每日重复提醒去重',
  `remark` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '备注（用药禁忌、医嘱等）',
  `stock_quantity` int(11) DEFAULT NULL COMMENT '剩余库存（按最小单位计）',
  `units_per_dose` int(11) NOT NULL DEFAULT '1' COMMENT '每次用量（最小单位）',
  `deleted` tinyint(4) NOT NULL DEFAULT '0' COMMENT '逻辑删除：0-未删除，1-已删除',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  PRIMARY KEY (`id`),
  KEY `idx_elder_status` (`elder_id`,`status`),
  KEY `idx_remind_time` (`remind_time`)
) ENGINE=InnoDB AUTO_INCREMENT=11 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='用药计划表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `notify_log` (
  `id` bigint(20) NOT NULL AUTO_INCREMENT,
  `user_id` bigint(20) NOT NULL,
  `channel` varchar(32) NOT NULL COMMENT 'feishu / sms',
  `biz_key` varchar(128) NOT NULL COMMENT '业务唯一键，如 sos:12、missed:88',
  `title` varchar(128) DEFAULT NULL,
  `content` varchar(1000) DEFAULT NULL,
  `status` tinyint(4) NOT NULL DEFAULT '2' COMMENT '0-失败待重试 1-已送达 2-模拟/跳过 3-免打扰待聚合',
  `reason` varchar(255) DEFAULT NULL,
  `created_at` datetime DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_notify_dedupe` (`biz_key`,`channel`,`user_id`),
  KEY `idx_notify_user` (`user_id`,`id`)
) ENGINE=InnoDB AUTO_INCREMENT=9 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='通知发送日志';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `notify_preference` (
  `user_id` bigint(20) NOT NULL COMMENT '家属账号ID，对应 family_user.id',
  `channels` varchar(64) NOT NULL DEFAULT '' COMMENT '启用通道，逗号分隔：feishu,sms',
  `feishu_webhook` varchar(255) DEFAULT NULL COMMENT '飞书群机器人 Webhook',
  `phone` varchar(32) DEFAULT NULL COMMENT '接收短信的手机号',
  `quiet_start` varchar(5) DEFAULT '22:00' COMMENT '免打扰开始 HH:mm',
  `quiet_end` varchar(5) DEFAULT '07:00' COMMENT '免打扰结束 HH:mm',
  `min_severity` varchar(16) NOT NULL DEFAULT 'warning' COMMENT '最低推送级别 info/warning/critical',
  `updated_at` datetime DEFAULT NULL,
  PRIMARY KEY (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='家属通知偏好';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
 SET character_set_client = utf8mb4 ;
CREATE TABLE `voice_report` (
  `id` bigint(20) unsigned NOT NULL AUTO_INCREMENT COMMENT '主键',
  `elder_id` bigint(20) unsigned NOT NULL COMMENT '老人ID',
  `plan_id` bigint(20) unsigned DEFAULT NULL COMMENT '关联的用药计划ID（可为空）',
  `device_sn` varchar(64) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '上报设备编号（Atlas 开发板 SN）',
  `audio_path` varchar(500) COLLATE utf8mb4_general_ci NOT NULL COMMENT '音频存储路径 / OBS URL',
  `audio_duration` int(11) DEFAULT NULL COMMENT '音频时长（毫秒）',
  `asr_text` text COLLATE utf8mb4_general_ci COMMENT 'ASR 语音识别文本',
  `moderation_result` tinyint(4) DEFAULT NULL COMMENT '内容审核结论：0-通过，1-疑似，2-违规，3-审核失败',
  `moderation_label` varchar(128) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '内容审核命中标签，如 normal/politics/abuse',
  `status` tinyint(4) NOT NULL DEFAULT '0' COMMENT '处理状态：0-待确认 1-转写中 2-审核中 3-已确认 4-失败 5-需关注 6-疑似漏服 7-严重漏服 8-已跳过',
  `error_msg` varchar(255) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '失败原因',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
  `photo_path` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '服药照片路径',
  `evidence_type` varchar(16) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '取证方式：voice/photo/both',
  `photo_verify_status` varchar(20) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '照片核验结论：matched/mismatch/uncertain/unreadable/degraded/unverified',
  `photo_verify_confidence` int(11) DEFAULT NULL COMMENT '核验置信度 0-100',
  `photo_verify_detail` varchar(500) COLLATE utf8mb4_general_ci DEFAULT NULL COMMENT '核验说明：识别药名、剂量比对与处理建议',
  `photo_verify_time` datetime DEFAULT NULL COMMENT '核验时间',
  PRIMARY KEY (`id`),
  KEY `idx_elder_created` (`elder_id`,`created_at`),
  KEY `idx_plan_id` (`plan_id`),
  KEY `idx_status` (`status`)
) ENGINE=InnoDB AUTO_INCREMENT=1052 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='语音上报记录表';
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

