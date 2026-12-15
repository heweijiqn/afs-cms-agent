import { request } from "./api.js";
import {
  $, busy, dateTime, errorIn, escape as e, metric, pageHead, renderMarkdown, table, toast,
  toneBadge
} from "./ui.js";

/**
 * AI 能力中心：把只存在于 API 的 RAG / 向量库 / 语义缓存 / 队列 / 评测能力放到控制台里。
 *
 * The page is read-mostly: ask a question, inspect retrieved chunks, rebuild the index, run the
 * eval suite. Everything here calls the same endpoints the QA harness uses, so the screen cannot
 * drift from the measured behaviour.
 */
export async function aiPlatform(target: HTMLElement, context: any, current: () => boolean) {
  target.innerHTML = pageHead(
    "AI 能力中心",
    "检索增强（RAG）、向量库、语义缓存、异步任务与评测结果。",
    '<button type="button" class="button secondary" id="ai-refresh">刷新状态</button>'
  );

  if (!context.localCms) {
    target.insertAdjacentHTML("beforeend",
      '<div class="placeholder">AI 能力中心仅在本地工作区（local-cms）模式下可用。</div>');
    return;
  }

  target.insertAdjacentHTML("beforeend", `
    <div class="cards" id="ai-overview" aria-live="polite">
      <div class="metric"><div class="metric-label">加载中</div><div class="metric-value">…</div></div>
    </div>

    <section class="panel">
      <div class="panel-head">
        <div><h2>知识库问答</h2><p class="sub">基于文章、读者反馈与广告文案切片回答，并给出引用来源。</p></div>
      </div>
      <form id="ai-ask-form" class="catalog-search">
        <label>问题<input type="search" name="query" required maxlength="300" placeholder="例如：种植牙的费用包含哪些项目"></label>
        <label>站点（可选）<input type="search" name="site" maxlength="80" placeholder="留空检索全库"></label>
        <button class="button" type="submit">提问</button>
        <button class="button secondary" type="button" data-search-only>仅检索片段</button>
      </form>
      <div id="ai-answer" aria-live="polite"></div>
    </section>

    <section class="panel">
      <div class="panel-head">
        <div><h2>索引与运维</h2><p class="sub">重建索引后会自动清空语义缓存；异步任务由后台队列消费。</p></div>
      </div>
      <div class="operation-buttons">
        <button class="button" type="button" data-action="rebuild">重建向量索引</button>
        <button class="button secondary" type="button" data-action="purge">清空语义缓存</button>
        <button class="button secondary" type="button" data-action="eval">运行 RAG 评测</button>
      </div>
      <div id="ai-action-result" aria-live="polite"></div>
    </section>

    <section class="panel">
      <div class="panel-head"><div><h2>评测历史</h2><p class="sub">答案关键词召回与检索召回分开评分；<code>cacheHitRate=0</code> 为关闭缓存后的真实延迟。</p></div></div>
      <div id="ai-eval"></div>
    </section>

    <section class="panel">
      <div class="panel-head"><div><h2>异步任务队列</h2><p class="sub">索引重建、评测等耗时任务经队列执行，带幂等键与重试。</p></div></div>
      <div id="ai-queue"></div>
    </section>

    <section class="panel">
      <div class="panel-head"><div><h2>提示词版本</h2><p class="sub">按 key + version 管理；同一时刻每个 key 只有一个激活版本。</p></div></div>
      <div id="ai-prompts"></div>
    </section>
  `);

  const overviewBox = $("#ai-overview", target) as HTMLElement;
  const answerBox = $("#ai-answer", target) as HTMLElement;
  const actionBox = $("#ai-action-result", target) as HTMLElement;
  const evalBox = $("#ai-eval", target) as HTMLElement;
  const queueBox = $("#ai-queue", target) as HTMLElement;
  const promptsBox = $("#ai-prompts", target) as HTMLElement;
  const askForm = $("#ai-ask-form", target) as HTMLFormElement;

  const jobTone = (status: string) => status === "SUCCEEDED" ? "teal"
    : status === "FAILED" || status === "DEAD" ? "red"
    : status === "RUNNING" ? "amber" : "gray";
  const jobLabel: Record<string, string> = {
    QUEUED: "排队中", RUNNING: "执行中", SUCCEEDED: "已完成", FAILED: "失败", DEAD: "已终止"
  };

  function renderOverview(overview: any) {
    const rag = overview.rag || {};
    const cache = overview.cache || {};
    const queue = overview.queue || {};
    const runs = overview.evalRuns || [];
    const latest = runs[0] || {};
    const lastBuilt = rag.lastRebuild && rag.lastRebuild.builtAt;
    overviewBox.innerHTML = [
      metric("向量库", rag.vectorStore || "—",
        `${rag.chunks ?? 0} 切片 · ${rag.documents ?? 0} 文档 · ${rag.dimensions ?? 0} 维`),
      metric("索引状态", rag.stale ? "需重建" : "最新",
        lastBuilt ? `重建于 ${dateTime(lastBuilt)}` : "尚未重建"),
      metric("语义缓存", `${cache.entries ?? 0} 条`,
        `命中 ${cache.hits ?? 0} 次 · 省 ${cache.tokensSaved ?? 0} tokens`),
      metric("异步队列", `${queue.queued ?? 0} 排队 / ${queue.running ?? 0} 执行`,
        `成功 ${queue.succeeded ?? 0} · 失败 ${queue.dead ?? 0}`),
      metric("最近评测", latest.cases ? `${latest.passed ?? 0}/${latest.cases}` : "未运行",
        latest.ctime ? `${latest.suite || "eval"} · ${dateTime(latest.ctime)}` : "点击上方「运行 RAG 评测」")
    ].join("");

    const recent = queue.recent || [];
    queueBox.innerHTML = table(
      ["任务", "类型", "状态", "尝试", "更新时间"],
      recent.map((job: any) => [
        `<span class="mono">#${e(job.id)}</span>`,
        `<code>${e(job.job_type)}</code>`,
        toneBadge(jobLabel[job.status] || job.status, jobTone(job.status)),
        e(job.attempts),
        e(dateTime(job.utime))
      ]),
      "队列为空"
    );

    evalBox.innerHTML = table(
      ["运行", "评测集", "通过", "通过率", "平均延迟", "缓存命中", "时间"],
      runs.map((run: any) => {
        const rate = run.cases ? Math.round((run.passed / run.cases) * 100) : 0;
        return [
          `<span class="mono">#${e(run.id)}</span>`,
          e(run.suite),
          `${e(run.passed)}/${e(run.cases)}`,
          toneBadge(`${rate}%`, rate >= 80 ? "teal" : rate >= 60 ? "amber" : "red"),
          `${e(run.avg_latency_ms)} ms`,
          e(`${Math.round((run.cache_hit_rate || 0) * 100)}%`),
          e(dateTime(run.ctime))
        ];
      }),
      "还没有评测记录"
    );

    const prompts = overview.prompts || [];
    promptsBox.innerHTML = table(
      ["Key", "版本", "角色", "变量", "状态", "说明", "创建时间"],
      prompts.map((p: any) => [
        `<code>${e(p.key)}</code>`,
        `v${e(p.version)}`,
        e(p.role),
        p.variables ? `<code>${e(p.variables)}</code>` : "—",
        p.active ? toneBadge("激活", "teal") : toneBadge("未激活", "gray"),
        e(p.note || "—"),
        e(dateTime(p.createdAt))
      ]),
      "没有提示词模板"
    );
  }

  async function loadOverview() {
    try {
      const overview = await request("/cms/ai/platform/overview");
      if (!current()) return;
      renderOverview(overview);
    } catch (error: any) {
      if (current()) errorIn(overviewBox, error?.message || "加载 AI 平台状态失败");
    }
  }

  function renderHits(hits: any[], label: string) {
    if (!hits.length) {
      answerBox.innerHTML = `<div class="placeholder">${e(label)}：没有足够相关的片段。可以换一种说法，或先重建索引。</div>`;
      return;
    }
    const body = hits.map((hit: any, index: number) => [
      `<span class="mono">${(hit.score ?? 0).toFixed(3)}</span>`,
      `[${index + 1}] ${toneBadge(hit.docType || "chunk", "gray")}`,
      `<strong>${e(hit.title || "—")}</strong>`,
      `<span class="analysis-text">${e((hit.content || "").slice(0, 180))}${(hit.content || "").length > 180 ? "…" : ""}</span>`
    ]);
    answerBox.innerHTML = `<p class="sub">${e(label)} · 共 ${hits.length} 条片段</p>` + table(
      ["相关度", "来源", "标题", "片段"], body, "没有片段"
    );
  }

  function renderAnswer(data: any) {
    const citations = data.citations || [];
    const meta = [
      toneBadge(data.model === "no-evidence" ? "无证据拒答" : (data.model || "模型"), data.model === "no-evidence" ? "amber" : "teal"),
      `耗时 ${e(data.latencyMs)} ms`,
      `prompt v${e(data.promptVersion)}`,
      data.cacheHit ? toneBadge("语义缓存命中", "teal") : toneBadge("实时生成", "gray")
    ].join(" ");
    const answerHtml = data.model === "no-evidence"
      ? `<p class="sub">${e(data.answer || "")}</p>`
      : `<div class="analysis-text">${renderMarkdown(data.answer || "")}</div>`;
    const citationHtml = citations.length
      ? `<h3 class="ai-citations-title">引用来源</h3>` + table(
          ["#", "类型", "标题", "站点", "片段"],
          citations.map((c: any, index: number) => [
            `[${index + 1}]`,
            e(c.docType || "—"),
            `<strong>${e(c.title || "—")}</strong>`,
            e(c.site || "全库"),
            e((c.snippet || "").slice(0, 160))
          ])
        )
      : "";
    answerBox.innerHTML = `<div class="ai-answer"><div class="ai-answer-meta">${meta}</div>${answerHtml}${citationHtml}</div>`;
  }

  async function ask(searchOnly: boolean) {
    const fields = askForm.elements as any;
    const query = String(fields.query?.value || "").trim();
    const site = String(fields.site?.value || "").trim();
    if (!query) {
      errorIn(answerBox, "请输入问题");
      return;
    }
    answerBox.innerHTML = `<div class="placeholder">${searchOnly ? "正在检索片段…" : "正在检索并生成回答…"}</div>`;
    if (searchOnly) {
      const data = await request("/cms/ai/rag/search", { body: { query, site, topK: 6 } });
      if (!current()) return;
      renderHits(data.hits || [], `检索「${query}」`);
      return;
    }
    const data = await request("/cms/ai/rag/answer", { body: { query, site, topK: 5 } });
    if (!current()) return;
    renderAnswer(data);
  }

  askForm.onsubmit = event => {
    event.preventDefault();
    const submit = askForm.querySelector('button[type="submit"]') as HTMLButtonElement;
    busy(submit, () => ask(false), message => errorIn(answerBox, message));
  };
  const searchOnlyButton = askForm.querySelector("[data-search-only]") as HTMLButtonElement;
  if (searchOnlyButton) {
    searchOnlyButton.onclick = () => busy(searchOnlyButton, () => ask(true), message => errorIn(answerBox, message));
  }

  async function waitForQueue() {
    for (let i = 0; i < 30; i++) {
      await new Promise(resolve => setTimeout(resolve, 2000));
      if (!current()) return;
      const overview = await request("/cms/ai/platform/overview");
      if (!current()) return;
      renderOverview(overview);
      if (!(overview.queue?.queued) && !(overview.queue?.running)) return;
    }
  }

  function wireAction(action: string, button: HTMLButtonElement) {
    if (action === "rebuild") {
      button.onclick = () => busy(button, async () => {
        actionBox.innerHTML = `<div class="placeholder">正在提交索引重建任务…</div>`;
        const result = await request("/cms/ai/rag/rebuild", { body: {} });
        if (!current()) return;
        const job = result.job || {};
        actionBox.innerHTML = `<div class="placeholder">重建任务 #${e(job.id ?? "—")} 已提交，后台队列会自动执行，状态会自动刷新。</div>`;
        toast("索引重建任务已提交");
        await loadOverview();
        await waitForQueue();
        await loadOverview();
        if (current()) toast("索引重建完成");
      }, message => errorIn(actionBox, message));
    } else if (action === "purge") {
      button.onclick = () => busy(button, async () => {
        const stats = await request("/cms/ai/cache/purge", { body: {} });
        if (!current()) return;
        actionBox.innerHTML = `<div class="placeholder">语义缓存已清空（剩余 ${e(stats.entries ?? 0)} 条）。</div>`;
        toast("语义缓存已清空");
        await loadOverview();
      }, message => errorIn(actionBox, message));
    } else if (action === "eval") {
      button.onclick = () => busy(button, async () => {
        actionBox.innerHTML = `<div class="placeholder">正在运行评测（会调用模型，通常需要几十秒）…</div>`;
        const result = await request("/cms/ai/eval/run", { body: {} });
        if (!current()) return;
        const rate = result.cases ? Math.round((result.passed / result.cases) * 100) : 0;
        actionBox.innerHTML = `<div class="placeholder">评测完成：${e(result.passed)}/${e(result.cases)} 通过（${rate}%），答案召回 ${e(result.avgKeywordRecall ?? "—")}，检索召回 ${e(result.avgRetrievalRecall ?? "—")}，平均延迟 ${e(result.avgLatencyMs ?? "—")} ms。</div>`;
        toast("评测已完成");
        await loadOverview();
      }, message => errorIn(actionBox, message));
    }
  }

  target.querySelectorAll<HTMLButtonElement>("[data-action]").forEach(button => {
    wireAction(button.dataset.action || "", button);
  });
  const refresh = $("#ai-refresh", target) as HTMLButtonElement;
  if (refresh) refresh.onclick = () => busy(refresh, loadOverview);

  await loadOverview();
}
