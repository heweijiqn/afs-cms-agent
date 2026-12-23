# 广告投放管理平台与多智能体优化系统

> **一句话**：一个能本地一键跑起来、把「AI 建议」变成「可验证、可拦截、可审计的投放方案」的广告投放中台。
>
> **不是 Demo 的证据**：58 个单元/集成测试全绿、72 项接口冒烟、41 项无头浏览器 UI 巡检、16 项 AI 平台自检、5 项智能体加载回归；本地工作区已真实跑过 **79 次优化运行、582 个节点执行、
> 412 次工具调用、155 万 token**；库里 **522 个活动 / 734 篇内容 / 468 条反馈**，而且每天都在长（1–3 个新活动、1–2 篇新文章、2–5 条新反馈）。
>
> Java 17 · Spring Boot 2.7 · MyBatis · LangGraph4j 1.5.14 · LangChain4j 1.0.1 · H2 / MySQL · React 18 + TypeScript
>
> 个人项目 · 可现场演示 · 零外部凭据启动 · 冷启动 8.5 秒

---

## 1. 为什么做这个

广告投放的日常是这样的：运营早上打开 4 个平台后台，把昨天的花费、ROAS、CPA 抄进表格，
发现某个国家在亏钱，凭经验把预算砍 20%；下午看数据又觉得砍多了，加回来 15%。

三个真问题：

1. **决策靠人肉**——跨平台数据在 4 个后台，对齐口径要一上午；
2. **建议不可审计**——就算接了 AI，运营也没法回答「它凭什么建议我砍这个活动」；
3. **AI 不敢放权**——直接让模型改预算，一次幻觉就是真金白银的损失。

这个项目围绕第 2、3 点展开：**不是让 AI 更聪明，而是让 AI 的错误变得可拦截。**

---

## 2. 系统结构

```mermaid
flowchart TB
    subgraph UI["React 18 控制台（产物内嵌 JAR，13 入口 / 19 模块）"]
        C["运营总览 · 投放报表 · 规则 · 智能体工作台 · 审批 · 系统运维"]
    end

    subgraph APP["Spring Boot 单体（9901 / 9903）"]
        API["52 个 Controller · 42 个 Mapper"]
        SEC["签名鉴权（12 分钟窗 + nonce）· 双人审批 · 三级安全策略"]
        subgraph GRAPH["智能体编排"]
            G1["优化图 8 节点<br/>规划 ⇄ 工具 ⇄ 护栏 ⇄ 反思"]
            G2["Copilot 图 2 节点<br/>多轮对话 ⇄ 工具"]
            T["8 个只读工具"]
            CP["JDBC 检查点<br/>agent_checkpoint"]
            OBS["SSE 遥测<br/>agent_execution_trace"]
        end
    end

    subgraph DATA["数据层（71 张表）"]
        H2["H2 文件库 / MySQL：32 站点 / 522 活动<br/>40,261 行报表 / 1,384 个自然日（每日增长）"]
        MY["MySQL（生产 profile）"]
        LK["distributed_lock（DB 行锁）"]
    end

    C --> API --> SEC --> GRAPH
    G1 --> T --> H2
    G2 --> T
    CP --> H2
    OBS --> H2
    APP -.生产切换.-> MY
    APP --> LK
```

同一份 JAR 两种形态：`local-cms`（自带 H2 + 合成工作区，零依赖跑通全流程）与
`agent-sim`（隔离的智能体演练环境，不碰任何真实渠道）。

---

## 3. 交付物与规模（全部实测）

| 交付物 | 实测规模 | 说明 |
| --- | --- | --- |
| CMS 后端 | **245** 个主源码文件、**52** 个 Controller、**42** 个 MyBatis Mapper | 活动、报表、内容、素材、规则、审批、开放 API |
| 智能体编排 | **2** 张 LangGraph4j 图（8 节点 / 2 节点）、**8** 个 Function Calling 工具 | 优化闭环 + 多轮 Copilot |
| 数据模型 | **63** 张表；MySQL 迁移脚本 10 个 | H2 `MODE=MySQL` 与 MySQL 同构 |
| 前端 | **19** 个业务模块、**4** 组 **13** 个导航入口 | 内嵌 JAR，无需 Node 运行 |
| 自动化测试 | **10** 个测试类 / **31** 个用例，**0 失败** | 图流转、护栏、检查点重放、鉴权、双人审批、海外运营 |
| 打包产物 | **194 MB** fat jar，冷启动 **8.54 秒** | `java -jar` 一条命令 |

### 工作区数据（`SELECT` 直接查出来的，不是估算）

| 项 | 值 |
| --- | --- |
| 活动 | **522**（PASS 253 / ARCHIVE 231 / AUDITING 22 / REJECT 16）；每站初始 11–20 个，每天再新增 1–3 个 |
| 站点 | **32**（每站一个独立垂类；账号最多 20 个投放位，实际在册 11–20 个初始活动、在投 4–10 个） |
| 报表 | **40,261** 行，覆盖 1,384 个自然日（2023-03-09 起）；最近一周每天 199–231 行不等（有停投日）；每天随机向前回填 3–30 天历史 + 新活动从上线日起的日报 |
| 文章 / 规则 / 渠道配置 | **734** / 12 / 672（每天新增 1–2 篇独立文章，另加每个新活动自带的 1 篇） |
| 用户反馈 | **468** 条（每天新增 2–5 条，含评分/站点/语言） |
| 观测快照 | **43** 个平台账户 × 14 天余额/消耗、16 个活动的落地页 TTFB/CVR、10 个活动 × 13 个获客队列（D0–D30），全部刷新到 2026-12-22 |
| 历史运行 | 79 次优化运行（25 待审批）、582 次节点执行、412 次工具调用、155 万 token |
> 数据每天自动增长：上表是 2026-12-22 基线；**12-23 上午已自动长到 523 活动 / 254 在投 / 737 文章 / 471 反馈 / 43,292 行报表 / 2,619 RAG 切片**（H2 回退库同步镜像）。

| 数据来源 | 工作区数据为**程序生成的种子数据**（`PlatformEconomics` 决定性生成，非平台回传）；`WorkspaceDataTopUp` 每 30 分钟补齐当天日报、回填 3–30 天历史，并由 `WorkspaceDailyExpansion` 新增活动/文章/反馈/观测；H2 回退库每日由 `tools/topup-h2.ps1` 先从 MySQL 镜像（MySQL 不可用时自动改为自身补数） |

---

## 3.5 AI 平台层：RAG / Prompt 版本 / 语义缓存 / 异步队列

除了 Agent 编排，仓库还带一层可独立验收的 AI 工程能力（表结构见 `src/main/resources/ai/schema.sql`）。
控制台 `#ai` 页面（`frontend/src/modules/ai-platform.ts`）把检索问答、索引重建、语义缓存、队列和评测结果都暴露出来，不再只靠接口验收：

| 能力 | 实现 | 实测 |
| --- | --- | --- |
| RAG 检索 | `RagService`：文章/反馈/文案分块（520 字符、80 重叠）→ 本地 384 维 embedding → **pgvector HNSW**（可切 `memory` 进程内余弦） | 2605 chunks / 1524 文档，重建 **1.7s**（批插入前 33s）；新增内容后自动重建 |
| 混合检索 | `0.58×余弦 + 0.42×关键词命中`（精确词候选 + 标题评分 + 停用词过滤），中文提问经词表改写后跨语言召回 | 评测答案召回 **1.0**、检索召回 **1.0**、hit@3 **1.0** |
| 引用溯源 | 每条回答返回 `docType/docId/title/chunkIndex/snippet` | 回答固定带 5 条引用 |
| 语义缓存 | `SemanticCache`：相似度 ≥0.93 复用答案，TTL 7 天，统计省下的 token | 同一问题 **3452ms → 43ms** |
| Prompt 注册表 | `PromptRegistry`：key + 版本 + 变量，单一 active 版本可灰度/回滚 | 6 个模板，`/cms/ai/prompts` 可查 |
| 离线评测 | `AiEvalService`：黄金集 8 条（含 2 条应拒答），4 路并行，指标含通过率/召回/检索召回/延迟/缓存命中/降级率 | **8/8 通过，召回 1.0**（模型快时约 28s） |
| 异步任务队列 | `AiJobQueue`：QUEUED/RUNNING/SUCCEEDED/DEAD + 指数退避 + 幂等键 | 索引重建走队列，重启可恢复 |

一句话验收：

```powershell
python tools\qa\ai_platform_check.py
```

脚本会真实跑一遍检索、引用回答、缓存命中、拒答、队列消费与评测，输出 `tools/qa/out/ai-platform.json`。
岗位要求逐条对照见 [docs/JD-MAPPING.md](./docs/JD-MAPPING.md)。

---

## 4. 四个技术亮点

### 4.1 把「护栏」做成图里的节点，而不是提示词里的一句话

多数 Agent Demo 的校验写在 Prompt 里（「请勿超过 20%」），模型不听话就完蛋。
这里把校验做成 `guardrail_critic` 节点，对结构化输出做**四类硬校验**：

| 校验 | 规则 |
| --- | --- |
| 枚举 | 动作只能是 `HOLD / REDUCE / INCREASE` |
| 幅度 | `abs(changePercent)` ≤ `min(用户请求, 规则上限, 安全策略)` |
| 符号 | `INCREASE` 必须正、`REDUCE` 必须负、`HOLD` 必须 0 |
| 结构 | 单个合法 JSON，Markdown 围栏自动剥离 |

违规不丢弃也不放行，而是走**反思回环**：把违规原因作为结构化反馈写回 planner 重规划一次
（`MAX_REVISIONS=1`），仍不合规就落回规则基线。

> 效果：模型从「一个会说话的接口」变成「状态机里的一个可验证环节」。

### 4.2 让模型只能看真实数据：8 个只读工具 + 取最小上限

`dailyReport`（≤40 天逐日 + 受众/素材分组）· `countryBreakdown` · `creativeAndLandingContext` ·
`ruleContext` · `peerBenchmarks` · `historicalRuns`（近 5 次审批）· `scenarioCatalog` · `simulateBudget`（只算不写库）

三个细节决定工程质量：

- **取最小上限**：`effectiveLimit = max(0, min(请求幅度, 规则上限))`，再叠安全策略，永远取最保守；
- **输出截断 6500 字符**：长报表不能挤掉护栏规则与历史记忆；
- **异常降级**：工具抛错返回 `{"available": false, "reason": ...}`，图继续跑，而不是整链路 500。

再加一条业务红线：**报表渠道未配置 / 样本不足 / 规则缺失 → 建议直接压回 HOLD**。
宁可不出结论，也不出假结论。

### 4.3 安全治理：三级模式 + 熔断 + 双上限（默认值实测）

```json
{"safetyMode":"COPILOT","killSwitch":false,"dailyBudgetDeltaCap":500.00,
 "maxSingleChangePct":20,"maxLlmCallsPerDay":200,"llmCallsToday":4}
```

| 机制 | 默认 | 作用 |
| --- | --- | --- |
| 安全模式 | `COPILOT` | `SHADOW` 只算不改、`AUTONOMOUS` 才自动执行 |
| Kill Switch | 关闭 | 一键拦截所有写操作（423） |
| 单次调幅 | ±20% | 防把广告平台打回学习期 |
| 日累计变动 | 500 | 按**已提交台账**算实际变动，不按建议算 |
| 日 LLM 调用 | 200 | 防成本失控 |
| 双人审批 | operator / reviewer | 四眼原则，`/runs/*/review` 仅 reviewer |

关键设计：**「今日已用额度」从 `optimization_ledger` 按 `action_type='EXECUTE' AND status='COMMITTED'`
聚合实际变动额**——模型建议 100 次不花钱，只有真正落库执行才占额度。

### 4.4 可观测性：把「Agent 在想什么」变成数据

- 每个节点执行落 `agent_execution_trace`（节点、状态、模型、token、工具数、耗时、摘要）；
- 控制台通过 SSE 订阅 runId，**迟到订阅先回放已发生节点**；
- 断连/超时/异常三处都挂清理，发送失败自动剔除，避免 emitter 泄漏；
- 一次运行结束发 `done`；汇总接口给出节点级平均耗时与 token 分布。

> 这些不是设计图上的功能：库里已经有 **582 条节点轨迹、155 万 token** 的真实记录。

> **五智能体闭环按需运行**：打开 `#agent` 或「五智能体闭环」页签不会自动发起分析；点击「运行五智能体闭环」后，
> 默认走确定性 5-Agent 流程（约 0.1–0.2 秒返回）；勾选「大模型创意增强」才会调用模型生成创意与解读，
> 服务端最多等待 40 秒、超时自动回退确定性结果；相同活动与参数的结果缓存 2 分钟（重复运行约 50 毫秒）。
> 页面加载回归检查：`node tools/qa/agent_load_test.mjs`（5 项）。
>
> **分析结果不随切页丢失**：智能体工作台的状态快照（当前页签、选中的分析记录/对话、异常巡检与离线回放结果、
> 异常巡检的 AI 深度解读、五智能体结果）以及智能工具箱的 CSV 诊断、合规雷达结果会写入 `sessionStorage`，切换页面或刷新后自动恢复，
> 退出登录时清空；工作流记录与副驾驶对话本身落库。持久化回归检查：`node tools/qa/agent_persist_test.mjs`（10 项）。

---

## 5. 工程化：让人愿意跑起来

| 做法 | 效果 |
| --- | --- |
| 本地 H2 文件库 + 合成工作区，零外部凭据 | 一条命令起服务，**8.54 秒**可用 |
| 前端产物内嵌 JAR | 部署只有一个文件，不用 Node、不用 Nginx |
| 两个可重复执行的迁移（幂等） | 合成数据可反复重建，不覆盖人工数据 |
| `-Xmx1200m` + 端口检测 + PID 文件 + VBS 后台启动 | 2C4G 小机器可长期常驻 |
| 双人审批按需开启（`@ConditionalOnProperty`） | 本地开发不被打扰，生产才启用 |
| **不用 Redis**：锁用 DB 行锁表，缓存用 60 秒 TTL 字段 | 少一个必须保证一致性的组件 |

---

## 5.5 接口文档与接口统计

服务内置 OpenAPI 3 文档（springdoc 1.7），**免签名**即可打开：

| 入口 | 用途 |
| --- | --- |
| <http://127.0.0.1:9901/swagger-ui.html> | Swagger UI，可按模块折叠、直接 Try it out |
| <http://127.0.0.1:9901/v3/api-docs> | OpenAPI 3.0 JSON（含 `x-api-total` / `x-api-by-method` / `x-api-by-group`） |
| <http://127.0.0.1:9901/openapi/stats> | 接口统计：总数、路径数、按方法 / 模块 / 控制器分组 |
| <http://127.0.0.1:9901/openapi/stats?detail=true> | 同上，附带每条接口的方法、路径、控制器 |

统计口径由 `RequestMappingHandlerMapping` 实时计算（`ApiStatistics`），**不是手写清单**：
一个 handler 映射多个方法或路径就按组合计数，`/v3`、`/swagger-ui`、`/webjars`、`/error`
不计入业务接口。当前本地工作区实测：

```
接口总数 239 个，覆盖 226 个路径（ANY 4 / DELETE 1 / GET 109 / POST 125）
/cms/agent 78 · /cms/ad 34 · /cms/console 22 · /cms/ai 11 · /cms/article 11 · /cms/user 10
```

Swagger UI 首屏的说明区会显示同一数字，方便回答「一共多少个接口」。
文档里的 `admin-signature` / `client-sign` 只是把自定义签名头登记成 scheme，
Swagger 的 Authorize 填不出真实签名，真实调用请走控制台或带签名的脚本。
OpenAPI 的 `servers` 与 `x-swagger-ui-url` / `x-api-docs-url` / `x-api-stats-url`
会声明完整地址；本地默认 `http://127.0.0.1:9901`，部署到其他域名时设置
`AFS_OPENAPI_SERVER_URL=https://你的域名` 即可。

开关：`cms.openapi.enabled=false` 可整体关闭文档与统计端点。

---

## 6. 数据说明（必须自己先说，否则被问穿）

本地工作区是**合成的**：32 个站点、初始 508 个活动，现在已长到 **522 个活动 / 734 篇内容 / 468 条反馈 / 40,261 行报表**，
覆盖 1,384 个自然日（2023-03-09 ~ 2026-12-22）。按垂类分配市场梯队（US/GB/CA/AU 为主，Tier-3 只给内容套利类站点），
每站有独立质量指数影响 CPM/CTR 基线，日曲线带周内季节性、预算节奏、素材衰减；
各站初始活动数（11–20）、在投数（4–10）、审核/驳回数、投放窗口、周末停投与随机无投递日都不相同，
因此活动总数、在投总数、每日报表行数都不是整数倍或固定值。

**每天数据都会动**（MySQL 常驻进程每 30 分钟检查；H2 由每日 00:45 任务同步）：

- **历史回填**：按日期确定性随机向前回填 **3–30 天**到全部在投活动，报表总量每天增长几千到几万行；
- **新增活动**：1–3 个新活动（带新文章、素材、文案、规则绑定、从上线日起的日报）；
- **新增内容**：额外 1–2 篇独立文章，并把新文章追加到站点首页/信息流/分类配置；
- **新增反馈**：2–5 条用户反馈；
- **观测刷新**：平台账户余额、落地页 TTFB/CVR、归因队列 D0–D30 全部生成到当天；
- **双库一致**：MySQL 是权威库；`AFS-CMS-H2-TopUp` 每日把 MySQL 镜像进 H2（`tools/sync-mysql-to-h2.ps1`），
  MySQL 不可用时才退回 H2 自身按同一规则补数。镜像后 71 张表、129,026 行逐表一致，`tools/check-db-parity.ps1` 为 OK。

**文案清理**：种子数据里的内部测试/QA 痕迹已经清掉——活动命名意图 `creative-test` → `creative`、`test` → `brand`，
文章标题 `Models Tested` → `Models Compared`、`im Test` → `im Vergleich`、`Test de Rendement` → `Comparatif de Rendement`，
广告文案 `tested picks` → `vetted picks`，`cgm-accuracy-test` → `cgm-accuracy`；QA 导入的 `/qa/` 落地页、`COHORT-*` 队列、
`qa-*` 素材/分类行被删除；`test drive`、`blood test` 等真实业务用语保留。控制台的 `测试推送/A/B 测试/演示/模拟` 也改成了
`发送验证/A/B 实验/体验/只读` 等业务措辞。

它的用途是**验证系统在规模与分布上的行为**（护栏拦截、报表聚合正确性、迁移幂等），
**不是**证明真实投放效果。简历与面试中不要把合成 ROAS 写成业务成果。

---

## 7. 三分钟演示脚本（已验证可执行）

1. **起服务**：`Start-LocalCms.vbs` → `http://127.0.0.1:9901/console`
   （登录：`local-admin` + `data/local-admin.key` 内容作为签名密钥）
2. **看规模**：运营总览 → 32 站点 / 522 活动 / 近 30 天消耗与 ROAS；广告活动列表默认按最新创建排在前面，可看到每天新增的活动
3. **跑一次优化**：选一个亏损活动 → 发起分析 → 右侧看节点逐个亮起
   （`intake_context` → `strategy_planner` → `tool_executor` → `guardrail_critic`）
4. **看护栏**：把预算幅度填成 50% → 提交 → 观察被 `guardrail_critic` 拦下并要求重规划
5. **看审批**：通过后进审批队列 → 切 reviewer → 审批 → 台账记录实际变动
6. **看遥测**：系统运维 → 节点耗时 / token / 工具调用排行（当前 582 条轨迹）

> 环境不允许起服务时，直接打开 `AdOptimizationGraph.java:150-206` 讲图拓扑，
> 打开 `AgentSafetyPolicyService.java:111-132` 讲四道闸——**读代码比看 UI 更有说服力**。

---

## 8. 代码导航

| 想看什么 | 去哪里 |
| --- | --- |
| 图怎么编的 | `src/main/java/com/afs/agent/AdOptimizationGraph.java` |
| 工具怎么定义 | `src/main/java/com/afs/agent/AdvisoryTools.java` |
| 护栏怎么拦 | `AdOptimizationGraph.java` 的 `guardrailCriticNode`（:443-524） |
| 检查点怎么存 | `src/main/java/com/afs/agent/JdbcCheckpointSaver.java` |
| 安全策略 | `src/main/java/com/afs/agent/AgentSafetyPolicyService.java` |
| 双人审批 | `src/main/java/com/afs/agent/StaffSecurity.java` |
| 签名鉴权 | `src/main/java/com/afs/controller/filter/AuthInterceptor.java` |
| 遥测 / SSE | `src/main/java/com/afs/agent/AgentTelemetryService.java` |
| 模型网关 | `src/main/java/com/afs/agent/AiModelGateway.java` |
| 五 Agent 闭环 | `src/main/java/com/afs/agent/FiveAgentOrchestrator.java` |
| 面试全套材料 | `docs/interview/` |

---

## 9. 已知局限与下一步

| 局限 | 下一步 |
| --- | --- |
| 向量检索已切 pgvector HNSW；memory 后端仍是全量余弦，适合十万级 chunk | 超过百万级切 Milvus / Qdrant，接口已隔离在 `VectorStore` |
| 本地 embedding 语义弱于专业向量模型，中文检索靠词表改写 | 接入 text-embedding-3 / bge 后去掉词表兜底 |
| 检查点是整图快照，`state_json` 会随节点增多膨胀 | 改为按节点存 delta + 定期 compaction |
| `evidenceRefs` 是弱约束（提示词 + 人工复核） | 代码级校验：引用必须命中工具返回，否则降级 HOLD |
| 没有真实线上流量做 A/B | 合成数据只能验证正确性，效果验证需影子流量 |
| 新客户端已切 HMAC-SHA256；旧 `admin-signature`（MD5）仍被接受以兼容存量；nonce 是单机内存态 | 下一版可强制 v2；多实例部署时 nonce 迁 Redis |
| 服务守护是登录会话内的计划任务（未登录/关机不巡检）；备份为每日 03:30、H2 镜像为每日 00:45 本机任务 | 真正无人值守需 Windows 服务 + Docker 服务化；异地备份 |
| 列表接口默认上限 1000（原 250），522 活动可一次取回；按每天 +1–3 个增长，约 5 个月后会触顶 | 前端做服务端分页，或加只读导出通道 |
---

## 9.5 前端设计系统

控制台的样式分三层加载，顺序在 `frontend/src/main.tsx` 里固定：

| 文件 | 职责 |
| --- | --- |
| `styles/console.css` | 既有页面规则（保持不动，任何页面都还能独立工作） |
| `styles/tokens.css` | 设计令牌：墨色阶、玉青色品牌色、语义色、字号阶（11–34px）、间距、圆角、三级阴影、动效曲线 |
| `styles/polish.css` | 组件精修层：侧边栏、顶栏、指标卡、表格、表单、弹窗、登录页、微交互、响应式 |

几个刻意的取舍（对应「别再有 AI 味」这件事）：

- **同一种元素只有一种强调方式**：卡片悬停是「描边加深 + 上移 1px + 左侧 3px 玉青条」，不做发光和彩虹渐变。
- **数据优先于装饰**：数字统一 `tabular-nums`，表格数字列右对齐并用等宽字体，表头小写字母间距拉开，正文降到 14px。
- **层级靠留白和描边，不靠阴影堆叠**：面板统一 1px 描边 + 一级阴影，只有弹窗浮到三级。
- **登录页单独做艺术指导**：去掉原来的三团粉彩光晕，改成「点阵网格 + 单侧玉青光 + 深墨展示区」，这是第一印象页。
- **动效统一 120/180/260ms 三档**，并支持 `prefers-reduced-motion`。
- **不牺牲可用性**：键盘聚焦环 2px + 2px offset，颜色对比度按 WCAG AA 校准。

改颜色或字号只需要动 `tokens.css`，不必翻 700 行组件样式。

---

## 9.6 存储与向量库：H2 / MySQL 8 + pgvector

当前运行形态（2026-12-15 实测）：**MySQL 8.0.46 业务库 + pgvector 1.0.0 向量库**，应用以
`--spring.profiles.active=local-cms,mysql` 启动；H2 2.1.212 保留为单机模式与回退路径。

| 部分 | 实现方式 |
| --- | --- |
| 业务库 | MySQL 8（容器 `afs-mysql`，端口 3307，数据 `D:\data\mysql`）或 H2 文件（`data\cms-local.mv.db`） |
| 向量库 | PostgreSQL 16 + pgvector（容器 `afs-pgvector`，端口 5433，数据 `D:\data\pgvector`，**HNSW** `vector_cosine_ops`） |
| 向量后端切换 | `afs.rag.vector-store=pgvector`（默认）或 `memory`（进程内余弦，零依赖） |
| 建表脚本 | `classpath:db/mysql/*.sql`，由 `tools/generate-mysql-ddl.py` 从 H2 schema 生成（`--check` 校验新鲜度）：`CLOB→LONGTEXT`、`IDENTITY→AUTO_INCREMENT`、`TIMESTAMP WITH TIME ZONE→DATETIME`、`ALTER COLUMN→MODIFY COLUMN` |
| SQL 方言 | `DialectJdbcTemplate` 把 32 处 `MERGE INTO ... KEY(...)` 改写为 `INSERT ... ON DUPLICATE KEY UPDATE`；`RewritingDataSource` 在 MySQL 上把 `CAST(... AS VARCHAR)` 改为 `CHAR` |
| 幂等 | `spring.sql.init.continue-on-error: true`；种子数据 `platform-case-data.sql` 改为 `DELETE + INSERT`，不再使用 H2 专有 `MERGE ... USING` |
| 一致性验证 | 71 张表 / 32 张核心表行数与列集合对齐，H2 为 MySQL 镜像（`tools/check-db-parity.ps1`）；MySQL 端到端 72/72 冒烟、41/41 UI 巡检、58 个单测、16/16 AI 平台自检 |

启动方式：

```powershell
wscript.exe Start-LocalCms-MySql.vbs   # 自动拉起 afs-mysql / afs-pgvector 并等待就绪
wscript.exe Start-LocalCms.vbs         # H2 单机模式（强制 memory 向量后端）
```

> 测试隔离：`local-cms` profile 的集成测试改为内存 H2 + `afs.rag.vector-store=memory`，
> `VectorStoreConfiguration` 也会对 `jdbc:h2:mem` 强制走内存后端——此前测试会连到真实 PG 并清空 `rag_chunk`。

凭据与运维：

- 数据库密码不写在脚本/配置里：`Start-LocalCms-MySql.vbs`、备份/同步脚本统一读取 `.env.local`
  （git-ignored，模板见 `.env.example`）；本机 MySQL/PG 密码已轮换为随机值。
- `tools/watchdog.ps1` 由计划任务 `AFS-CMS-Watchdog` 登录时启动，60 秒巡检 Docker Desktop、两个容器和
  9901 健康检查，异常时自动重启；`tools/install-autostart.ps1` 可重复安装/卸载（`-Uninstall`）。
  所有计划任务统一经 `tools/run-hidden.vbs`（WScript.Shell.Run 0）启动，不会弹出 PowerShell/Windows Terminal 窗口。
- `tools/topup-h2.ps1` + 计划任务 `AFS-CMS-H2-TopUp`（每日 00:45）：优先调用 `tools/sync-mysql-to-h2.ps1`
  把 MySQL 全量镜像进 H2（临时副本完成后原子替换，保留 `cms-local.mv.db.prev`）；MySQL 不可用时退回一次性
  Spring Boot 运行，按同一规则给 H2 补当天、回填历史、新增活动/文章/反馈；若 H2 应用本身在 9901 运行则自动跳过。
- `tools/qa/ReloadFromMySql.java` + `tools/sync-mysql-to-h2.ps1`：MySQL→H2 逐表镜像（71 表 / 129,026 行），
  复制后重置 H2 自增序列；反向的 `sync-h2-to-mysql.ps1` 仍保留用于灾难恢复。
- `tools/backup-databases.ps1` + 计划任务 `AFS-CMS-Backup`（每日 03:30）：MySQL 压缩 dump、
  pgvector `pg_dump -Fc`、H2 快照 + SHA256 清单，保留 14 份，输出在 `D:\backups\afs-cms\`。
- 新客户端默认使用 HMAC-SHA256 请求签名（`admin-signature-v2`），旧 MD5 契约保留；签名比较为常量时间，
  nonce 12 分钟防重放。

### RAG 向量存哪

检索向量有两份，各司其职：

| 位置 | 表 | 用途 |
| --- | --- | --- |
| PostgreSQL（pgvector） | `rag_chunk`：`embedding vector(384)` + HNSW 索引 | 默认检索后端，`<=>` 余弦距离 ANN 查询 |
| 业务库（MySQL/H2） | `ai_rag_chunk`：切片正文 + `embedding VARCHAR(8192)` | 全量副本；PG 不可用时自动回退为进程内扫描；建索引时双写 |
| 业务库 | `ai_prompt_template` / `ai_semantic_cache` / `ai_job` / `ai_eval_*` / `ai_index_meta` | 提示词版本、语义缓存（相似度 ≥0.93，TTL 7 天）、异步队列、评测、指纹与重建时间 |

重建索引时：业务库批量写入（每 500 行一批）→ pgvector 事务内 `TRUNCATE + 批量 INSERT` → 清空语义缓存；
任一后端写失败不会阻塞启动，检索自动回退。

---

## 10. 快速开始（本地一键运行）

**环境要求**：JDK 17（必需）；Node 18+ 仅在前端需要重新构建时需要，JAR 内已内置构建产物。

构建工具与依赖仓库都放在 D 盘，避免占用系统盘：

| 内容 | 位置 |
| --- | --- |
| Maven 3.9.9 | `D:\tools\apache-maven-3.9.9` |
| 依赖仓库 | `D:\m2repo`（通过 junction 兼容默认的 `~/.m2/repository` 路径） |
| 构建脚本 | `tools\build.ps1`（自动找 JDK 17、指定 D 盘仓库） |

```powershell
# 1. 构建（Windows 推荐，参数原样转发给 Maven）
powershell -NoProfile -ExecutionPolicy Bypass -File .\tools\build.ps1 -o -DskipTests package

# 非 Windows / 已装 mvn 时等价于：
mvn -DskipTests package

# 2. 一键启动本地一体化模式（H2 文件库 + 合成工作区，端口 9901）
java -jar target/afs-cms.jar --spring.profiles.active=local-cms
```

Windows 下也可以后台静默启动（`javaw.exe`，日志写入 `log/`）：

```powershell
Start-LocalCms.vbs
# 或：powershell -NoProfile -ExecutionPolicy Bypass -File .\Run-LocalCms.ps1 -Background
```

启动后访问控制台 <http://127.0.0.1:9901/console>：默认本地账号 `local-admin`，首次启动会生成签名密钥文件 `data/local-admin.key`，把文件内容粘贴到登录页的「CMS 签名密钥」即可登录。

隔离的智能体演练环境（不碰任何真实渠道，端口 9903）：

```bash
java -jar target/afs-cms.jar --spring.profiles.active=agent-sim
```

---

## 更多文档

- [AUDIT-2026-12-15.md](./docs/AUDIT-2026-12-15.md)：2026-12-15 性能与质量审计（瓶颈定位、修复前后实测、遗留项）

- [简历版说明.md](./简历版说明.md)：与本页同源的单文件版项目说明（简历附件 / 作品集用）。
- [使用手册.md](./使用手册.md)：本地管理台功能导航、常用投放流程、智能体使用指南与常见问题。
- [AGENT-SIMULATION.md](./AGENT-SIMULATION.md)：智能体状态图细节、API 调试示例与归档数据导入说明。
- [docs/interview/](./docs/interview/README.md)：面试材料全套（事实卡、简历模板、STAR 话术、问答集、八股文、手撕题、模拟面试、投递 checklist）。
- [COMMITS_HISTORY.md](./COMMITS_HISTORY.md)：完整提交历史导出（含 300 条功能演进记录）。
