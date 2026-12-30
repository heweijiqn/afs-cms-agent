# AFS 广告投放管理与 AI 运营平台

> 一个可本地运行的广告投放中台：把跨平台数据、投放诊断、护栏校验、人工审批、执行审计、RAG 知识库、提示词版本管理和离线评测放进同一套系统。

![Java](https://img.shields.io/badge/Java-17-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-2.7-brightgreen)
![React](https://img.shields.io/badge/React-18-blue)
![MySQL](https://img.shields.io/badge/MySQL-8-4479A1)
![pgvector](https://img.shields.io/badge/pgvector-HNSW-336791)

## 界面预览

### 投放运营

<table>
  <tr>
    <td width="50%">
      <img src="docs/screenshots/overview.png" alt="运营总览">
      <br><strong>运营总览</strong>：消耗、收入、净利润、ROAS、趋势与智能待办
    </td>
    <td width="50%">
      <img src="docs/screenshots/campaigns.png" alt="广告活动">
      <br><strong>广告活动</strong>：跨平台活动、规则绑定、审核状态与诊断入口
    </td>
  </tr>
  <tr>
    <td>
      <img src="docs/screenshots/content.png" alt="内容管理">
      <br><strong>内容管理</strong>：文章、广告素材、广告文案与站点内容分类
    </td>
    <td>
      <img src="docs/screenshots/feedback.png" alt="用户反馈">
      <br><strong>用户反馈</strong>：站点评分、语言、评论与满意度汇总
    </td>
  </tr>
</table>

### 智能体工作台

<table>
  <tr>
    <td width="50%">
      <img src="docs/screenshots/agent-workbench.png" alt="分析与审批">
      <br><strong>分析与审批</strong>：诊断决策卡、护栏结论、证据链与人工审批
    </td>
    <td width="50%">
      <img src="docs/screenshots/agent-scan.png" alt="异常巡检">
      <br><strong>异常巡检</strong>：损失、低回收、放量机会与缺规则活动
    </td>
  </tr>
  <tr>
    <td>
      <img src="docs/screenshots/agent-five-agent.png" alt="五智能体闭环">
      <br><strong>五智能体闭环</strong>：监控、受众、创意、出价与预算优化
    </td>
    <td>
      <img src="docs/screenshots/agent-observability.png" alt="运行统计">
      <br><strong>运行统计</strong>：节点耗时、数据调用与模型执行效率
    </td>
  </tr>
</table>

### AI 能力中心

<table>
  <tr>
    <td width="50%">
      <img src="docs/screenshots/ai-platform.png" alt="AI 能力中心">
      <br><strong>AI 能力中心</strong>：向量库、语义缓存、评测、索引与运维入口
    </td>
    <td width="50%">
      <img src="docs/screenshots/ai-search.png" alt="RAG 检索">
      <br><strong>RAG 检索</strong>：相关度排序、来源类型、文档标题与切片片段
    </td>
  </tr>
  <tr>
    <td>
      <img src="docs/screenshots/ai-history.png" alt="评测历史与向量索引">
      <br><strong>评测与索引</strong>：5000 条评测历史与向量索引任务分页
    </td>
    <td>
      <img src="docs/screenshots/vector-index-chunks.png" alt="文档与切片">
      <br><strong>文档与切片</strong>：切片编号、索引 ID、token、时间与完整正文
    </td>
  </tr>
  <tr>
    <td>
      <img src="docs/screenshots/ai-prompts.png" alt="提示词实际用途">
      <br><strong>提示词注册表</strong>：6 类已接入模板、变量、版本与激活状态
    </td>
    <td>
      <img src="docs/screenshots/prompt-editor.png" alt="提示词编辑">
      <br><strong>提示词编辑</strong>：变量校验、发布新版本、自动激活与回滚
    </td>
  </tr>
</table>

### 用户、系统运维与移动端

<table>
  <tr>
    <td colspan="2">
      <img src="docs/screenshots/user-management.png" alt="用户管理">
      <br><strong>用户管理</strong>：多账号、管理员/普通用户角色、授权站点、业务权限、启停与密码重置
    </td>
  </tr>
  <tr>
    <td width="70%">
      <img src="docs/screenshots/system.png" alt="系统运维">
      <br><strong>系统运维</strong>：服务健康检查、数据重算与日报工具
    </td>
    <td width="30%">
      <img src="docs/screenshots/mobile-overview.png" alt="移动端运营总览" width="260">
      <br><strong>移动端</strong>：响应式导航、指标卡与趋势视图
    </td>
  </tr>
</table>

## 核心能力

- **投放运营控制台**：运营总览、广告活动、投放报表、规则、内容、站点、渠道密钥与用户反馈。
- **多智能体优化闭环**：基于 LangGraph4j / LangChain4j 编排，连接只读业务工具、护栏节点、反思回环、检查点与人工审批。
- **可审计执行**：每次建议保留节点轨迹、工具调用、token、审批人、预算变动与回滚记录。
- **AI 能力中心**：RAG 问答、向量索引浏览、语义缓存、5000 条离线评测、向量索引任务和提示词版本管理。
- **用户与权限管理**：仅管理员可新增、编辑、启停和重置用户；支持管理员/普通用户角色、站点授权与业务权限分配，并防止停用或降级最后一个管理员。
- **多存储支持**：本地 H2 单机运行；生产形态使用 MySQL 8 + PostgreSQL pgvector HNSW。
- **安全控制台**：浏览器登录使用 HttpOnly + Secure + SameSite=Strict 会话 Cookie（JS 不可读、不写 Web Storage）；接口/QA 继续支持 HMAC-SHA256 签名与防重放 nonce；Webhook 目标域名白名单 + 私网/元数据 DNS 拦截（SSRF 防护）；LLM 提示词系统/数据分离、输入白名单与输出合规复核；CSP 加固；Log4j2 2.26.1 / htmlunit 3.9.0 / Vite 8.4.6 无已知漏洞组件。

## AI 能力中心

### 向量索引与 RAG

- 文章、读者反馈和广告文案统一切片并生成本地 384 维向量。
- 默认使用 pgvector HNSW；向量库不可用时自动回退到业务库切片扫描。
- 混合检索分数：`0.58 × 向量余弦 + 0.42 × 关键词召回`，并支持中英文查询扩词。
- 回答返回引用来源，包括文档类型、文档 ID、标题、切片序号和片段。
- 向量索引页面可浏览具体文档与切片正文，支持标题、文档 ID、类型、站点筛选和分页。

### 语义缓存

- 相似度阈值 `0.93`，有效期 7 天，统计缓存条数、命中次数和节省 token。
- 正常“提问”会写入并复用缓存；命中缓存时仍重新检索当前切片生成引用，只跳过模型生成。
- “仅检索片段”不使用缓存；“运行 RAG 评测”会主动关闭缓存，保证延迟数据真实可比。
- 重建向量索引会清空缓存，避免复用与旧切片不一致的答案。

### 5000 条离线评测

评测集 `rag-answer-quality` 固定为 **5000 条**：

| 类型 | 数量 | 执行方式 |
| --- | ---: | --- |
| 回答质量用例 | 40 | 真实调用模型，覆盖知识问答、拒答、隐私、凭据和误导内容 |
| 检索覆盖用例 | 4960 | 基于真实索引切片验证 Top-3 召回，不重复消耗模型调用 |

当前验证结果：**5000/5000 通过**。评测详情每页显示 50 条；评测历史每页显示 5 条，支持完整分页。

### 提示词版本管理

控制台中的 6 个提示词均已接入真实调用：

| Key | 实际用途 |
| --- | --- |
| `anomaly.scan` | 异常巡检 AI 深度解读 |
| `compliance.radar` | 海外广告合规审核 |
| `copilot.system` | 投放 Copilot 系统提示词 |
| `creative.lab` | 广告创意草稿生成 |
| `rag.answer` | 知识库提问 |
| `rag.answer.strict` | RAG 评测中的严格回答 |

支持查看正文、编辑并发布新版本、变量占位符校验、自动激活和旧版本回滚。保存编辑后会生成新版本，不覆盖历史版本。

![提示词实际用途](docs/screenshots/ai-prompts.png)

### 向量索引任务

- 后台队列支持 `QUEUED / RUNNING / SUCCEEDED / DEAD`、重试和幂等键。
- 控制台只展示向量索引任务；成功任务可直接点击进入文档与切片。
- 服务重启时会自动恢复因进程退出而中断的任务。

## 系统架构

```mermaid
flowchart LR
    UI["React 18 + TypeScript 控制台"] --> API["Spring Boot API"]

    subgraph AGENT["智能体层"]
        OPT["优化图<br/>工具调用 / 护栏 / 反思 / 检查点"]
        COP["Copilot 图<br/>多轮对话 / 工具"]
        WF["五智能体闭环"]
    end

    subgraph AI["AI 平台层"]
        RAG["RAG 检索与引用回答"]
        CACHE["语义缓存"]
        EVAL["5000 条离线评测"]
        PROMPT["PromptRegistry<br/>版本 / 激活 / 回滚"]
        JOBS["持久化任务队列"]
    end

    API --> AGENT
    API --> AI
    OPT --> TOOLS["只读业务工具"]
    COP --> TOOLS
    RAG --> VEC["pgvector HNSW"]
    RAG --> DB["MySQL 8 / H2"]
    AGENT --> DB
    PROMPT --> DB
    JOBS --> DB
```

## 技术栈

- **后端**：Java 17、Spring Boot 2.7、MyBatis、JdbcTemplate
- **智能体**：LangGraph4j 1.5.14、LangChain4j 1.0.1
- **前端**：React 18、TypeScript、Vite
- **业务库**：MySQL 8；本地零依赖模式使用 H2
- **向量库**：PostgreSQL + pgvector HNSW，可切换进程内 memory 后端
- **评测与运维**：持久化任务队列、离线评测、OpenAPI 文档、健康检查

## 快速开始

### 环境要求

- JDK 17
- Maven 3.9+
- Node.js 18+（仅重新构建前端时需要）
- Docker Desktop（仅 MySQL + pgvector 模式需要）

### 构建

```powershell
mvn test
mvn -DskipTests package
```

### 本地 H2 单机模式

```powershell
java -jar target/afs-cms.jar --spring.profiles.active=local-cms
```

### MySQL + pgvector 模式

复制环境模板并填写本地凭据：

```powershell
Copy-Item .env.example .env.local
```

Windows 下可直接启动：

```powershell
wscript.exe Start-LocalCms-MySql.vbs
```

### 打开控制台

- 地址：<http://127.0.0.1:9901/console>
- 默认账号：`local-admin`
- 登录密钥：首次启动后生成的 `data/local-admin.key`

### 重新构建前端

```powershell
cd frontend
npm install
npm run build
```

构建产物会写入 `src/main/resources/static/`，并随 JAR 一起打包。

## 验证方式

```powershell
# 后端单元 / 集成测试
mvn test

# 需要先启动本地服务；巡检会真实操作索引、缓存与评测队列
node tools/qa/ui_test.mjs
```

当前基线：

- 后端测试：**78/78**（含 SSRF、提示词注入、Cookie 会话安全与日期序列稳定性测试）
- 无头浏览器巡检：**59/59**；`npm audit`：**0 vulnerabilities**
- 离线评测：**5000/5000**
- 最新界面与报告：`tools/qa/out/ui/`

## 项目结构

```text
afs-cms/
├─ frontend/                         React 控制台源码
├─ src/main/java/com/afs/
│  ├─ agent/                         智能体、RAG、评测、Prompt、任务队列
│  ├─ controller/                    CMS 与开放 API
│  ├─ service/                       投放、报表、内容与系统服务
│  └─ db/                            数据库方言与迁移支持
├─ src/main/resources/
│  ├─ static/                        内嵌 JAR 的前端产物
│  ├─ ai/schema.sql                  AI 平台表结构
│  └─ db/mysql/                      MySQL DDL
├─ src/test/                         后端测试
├─ tools/qa/                         浏览器巡检与接口验收脚本
├─ docs/screenshots/                 界面图片资源
├─ docs/interview/                   项目讲解与面试材料
├─ Start-LocalCms.vbs                H2 单机启动
└─ Start-LocalCms-MySql.vbs          MySQL + pgvector 启动
```

## 数据说明

本地工作区数据由程序生成并持续扩展，用于验证跨站点、跨平台和长周期报表下的系统行为，不代表真实广告投放效果。真实渠道信息通过“渠道密钥”和平台配置接入；本地演示不依赖外部广告平台凭据。

## 更多文档

- [使用手册](./使用手册.md)
- [智能体模拟说明](./AGENT-SIMULATION.md)
- [架构与质量审计](./docs/AUDIT-2026-12-15.md)
- [岗位能力映射](./docs/JD-MAPPING.md)
- [提交历史](./COMMITS_HISTORY.zh-CN.md)
- [面试与项目讲解材料](./docs/interview/README.md)
