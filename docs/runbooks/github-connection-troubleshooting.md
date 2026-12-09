# GitHub 连接失败专项排查操作手册

| 项 | 内容 |
| --- | --- |
| 文档编号 | RUNBOOK-GH-CONN-001 |
| 版本 | v1.0 |
| 编制日期 | 2026-12-09 |
| 适用平台 | Windows / macOS / Linux |
| 适用场景 | Git 克隆、推送、拉取失败，SSH/HTTPS 认证失败，GitHub 域名不可达 |
| 关联实例 | 2026-12-09 GitHub 推送 `Recv failure: Connection was reset`（直连被重置，代理可用） |

> 使用方式：按第 2 章顺序逐层排查，每层均给出「命令 → 预期正常输出 → 异常判定标准」。命中异常即进入第 3 章对应根因处理。

---

## 1. 故障现象明细

### 1.1 终端原始报错信息（收集清单）

排查前必须原样留存以下命令的完整输出（含命令本身），禁止转述：

| 收集项 | 命令 | 需记录内容 |
| --- | --- | --- |
| 复现命令 | 实际执行的 `git clone` / `git push` / `git pull` / `git ls-remote` | 完整命令行 |
| HTTPS 报错 | `git -c core.sshCommand= ls-remote https://github.com/<owner>/<repo>.git` | 全部 stderr |
| SSH 报错 | `ssh -vT git@github.com` | 全部调试输出 |
| 连通性 | `curl -Iv https://github.com` 或 `curl -I https://github.com` | HTTP 状态行、TLS 握手、错误 |
| 域名解析 | `nslookup github.com` / `dig github.com` | 解析结果或报错 |

常见原始报错模板（用于快速归类）：

```text
# 连接被重置（本次实例）
fatal: unable to access 'https://github.com/...': Recv failure: Connection was reset

# 超时
fatal: unable to access 'https://github.com/...': Failed to connect to github.com port 443: Connection timed out

# DNS 解析失败
Could not resolve host: github.com
fatal: unable to access '...': Could not resolve host: github.com

# 认证失败
git@github.com: Permission denied (publickey).
fatal: Could not read from remote repository.

# 证书错误
SSL certificate problem: self signed certificate in certificate chain
fatal: unable to access '...': OpenSSL SSL_connect: SSL_ERROR_SYSCALL
```

### 1.2 可稳定复现的操作步骤

记录并复现以下最小步骤，确认「稳定复现」而非偶发：

1. 清理上下文后重试同一命令 3 次：`git ls-remote https://github.com/<owner>/<repo>.git`。
2. 切换协议复现：HTTPS 失败则试 `git ls-remote git@github.com:<owner>/<repo>.git`；SSH 失败则试 HTTPS。
3. 切换网络复现：接入手机热点，重复步骤 1。
4. 切换设备复现：另一台终端执行步骤 1。

判定：3 次中 ≥2 次失败视为稳定复现；仅 1 次失败视为偶发，需先排查抖动。

### 1.3 时间频率统计

| 统计维度 | 记录字段 |
| --- | --- |
| 首次发生时间 | 精确到分钟（含时区） |
| 最近发生时间 | 精确到分钟 |
| 发生频次 | 次/小时、次/天，或「持续不可用」 |
| 持续时长 | 单次失败持续多久，是否自愈 |
| 时间规律 | 是否与定时任务、代理重启、网络高峰重合 |

### 1.4 影响范围界定（细分场景）

| 场景 | 判定特征 | 影响面 |
| --- | --- | --- |
| A. 仅 Git 克隆/推送失败，网页可开 | `curl -I https://github.com` 返回 200，但 git 失败 | 多为 Git 代理/配置/密钥问题 |
| B. 仅代码推送失败，克隆正常 | `git clone` 成功，`git push` 失败 | 多为认证、权限、钩子或出口限制 |
| C. 完全无法访问 GitHub 域名 | `ping`/`curl`/`git` 全部失败 | 网络层/DNS/防火墙/运营商问题 |
| D. 仅 SSH 失败，HTTPS 正常 | `ssh -T git@github.com` 失败，HTTPS 成功 | SSH 密钥/22 端口问题 |
| E. 仅 HTTPS 失败，SSH 正常 | HTTPS 失败，`ssh -T` 成功 | 443/证书/代理问题 |
| F. GitHub 服务侧故障 | 本地全部正常但 `https://www.githubstatus.com` 显示异常 | 等待官方恢复 |

---

## 2. 分层排查流程

### 2.1 网络层检测模块

#### 2.1.1 本地网络连通性检测

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| Windows | `Test-Connection github.com -Count 4` | 4 次 Reply，0% 丢失 | 100% 丢失或请求超时 |
| macOS | `ping -c 4 github.com` | 4 packets transmitted, 4 received | 4 sent, 0 received |
| Linux | `ping -c 4 github.com` | 同上 | 同上 |
| 通用 | `curl -I -m 10 https://github.com` | `HTTP/2 200` 或 `HTTP/1.1 301/200` | 超时或非 2xx/3xx |

#### 2.1.2 GitHub 域名 DNS 解析结果查询

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| Windows | `Resolve-DnsName github.com` | 解析到 `140.82.x.x` / `20.205.x.x` 等公网地址 | `NXDOMAIN`、`0.0.0.0`、`127.0.0.1` |
| macOS/Linux | `dig github.com +short` 或 `nslookup github.com` | 同上 | 无记录或解析为内网/回环地址 |

处理：若解析异常，刷新 DNS 缓存（Windows `ipconfig /flushdns`；macOS `sudo dscacheutil -flushcache && sudo killall -HUP mDNSResponder`；Linux `sudo systemd-resolve --flush-caches`）。

#### 2.1.3 本地防火墙规则校验

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| Windows | `netsh advfirewall show allprofiles state`；`Get-NetFirewallRule -Enabled True \| Where-Object { $_.DisplayName -match 'git\|github' }` | 防火墙状态可见，无针对 git/443 的阻止规则 | 存在阻止 443/22 或 git 的规则 |
| macOS | `sudo /usr/libexec/ApplicationFirewall/socketfilterfw --getglobalstate`；`sudo pfctl -s rules` | `Firewall is enabled` 且规则未拦截 443/22 | 规则含 block 443/22 |
| Linux | `sudo ufw status`；`sudo iptables -L -n -v \| grep -E '443\|22'`；`sudo firewall-cmd --list-all` | 无 DROP/REJECT 443/22 | 存在 DROP/REJECT |

#### 2.1.4 系统代理规则校验

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| Windows | `netsh winhttp show proxy`；`Get-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' \| Select-Object ProxyEnable, ProxyServer, AutoConfigURL` | 代理设置与预期一致 | 代理被清空/指向不可用地址 |
| macOS | `scutil --proxy`；`networksetup -getwebproxy Wi-Fi`；`networksetup -getsecurewebproxy Wi-Fi` | 代理配置与预期一致 | `Enabled: No` 但需代理，或地址错误 |
| Linux | `env \| grep -i proxy`；`cat /etc/environment`；`gsettings get org.gnome.system.proxy mode` | 代理变量正确 | 存在冲突的 `http_proxy`/`https_proxy`/`no_proxy` |

#### 2.1.5 企业/运营商侧防火墙/代理排查指引

1. 对比测试：`curl -I https://github.com` 与 `curl -I https://www.baidu.com`。若后者通、前者不通，指向出口侧拦截。
2. 路径追踪：Windows `tracert github.com`；macOS/Linux `traceroute github.com`，观察在某一跳后中断。
3. 热点对照：手机热点下重试，若恢复则定位为局域网/运营商出口问题。
4. 升级处理：携带上述原始输出联系网络管理员或 ISP，核查是否封禁 GitHub 域名/IP 段。

---

### 2.2 协议层检测模块

#### 2.2.1 本地 SSH 密钥配置完整性校验

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| 通用 | `ls -la ~/.ssh`（Windows：`Get-ChildItem $env:USERPROFILE\.ssh`） | 存在 `id_ed25519`/`id_rsa` 及对应 `.pub` | 密钥文件缺失 |
| 通用 | `ssh-keygen -lf ~/.ssh/id_ed25519.pub` | 输出指纹与位数 | 文件损坏/格式错误 |
| 通用 | `cat ~/.ssh/config` | `Host github.com` 段正确指向密钥文件 | 配置缺失或指向错误路径 |

权限要求：`~/.ssh` 应为 `700`，私钥 `600`（Linux/macOS：`chmod 700 ~/.ssh && chmod 600 ~/.ssh/id_*`）。

#### 2.2.2 SSH 密钥与 GitHub 账户绑定状态验证

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| 通用 | `ssh -T git@github.com` | `Hi <用户名>! You've successfully authenticated, but GitHub does not provide shell access.` | `Permission denied (publickey).` |
| 通用 | `ssh -vT git@github.com` | 调试日志显示 `Offering public key` 且 `Server accepts key` | 未尝试密钥或被拒绝 |
| 通用 | `ssh -T -p 443 git@ssh.github.com` | 同上（443 端口备用通道） | 22 端口被封时用于区分 |

若认证失败：确认公钥已添加到 GitHub（Settings → SSH and GPG keys），且本地使用了正确私钥（`ssh-add -l` 查看已加载密钥）。

#### 2.2.3 HTTPS 证书有效性检测

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| macOS/Linux | `openssl s_client -connect github.com:443 -servername github.com </dev/null 2>/dev/null \| openssl x509 -noout -subject -dates` | `subject=CN=github.com`，`notAfter` 未过期 | 证书过期或签发者异常 |
| Windows | `curl -Iv https://github.com`（观察 TLS 握手） | `SSL certificate verify ok` | `SSL certificate problem` |
| 通用 | `curl -Iv https://github.com` | 显示证书链与有效期 | 自签证书/证书链错误 |

若为自签证书（企业中间人代理），需将企业根证书加入系统信任库，或改用 SSH。

#### 2.2.4 GitHub 核心端口（22、443）连通性测试

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| Windows | `Test-NetConnection github.com -Port 22`；`Test-NetConnection github.com -Port 443` | `TcpTestSucceeded : True` | `False` |
| macOS/Linux | `nc -vz github.com 22`；`nc -vz github.com 443` | `succeeded!` / `open` | `Connection refused` / `timed out` |
| Linux 备选 | `timeout 5 bash -c 'cat < /dev/null > /dev/tcp/github.com/443' && echo ok` | `ok` | 无输出/报错 |

判定：22 不通但 443 通 → 改用 SSH over 443 或 HTTPS；两者皆不通 → 回网络层排查。

---

### 2.3 客户端配置检测模块

#### 2.3.1 Git 全局配置参数校验

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| 通用 | `git config --list --show-origin` | 列出配置文件来源与键值 | 存在错误 `insteadOf`、`http.proxy` 残留 |
| 通用 | `git config --global --get user.name` / `user.email` | 返回正确身份 | 空值或与仓库要求不符 |
| 通用 | `git config --global --get-regexp '^url\.'` | 无异常 URL 重写 | 存在错误 `insteadOf` 指向 |

#### 2.3.2 Git 客户端代理配置检查

| 平台 | 命令 | 预期正常输出 | 异常判定 |
| --- | --- | --- | --- |
| 通用 | `git config --global --get http.proxy`；`git config --global --get https.proxy` | 与当前网络环境一致 | 指向已失效代理或为空但需代理 |
| 通用 | `git config --global --get http.https://github.com.proxy` | 明确值 | 存在覆盖全局的错误值 |
| 通用 | `git config --global --get http.sslVerify` | `true`（默认） | 被误设为 `false`（安全风险） |

#### 2.3.3 系统 hosts 文件中 GitHub 相关条目核查

| 平台 | hosts 路径 | 命令 | 异常判定 |
| --- | --- | --- | --- |
| Windows | `C:\Windows\System32\drivers\etc\hosts` | `Get-Content C:\Windows\System32\drivers\etc\hosts \| Select-String github` | 存在指向 `0.0.0.0`/`127.0.0.1`/错误 IP 的条目 |
| macOS | `/etc/hosts` | `grep -i github /etc/hosts`（或 `cat /etc/hosts`） | 同上 |
| Linux | `/etc/hosts` | `grep -i github /etc/hosts` | 同上 |

---

## 3. 常见根因分类与对应解决方案

> 按发生概率从高到低排序。每项均提供一键修复步骤。

### 根因 1：代理配置错误或代理不可用（概率：高）

- **特征**：直连失败、代理可用；或反之。`Recv failure: Connection was reset` 为典型表现（本次实例）。
- **一键修复**：
  ```bash
  # 查看当前 Git 代理
  git config --global --get http.proxy

  # 情况 A：需要走代理（本次实例）
  git config --global http.proxy http://127.0.0.1:7890
  git config --global https.proxy http://127.0.0.1:7890

  # 情况 B：需要直连（清空代理）
  git config --global --unset http.proxy
  git config --global --unset https.proxy
  git config --global --unset http.https://github.com.proxy
  ```
- **验证**：`git ls-remote https://github.com/<owner>/<repo>.git` 返回引用。

### 根因 2：DNS 污染或 hosts 劫持（概率：高）

- **特征**：`Could not resolve host`，或解析到 `0.0.0.0`/`127.0.0.1`/内网地址。
- **一键修复**：
  ```bash
  # 1) 清理 hosts 中 github 相关异常条目（编辑对应文件，删除异常行）
  # 2) 刷新 DNS 缓存
  # Windows:
  ipconfig /flushdns
  # macOS:
  sudo dscacheutil -flushcache && sudo killall -HUP mDNSResponder
  # Linux:
  sudo systemd-resolve --flush-caches
  ```
- **验证**：`nslookup github.com` 返回公网地址，`git ls-remote` 成功。

### 根因 3：本地防火墙/安全软件拦截（概率：中）

- **特征**：端口测试 `TcpTestSucceeded: False` 或 `nc` 超时，且网络层其余站点正常。
- **一键修复**：
  ```bash
  # Windows：临时关闭防火墙测试（测试后恢复）
  netsh advfirewall set allprofiles state off
  # macOS：
  sudo /usr/libexec/ApplicationFirewall/socketfilterfw --setglobalstate off
  # Linux（ufw）：
  sudo ufw disable
  ```
  测试后立即恢复（把 `off` 改回 `on` / `sudo ufw enable`），并改为添加精准放行规则而非长期关闭。
- **验证**：`Test-NetConnection github.com -Port 443` 为 `True`。

### 根因 4：SSH 密钥缺失/权限错误/未绑定（概率：中）

- **特征**：`Permission denied (publickey).`
- **一键修复**：
  ```bash
  # 1) 生成密钥
  ssh-keygen -t ed25519 -C "your_email@example.com"
  # 2) 修正权限（macOS/Linux）
  chmod 700 ~/.ssh && chmod 600 ~/.ssh/id_ed25519
  # 3) 加载并查看
  eval "$(ssh-agent -s)"; ssh-add ~/.ssh/id_ed25519; ssh-add -l
  # 4) 复制公钥并添加到 GitHub（Settings → SSH and GPG keys）
  cat ~/.ssh/id_ed25519.pub
  ```
- **验证**：`ssh -T git@github.com` 返回 `Hi <用户名>! You've successfully authenticated`。

### 根因 5：本地网络/运营商出口问题（概率：中）

- **特征**：热点可通、办公网不通；`traceroute` 在中途断点；仅 GitHub 域名异常。
- **一键修复**：
  ```bash
  # 切换至手机热点验证；如恢复，联系网络管理员/ISP
  # 或临时改用 SSH over 443 通道
  ssh -T -p 443 git@ssh.github.com
  # 并在 ~/.ssh/config 增加：
  # Host github.com
  #   Hostname ssh.github.com
  #   Port 443
  #   User git
  ```
- **验证**：热点或 443 通道下 `git push` 成功。

### 根因 6：Git 配置残留（url 重写/错误代理）（概率：中低）

- **特征**：仅特定域名异常，其他 Git 服务正常。
- **一键修复**：
  ```bash
  git config --global --list | grep -i -E 'proxy|insteadof|url\.'
  git config --global --unset-all url.<bad-base>.insteadOf
  git config --global --remove-section http.https://github.com 2>/dev/null || true
  ```
- **验证**：`git ls-remote` 成功。

### 根因 7：GitHub 服务侧故障（概率：低）

- **特征**：本地全部检测正常，但无法访问；`githubstatus.com` 显示异常。
- **一键修复**：无需本地操作，等待官方恢复；可临时切换镜像/热点。
- **验证**：`https://www.githubstatus.com` 全绿后重试。

### 根因 8：系统时间或证书链错误（概率：低）

- **特征**：`SSL certificate problem`、证书校验失败，或系统时间明显偏差。
- **一键修复**：
  ```bash
  # 校准系统时间（Windows：设置→时间→立即同步；macOS：sudo sntp -sS time.apple.com；Linux：sudo ntpdate pool.ntp.org）
  # 校验证书链
  openssl s_client -connect github.com:443 -servername github.com </dev/null 2>/dev/null | openssl x509 -noout -dates
  ```
- **验证**：`curl -Iv https://github.com` 显示 `SSL certificate verify ok`。

---

## 4. 验证步骤与恢复确认标准

修复后必须按顺序执行以下验证，全部通过方可判定恢复。

| # | 验证操作 | 命令 | 量化通过标准 |
| --- | --- | --- | --- |
| 1 | 域名解析 | `nslookup github.com` / `Resolve-DnsName github.com` | 返回公网 IP，无 NXDOMAIN |
| 2 | HTTPS 连通 | `curl -I -m 10 https://github.com` | HTTP 200/301，握手成功，耗时 < 500 ms |
| 3 | 端口连通 | `Test-NetConnection github.com -Port 443` / `nc -vz github.com 443` | `True` / `succeeded` |
| 4 | 远端引用读取 | `git ls-remote https://github.com/<owner>/<repo>.git` | 返回引用列表，无 fatal |
| 5 | 克隆 | `git clone https://github.com/<owner>/<repo>.git` | 退出码 0，工作区文件完整 |
| 6 | 推送 | `git push` | 退出码 0，远端引用与本地一致 |
| 7 | SSH 认证（如用 SSH） | `ssh -T git@github.com` | 返回 `Hi <用户名>!` |
| 8 | 稳定性 | 连续执行步骤 4 共 3 次 | 3/3 成功，无 `Recv failure`/超时 |

**恢复确认标准**：步骤 1~8 全部满足，且步骤 8 连续 3 次成功、步骤 2 平均耗时 < 500 ms，判定为「连接完全恢复」。

---

## 5. 预防措施与长效配置建议

1. **代理配置固化与自动探测**：将代理设置写入脚本，推送前自动执行 `curl -I -m 10 https://github.com` 与 `git ls-remote` 探测，失败时自动切换直连/代理路径。
2. **SSH over 443 备用通道**：在 `~/.ssh/config` 固定 `ssh.github.com:443` 作为 22 端口被封时的备用，降低单点风险。
3. **定期健康检查**：以定时任务执行 `git ls-remote` 与 `curl` 探测并记录结果，异常即告警。
4. **服务状态监控**：将 `https://www.githubstatus.com` 纳入监控，区分「本地故障」与「服务侧故障」。
5. **密钥与配置备份**：备份 `~/.ssh`（含私钥）与 `.gitconfig`，新设备可一键恢复。
6. **hosts 与 DNS 基线**：记录 `github.com` 正常解析 IP 段，发现异常解析立即告警。
7. **变更留痕**：代理/DNS/防火墙变更需记录时间点，便于与故障时间线比对（参见第 1.3 节）。
8. **文档化与演练**：将本手册纳入团队运维手册，每季度演练一次。

---

## 附录：三平台命令速查表

| 用途 | Windows | macOS | Linux |
| --- | --- | --- | --- |
| 连通性 | `Test-Connection github.com -Count 4` | `ping -c 4 github.com` | `ping -c 4 github.com` |
| DNS 解析 | `Resolve-DnsName github.com` | `dig github.com +short` | `dig github.com +short` |
| 端口测试 | `Test-NetConnection github.com -Port 443` | `nc -vz github.com 443` | `nc -vz github.com 443` |
| 系统代理 | `netsh winhttp show proxy` | `scutil --proxy` | `env \| grep -i proxy` |
| 防火墙 | `netsh advfirewall show allprofiles state` | `sudo pfctl -s rules` | `sudo ufw status` |
| hosts | `C:\Windows\System32\drivers\etc\hosts` | `/etc/hosts` | `/etc/hosts` |
| SSH 认证 | `ssh -T git@github.com` | `ssh -T git@github.com` | `ssh -T git@github.com` |
| 证书 | `curl -Iv https://github.com` | `openssl s_client -connect github.com:443 -servername github.com` | 同 macOS |

---

| 项 | 内容 |
| --- | --- |
| 文档状态 | 已发布 |
| 维护责任 | 运维/平台组 |
| 下次复审 | 2027-03-09 |
