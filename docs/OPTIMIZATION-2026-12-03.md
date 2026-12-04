# 本轮优化清单（2026-12-03）

按「前端 / 后端 / 智能体 / RAG」四条线自查后落地的改动，全部有可复现的验证口径。

## RAG（收益最大的一类）

| 优化 | 之前 | 现在 | 怎么验证 |
| --- | --- | --- | --- |
| 检索分数闸门 | 语料外问题仍返回 5 条「最近邻」（得分 0.22–0.24），模型拿噪声编答案 | 低于绝对下限 0.26 或低于最佳命中 55% 的片段直接丢弃 | `POST /cms/ai/rag/search` 问一句烤箱菜谱 → `hits=0` |
| 无证据即拒答 | 仍调用模型，产出看似合理的幻觉答案 | 直接返回「知识库无相关片段」，**0 token、约 100ms** | `POST /cms/ai/rag/answer`，看 `model=no-evidence`、`citations=0` |
| 站点检索回退 | 指定 site 后候选池太小，常只剩 1 条片段 | 命中不足 3 条时自动扩到全库并合并去重 | 同问题 `citations` 1 → 4 |
| 索引新鲜度 | 只在索引为空时重建，文章/反馈新增后索引长期陈旧 | 用「语料指纹」（文章:反馈:文案 计数）判断，启动时不一致就重建（757ms） | 跑一次 smoke（会写入反馈）后重启，日志出现 `RAG index rebuilt at startup` |
| 索引元数据持久化 | 重建时间只存在内存，重启即丢 | 落 `ai_index_meta` 表，`overview` 重启后仍能报 `builtAt` / `stale` | `GET /cms/ai/platform/overview` → `rag.stale=false` |
| 评测覆盖检索 | 只评最终答案关键词召回 | 增加 `avgRetrievalRecall`、`retrievalHitAt3`，检索与生成分开评分 | `POST /cms/ai/eval/run` |

本轮评测结果：**7/8 通过，答案召回 0.938，检索召回 0.938，hit@3 0.875**。

## 后端

| 优化 | 说明 | 效果 |
| --- | --- | --- |
| 报表热路径索引 | `adsense_data(ad_resource_id, date)`、四张平台表 `(campaign_id, date)`、`ad_data(ad_id, day_time)`、`feedback(site, ctime)` | 活动聚合查询 **0.22ms/次**（原为全表扫描 2.7 万行） |
| 数据保鲜 | `WorkspaceDataTopUp` 启动时 + 每 6 小时补齐在投活动的缺失日期，并重算活动花费/收入/ROAS | 「近 7 天」永远以今天结束；补数与聚合 **0 条不一致** |

## 智能体

- 本轮未改图结构（护栏/工具/审批链路保持不变），只做了与 RAG 相关的衔接：评测改用生产同一条检索入口，避免「评测通过、线上不同路径」的假绿灯。

## 前端

| 优化 | 说明 |
| --- | --- |
| 「近 N 天」结束日兜底 | 结束日期为空时按今天算，而不是昨天；配合数据保鲜，快捷区间不再落在历史中 |
| 设计系统（前一轮已交付） | `tokens.css` + `polish.css` 三层加载，登录页重做，表格/表单/弹窗精修 |

## 验证口径

```powershell
python tools\qa\smoke.py            # 72/72
python tools\qa\ai_platform_check.py # 15 项 AI 平台检查
powershell -File .\tools\build.ps1 -o test   # 31 个单元测试
```

## 已知未做（诚实边界）

1. 向量仍是本地哈希 embedding（384 维），跨语言能力依赖词表改写；换 `text-embedding-3` 或 bge 可去掉词表。
2. 检索引擎是 H2 全表扫描 + 内存余弦，十万级 chunk 以上需要 pgvector/Milvus。
3. 智能体的 `evidenceRefs` 仍是弱约束（提示词 + 人工复核），未做「引用必须命中工具返回」的代码级校验。
4. 前端仍是模板字符串渲染，未迁移到组件化；这次只做样式与交互层。
