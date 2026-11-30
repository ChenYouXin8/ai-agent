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
application-local.yml  →  api-key: ${AI_API_KEY:}
```

- `application*.yml` 里只剩 `${AI_API_KEY:}` 占位符，可以安全提交；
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

---

## 6. 还没做的（诚实边界）

1. **没有用户体系**：legacy 模式是单 Token，所有人共用一个身份；多租户靠请求头里的 tenantId，不可信（`CHENMANUS_TRUST_IDENTITY_HEADERS` 默认 false 时以本地身份为准）。
2. **没有速率限制**：单个客户端可以刷爆 LLM 额度。生产需要网关层限流。
3. **没有密钥轮换**：`.env` 换 Key 要重启进程。
4. **上传文件不查毒**：只校验扩展名与大小，不校验真实文件头（`Content-Type` 可伪造）。
5. **审计只到任务级**：没有「谁在什么时间调用了哪个接口」的访问日志。

这五条都写在这里，而不是假装不存在。
