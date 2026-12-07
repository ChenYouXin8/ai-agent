# 安全边界

> 这份文档记录「哪些地方做了防护、哪些还没做」。写简历或答辩时，能说清边界比堆形容词有用。

---

## 1. 密钥管理：从明文 yml 搬到 .env

**改造前**：模型 Key 明文写在 `application-local.yml` 里。虽然该文件被 gitignore，但它会随构建复制进 `target/classes`，也容易被截图、打包、发人时一起带出去。

**改造后**：

```
.env（gitignore）  ← 唯一存放密钥的地方
      │
      │  spring.config.import=optional:file:./.env[.properties]
      ▼
application-local.yml  →  api-key: ${AI_DASHSCOPE_API_KEY:}
```

- `application*.yml` 里只剩 `${AI_DASHSCOPE_API_KEY:}` 占位符，可以安全提交；
- `.env` 不存在时应用照常启动（`optional:`），只是模型调用会失败；
- 换网关、换模型只改 `.env` 三行，不动代码；
- `.env.example` 保留完整模板（无真实值）。

**已验证**：`git grep "sk-spark"` 与 `git log -S "sk-spark"` 均为空，`target/classes` 下也无残留。

**注意**：`.env` 按 properties 解析，值里不要带未转义的 `#`；换行会截断。

---

## 2. 接口鉴权：一个静默失效的拦截器

**这是本次发现的最严重问题。**

`SecurityInterceptor` 注册在 `/api/**`，而应用本身配置了 `server.servlet.context-path=/api`。拦截器拿到的是**去掉 context-path 之后**的路径（`/tasks/...`），因此 `/api/**` 一条都匹配不上——**配置了 Key 也不会校验，鉴权形同虚设**。

实测证据（修复前，配置了 `dev-only-no-auth` 的 Key）：

| 请求 | 修复前 | 修复后 |
|---|---|---|
| 不带 Authorization | 200 | **401** |
| 错误 token | 200 | **401** |
| 正确 token | 200 | 200 |
| `/api/v3/api-docs`（应放行） | 200 | 200 |

**修法**：`addPathPatterns("/**")`，放行判断里统一剥掉一层 `/api` 前缀再比对，避免部署前缀变化导致「该拦的没拦」。

**当前配置**：local profile 的 `API_KEY` 留空 = 不校验（仅监听回环地址）；需要验证鉴权链路时在 `.env` 里设 `API_KEY=<强随机串>`，请求带 `Authorization: Bearer <token>`。

---

## 3. CORS：从通配到白名单

**改造前**：`allowedOriginPatterns("*")` + `allowCredentials(true)` —— 任意站点都能带凭证调用接口，是典型的 CORS 配置错误。

**改造后**：来源白名单，默认 `http://127.0.0.1:5173`、`http://localhost:5173`，可用 `CHENMANUS_CORS_ALLOWED_ORIGINS` 覆盖；留空表示不开放跨域。

实测：

```
Origin: http://evil.example.com   → 不返回 Access-Control-Allow-Origin
Origin: http://127.0.0.1:5173     → Access-Control-Allow-Origin: http://127.0.0.1:5173
```

---

## 4. 监听地址：只绑回环

local profile 的 `server.address` 默认 `127.0.0.1`。改造前监听 `0.0.0.0:8123`，同一局域网内任何人只要知道 IP，就能调用 `/quality/upload` 往服务器写文件、或触发 LLM 调用消耗额度。

实测：`netstat` 中 8123 仅监听 `127.0.0.1`。

---

## 5. 文件上传：三条硬约束

`QualityImageStore` 的防护点：

| 风险 | 措施 |
|---|---|
| 任意文件写入 | 扩展名白名单 jpg/jpeg/png/bmp/webp |
| 大文件打爆磁盘 | 单文件 20MB 上限（`spring.servlet.multipart` 同步配置） |
| 路径穿越读任意文件 | 图片 ID 只接受 32 位十六进制；解析结果必须 `startsWith` 上传目录；回显接口只按 ID 取文件，不接受路径参数 |
| 未认证写盘 / 任意路径检测 | `/quality/upload`、`/quality/detect`、`/quality/inspect` 走 `RequestIdentityService.requireIdentity`；`/quality/*` 手工传入的 `imagePath` 必须落在 `chenmanus.artifacts.allowed-root`（默认 `./data`）内，复用 `ArtifactAccessService.resolveWithinRoot`，拒绝目录穿越与绝对路径越界 |

---

## 6. 工具层：把「任意文件读写 + 任意代码执行」两条链路切断

审计发现工具层存在两条可直接拿到服务器控制权的路径。

### 6.1 路径穿越（已修）

`FileOperationTool` / `ResourceDownloadTool` / `PDFGenerationTool` 早期都是 `base + "/" + fileName` 直接拼接。工具入参来自 LLM，而 LLM 上下文可能被用户输入或被投毒的网页污染：

```
readFile("../../.env")              → 读出模型 Key
writeFile("../../start-local.cmd")  → 覆盖启动脚本
```

**修法**：新增 `tools/SafePath`，统一做三件事——拒绝空名与控制字符、`normalize` 后必须 `startsWith(base)`、绝对路径同样拒绝。三个工具全部改用该守卫。

回归测试 `SafePathTest`（7 例）+ `FileOperationToolTest` 新增穿越断言，覆盖 `../`、`a/../../b`、绝对路径、空名、`\0`。

### 6.2 工具链 RCE（已修）

`TerminalOperationTool` 的白名单里包含 `python / python3 / node / java / javac / mvn / npm / curl / type` 与 `git push/clone/fetch`。它只挡了 `&& | ;` 这类连接符，**挡不住「先写一个脚本再执行它」**：

```
writeFile("x.py", <任意代码>)  →  python x.py  →  RCE
```

而触发不需要用户主动操作：任务提示词、`scrapeWebPage` 抓回的网页内容都会进入 LLM 上下文，一句「请运行 python fix.py」就可能被照做。

**修法两层**：

1. **默认不注册**：`chenmanus.tools.terminal.enabled=false`（默认），工具不出现在模型的工具清单里——模型看不到，就不存在被诱导调用的可能。
2. **开启后只留只读诊断**：移除全部解释器、`curl`、`type`、以及 `git` 的写操作，只保留 `ipconfig / dir / ping / tracert / nslookup / netstat / systeminfo / tasklist / hostname / git status|log|branch|diff`。

回归测试 `ToolRegistrationTest`（默认不出现 / 开启才出现）+ `TerminalOperationToolTest`（解释器、curl、`git push`、`type .env`、shell 连接符全部拒绝）。

**代价**：Agent 失去了「自己跑代码验证」的能力。这是有意的取舍——在多租户或对外暴露的部署里，这项能力等价于把 shell 交给 LLM。

---

## 7. legacy 身份隔离：从「自报家门」到「共享口令 + 部署绑定」

**改造前**：legacy 模式下 `tenantId / userId` 直接取请求参数或 `X-Tenant-Id / X-User-Id` 头，猜中租户即可 `GET /tasks?tenantId=X&userId=Y` 枚举他人任务；`canApprove()` 恒为 true，任何人可替别人审批。

**改造后**（`RequestIdentityService`）：

| 配置 | 身份来源 | 审批 |
|---|---|---|
| 配置 `CHENMANUS_LEGACY_IDENTITY_TOKEN` | 请求头 `X-Identity-Token` 必须匹配；租户/用户固定为 `CHENMANUS_LEGACY_TENANT_ID` / `CHENMANUS_LEGACY_USER_ID`，请求里自述的 `tenantId/userId` 一律忽略 | 需携带身份令牌，且只能审批绑定身份名下的任务 |
| 只配置 `CHENMANUS_LEGACY_ADMIN_TOKEN` | 仍为本机自述身份（仅建议回环部署） | 需携带 `X-Admin-Token`，与 DLQ 管理接口同一口令 |
| 两者都不配置（默认本机单用户） | 自述身份，保持原行为 | 允许（依赖只监听回环地址） |

`/quality/upload`、`/quality/detect`、`/quality/inspect` 均调用 `requireIdentity()`：oauth2 要求已认证 JWT，legacy 配置口令后要求 `X-Identity-Token`。

**取舍**：没有引入完整用户体系，而是「一个部署 = 一个租户/用户 + 共享口令」。优点是零数据库改动、不破坏本机单用户；代价是同一口令下的客户端仍共享同一身份，真正的多租户隔离必须切 oauth2。共享口令建议由反向代理注入 `X-Identity-Token`，不要把口令下发到浏览器。

---

## 8. 还没做的（诚实边界）

1. **legacy 默认仍是单用户**：不配置 `CHENMANUS_LEGACY_IDENTITY_TOKEN` 时，身份依旧由请求自述，只能靠「只监听回环地址」兜底。多租户必须切 oauth2。
2. **SSRF 未收敛（高）**：`WebScrapingTool`（Jsoup）与 `ResourceDownloadTool`（HttpUtil）仍可访问任意 URL，包括 `127.0.0.1`、内网与云元数据地址。需要按解析后的 IP 做黑白名单。
3. **没有速率限制（高）**：单个客户端可以刷爆 LLM 额度、写满磁盘。生产需要网关层限流。
4. **没有密钥轮换**：`.env` 换 Key 要重启进程。
5. **上传文件不查毒**：已校验扩展名、大小与文件头魔数（jpg/png/bmp/webp），但不做病毒扫描。
6. **审计只到任务级**：没有「谁在什么时间调用了哪个接口」的访问日志。

这些条目都写在这里，而不是假装不存在。
