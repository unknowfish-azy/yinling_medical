# 远程服务器检查摘要

| 项目 | 内容 |
| --- | --- |
| 文档编号 | OPS-2026-12-06-001 |
| 检查日期 | 2026-12-06 |
| 检查执行人 | 运维/开发组（通过 `scripts/remote_ops.py` 与 paramiko 远程采集） |
| 数据来源 | 目标机实时命令输出（uptime/free/df/sar/ss/docker/firewalld 等），非估算 |
| 结论摘要 | 业务服务与资源状态健康；存在 **1 项高危**（操作系统已停止维护）、4 项中危、3 项低危 |

---

## 一、检查基本信息

| 项目 | 值 |
| --- | --- |
| 检查执行时间 | 2026-12-06 09:38:37 CST（采集持续约 3 分钟） |
| 目标服务器 IP | `47.110.73.0`（公网入口）；内网地址 `172.19.120.174/20`（eth0） |
| 主机标识 | `iZbp1bu5b5zt14rsxldl4oZ`（阿里云 ECS 命名规范） |
| 登录方式 | root + 私钥 `.deploy/id_ed25519`，`PasswordAuthentication no` |
| 操作系统 | CentOS Linux 7 (Core)，内核 `3.10.0-1160.119.1.el7.x86_64` |
| 运行时长 | 23 天 16 小时 38 分（自 2026-11-12 17:00 启动，期间无重启） |
| 检查范围 | ① 系统资源（CPU/内存/磁盘/网络）② 业务与系统服务状态 ③ 端口与防火墙 ④ 登录与审计日志 ⑤ 应用与容器运行状态 ⑥ 更新与漏洞面 |
| 未覆盖范围 | 未安装 OpenVAS/Nessus 等漏洞扫描器，未执行主机层 CVE 扫描；未做应用层渗透测试；带宽仅采样 1 秒与 7 天 sar 日均，未做 7×24 连续流量趋势 |

---

## 二、服务器基础状态摘要

### 2.1 CPU

| 项目 | 当前值 | 近 7 天日均（sar，%idle） |
| --- | --- | --- |
| 逻辑核数 | 2 | — |
| 负载（1/5/15 分钟） | 0.00 / 0.02 / 0.05 | — |
| 空闲率 | 98.25%（12-06 日均） | 11-29：97.66%；11-30：97.73%；12-01：97.95%；12-02：97.91%；12-03：97.84%；12-04：97.47%；12-05：97.86% |

趋势判定：**负载长期低于 0.05，CPU 无压力，7 天内无异常峰值。**

### 2.2 内存

| 项目 | 当前值 |
| --- | --- |
| 总内存 | 1,756 MB |
| 已用 | 898 MB（51.1%） |
| 可用（available） | 700 MB |
| 缓存（buff/cache） | 785 MB |
| Swap | 1,024 MB，已用 54 MB（5.3%） |

近 7 天 sar 内存日均（kbmemused 折算）：11-29 至 12-04 稳定在约 78,000–83,000 KB（约 4.6%–4.8% 变化区间），**12-05 起升至 118,620–124,198 KB（约 +45%）**，`%commit` 由 108% 升至 85% 区间波动（含超分提交口径）。当前无 OOM 事件、Swap 使用极低。

趋势判定：**内存水位 12-05 起抬升，需持续观察是否与业务量增长或新增容器有关；当前尚未触及告警阈值。**

### 2.3 磁盘空间

| 文件系统 | 容量 | 已用 | 可用 | 使用率 | inode 使用率 |
| --- | --- | --- | --- | --- | --- |
| `/dev/vda1`（ext4，挂载 `/`） | 40 G | 11 G | 27 G | **29%** | 6% |

目录占用：`/www` 2.9 G、`/var/lib/docker` 2.7 G、`/opt` 2.4 G、`/var/log` 110 M。
Docker 空间：镜像 1.143 G（3 个）、容器可写层 84.57 kB、本地卷 402.5 MB，**可回收空间 0 B**（无悬空镜像/未用卷）。

近 7 天磁盘 IO（sar，日均）：`%util` 5.5%–34.4%，`await` 7.6–150.5 ms；12-04 出现一次 IO 峰值（util 27.65%、await 1372 ms），随后回落。

趋势判定：**空间充裕；12-04 存在一次 IO 抖动，未造成服务中断，建议保留观察。**

### 2.4 网络带宽

| 项目 | 当前/日均 |
| --- | --- |
| 公网入口 | 47.110.73.0；内网 eth0 172.19.120.174/20 |
| 7 天 eth0 日均接收 | 11-29：0.12 kB/s；11-30：0.13；12-01：0.10；12-02：0.09；12-03：0.09；**12-04：2.78；12-05：8.32**；12-06：0.11 kB/s |
| 7 天 eth0 日均发送 | 0.11–0.74 kB/s |
| 连接数 | TCP 总计 93（established 2、closed 82、timewait 62），无 SYN 堆积 |

趋势判定：**12-04 至 12-05 接收流量较前期放大约 30–90 倍（绝对量仍很小），与业务发布/评测时间吻合；当前无带宽瓶颈。**

---

## 三、核心服务运行状态

### 3.1 容器化业务服务（Docker）

| 服务 | 镜像 | 状态 | 运行时长 | CPU | 内存 | 重启次数 | OOM |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `yinling-api` | eclipse-temurin:17-jre | Up | 23 小时（12-05 02:50 启动） | 0.25% | 437 MiB / 1.715 GiB（24.88%） | 0 | 否 |
| `yinling-mysql` | mysql:8.0 | Up (healthy) | 31 小时（12-04 19:02 启动） | 0.60% | 231.6 MiB / 1.715 GiB（13.19%） | 0 | 否 |
| `yinling-web` | nginx:1.27-alpine | Up | 23 小时（12-05 02:50 启动） | 0.00% | 4.85 MiB / 1.715 GiB（0.28%） | 0 | 否 |

### 3.2 系统服务

| 项目 | 结果 |
| --- | --- |
| 失败的 systemd 单元 | **0 个**（`systemctl list-units --state=failed` 为空） |
| 关键服务 | sshd、docker、containerd、firewalld、auditd、crond、chronyd、rsyslog、postfix、rpcbind、BT-Panel、bt、aegis、aliyun 均为 active running |

### 3.3 端口监听情况

| 端口 | 监听地址 | 进程 | 判定 |
| --- | --- | --- | --- |
| 22/tcp | `*`（双栈） | sshd | 正常（业务必需） |
| 80/tcp | `*`（双栈） | docker-proxy → yinling-web | 正常（Web 入口） |
| 25/tcp | 127.0.0.1 / ::1 | postfix | 本地邮件，可接受 |
| 111/tcp+udp | `*`（双栈） | rpcbind | **低危**：无 NFS 需求时建议关闭 |
| 18346/tcp | `*` | BT-Panel | **中危**：面板端口对公网开放，依赖防火墙与强口令 |

### 3.4 异常告警记录（近 24 小时）

| 时间 | 来源 | 内容 | 级别 |
| --- | --- | --- | --- |
| 12-06 07:48 | yinling-api | `HttpMediaTypeNotAcceptableException`（Accept 头不匹配触发异常处理器失败，WARN） | 低危 |
| 12-06 09:29 | yinling-api | `ShortTtsService` 短文本语音合成失败：`input ak cannot be null or empty`，已降级浏览器 TTS | 中危 |
| 12-06 01:37–01:38 | yinling-web | 健康检查 `GET /backend/actuator/health` → 200，首页 → 200 | 正常 |
| 12-04 至 12-05 | sshd（journal） | `monitor_read: unpermitted request 6` 等协议级噪声，未导致会话中断 | 低危 |

---

## 四、安全检查结果

### 4.1 漏洞扫描

| 项目 | 结果 |
| --- | --- |
| 主机漏洞扫描器 | **未安装**（无 OpenVAS/Nessus/nmap 脚本扫描记录） |
| 可用安全更新 | `yum check-update --security` 返回 0 条（当前无待装安全更新） |
| 系统生命周期 | **CentOS 7 已于 2024-06-30 结束维护**，内核 3.10 不再获得官方安全补丁 |
| 暴露面 | 防火墙放行 20/21/22/80/443/8888/18346/39000-40000/20731/37494/3306/8080，其中 20、21、3306、8080 当前无监听进程 |

### 4.2 防火墙规则有效性

| 项目 | 结果 |
| --- | --- |
| firewalld | active，zone=public，接口 eth0 |
| 放行服务 | dhcpv6-client、ssh |
| 放行端口 | 见 4.1；规则生效且与监听端口基本匹配，**但放行范围偏宽** |
| 无效放行 | 20/21（FTP）、3306（MySQL）、8080 无对应监听，属冗余暴露 |

### 4.3 登录日志异常

| 项目 | 结果 |
| --- | --- |
| `/var/log/secure` 中 `Failed password` 计数 | 0（日志已轮转，历史记录转入 btmp） |
| `btmp` 失败登录记录 | **76 条**（自 2026-12-01 03:48 起） |
| 高频来源 IP | `106.54.25.213`（多用户名枚举：gosanda/scrollne/shelton/xj3/user 等）、`64.62.197.177`、`111.231.171.239`、`124.223.181.153`、`106.12.74.119`、`81.70.28.243` |
| 历史爆破 | 11-26 来自 `111.1.238.122` 的 root 认证尝试超限（已被 sshd 拒绝） |
| 成功登录 | 最近一次 root 登录 2026-11-12 17:04，来源 `100.104.86.50`，无异常成功记录 |
| 防护措施 | **fail2ban 未安装**（`systemctl is-active` 返回 unknown） |

### 4.4 权限配置合规性

| 项目 | 结果 |
| --- | --- |
| SSH 认证 | `PasswordAuthentication no`（合规，仅密钥登录）；`PermitRootLogin yes`（**中危**，允许 root 直接登录） |
| `MaxAuthTries` | 6（生效值） |
| 应用目录 | `/opt/yinling` 与 `/opt/yinling/app` 为 `drwxr-xr-x root:root`（合规） |
| 应用包 | `app.jar` 70 MB（12-05 10:47），另有 8 个历史备份包合计约 570 MB，权限 `-rw-r--r--` |
| 审计 | auditd 运行中；日志保留策略未见异常 |

---

## 五、已发现问题与风险分级

| 编号 | 级别 | 问题 | 影响说明 |
| --- | --- | --- | --- |
| R-01 | **高危** | CentOS 7 已 EOL（2024-06-30），内核 3.10 无官方安全更新 | 新披露的系统级漏洞无法修补，长期暴露风险高 |
| R-02 | 中危 | 允许 root 直接 SSH 登录（`PermitRootLogin yes`） | 一旦私钥泄露即获得最高权限，缺少二级账号隔离 |
| R-03 | 中危 | 未安装 fail2ban，公网 SSH 已出现 76 条爆破记录与多 IP 枚举 | 暴力破解仅靠 sshd 自身限制，缺乏自动封禁 |
| R-04 | 中危 | 防火墙放行 3306、8080、20/21 等无监听端口 | 冗余暴露面，未来若误启服务将直接暴露 |
| R-05 | 中危 | 短文本 TTS 因 AK 缺失持续失败并降级 | 语音播报体验受损，且反映密钥配置不完整 |
| R-06 | 低危 | rpcbind（111）对公网监听 | 无 NFS 需求时易被用于反射放大探测 |
| R-07 | 低危 | `/opt/yinling/app` 保留 8 个历史 jar 备份（约 570 MB） | 占用磁盘、增加版本混淆风险 |
| R-08 | 低危 | 12-06 07:48 出现 `HttpMediaTypeNotAcceptableException` | 客户端 Accept 头不匹配时的告警，未影响主流程 |
| R-09 | 低危 | 内存水位自 12-05 起抬升约 45% | 尚未超阈值，需观察是否持续增长 |

---

## 六、整改建议与后续计划

| 优先级 | 对应问题 | 整改措施 | 建议完成时限 |
| --- | --- | --- | --- |
| P0 | R-01 | 制定迁移计划：升级至受支持系统（如 Alibaba Cloud Linux 3 / CentOS Stream 9），迁移前对当前系统做快照并关闭非必要公网入口 | 1 个月内出方案，3 个月内完成 |
| P1 | R-02 | 新增运维账号 + sudo，`PermitRootLogin` 改为 `prohibit-password` 或 `no`，保留密钥登录 | 2 周内 |
| P1 | R-03 | 安装并配置 fail2ban（sshd jail，封禁 1 小时），或将 SSH 端口限制到固定来源 | 2 周内 |
| P1 | R-05 | 在 KMS/配置中心补齐 TTS AK/SK，验证 `ShortTtsService` 成功后关闭浏览器 TTS 降级 | 1 周内 |
| P2 | R-04 | 移除 20/21/3306/8080/39000-40000 等无用放行；3306 仅允许内网 | 2 周内 |
| P2 | R-06 | 停止 rpcbind 或仅在 localhost 监听 | 1 周内 |
| P2 | R-09 | 加内存水位监控（>80% 告警），核对 12-05 起新增负载来源 | 1 周内 |
| P3 | R-07 | 仅保留最近 2 个 jar 备份，其余归档到对象存储 | 1 个月内 |
| P3 | R-08 | 在全局异常处理中兼容 Accept 头不匹配场景，消除 WARN 噪声 | 下次迭代 |

---

## 七、检查结论

**整体健康度评级：良好（B 级，可继续运行，需在限期内完成安全整改）**

判定依据：

1. **资源层面健康**：CPU 空闲率 97%–98%、磁盘 29%、无 OOM、无容器重启、无失败系统服务；
2. **业务层面健康**：三个核心容器（api/mysql/web）连续运行 23–31 小时，首页 HTTP 200，后端健康检查 `{"status":"UP"}`；
3. **安全层面存在短板**：操作系统 EOL 属高危，root 直登与缺少 fail2ban 放大了公网爆破风险，需在 2 周内完成 P0/P1 项整改；
4. **趋势层面需观察**：内存水位自 12-05 起抬升约 45%，磁盘在 12-04 出现一次 IO 抖动，均未见业务影响，建议纳入监控。

**复核建议**：完成 P1 整改后 7 天内复查 SSH 爆破封禁效果与内存水位；每季度复评操作系统迁移进度。

---

## 附录：本次检查执行的命令清单

```
date / uptime / nproc / cat /proc/loadavg / free -m / cat /proc/swaps
df -hT / df -i / ip -br addr / cat /proc/net/dev
ss -tlnp / ss -s / docker ps / docker stats --no-stream / docker inspect
systemctl list-units --state=failed / systemctl list-units --state=running
journalctl -p err -n 20 / last -n 15 / lastb -n 10 / grep Failed password /var/log/secure
sshd -T / grep PermitRootLogin,PasswordAuthentication /etc/ssh/sshd_config
firewall-cmd --list-all / iptables -S / systemctl is-active fail2ban
yum check-update --security / apt list --upgradable
sar -u / sar -r / sar -b / sar -n DEV（/var/log/sa/sa29..sa06）
du -sh /var/lib/docker /var/log /www /opt / docker system df
ls -ld /opt/yinling /opt/yinling/app / ls -lh /opt/yinling/app
docker logs --since 24h yinling-api / yinling-web / yinling-mysql
curl -s http://127.0.0.1/backend/actuator/health / curl -o /dev/null -w '%{http_code}' http://127.0.0.1/
crontab -l / ls /etc/cron.d / cat /etc/crontab
```
