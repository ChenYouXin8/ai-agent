# 工业质检 Agent 链路联调报告

> 项目：chen-ai-agent（Spring Boot 4 + Spring AI 2.0）
> 场景：铝型材表面缺陷质检（YOLOv11n 六类）
> 时间：2026-11-29
> 结论：端到端跑通，任务状态 `COMPLETED`，验收通过

---

## 1. 改造后的链路

```
POST /api/quality/inspect
        │  {imagePath, batchNo, reviewThreshold}
        ▼
QualityInspectionController           ← 新增：把一张图翻译成一次受约束的质检任务
        │  预置固定 2 步 DAG（跳过 LLM 规划）
        ▼
TaskManager / TaskRuntimeService      ← 复用：调度、并发、审批、恢复、死锁、审计（未改）
        │
        ├─ Step 1  INSPECTOR  调 detectDefects → 汇总六类 → 出 Markdown 报告
        │           │
        │           ▼  HTTP
        │      DefectDetectionTool → http://127.0.0.1:8010/predict
        │           │  {status, total, defects[], summary}
        │           ▼  三态：ok 有检出 / ok 空检出 / error
        │      defect_service.py（毕设侧新增 serving/，复用 app.core.detector.Detector）
        │
        └─ Step 2  人工复核确认（approvalStatus=PENDING，依赖 Step 1）
                   → 任务挂起 WAITING_USER，人工 approve 后才继续
                        │
                        ▼
              QualityReportValidator（新增）确定性验收 → COMPLETED
```

**改造原则**：只加外壳，`TaskRuntimeService` 的调度 / 重试 / 审批 / 死信 / 锁 一行没动。

---

## 2. 契约（三态，防 Agent 死循环的关键）

| 场景 | status | 关键字段 | Agent 行为 |
|---|---|---|---|
| 检出缺陷 | `ok` | `total>0`、`defects[]`、`summary{}` | 正常出报告 |
| 未检出 | `ok` | `total=0`、`defects=[]` | 判「未检出」为**正常结果**，不重试、不补写 |
| 检测失败 | `error` | `reason`、`detail` | 停止判定，写明失败原因，禁止编造 |

空检出必须是 `ok` 而不是 `error`，否则 Agent 会把「这张图没缺陷」当成工具故障反复重试。

---

## 3. 实测记录（本机，GPU device=0）

| # | 图片 | 工具返回 | 报告关键数字 | 审批 | 终态 | 耗时 |
|---|---|---|---|---|---|---|
| 1 | img1076 | 碰凹 0.5176 + 起皮 0.3902 | total 2；最高 0.5176 | 触发（低于 0.60） | 首版 FAILED（Reviewer 漂移） | 149s |
| 2 | img1076 | 同上 | 同上 | 触发 | FAILED（缺裂纹类别统计） | 62s |
| 3 | img1076 | 同上 | 六类齐全，最高 0.5176 | 触发 | FAILED（Reviewer 追加新要求） | 61s |
| 4 | img1085 | 裂纹 0.8368 | total 1；裂纹 0.8368 | 触发（裂纹必审） | **COMPLETED** | 30.9s |

第 4 次完整数据（`task_706e24bb11e2`）：

- 模型调用 2 次，输入 8468 tokens，输出 749 tokens，总耗时 30.9s
- Step 1 报告：六类逐类列出（未检出写 0），`检出总数 1`，`裂纹 0.8368`
- 审批：`WAITING_USER` → `POST /approve` → `QUEUED` → `RUNNING`
- Step 2：写明「人工复核：已批准」，处置建议「报废」
- 验收：`{"passed":true,"feedback":"质检报告通过字段校验：6 类齐全、含总数与置信度、含处置建议"}`

**报告内的检测数字与 Python 服务返回逐位一致**（0.8368），说明数字是工具透传，没有被 LLM 二次生成。

---

## 4. 联调中暴露并修掉的 4 个问题

| 现象 | 根因 | 修法 |
|---|---|---|
| 第一次 POST 直接 500 | `record` 里 `double reviewThreshold` 是基本类型，请求不传该字段时 Jackson 3 报 `Cannot map null into double` | 改 `Double` 包装类型 + 判空 |
| 第二次 500，message「Format specifier `%.2f`」 | 改 prompt 时新增了一个 `%.2f` 占位符，`formatted()` 实参没跟着加 | 补齐第五个实参 |
| 5 步 DAG 全部输出「任务已…完成」 | Planner 现编 5 步 + 每步都收到完整原始任务 → 每步都想把整件事做完，并在 Step 1 就 `doTerminate` | 质检改为**预置固定 2 步**，跳过 LLM 规划；prompt 明确禁 `doTerminate` |
| 同一份报告三次验收结论都不同（缺裂纹 → 缺处置依据 → 报告不该含复核步） | `TaskReviewerService` 是纯 LLM 验收，每次调用标准漂移，越验越严 | 新增 `QualityReportValidator`，质检场景走**规则校验**（六类齐全 / 含总数 / 含置信度 / 含处置建议），同一份报告永远同一结论 |
| 空检出报告写「检出总数 0」，容易被读成「这批合格」，实际 img1006 有 2 个碰凹 GT 未检出 | 工具如实返回空，但措辞把「没看到」说成了「没问题」，线上一漏检就是批量事故 | prompt + 验器同时约束：空检出只能写「未检出缺陷，建议人工抽样确认」，整份报告禁止出现「合格 / 放行」；验器加两条硬校验（缺人工确认 / 出现合格均判失败） |

第 4 条是这次最有价值的一处改动：**LLM 自由验收在工业场景不可用**，因为它是不可复现的。质检的验收标准本来就是确定的，应该用规则而不是让模型自由发挥。

---

## 5. 启动依赖（换机器复现必看）

三个进程必须都在：

```cmd
:: 1) 检测服务（必须用毕设 venv 的 python，系统 python 没装 ultralytics）
cd D:\projectt\Aluminum_Defect_YOLOv11
serving\start_service.cmd                 :: 监听 8010，首次 CUDA 预热约 33s

:: 2) Chroma（Spring AI 的 vectorStore bean 连不上会直接启动失败）
chroma run --path D:\projectt\chen-ai-agent\data\chroma --port 8000 --host 0.0.0.0

:: 3) 应用（8123，context-path=/api）
D:\projectt\chen-ai-agent\start-local.cmd
```

**踩坑**：`chroma run` 默认 `--host localhost`，新版只监听 IPv6，Spring AI 配的是 `127.0.0.1:8000`，会 `Connection refused` 导致整个应用起不来。必须显式 `--host 0.0.0.0`。

Redis(6379) 没起不影响：分布式锁 fail-closed，单机模式走本地队列。

### 换模型（OpenAI 兼容网关）

模型只由 `application-local.yml` 的三个字段决定，代码不动：

```yaml
spring.ai.openai.base-url: https://<网关域名>/v1
spring.ai.openai.api-key:  <key>
spring.ai.openai.chat.options.model: <模型名>
```

**两个必须知道的坑**

1. **base-url 要带 `/v1`**。Spring AI 只在 base-url 后追加 `/chat/completions`，不会补 `/v1` 前缀。写成 `https://网关:2300` 会得到 `404 {"detail":"Not Found"}`——这个 404 来自网关的 FastAPI 默认路由，不是模型不存在，很容易误判。
2. **聚合网关通常没有 `/v1/embeddings`**。Chroma 向量记忆依赖 embedding，缺失时 `TaskMemoryService` 的 add/search 都会抛异常，但两处都有 catch，降级为「只写本地 Markdown」，质检链路不受影响（已实测）。

另外，网关的模型别名不一定等于官方名。例如请求 `Qwen/Qwen3.8-Flash-Next-Uncensored` 会返回
`The model ... does not exist. Valid aliases: Qwen/Qwen3.8-Flash-Next`——**别名错误时网关会直接把可用别名告诉你**，按提示改即可。

---

## 6. 当前限制（写简历前必须知道）

1. **单图、同步**：一次一张，批量检测与目录监听未做；前端已支持上传与结果可视化。
2. **无评测集**：成功率 / 平均耗时 / 单张成本都还没有统计口径，现在只有散点记录（见评测报告）。
3. ~~审批是必经的~~：已改为按需审批（见第 9 节），只有裂纹 / 低置信度 / 判废才需要人点。
4. **Chroma 是硬依赖**：`TaskMemoryService` 构造注入 `vectorStore`，没有它应用起不来（记忆降级逻辑只处理运行期异常，不处理 bean 创建失败）。
5. **GPU 首次加载慢**：预热 33s，冷启动体验差，需要改成长驻进程或延迟预热。

---

## 7. 前端质检工作台（新增）

路由 `#/quality`，侧栏「质检工作台」。三步交互，每步对应一个接口：

| 步骤 | 用户动作 | 接口 | 耗时 |
|---|---|---|---|
| 1 | 上传 / 拖拽图片 | `POST /quality/upload`（multipart） | 毫秒级 |
| 2 | 自动直连检测并画框 | `POST /quality/detect` | 100–260 ms |
| 3 | 提交 Agent 质检任务 | `POST /quality/inspect` | 20–35 s（2 次模型调用） |

**为什么上传后立刻检测、不等 LLM**：让「模型看到什么」先于「Agent 说什么」呈现。等待 LLM 的 20 多秒里界面不至于空白，也让演示时能先讲检测框、再讲报告。

新增三个接口（`QualityInspectionController`）：

- `POST /api/quality/upload`：`multipart/form-data`，字段 `file`，返回 `imageId / imageName / size / imageUrl`；上限 20MB（`spring.servlet.multipart`，默认 1MB 会直接 413）
- `GET /api/quality/image/{imageId}`：回显原图；`imageId` 只接受 32 位十六进制，且解析结果必须落在 `data/quality-uploads/` 内，避免借回显接口读任意文件
- `POST /api/quality/detect`：`{imageId, batchNo}`，直连检测服务并原样返回结构化 JSON（含 `bbox`），与 Agent 链路共用 `DefectDetectionTool`，保证「前端看到的框」与「报告里的数字」同源

`/quality/inspect` 新增可选 `imageId`，与原有 `imagePath` 二选一，旧调用方式不受影响。

**两个实现取舍**

1. 画框用百分比定位而非 SVG `viewBox`：原图 2560px 宽，按 viewBox 缩放后 4 单位线宽只剩 1px 左右；百分比 + 固定 2px 边框、10px 标签，任何尺寸下都可读。
2. Markdown 渲染关掉 `linkify` 并把 `normalizeLink` 改成恒等：markdown-it 依赖 Node 内置 `punycode` 处理国际化域名，浏览器构建里该模块被外部化为空对象，报告里一旦出现图片/链接路径就会抛错。外层再包 try/catch 兜底为纯文本，宁可丢样式也不能白屏。

---

## 8. 联调暴露的第 5 个问题：补救步骤永远无效

**现象**：前端跑全流程，任务出现 3 个步骤，第 3 步是运行时自动追加的「补救与修正」，报告在第 3 步里完全正确，但任务终态仍是 `FAILED`。

**根因**：`QualityReportValidator` 固定读 `sequence == 1` 的输出。第 1 步被模型提前收尾（只回一句「任务已经完成，质检报告已生成。」），真正的报告落在补救步，验收器看不见——补救机制形同虚设。

**修法**：验收对象改为「最终执行步」。

- 排除人工复核闸门（`approvalStatus != NONE`）：复核步只是复述结论，把它当报告来源会掩盖执行步的真实缺失，也可能让编造的数字蒙混过关
- 在剩余步骤中取「序号最大、且含『检出总数』」的那一步

回归测试 `QualityReportValidatorTest`（6 个用例）覆盖：正常 2 步通过、补救步通过、复核步编造数字不通过、空检出缺人工确认不通过、空检出含「合格」不通过。前端 `reportStep` 用同一口径，保证「界面展示的报告」与「验收器判定的报告」是同一份。

**修复后实测**（前端链路，img1076，碰凹 0.5176 + 起皮 0.3902）：

| 项 | 值 |
|---|---|
| 步骤数 / 终态 | 2 / `COMPLETED` |
| 验收 | `PASS` —「6 类齐全、含总数与置信度、处置结论合规」 |
| 耗时 / 模型调用 | 34.9 s / 2 次 |
| 前端控制台错误 | 0 |

---

## 9. 按需审批：把「每次必审」改成「可疑才审」

**问题**：原实现把人工复核闸门写死为 `ApprovalStatus.PENDING`，每张图都要人点一次批准。产线上良品占多数，这等于把人变成流水线的一个环节。

**做法**：不改核心运行时，加一个策略接缝。

```
TaskRuntimeService.runPendingSteps()
  └─ 每轮调度前 → for (StepGatePolicy p : policies) p.adjust(task)
        └─ QualityApprovalPolicy：读执行步报告 → 放行 / 保持等待
```

`StepGatePolicy` 是通用接口（`task` 包），运行时只负责调用，不认识任何质检规则。放行的实现是把闸门步骤标记为 `SKIPPED`，运行时因此不会执行它，**省掉第二次 LLM 调用**；原因写入 `approvalNote`，事件流里也留一条。

**判定规则**（全部基于已落盘的报告，不额外调模型）

| 条件 | 结论 | 理由 |
|---|---|---|
| 报告缺字段 / 解析失败 | 需审批 | 无法判定就交给人，不做乐观假设 |
| 检出裂纹 | 需审批 | 结构性缺陷，漏判代价最高 |
| 空检出 | 自动放行 | 报告已写明「建议人工抽样确认」，抽样是离线统计动作，不该阻塞任务 |
| 任一类最高置信度低于阈值 | 需审批 | 模型自己都不确定 |
| 处置结论含「报废」 | 需审批 | 判废是最贵的决策，必须留人签字 |
| 其余（有检出、无裂纹、置信度达标、仅返工） | 自动放行 | 可自动流转 |

**效果**（同一组 20 张，同一模型）

| 指标 | 每次必审 | 按需审批 |
|---|---|---|
| 人工介入 | 20 次 | **9 次**（−55%） |
| 模型调用 | 40 次 | **29 次**（−27%） |
| 耗时 P50 | 26.2 s | **16.0 s**（−39%） |
| Token 总量 | 225 528 | **148 440**（−34%） |
| 验收通过率 | 100% | 100% |

明细见 `docs/quality-eval-report.md` 第 8 节。

**两个在改造中暴露的真问题**

1. **验收器把免责说明当成违规**：报告写「未检出不代表合格或放行」，全文关键词匹配直接判失败。改成只在「处置结论」段落查禁词——规则要拦的是结论，不是措辞。
2. **模型把处置结论推给复核步**：低置信度时执行步只写「建议人工复核」，导致执行步报告缺处置结论、验收失败、补救也救不回来（补救步只回了一句「任务已完成」）。修法是在提示词里明确：有检出时必须二选一给出「返工」或「报废」，复核是流程动作不是结论。修复后同一用例复测通过。

---

## 10. 下一步（按性价比排序）

1. 建 20–25 张带标注的评测集，跑 20 次连跑，出三张表：类别召回、平均耗时、单张 token 成本 —— 这是简历上唯一能写的「量化结果」。
2. ~~把审批从「每次必审」改为「裂纹或低置信度才审」~~ **已完成**（见第 9 节）。
3. ~~补一个上传页，让演示不依赖 curl~~ **已完成**（见第 7 节）。
4. README 补质检用法与上面的启动依赖。
