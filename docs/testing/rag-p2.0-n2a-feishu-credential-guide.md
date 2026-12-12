# 飞书应用凭据获取与 lark-cli 绑定操作指南（N2-A）

> 目的：为 N2-A 进度通知发送补齐 Hermes 应用凭据，使 `lark-cli config bind --source hermes --identity bot-only` 可成功执行。
> 适用环境：Windows（PowerShell）、Hermes Agent + lark-cli v1.0.10。
> 关联：[rag-p2.0-n2a-progress-notice-2026-12-12.md](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n2a-progress-notice-2026-12-12.md)

---

## 第 0 步 前置检查（必须先做）

当前阻塞原因有两个，先修复再取凭据：

| 问题 | 现状 | 修正动作 |
|---|---|---|
| `HERMES_HOME` 带引号 | 值为 `"E:/Tools/hermes-agent/home"`（含首尾双引号），lark-cli 会拼出 `.\"E:\...\.env"` | 去掉引号，改为 `E:/Tools/hermes-agent/home`；若该目录非实际 Hermes 主目录，改为真实路径 |
| 缺少 `.env` | `E:\Tools\hermes-agent\home\` 下仅有空 `config.yaml`（`{}`），无 `.env` | 按本指南第 4 步新建并填写 `.env` |

```powershell
# 查看当前值
$env:HERMES_HOME
# 临时修正（仅当前会话）
$env:HERMES_HOME = 'E:/Tools/hermes-agent/home'
# 永久修正（系统级，需管理员 PowerShell）
setx HERMES_HOME "E:\Tools\hermes-agent\home"
```

---

## 第 1 步 进入飞书开放平台

1. 浏览器打开 <https://open.feishu.cn/app>（国际版为 <https://open.larksuite.com/app>）。
2. 使用**企业内管理员或具备开发者权限**的飞书账号登录。
   - 个人版/无权限账号无法创建自建应用，需联系租户管理员开通「开发者」权限。

---

## 第 2 步 创建企业自建应用（如已有可跳过）

1. 在控制台点击 **创建企业自建应用**。
2. 填写：
   - 应用名称：如 `银铃药守-N2A 通知助手`
   - 应用描述：如「用于 RAG P2.0 N2-A 阶段进度通知的机器人」
   - 应用图标：可上传或留空
3. 点击 **创建**，进入应用详情页。

---

## 第 3 步 获取 App ID 与 App Secret

1. 在应用详情左侧菜单选择 **凭证与基础信息**（旧版为「基础信息」）。
2. 记录两项凭证：

| 字段 | 位置 | 示例格式 |
|---|---|---|
| **App ID**（`app_id`） | 「凭证与基础信息」页上部 | `cli_xxxxxxxxxxxxxxxx` |
| **App Secret**（`app_secret`） | 同页，点击 **查看** 后显示（可能需要二次验证） | 32 位随机串 |

> 安全要求：App Secret 等同密码，**只写入本机 `.env` 与密钥存储**，不得提交代码库、写入日志、发送到群聊或粘贴进文档。

---

## 第 4 步 补齐其他必填配置项

### 4.1 域名（Brand / Domain）

- 国内飞书租户：`feishu`
- 国际版 Lark 租户：`larksuite`

写入 `.env` 的键名为 `FEISHU_DOMAIN`。

### 4.2 开启机器人能力

在应用详情左侧选择 **添加应用能力** → **机器人** → **启用**。

### 4.3 配置权限（`scope`）

进入 **权限管理**，搜索并开通以下权限（N2-A 通知所需最小集）：

| 权限标识 | 用途 |
|---|---|
| `im:message` | 读取消息（按需） |
| `im:message:send_as_bot` | 以机器人身份发送消息（**必需**） |
| `contact:user.base:readonly` | 查询用户基本信息，用于姓名解析 open_id（按需） |

### 4.4 发布版本并通过审核

1. 左侧 **版本管理与发布** → **创建版本** → 填写版本说明。
2. 点击 **申请发布**，等待企业管理员审核通过。
   - 未发布的版本权限不生效；若自审，请在后台确认状态为「已发布/已生效」。

### 4.5 事件回调（本次不需要）

进度通知为一次性主动发送，**无需**配置事件订阅与回调地址，可跳过。

---

## 第 5 步 填写 `.env`

在 Hermes 主目录下新建/编辑 `.env`：

```env
# Hermes 飞书应用凭据（键名以 lark-cli v1.0.10 读取约定为准）
FEISHU_APP_ID=cli_xxxxxxxxxxxxxxxx
FEISHU_APP_SECRET=xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx
FEISHU_DOMAIN=feishu
```

校验清单：

- [ ] 三项均已填写，无多余空格与引号
- [ ] `FEISHU_APP_SECRET` 为完整 32 位，不是截断值
- [ ] `.env` 位于 `$HERMES_HOME` 指向的目录根下（即 `E:\Tools\hermes-agent\home\.env`）
- [ ] `.env` 权限收敛（仅本人可读写），未加入项目仓库

---

## 第 6 步 绑定并验证

```powershell
# 1) 重新加载环境变量（若刚 setx，需重开终端）
$env:HERMES_HOME = 'E:/Tools/hermes-agent/home'

# 2) 绑定到 Agent 既有应用（bot-only）
lark-cli config bind --source hermes --identity bot-only

# 3) 查看绑定结果
lark-cli config show
lark-cli doctor

# 4) 确认身份（bot 身份无需用户授权即可发送）
lark-cli auth status
```

预期：`config bind` 返回绑定成功；`auth status` 显示可用身份为 `bot`。
若提示 `missing_scopes`，回到第 4.3/4.4 步补权限并重新发布版本。

---

## 常见问题

| 现象 | 处理 |
|---|---|
| `Failed to read Hermes config: stat .\"...\.env\": no such file` | `HERMES_HOME` 仍带引号或目录错误，回第 0 步 |
| `FEISHU_APP_ID not found in ...` | `.env` 键名写错或文件不在 HERMES_HOME 根目录 |
| 发送返回 `permission_denied` / `99991672` | 权限未开通或版本未发布，回第 4.3/4.4 步 |
| 找不到目标用户/群 | 需先取得 open_id 或群 chat_id，且机器人已被加入该群 |

---

*配套：[N2-A 进度通知正文](file:///e:/ICT/Medical/docs/testing/rag-p2.0-n2a-progress-notice-2026-12-12.md)*
