# ChenManus — 多 Agent 任务运行时

这个项目的起点是一个很具体的问题：工业铝型材的表面质检报告，靠人写太慢，靠大模型直接写又不可控——同一张图，三次能给出三个结论。

所以把链路拆成三层，各管一件事：

- **视觉模型**只管「看到什么」：YOLOv11n 检出六类缺陷，输出框与置信度
- **大模型**只管「怎么表述和判定」：组织报告、给处置结论
- **规则**只管「合不合格」：六类齐全、检出总数、置信度、处置结论，缺一项就不通过

三层之间用固定契约衔接，出了问题能立刻定位是哪一层。跑通之后，我把同一套思路搬到了第二个场景（电商投流复盘：规则判定异常、模型负责归因），那个仓库在 [ad-review-analyst](https://github.com/ChenYouXin8/ad-review-analyst)。

---

## 落地结果

同一组 20 张图（六类各 3 张 + 2 张空图），完整链路连跑：

| 指标 | 结果 |
| --- | --- |
| 任务完成 / 规则验收通过 | 20 / 20 |
| **报告数字与检测服务返回一致** | **20 / 20** |
| 人工介入 | 20 次 → 9 次（−55%） |
| P50 耗时 | 26.2 s → 16.0 s |
| Token 总量 | −34% |

「数字一致」是逐项比对出来的：从报告正文解析检出总数与六类数量，和检测服务返回的 `summary` 一个一个对。这是「模型只抄写、没编造」的唯一硬证据——不是靠提示词要求它别编。

评测脚本在 [`scripts/quality-batch-eval.py`](scripts/quality-batch-eval.py)，完整报告与三次换模型对照在 [`docs/quality-eval-report.md`](docs/quality-eval-report.md)。

---

## 三个关键设计

### 1. 验收交给规则，不交给模型

一开始让 LLM 自己判断「这份报告合不合格」，结果是同一份报告三次判出三个不同结论——第一次说缺裂纹、第二次说缺处置依据、第三次说报告不该包含复核步骤。

工业质检的验收标准本来就是确定的，规则问题不该交给概率模型。改成字段校验后，同一份报告永远同一结论。空检出强制写「建议人工抽样确认」，报告里禁止出现「合格」「放行」——空检出只说明「这批没检出」，推不出「这批没问题」。

代码：[`QualityReportValidator`](src/main/java/io/github/chenyouxin8/chenaiagent/task/QualityReportValidator.java)

### 2. 审批按结果决定，不是每次必审

原实现把人工闸门写死，每张图都要人点一次。产线上良品占多数，等于把人变成流水线的一个环节。

改成读执行结果判定：检出裂纹 / 任一类置信度低于阈值 / 处置含「报废」才需要人签字；空检出与仅返工的自动放行。放行的实现是把闸门步骤标成 `SKIPPED`，运行时不执行它，顺带省掉第二次 LLM 调用——P50 从 26.2 s 降到 16.0 s 是这个原因，不是模型变快了。

代码：[`QualityApprovalPolicy`](src/main/java/io/github/chenyouxin8/chenaiagent/quality/QualityApprovalPolicy.java)

### 3. 评测进 CI，不是跑一次看个数

真实报告冻结成测试样本（`src/test/resources/quality-golden/`），改提示词或验收规则导致结论漂移，`mvn test` 直接红。另有基线守卫：提交一份更差的评测基线，测试也红。

CI 跑不了真评测（没 GPU、没 Key、没额度），所以把评测**结论**固化成断言，而不是把脚本塞进流水线。

---

## 运行时本身

质检只是这套运行时的一个用法。运行时提供的通用能力：

- **DAG 规划**：LLM Planner 输出结构化计划，环路检测，高风险步骤二次审批
- **并发调度**：Semaphore + 自定义线程池，多角色子 Agent 经 Handoff 交接
- **审核补救**：Reviewer 验收未过自动补救一轮，仍不过进死信队列，可由管理员重放
- **实时事件流**：SSE 推送全生命周期事件，断线自动重放历史
- **任务记忆**：Markdown + Chroma 双层；启动时强依赖 Chroma（不可用则启动失败），运行期向量写入/检索失败时回落到本地 Markdown 文件
- **制品管理**：PDF 与下载文件统一登记，支持预览与下载
- **可观测**：Actuator 健康检查（含数据库与 Chroma）、任务审计、Token / 耗时 / 成本指标

---

## 已知边界

写在这里，而不是假装不存在：

| 边界 | 说明 |
| --- | --- |
| 按需审批读的是报告文本 | 用正则从 LLM 生成的 Markdown 里提数据做决策，脆弱。更合理的是直接读检测服务的结构化返回，报告文本只用于展示 |
| 评测集只有 20 张 | 够发现系统性问题（格式不稳、编数字），不够算置信区间 |
| 验收靠关键词匹配 | 模型换个说法（「擦伤」而非「擦花」）就判失败。用可复现换覆盖率 |
| 身份不可信 | 租户隔离靠请求参数自述（tenantId / userId），猜中就能读他人任务；有任务配额，但没有速率限制。多租户必须切 oauth2 + 网关限流 |
| 终端工具默认关闭 | 开启后只留只读诊断命令，解释器与 curl 已移除——「写文件 + 执行脚本」等于把 shell 交给模型 |

安全审计记录见 [`docs/security.md`](docs/security.md)，联调过程与踩坑见 [`docs/quality-inspection-e2e.md`](docs/quality-inspection-e2e.md)。

---

## 技术栈

| 层 | 技术 | 版本 |
| --- | --- | --- |
| 语言 / 运行时 | Java | 21 |
| 后端框架 | Spring Boot | 4.1.0 |
| AI 框架 | Spring AI（OpenAI 兼容协议接入 DashScope） | 2.0.0 |
| 大模型 / Embedding | 通义千问 qwen-max / text-embedding-v3 | OpenAI 兼容协议 |
| 数据库 | H2（本地默认）/ PostgreSQL（生产） | 随 Spring Boot |
| 向量库 | Chroma | 1.0.0（HTTP API v2） |
| 缓存 / 队列 | Redis（可选，分布式锁与队列） | - |
| 工具 | Hutool、SpringDoc OpenAPI、iText | 5.8.46 / 3.1.1 等 |
| 前端 | Vue 3、Vite 4、TypeScript、Naive UI、Pinia、Tailwind CSS | Vue 3.2 / Vite 4 |
| 部署 | Docker、docker-compose | - |

---

## 整体架构

### 组件视图

```mermaid
flowchart TB
    subgraph FE["前端（Vue 3 + Vite，:5173）"]
        UI["工作区聊天界面<br/>任务列表 / 事件时间线 / 审批 / 制品"]
    end

    subgraph BE["后端（Spring Boot，:8123，context-path=/api）"]
        Ctl["TaskController / TaskAdminController<br/>ArtifactController（REST + SSE）"]
        Runtime["TaskRuntimeService<br/>编排：规划→执行→审核→补救"]
        Planner["LlmPlanner<br/>AgentTeamPlannerService"]
        Handoff["AgentHandoffService<br/>角色分配与交接"]
        Reviewer["TaskReviewerService"]
        Approval["TaskApprovalService / PolicyService"]
        Queue["TaskQueueService + TaskQueueWorker<br/>TaskQuotaService"]
        Manager["TaskManager（内存聚合 + 事件总线）"]
        Repo["TaskRepository（H2/PG）"]
        Memory["TaskMemoryService（Markdown + Chroma）"]
        Agents["ChenManus 等 ToolCallAgent<br/>ReActAgent / 8 个内置工具 / MCP"]
        Ctl --> Runtime
        Runtime --> Planner --> Handoff --> Agents
        Runtime --> Reviewer
        Runtime --> Approval
        Runtime --> Queue --> Manager
        Manager --> Repo
        Runtime --> Memory
    end

    UI -- "REST / SSE（Vite 代理 /api）" --> Ctl
    Agents -- "OpenAI 兼容协议" --> LLM[("DashScope<br/>qwen-max")]
    Memory --> Chroma[("Chroma :8000")]
    Queue -.可选.-> Redis[("Redis :6379")]
    Repo --> DB[("H2 文件库 / PostgreSQL")]
```

### 任务生命周期

```mermaid
stateDiagram-v2
    [*] --> CREATED: 创建任务
    CREATED --> QUEUED: 入队（配额校验）
    QUEUED --> PLANNING: Worker 拉取
    PLANNING --> RUNNING: 计划生成
    RUNNING --> WAITING_USER: 命中高风险策略
    WAITING_USER --> RUNNING: 批准
    WAITING_USER --> FAILED: 驳回
    RUNNING --> REVIEWING: 步骤完成
    REVIEWING --> RUNNING: 审核不通过，自动补救（最多 1 轮）
    REVIEWING --> COMPLETED: 审核通过
    RUNNING --> PAUSED: 暂停
    PAUSED --> RUNNING: 恢复
    PLANNING --> CANCELLED: 取消
    RUNNING --> CANCELLED: 取消
    REVIEWING --> FAILED: 补救后仍不通过
    FAILED --> DLQ: 进入死信队列
    DLQ --> QUEUED: 管理员重放
```

### 后端核心包

| 包 / 类 | 职责 |
| --- | --- |
| `controller/TaskController` | 任务 CRUD、暂停/恢复/取消、批准/驳回、SSE 事件流、历史事件、配额查询 |
| `controller/TaskAdminController` | 死信队列查看与重放（需管理员令牌） |
| `controller/ArtifactController` | 任务制品下载与预览 |
| `controller/QualityInspectionController` | 质检入口：图片上传/回显、直连检测、提交质检任务（预置 2 步 DAG） |
| `task/QualityReportValidator` | 质检报告的确定性字段验收（六类 / 总数 / 置信度 / 处置结论） |
| `tools/DefectDetectionTool` | 包装外部 YOLOv11n 检测服务，三态透传（有检出 / 空检出 / error） |
| `task/TaskRuntimeService` | 核心编排：规划、执行、审核、补救、取消的状态机 |
| `task/TaskQueueService` / `TaskQueueWorker` | 任务队列、250ms 轮询调度、并发控制（默认 4） |
| `task/TaskManager` | 任务聚合根的内存缓存、事件持久化与 SSE 监听器管理（坏监听器自动隔离） |
| `task/TaskRepository` | H2/PostgreSQL 持久化（`schema.sql` 自动建表） |
| `task/LlmPlanner`（`planner` 包） | 调用 LLM 生成计划与步骤 |
| `task/AgentTeamPlannerService` / `AgentHandoffService` | 步骤角色分配与 Agent 交接 |
| `task/TaskReviewerService` | Reviewer 审核与补救决策 |
| `task/TaskApprovalService` / `TaskApprovalPolicyService` | 高风险操作审批门禁与策略 |
| `task/TaskMemoryService` | 任务记忆：本地 Markdown 摘要 + Chroma 向量检索（best-effort） |
| `task/TaskMetricsService` | Token、耗时、模型调用次数与估算成本 |
| `task/TaskQuotaService` | 租户活跃任务配额（默认 20） |
| `agent/ChenManus` | 通用 ToolCallAgent（继承 `ToolCallAgent` / `ReActAgent` / `BaseAgent`） |
| `tools/` | 8 个内置工具与统一注册（`ToolRegistration`，终端工具默认不注册） |
| `config/` | CORS、MVC、OAuth2 安全配置、身份拦截器 |

### 内置工具

| 工具 | 说明 | 依赖 |
| --- | --- | --- |
| DefectDetectionTool | 工业质检缺陷检测（YOLOv11n 六类） | 外部服务 `chenmanus.defect.service-url`（默认 `127.0.0.1:8010`） |
| WebSearchTool | 联网搜索（searchapi.io） | 环境变量 `SEARCH_API_KEY`（未配置则不可用） |
| WebScrapingTool | 网页内容抓取 | 无 |
| FileOperationTool | 工作目录内文件读写（路径守卫，禁止越界） | 无 |
| ResourceDownloadTool | 网络资源下载（路径守卫） | 无 |
| TerminalOperationTool | 终端只读诊断命令 | **默认不注册**（`chenmanus.tools.terminal.enabled=false`） |
| PDFGenerationTool | 生成 PDF 制品（路径守卫） | 无 |
| TerminateTool | 任务主动终止 | 无 |

MCP 扩展默认不启用；在 `mcp-servers.json` 中配置后可接入高德地图、图片搜索等 stdio MCP 服务。

---

## 目录结构

```
chen-ai-agent/
├── src/main/java/io/github/chenyouxin8/chenaiagent/
│   ├── advisor/          # ChatClient 日志 Advisor
│   ├── agent/            # BaseAgent / ReActAgent / ToolCallAgent / ChenManus
│   ├── common/           # 统一响应、业务异常、全局异常处理
│   ├── config/           # CORS、安全、MVC 配置
│   ├── constant/         # 常量
│   ├── controller/       # REST + SSE 控制器
│   ├── planner/          # LLM 计划模型（Plan / PlanStep / LlmPlanner）
│   ├── task/             # 任务编排核心（状态机、队列、审批、审核、记忆、配额…）
│   └── tools/            # 内置工具与注册
├── src/main/resources/
│   ├── application.yml                  # 主配置（环境变量占位）
│   ├── application-local.example.yml    # 本地开发配置模板
│   ├── application-oauth2.yml           # OAuth2 生产 profile
│   ├── mcp-servers.example.json         # MCP 服务配置模板
│   └── schema.sql                       # 数据库建表脚本
├── src/test/            # 单元测试（ChenManusTest 为真实 LLM 集成测试，POM 默认排除）
├── chen-ai-agent-frontend/             # Vue 3 前端
│   └── src/
│       ├── api/tasks.ts                # 任务接口与 SSE 封装
│       ├── views/workspace/index.vue   # 工作区主界面
│       ├── views/shell/                # 侧边栏与外壳
│       ├── components/common/          # NaiveProvider / SvgIcon / 设置弹窗
│       ├── router/、store/、locales/、styles/
├── docker-compose.yml
├── Dockerfile / Dockerfile.frontend
└── start-local.cmd       # Windows 本地一键启动后端（需按本机改 JAVA_HOME）
```

---

## 本地运行

### 前置要求

- **JDK 21**（必须，项目使用 Java 21）
- **Node.js 18+**（开发环境使用 Node 22 验证）
- **ChromaDB（必需，必须在后端启动前运行）**：`TaskMemoryService` 构造器强依赖 `VectorStore`，Chroma 自动配置的 `afterPropertiesSet` 会在启动阶段直接发起 HTTP 请求；Chroma 不可达时应用会**启动失败**（实测报错 `Connection refused: 127.0.0.1:8000`），不会降级为本地文件继续启动。单元测试能离线通过，是因为 `ChenAiAgentApplicationTests` 显式排除了 Chroma 自动配置并注入 `SimpleVectorStore`，不代表生产启动路径。
  ```bash
  pip install chromadb
  chroma run --host 127.0.0.1 --port 8000 --path ./.chroma
  ```
  > 版本要求：Spring AI 2.0 使用 `/api/v2`，需要 Chroma ≥ 0.6.0（0.5.x 不支持该路径）。docker-compose 固定 `chromadb/chroma:1.0.0`，健康检查为 `GET /api/v2/heartbeat`；该版本组合依据官方文档与镜像内容核对，未在本仓库环境实际启动容器验证。
- **通义千问 API Key**（DashScope，OpenAI 兼容模式）

### 1. 准备后端配置

```bash
# 复制本地配置模板（application-local.yml 已被 .gitignore 忽略）
cp src/main/resources/application-local.example.yml src/main/resources/application-local.yml
```

在 `application-local.yml` 中填入 Key，或直接设置环境变量（推荐，不用改文件）：

```bash
# Windows PowerShell
$env:AI_DASHSCOPE_API_KEY = "sk-你的DashScope Key"
# 可选：联网搜索
$env:SEARCH_API_KEY = "你的 searchapi.io Key"
```

> 主配置 `application.yml` 中所有密钥均为环境变量占位，未配置时应用使用占位值启动（仅保证冒烟测试可用，真实任务必须配置有效 Key）。但这只影响模型调用，**不改变 Chroma 的启动前置条件**：后端启动时 Chroma 必须可达，否则启动失败。

### 2. 启动 Chroma（终端 1）

```bash
chroma run --host 127.0.0.1 --port 8000 --path ./.chroma
```

### 3. 启动后端（终端 2，仓库根目录）

```bash
# Windows
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.arguments=--spring.profiles.active=local"

# macOS / Linux
./mvnw spring-boot:run -Dspring-boot.run.arguments=--spring.profiles.active=local
```

后端启动后：

- 健康检查：http://127.0.0.1:8123/api/actuator/health
- 接口文档：http://127.0.0.1:8123/api/swagger-ui.html
- 数据默认存于 H2 文件库 `./data/chenmanus-db.mv.db`，任务记忆在 `./data/task-memory/`

Windows 也可直接修改并运行 `start-local.cmd`（将其中的 `JAVA_HOME` 改成本机 JDK 21 路径）。

### 4. 启动前端（终端 3）

```bash
cd chen-ai-agent-frontend
npm install
npm run dev
```

打开 Vite 输出的地址（默认 http://127.0.0.1:5173），进入「工作区」即可创建任务。前端开发服务器会把 `/api` 代理到 `http://localhost:8123`（见 `vite.config.ts` 与前端 `.env`）。

### 可选：启用 MCP 服务

```bash
cp src/main/resources/mcp-servers.example.json src/main/resources/mcp-servers.json
# 填入高德 / Pexels Key，并在 application-local.yml 中取消 mcp client 三行注释
```

### 可选：启用 Redis（分布式锁 / 队列）

```bash
# docker-compose up -d redis，然后设置
$env:CHENMANUS_REDIS_ENABLED = "true"
```

未启用 Redis 时使用单机内存锁与内存队列，适合本地开发。

---

## 主要配置项

| 环境变量 | 默认值 | 说明 |
| --- | --- | --- |
| `AI_DASHSCOPE_API_KEY` | 占位值 | 通义千问 API Key（真实任务必填） |
| `SEARCH_API_KEY` | 占位值 | searchapi.io 联网搜索 Key |
| `DATABASE_URL` | `jdbc:h2:file:./data/chenmanus-db;...` | 数据库连接，生产可换 PostgreSQL |
| `REDIS_URL` | `redis://127.0.0.1:6379` | Redis 地址（需配合 `CHENMANUS_REDIS_ENABLED=true`） |
| `CHENMANUS_REDIS_ENABLED` | `false` | 是否启用 Redis 锁与队列 |
| `CHENMANUS_SECURITY_MODE` | `legacy` | 安全模式：`legacy` / `oauth2` |
| `CHENMANUS_LEGACY_ADMIN_TOKEN` | 空 | legacy 模式下管理接口（DLQ）的 X-Admin-Token |
| `API_KEY` | 空 | legacy 模式全局 Bearer Token（空则不鉴权） |
| `CHENMANUS_OIDC_ISSUER_URI` / `CHENMANUS_OIDC_AUDIENCE` | 空 | OAuth2 模式的 OIDC 发行方与受众 |
| `CHENMANUS_APPROVAL_ENABLED` | `true` | 是否启用高风险操作审批 |
| `CHENMANUS_APPROVAL_REQUIRED_TYPES` | `DEPLOY,PURCHASE,PAYMENT` | 需要审批的步骤类型 |
| `CHENMANUS_APPROVAL_REQUIRED_KEYWORDS` | 发布/部署/支付/删除等 | 触发审批的关键词（中英文） |
| `CHENMANUS_MAX_PARALLEL_STEPS` | `4` | 单任务并行步骤上限 |
| `CHENMANUS_MAX_ACTIVE_TASKS_PER_TENANT` | `20` | 每租户活跃任务配额 |
| `CHENMANUS_QUEUE_POLL_MS` | `250` | 队列轮询间隔 |
| `CHENMANUS_ARTIFACT_ALLOWED_ROOT` | `./data` | 制品允许访问的根目录（防目录穿越） |

> 完整配置见 `src/main/resources/application.yml`。

---

## HTTP API 概览

所有接口前缀为 `/api`，统一返回 `{ code, message, data, time }`。

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/tasks` | 创建任务（prompt、tenantId、userId、sessionId、priority） |
| GET | `/tasks` | 查询任务列表（按身份范围过滤） |
| GET | `/tasks/quota` | 查询当前租户配额与活跃任务数 |
| GET | `/tasks/{taskId}` | 任务详情（含步骤、指标） |
| POST | `/tasks/{taskId}/pause` / `/resume` / `/cancel` | 暂停 / 恢复 / 取消 |
| POST | `/tasks/{taskId}/approve` / `/reject` | 高风险步骤批准 / 驳回 |
| GET | `/tasks/{taskId}/events` | SSE 实时事件流（`text/event-stream`） |
| GET | `/tasks/{taskId}/events/history` | 历史事件（断线重放） |
| GET | `/tasks/{taskId}/artifacts/{artifactId}/download` | 下载制品 |
| GET | `/tasks/{taskId}/artifacts/{artifactId}/preview` | 预览制品 |
| GET | `/tasks/admin/dlq` | 死信队列列表（管理员） |
| POST | `/tasks/admin/dlq/replay` | 重放死信任务（管理员） |

---

## 测试

```bash
# 离线单元测试（默认行为）：pom.xml 已排除 ChenManusTest
.\mvnw.cmd test

# 显式运行真实 LLM 集成测试（会产生费用；-Dtest 会覆盖 pom 中的 excludes）
.\mvnw.cmd test "-Dtest=ChenManusTest"

# 前端类型检查与构建
cd chen-ai-agent-frontend
npm run type-check
npm run build
```

`pom.xml` 的 surefire `excludes` 已默认排除 `ChenManusTest`，因此直接执行 `.\mvnw.cmd test` 不会触发真实模型调用。需要运行它时显式加 `-Dtest=ChenManusTest`（Surefire 的 `test` 参数会覆盖 `excludes`），并先配置有效的 `AI_DASHSCOPE_API_KEY`；该测试自身排除了 Chroma 自动配置，无需启动 Chroma，但仍会联网并产生费用。CI 见 `.github/workflows/ci.yml`。

---

## Docker 部署

- `docker-compose up -d`：启动 PostgreSQL、Redis、Chroma、后端与前端（生产构建）。
  - **必须先设置 `API_KEY`**：compose 使用 `${API_KEY:?...}` 强制校验，未设置会直接报错退出，避免 legacy 模式在空 Key 下放行任务 / 上传 / 质检接口。
  - 后端与前端端口默认只发布到宿主机回环地址（`127.0.0.1:8123`、`127.0.0.1:5173`），局域网无法直接访问；需要对外提供服务时，请显式调整端口绑定并另配鉴权与反向代理。
  - `backend` 通过 `SPRING_AI_VECTORSTORE_CHROMA_CLIENT_HOST=http://chroma` / `..._PORT=8000` 连接 compose 内的 `chroma` 服务（容器内的 `127.0.0.1` 不可用）；`depends_on` 已配置 `condition: service_healthy`，后端会等 Chroma 的 `/api/v2/heartbeat` 健康检查通过后再启动。
- 仅后端：`docker build -t chen-ai-agent .`
- 仅前端：`docker build -f Dockerfile.frontend -t chen-ai-agent-frontend ./chen-ai-agent-frontend`
- 生产环境使用 `--spring.profiles.active=oauth2` 并配置 OIDC 发行方、受众与 `CHENMANUS_LEGACY_ADMIN_TOKEN`。

生产建议：关闭 Swagger（`springdoc.api-docs.enabled=false`）、启用 HTTPS、配置外部 PostgreSQL 与 Redis、通过环境变量注入所有密钥。

---

## 安全与多租户

- 每个请求携带 `tenantId` / `userId` / `sessionId`（`X-Tenant-Id` 等请求头或查询参数），任务、事件、制品均按身份隔离。
- **legacy 模式**：全局 Bearer Token（`API_KEY`）；为空时本机直接启动不鉴权，docker-compose 默认强制要求非空。管理接口需 `X-Admin-Token`（`CHENMANUS_LEGACY_ADMIN_TOKEN`，未配置时管理接口关闭）。
- **oauth2 模式**：Spring Security 资源服务器校验 JWT，按角色限制管理接口。
- 制品访问限制在 `CHENMANUS_ARTIFACT_ALLOWED_ROOT` 内，防止路径穿越。
- 终端执行、发布、购买、支付等动作受审批策略约束，必须人工确认。

---

## 开源协议

[MIT](LICENSE)。本项目免费开源，没有任何形式的付费行为。
