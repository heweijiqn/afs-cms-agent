import { request } from "./api.js";
import {
  $, busy, closeDialog, dateTime, dialog, errorIn, escape as e, metric, pageHead,
  renderMarkdown, table, toast, toneBadge
} from "./ui.js";

function pctText(value: any) {
  const scaled = Number(value || 0) * 100;
  if (!Number.isFinite(scaled)) return "0%";
  if (Math.abs(scaled - Math.round(scaled)) < 0.005) return `${Math.round(scaled)}%`;
  return `${scaled.toFixed(2).replace(/0+$/, "").replace(/\.$/, "")}%`;
}

function passRateText(passed: any, cases: any) {
  const total = Number(cases || 0);
  return total > 0 ? pctText(Number(passed || 0) / total) : "0%";
}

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
        <button class="button" type="button" data-action="rebuild" aria-describedby="ai-action-result">重建向量索引</button>
        <button class="button secondary" type="button" data-action="purge" aria-describedby="ai-action-result">清空语义缓存</button>
        <button class="button secondary" type="button" data-action="eval" aria-describedby="ai-action-result">运行 RAG 评测</button>
      </div>
      <div id="ai-action-result" class="ai-operation-status is-idle" role="status" aria-live="polite" aria-atomic="true">
        <span class="ai-operation-mark" aria-hidden="true"></span>
        <div><strong>等待操作</strong><p>点击上方按钮后，这里会持续显示执行进度和结果。</p></div>
      </div>
    </section>

    <section class="panel">
      <div class="panel-head"><div><h2>评测历史</h2><p class="sub">答案关键词召回与检索召回分开评分；评测关闭语义缓存以记录真实延迟。</p></div></div>
      <div id="ai-eval"></div>
    </section>

    <section class="panel">
      <div class="panel-head"><div><h2>向量索引</h2><p class="sub">仅展示向量索引重建记录；点击任务可查看具体文档与切片。</p></div></div>
      <div id="ai-queue"></div>
    </section>

    <section class="panel">
      <div class="panel-head"><div><h2>提示词版本</h2><p class="sub">仅列出已接入实际 AI 调用的模板；同一时刻每个 key 只有一个激活版本。</p></div></div>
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
  const actionButtons = Array.from(target.querySelectorAll<HTMLButtonElement>("[data-action]"));
  const canManageAi = context.account?.root === undefined || context.account?.root === 1;
  let latestOverview: any = null;
  let evalHistoryPage = 1;
  let indexHistoryPage = 1;
  const HISTORY_PAGE_SIZE = 5;

  function setActionStatus(kind: "idle" | "queued" | "running" | "success" | "error" | "locked",
                           title: string, detail: string, actionHtml = "") {
    if (!current()) return;
    actionBox.className = `ai-operation-status is-${kind}`;
    actionBox.innerHTML = `
      <span class="ai-operation-mark" aria-hidden="true"></span>
      <div><strong>${e(title)}</strong><p>${e(detail)}</p>${
        actionHtml ? `<div class="ai-operation-actions">${actionHtml}</div>` : ""
      }</div>
    `;
    wireIndexBrowseButtons(actionBox);
  }

  function setPeerActionButtons(active: HTMLButtonElement, disabled: boolean) {
    actionButtons.forEach(button => {
      if (button !== active) button.disabled = disabled;
    });
  }

  const jobTone = (status: string) => status === "SUCCEEDED" ? "teal"
    : status === "FAILED" || status === "DEAD" ? "red"
    : status === "RUNNING" ? "amber" : "gray";
  const jobLabel: Record<string, string> = {
    QUEUED: "排队中", RUNNING: "执行中", SUCCEEDED: "已完成", FAILED: "失败", DEAD: "失败"
  };
  const jobTypeLabel = (type: string) => ({
    "rag.rebuild": "向量索引",
    "eval.run": "RAG 评测"
  } as Record<string, string>)[type] || type || "后台任务";
  const jobFailed = (status: string) => status === "FAILED" || status === "DEAD";

  function renderOverview(overview: any) {
    latestOverview = overview;
    const rag = overview.rag || {};
    const cache = overview.cache || {};
    const queue = overview.queue || {};
    const runs = overview.evalRuns || [];
    const latest = runs[0] || {};
    const lastBuilt = rag.lastRebuild && rag.lastRebuild.builtAt;
    overviewBox.innerHTML = [
      metric("向量库", rag.vectorStore || "—",
        `${rag.chunks ?? 0} 切片 · ${rag.documents ?? 0} 文档 · ${rag.dimensions ?? 0} 维`,
        '<button type="button" class="metric-action-link" data-index-browse>查看文档与切片</button>'),
      metric("索引状态", rag.stale ? "需重建" : "最新",
        lastBuilt ? `重建于 ${dateTime(lastBuilt)}` : "尚未重建"),
      metric("语义缓存", `${cache.entries ?? 0} 条`,
        `命中 ${cache.hits ?? 0} 次 · 省 ${cache.tokensSaved ?? 0} tokens`,
        '<button type="button" class="metric-action-link" data-cache-detail aria-haspopup="dialog">查看缓存状态</button>'),
      metric("向量索引任务", `${queue.indexQueued ?? 0} 排队 / ${queue.indexRunning ?? 0} 执行`,
        `成功 ${queue.indexSucceeded ?? 0} · 失败 ${queue.indexDead ?? 0}`),
      metric("最近评测", latest.cases ? `${latest.passed ?? 0}/${latest.cases}` : "未运行",
        latest.ctime ? `${latest.suite || "eval"} · ${dateTime(latest.ctime)}` : "点击上方「运行 RAG 评测」",
        latest.id ? `<button type="button" class="metric-action-link" data-latest-eval="${e(latest.id)}" aria-haspopup="dialog">查看评测详情</button>` : "")
    ].join("");
    wireIndexBrowseButtons(overviewBox);
    wireLatestEvalButtons(overviewBox);
    wireCacheDetailButtons(overviewBox);

    renderIndexHistory(queue.indexJobs || []);
    renderEvalHistory(runs);

    const prompts = overview.prompts || [];
    promptsBox.innerHTML = '<div class="ai-clickable-table">' + table(
      ["Key", "版本", "角色", "变量", "状态", "实际用途", "创建时间", "操作"],
      prompts.map((p: any) => [
        `<code>${e(p.key)}</code>`,
        `v${e(p.version)}`,
        e(p.role),
        p.variables ? `<code>${e(p.variables)}</code>` : "—",
        p.active ? toneBadge("激活", "teal") : toneBadge("未激活", "gray"),
        e(p.note || "—"),
        e(dateTime(p.createdAt)),
        `<button type="button" class="table-link" data-prompt-detail="${e(p.key)}"
          data-prompt-version="${e(p.version)}" aria-haspopup="dialog">查看 / 激活</button>`
      ]),
      "没有提示词模板"
    ) + '</div>';
    wireRows(promptsBox, "[data-prompt-detail]", button =>
      openPromptDetail(button.dataset.promptDetail || "", Number(button.dataset.promptVersion)));
  }

  function renderIndexHistory(jobs: any[]) {
    const pageCount = Math.max(1, Math.ceil(jobs.length / HISTORY_PAGE_SIZE));
    indexHistoryPage = Math.min(Math.max(1, indexHistoryPage), pageCount);
    const from = (indexHistoryPage - 1) * HISTORY_PAGE_SIZE;
    const visible = jobs.slice(from, from + HISTORY_PAGE_SIZE);
    queueBox.innerHTML = '<div class="ai-clickable-table">' + table(
      ["任务", "状态", "尝试", "更新时间", "操作"],
      visible.map((job: any) => {
        const failed = jobFailed(job.status);
        const indexSucceeded = job.status === "SUCCEEDED";
        const action = indexSucceeded
          ? `<button type="button" class="table-link" data-queue-open="index" aria-haspopup="dialog">查看索引</button>`
          : `<button type="button" class="table-link" data-queue-open="job" data-job-detail="${e(job.id)}" aria-haspopup="dialog">${failed ? "查看失败" : job.status === "QUEUED" || job.status === "RUNNING" ? "查看进度" : "查看任务"}</button>`;
        const status = toneBadge(jobLabel[job.status] || job.status, jobTone(job.status))
          + (failed
            ? `<span class="ai-queue-error">${e(job.last_error || "后台未返回失败原因")}</span>`
            : "");
        return [
          `<span class="mono">#${e(job.id)}</span>`,
          status,
          e(job.attempts),
          e(dateTime(job.utime)),
          action
        ];
      }),
      "还没有向量索引记录"
    ) + '</div>';
    wireRows(queueBox, "[data-queue-open]", button => {
      if (button.dataset.queueOpen === "index") openIndexBrowser();
      else openJobDetail(Number(button.dataset.jobDetail));
    });
    appendHistoryPager(queueBox, "index-history", indexHistoryPage, pageCount, jobs.length, page => {
      indexHistoryPage = page;
      renderIndexHistory(jobs);
    });
  }

  function renderEvalHistory(runs: any[]) {
    const pageCount = Math.max(1, Math.ceil(runs.length / HISTORY_PAGE_SIZE));
    evalHistoryPage = Math.min(Math.max(1, evalHistoryPage), pageCount);
    const from = (evalHistoryPage - 1) * HISTORY_PAGE_SIZE;
    const visible = runs.slice(from, from + HISTORY_PAGE_SIZE);
    evalBox.innerHTML = '<div class="ai-clickable-table">' + table(
      ["运行", "评测集", "通过", "通过率", "平均延迟", "缓存", "时间", "操作"],
      visible.map((run: any) => {
        const rate = run.cases ? (run.passed / run.cases) * 100 : 0;
        return [
          `<span class="mono">#${e(run.id)}</span>`,
          e(run.suite),
          `${e(run.passed)}/${e(run.cases)}`,
          toneBadge(passRateText(run.passed, run.cases), rate >= 80 ? "teal" : rate >= 60 ? "amber" : "red"),
          `${e(run.avg_latency_ms)} ms`,
          toneBadge("已关闭", "gray"),
          e(dateTime(run.ctime)),
          `<button type="button" class="table-link" data-eval-detail="${e(run.id)}" aria-haspopup="dialog">查看详情</button>`
        ];
      }),
      "还没有评测记录"
    ) + '</div>';
    wireRows(evalBox, "[data-eval-detail]", button => openEvalRunDetail(Number(button.dataset.evalDetail)));
    appendHistoryPager(evalBox, "eval-history", evalHistoryPage, pageCount, runs.length, page => {
      evalHistoryPage = page;
      renderEvalHistory(runs);
    });
  }

  function appendHistoryPager(container: HTMLElement, key: string, page: number,
                              pageCount: number, total: number, go: (page: number) => void) {
    if (pageCount <= 1) return;
    container.insertAdjacentHTML("beforeend", `
      <div class="ai-index-pagination" data-history-pager="${key}">
        <button type="button" class="button secondary small" data-history-page="${key}:${page - 1}" ${page <= 1 ? "disabled" : ""}>上一页</button>
        <span>第 ${page} / ${pageCount} 页 · 每页 ${HISTORY_PAGE_SIZE} 条 · 共 ${total} 条</span>
        <button type="button" class="button secondary small" data-history-page="${key}:${page + 1}" ${page >= pageCount ? "disabled" : ""}>下一页</button>
      </div>
    `);
    container.querySelectorAll<HTMLButtonElement>("[data-history-page]").forEach(button => {
      button.onclick = () => {
        const [, target] = String(button.dataset.historyPage || "").split(":");
        go(Number(target));
      };
    });
  }

  function wireRows(container: HTMLElement, selector: string, open: (button: HTMLButtonElement) => void) {
    container.querySelectorAll<HTMLTableRowElement>("tbody tr").forEach(row => {
      const button = row.querySelector<HTMLButtonElement>(selector);
      if (!button) return;
      row.classList.add("interactive-row");
      row.onclick = () => {
        if (current()) open(button);
      };
    });
  }

  function appendDialogActions(content: HTMLElement, extra = "") {
    const actions = document.createElement("div");
    actions.className = "form-actions";
    actions.innerHTML = `${extra}<button type="button" class="button secondary" data-close-dialog>关闭</button>`;
    content.append(actions);
    actions.querySelector<HTMLButtonElement>("[data-close-dialog]")?.addEventListener("click", closeDialog);
    return actions;
  }

  async function openPromptDetail(key: string, version: number) {
    const content = dialog(`提示词版本 · ${key} v${version}`,
      '<div class="placeholder">正在读取提示词版本详情…</div>');
    try {
      const prompt = await request(`/cms/ai/prompts/${encodeURIComponent(key)}/${version}`);
      if (!content.isConnected) return;
      const variables = String(prompt.variables || "").split(",").filter(Boolean);
      content.innerHTML = `
        <div class="ai-detail-summary">
          <div><span>模板 Key</span><strong><code>${e(prompt.key)}</code></strong></div>
          <div><span>版本</span><strong>v${e(prompt.version)}</strong></div>
          <div><span>角色</span><strong>${e(prompt.role || "—")}</strong></div>
          <div><span>状态</span><strong>${prompt.active ? toneBadge("当前激活", "teal") : toneBadge("未激活", "gray")}</strong></div>
          <div class="wide"><span>变量</span><strong>${variables.length
            ? variables.map(variable => `<code>${e(variable.trim())}</code>`).join(" ")
            : "—"}</strong></div>
          <div class="wide"><span>实际用途</span><strong>${e(prompt.note || "—")}</strong></div>
        </div>
        <h3 class="ai-detail-heading">提示词正文</h3>
        <pre class="ai-detail-code">${e(prompt.content || "")}</pre>
        <div id="ai-dialog-feedback" aria-live="polite"></div>
      `;
      let extra = prompt.active
        ? toneBadge("当前激活版本", "teal")
        : canManageAi
          ? '<button type="button" class="button" id="ai-prompt-activate">激活此版本</button>'
          : '<span class="badge amber">仅超级管理员可激活</span>';
      if (canManageAi) {
        extra += '<button type="button" class="button" id="ai-prompt-edit">编辑并发布新版本</button>';
      }
      appendDialogActions(content, extra);
      const activate = content.querySelector("#ai-prompt-activate") as HTMLButtonElement | null;
      if (activate) {
        activate.onclick = () => busy(activate, async () => {
          const response = await request("/cms/ai/prompts/activate", {
            body: { key: prompt.key, version: prompt.version }
          });
          if (!current()) return;
          closeDialog();
          setActionStatus("success", "提示词版本已切换",
            `${prompt.key} 当前激活版本已切换为 v${response.activeVersion ?? prompt.version}。`);
          toast(`${prompt.key} 已激活 v${response.activeVersion ?? prompt.version}`);
          await loadOverview();
        }, message => {
          errorIn($("#ai-dialog-feedback", content), message);
          toast(message);
        });
      }
      const edit = content.querySelector("#ai-prompt-edit") as HTMLButtonElement | null;
      if (edit) {
        edit.onclick = () => {
          if (!current()) return;
          content.innerHTML = `
            <div class="ai-detail-summary">
              <div><span>模板 Key</span><strong><code>${e(prompt.key)}</code></strong></div>
              <div><span>基于版本</span><strong>v${e(prompt.version)}</strong></div>
              <div><span>角色</span><strong>${e(prompt.role || "—")}</strong></div>
              <div><span>实际用途</span><strong>${e(prompt.note || "—")}</strong></div>
              <div class="wide"><span>变量约束</span><strong>${variables.length
                ? variables.map(variable => `<code>${e(variable.trim())}</code>`).join(" ")
                : "此模板没有变量占位符"}</strong></div>
            </div>
            <label class="ai-prompt-editor-label" for="ai-prompt-editor">编辑提示词正文</label>
            <textarea id="ai-prompt-editor" class="ai-prompt-editor" spellcheck="false">${e(prompt.content || "")}</textarea>
            <p class="sub ai-cache-note">保存后会创建新版本并立即激活，v${e(prompt.version)} 会保留用于回滚。${
              variables.length ? `正文必须保留 ${variables.map(variable => `{{${e(variable.trim())}}}`).join("、")}。` : ""
            }</p>
            <div id="ai-prompt-edit-feedback" aria-live="polite"></div>
          `;
          const editor = content.querySelector("#ai-prompt-editor") as HTMLTextAreaElement | null;
          const feedback = content.querySelector("#ai-prompt-edit-feedback") as HTMLElement | null;
          const actions = document.createElement("div");
          actions.className = "form-actions";
          actions.innerHTML = `
            <button type="button" class="button" id="ai-prompt-save">发布新版本并激活</button>
            <button type="button" class="button secondary" data-close-dialog>取消</button>
          `;
          content.append(actions);
          actions.querySelector<HTMLButtonElement>("[data-close-dialog]")?.addEventListener("click", closeDialog);
          const save = actions.querySelector("#ai-prompt-save") as HTMLButtonElement | null;
          if (!editor || !save) return;
          save.onclick = () => busy(save, async () => {
            const nextContent = editor.value.trim();
            if (!nextContent) throw new Error("提示词正文不能为空");
            const saved = await request(
              `/cms/ai/prompts/${encodeURIComponent(prompt.key)}/${prompt.version}/revisions`,
              { body: { content: nextContent } });
            if (!current()) return;
            closeDialog();
            toast(`${prompt.key} v${saved.version} 已发布并激活`);
            setActionStatus("success", "提示词版本已发布",
              `${prompt.key} 已生成并立即激活 v${saved.version}，旧版本保留用于回滚。`);
            await loadOverview();
            if (current()) openPromptDetail(saved.key, saved.version);
          }, message => {
            if (feedback) errorIn(feedback, message);
            toast(message);
          });
        };
      }
    } catch (error: any) {
      if (content.isConnected) errorIn(content, error?.message || "加载提示词详情失败");
      toast(error?.message || "加载提示词详情失败");
    }
  }

  async function openEvalRunDetail(runId: number) {
    const content = dialog(`评测运行 #${runId}`, '<div class="placeholder">正在读取评测明细…</div>');
    try {
      const detail = await request(`/cms/ai/eval/runs/${runId}`);
      if (!content.isConnected) return;
      const metrics = detail.metrics || {};
      const cases = Number(metrics.cases ?? detail.cases ?? 0);
      const passed = Number(metrics.passed ?? detail.passed ?? 0);
      const passRate = cases ? passed / cases : Number(metrics.passRate ?? 0);
      const details = Array.isArray(metrics.details) ? metrics.details : [];
      const answerCases = Number(metrics.answerCases ?? cases);
      const retrievalCases = Number(metrics.retrievalCases ?? 0);
      content.innerHTML = `
        <div class="cards ai-detail-metrics">
          ${metric("通过率", pctText(passRate), `${passed}/${cases} 个用例通过`)}
          ${metric("关键词召回", pctText(metrics.avgKeywordRecall),
            retrievalCases > 0 ? `${answerCases} 条回答质量 + ${retrievalCases} 条检索覆盖` : "回答命中期望事实关键词")}
          ${metric("检索召回", pctText(metrics.avgRetrievalRecall), `前 3 命中 ${pctText(metrics.retrievalHitAt3)}`)}
          ${metric("降级率", pctText(metrics.degradedRate), `提示词 v${metrics.promptVersion ?? "—"}`)}
        </div>
        <div class="ai-detail-run-meta">
          ${toneBadge(detail.suite || metrics.suite || "评测集", "gray")}
          <span>运行 #${e(detail.id)}</span>
          <span>平均延迟 ${e(metrics.avgLatencyMs ?? detail.avg_latency_ms ?? "—")} ms</span>
          ${retrievalCases > 0 ? `<span>检索覆盖平均 ${e(metrics.avgRetrievalLatencyMs ?? "—")} ms</span>` : ""}
          <span>${e(dateTime(detail.ctime))}</span>
        </div>
        <h3 class="ai-detail-heading">逐用例结果</h3>
        <div id="ai-eval-cases"></div>
      `;
      appendDialogActions(content);
      const casesBox = content.querySelector("#ai-eval-cases") as HTMLElement | null;
      if (!casesBox) return;
      if (!details.length) {
        casesBox.innerHTML = '<div class="placeholder">该次运行没有保存逐用例明细。</div>';
        return;
      }
      const pageSize = 50;
      const pageCount = Math.max(1, Math.ceil(details.length / pageSize));
      let page = 1;
      const renderPage = () => {
        const from = (page - 1) * pageSize;
        const visible = details.slice(from, from + pageSize);
        casesBox.innerHTML = '<div class="ai-clickable-table">' + table(
          ["用例", "站点", "结果", "关键词召回", "检索召回", "延迟", "模式"],
          visible.map((item: any, offset: number) => [
            `<span class="mono">#${from + offset + 1}</span><br><strong>${e(item.question || "—")}</strong>`,
            e(item.site || "全库"),
            item.passed ? toneBadge("通过", "teal") : toneBadge("未通过", "red"),
            pctText(item.recall),
            pctText(item.retrievalRecall),
            `${e(item.latencyMs ?? "—")} ms`,
            item.kind === "retrieval" ? toneBadge("检索覆盖", "gray") : e(item.mode || "—")
          ])
        ) + '</div>';
        if (pageCount > 1) {
          casesBox.insertAdjacentHTML("beforeend", `
            <div class="ai-index-pagination">
              <button type="button" class="button secondary small" data-eval-page="${page - 1}" ${page <= 1 ? "disabled" : ""}>上一页</button>
              <span>第 ${page} / ${pageCount} 页 · 共 ${details.length} 条</span>
              <button type="button" class="button secondary small" data-eval-page="${page + 1}" ${page >= pageCount ? "disabled" : ""}>下一页</button>
            </div>
          `);
          casesBox.querySelectorAll<HTMLButtonElement>("[data-eval-page]").forEach(button => {
            button.onclick = () => {
              page = Math.max(1, Math.min(pageCount, Number(button.dataset.evalPage || 1)));
              renderPage();
            };
          });
        }
      };
      renderPage();
    } catch (error: any) {
      if (content.isConnected) errorIn(content, error?.message || "加载评测详情失败");
      toast(error?.message || "加载评测详情失败");
    }
  }

  function openJobDetail(jobId: number) {
    const job = (latestOverview?.queue?.recent || [])
      .find((item: any) => Number(item.id) === Number(jobId));
    if (!job) {
      toast("任务记录已刷新，请关闭后重新打开");
      return;
    }
    const failed = jobFailed(job.status);
    const typeName = jobTypeLabel(job.job_type);
    const retryable = canManageAi && failed;
    const content = dialog(`${typeName} #${job.id}${failed ? " · 失败" : ""}`, `
      <div class="ai-detail-summary">
        <div><span>任务 ID</span><strong class="mono">#${e(job.id)}</strong></div>
        <div><span>任务类型</span><strong>${e(typeName)}</strong></div>
        <div><span>当前状态</span><strong>${toneBadge(jobLabel[job.status] || job.status, jobTone(job.status))}</strong></div>
        <div><span>尝试次数</span><strong>${e(job.attempts)} / ${e(job.max_attempts ?? "—")}</strong></div>
        <div><span>创建时间</span><strong>${e(dateTime(job.ctime))}</strong></div>
        <div><span>更新时间</span><strong>${e(dateTime(job.utime))}</strong></div>
        ${failed || job.last_error
          ? `<div class="wide"><span>${failed ? "失败原因" : "最近错误"}</span><strong class="ai-detail-error">${e(job.last_error || "后台未返回失败原因")}</strong></div>`
          : ""}
      </div>
      <h3 class="ai-detail-heading">任务载荷</h3>
      <pre class="ai-detail-code">${e(job.payload || "{}")}</pre>
      <div id="ai-dialog-feedback" aria-live="polite"></div>
    `);
    const extra = retryable
      ? '<button type="button" class="button" id="ai-job-retry">重新入队</button>'
      : job.status === "QUEUED" || job.status === "RUNNING"
        ? '<span class="badge amber">后台正在处理</span>'
        : "";
    appendDialogActions(content, extra);
    const retry = content.querySelector("#ai-job-retry") as HTMLButtonElement | null;
    if (retry) {
      retry.onclick = () => busy(retry, async () => {
        await request(`/cms/ai/jobs/${job.id}/retry`, { body: {} });
        if (!current()) return;
        closeDialog();
        setActionStatus("queued", `任务 #${job.id} 已重新入队`, "任务会由后台队列重新执行，下面会持续显示进度。");
        toast(`任务 #${job.id} 已重新入队`);
        await loadOverview();
        const done = await waitForJob(job.id, "任务重试");
        if (!current() || done.interrupted) return;
        if (done.timeout) {
          setActionStatus("queued", `任务 #${job.id} 仍在运行`, "任务仍在后台执行，可稍后刷新状态查看结果。");
          return;
        }
        if (job.job_type === "rag.rebuild") {
          const stats = done.overview?.rag?.lastRebuild || {};
          setActionStatus("success", `向量索引 #${job.id} 已完成`,
            `${stats.documents ?? "—"} 篇文档 · ${stats.chunks ?? "—"} 个切片 · 耗时 ${stats.rebuildMs ?? "—"} ms。`,
            '<button type="button" class="metric-action-link" data-index-browse>查看具体文档与切片</button>');
        } else {
          setActionStatus("success", `任务 #${job.id} 重试完成`, `任务类型 ${typeName} 已执行成功。`);
        }
        toast(`任务 #${job.id} 重试完成`);
      }, message => {
        if (job.job_type === "rag.rebuild") {
          setActionStatus("error", `向量索引 #${job.id} 失败`, message);
        }
        errorIn($("#ai-dialog-feedback", content), message);
        toast(message);
      });
    }
  }

  function wireIndexBrowseButtons(container: HTMLElement) {
    container.querySelectorAll<HTMLButtonElement>("[data-index-browse]").forEach(button => {
      button.onclick = event => {
        event.stopPropagation();
        if (current()) openIndexBrowser();
      };
      const card = button.closest<HTMLElement>(".metric");
      if (card) {
        card.classList.add("is-clickable");
        card.onclick = () => button.click();
      }
    });
  }

  function wireLatestEvalButtons(container: HTMLElement) {
    container.querySelectorAll<HTMLButtonElement>("[data-latest-eval]").forEach(button => {
      button.onclick = event => {
        event.stopPropagation();
        if (current()) openEvalRunDetail(Number(button.dataset.latestEval));
      };
      const card = button.closest<HTMLElement>(".metric");
      if (card) {
        card.classList.add("is-clickable");
        card.onclick = () => button.click();
      }
    });
  }

  function wireCacheDetailButtons(container: HTMLElement) {
    container.querySelectorAll<HTMLButtonElement>("[data-cache-detail]").forEach(button => {
      button.onclick = event => {
        event.stopPropagation();
        if (current()) openCacheDetail();
      };
      const card = button.closest<HTMLElement>(".metric");
      if (card) {
        card.classList.add("is-clickable");
        card.onclick = () => button.click();
      }
    });
  }

  function openCacheDetail() {
    const cache = latestOverview?.cache || {};
    const entries = Number(cache.entries || 0);
    const content = dialog("语义缓存", `
      <div class="ai-detail-summary">
        <div><span>功能状态</span><strong>${toneBadge("已启用", "teal")}</strong></div>
        <div><span>当前条目</span><strong>${e(entries)} 条</strong></div>
        <div><span>累计命中</span><strong>${e(cache.hits ?? 0)} 次</strong></div>
        <div><span>节省 tokens</span><strong>${e(cache.tokensSaved ?? 0)}</strong></div>
        <div><span>相似度阈值</span><strong>${e(cache.threshold ?? "—")}</strong></div>
        <div><span>有效期</span><strong>${e(cache.ttlDays ?? "—")} 天</strong></div>
      </div>
      <p class="sub ai-cache-note">${entries > 0
        ? "同一登录用户在同一站点下再次提出相同或语义相近的问题时会复用回答。缓存按用户与站点隔离，不会跨用户共享。"
        : "缓存功能已启用，但当前没有条目。完成一次知识库问答后会写入；缓存按登录用户与站点隔离，重建向量索引会自动清空，RAG 评测则主动关闭缓存。"}</p>
    `);
    appendDialogActions(content);
  }

  function indexTypeLabel(type: string) {
    const labels: Record<string, string> = { article: "文章", feedback: "读者反馈", copy: "广告文案" };
    return labels[type] || type || "文档";
  }

  async function openIndexBrowser(initial: any = {}) {
    const state = {
      query: String(initial.query || ""),
      docType: String(initial.docType || ""),
      site: String(initial.site || ""),
      page: Math.max(1, Number(initial.page || 1)),
      pageSize: 20
    };
    const content = dialog("向量索引 · 文档与切片", `
      <div class="ai-index-summary" id="ai-index-summary">正在读取索引文档目录…</div>
      <form id="ai-index-filter" class="catalog-search ai-index-filter">
        <label>搜索标题或文档 ID
          <input type="search" name="query" maxlength="120" value="${e(state.query)}" placeholder="例如：implant、读者反馈、afs-article">
        </label>
        <label>文档类型
          <select name="docType"><option value="">全部类型</option></select>
        </label>
        <label>站点
          <input type="search" name="site" maxlength="128" value="${e(state.site)}" placeholder="留空查看全部站点">
        </label>
        <button class="button" type="submit">筛选</button>
        <button class="button secondary" type="button" data-index-reset>重置</button>
      </form>
      <div id="ai-index-results"><div class="placeholder">正在读取已索引文档…</div></div>
    `);
    appendDialogActions(content);
    const summary = content.querySelector("#ai-index-summary") as HTMLElement | null;
    const filter = content.querySelector("#ai-index-filter") as HTMLFormElement | null;
    const results = content.querySelector("#ai-index-results") as HTMLElement | null;
    const typeSelect = filter?.querySelector<HTMLSelectElement>("select[name=docType]") || null;
    let typesLoaded = false;

    if (!filter || !results || !summary) return;

    const loadDocuments = async (page = 1) => {
      state.page = Math.max(1, page);
      results.innerHTML = '<div class="placeholder">正在读取已索引文档…</div>';
      try {
        const params = new URLSearchParams({
          page: String(state.page),
          pageSize: String(state.pageSize)
        });
        if (state.query) params.set("query", state.query);
        if (state.docType) params.set("docType", state.docType);
        if (state.site) params.set("site", state.site);
        const data = await request(`/cms/ai/rag/documents?${params.toString()}`);
        if (!content.isConnected || !results.isConnected) return;
        const documents = data.documents || [];
        const pageCount = Math.max(1, Number(data.pageCount || 0));
        state.page = Number(data.page || state.page);
        if (typeSelect && !typesLoaded) {
          typeSelect.innerHTML = '<option value="">全部类型</option>' + (data.types || []).map((item: any) =>
            `<option value="${e(item.docType)}">${e(indexTypeLabel(item.docType))} · ${e(item.documents)} 篇 / ${e(item.chunks)} 切片</option>`
          ).join("");
          typeSelect.value = state.docType;
          typesLoaded = true;
        }
        summary.innerHTML = `已索引 <strong>${e(data.totalDocuments ?? 0)}</strong> 篇文档、<strong>${e(data.totalChunks ?? 0)}</strong> 个切片` +
          (state.query || state.docType || state.site
            ? `；当前筛选匹配 <strong>${e(data.totalDocuments ?? 0)}</strong> 篇`
            : "") +
          `，当前第 ${e(state.page)} / ${e(pageCount)} 页。点击文档即可查看每个切片正文。`;
        if (!documents.length) {
          results.innerHTML = '<div class="placeholder">没有匹配的文档。可以清空关键词或切换文档类型后重试。</div>';
          return;
        }
        results.innerHTML = '<div class="ai-clickable-table">' + table(
          ["类型", "文档", "站点", "索引统计", "操作"],
          documents.map((doc: any, index: number) => [
            toneBadge(indexTypeLabel(doc.docType), doc.docType === "article" ? "teal" : doc.docType === "feedback" ? "amber" : "gray"),
            `<strong>${e(doc.title || "—")}</strong><br><code>${e(doc.docId || "—")}</code>`,
            e(doc.site || "全库"),
            `${e(doc.chunkCount)} 个切片 · ${e(doc.tokens)} tokens<br><span class="ai-index-date">${e(dateTime(doc.updatedAt))}</span>`,
            `<button type="button" class="table-link" data-index-document="${index}" aria-haspopup="dialog">查看切片</button>`
          ])
        ) + '</div>';
        wireRows(results, "[data-index-document]", button => {
          openDocumentChunks(documents[Number(button.dataset.indexDocument)], { ...state });
        });
        if (pageCount > 1) {
          results.insertAdjacentHTML("beforeend", `
            <div class="ai-index-pagination">
              <button type="button" class="button secondary small" data-index-page="${state.page - 1}" ${state.page <= 1 ? "disabled" : ""}>上一页</button>
              <span>第 ${e(state.page)} / ${e(pageCount)} 页</span>
              <button type="button" class="button secondary small" data-index-page="${state.page + 1}" ${state.page >= pageCount ? "disabled" : ""}>下一页</button>
            </div>
          `);
          results.querySelectorAll<HTMLButtonElement>("[data-index-page]").forEach(button => {
            button.onclick = () => loadDocuments(Number(button.dataset.indexPage || 1));
          });
        }
      } catch (error: any) {
        if (results.isConnected) errorIn(results, error?.message || "读取索引文档失败");
        toast(error?.message || "读取索引文档失败");
      }
    };

    filter.onsubmit = event => {
      event.preventDefault();
      const fields = filter.elements as any;
      state.query = String(fields.query?.value || "").trim();
      state.docType = String(fields.docType?.value || "");
      state.site = String(fields.site?.value || "").trim();
      loadDocuments(1);
    };
    const reset = filter.querySelector<HTMLButtonElement>("[data-index-reset]");
    if (reset) {
      reset.onclick = () => {
        filter.reset();
        state.query = "";
        state.docType = "";
        state.site = "";
        if (typeSelect) typeSelect.value = "";
        loadDocuments(1);
      };
    }
    await loadDocuments(state.page);
  }

  async function openDocumentChunks(doc: any, browserState: any) {
    const content = dialog(`文档切片 · ${doc.title || doc.docId || "未命名文档"}`, `
      <div class="placeholder">正在读取该文档的全部切片…</div>
    `);
    try {
      const params = new URLSearchParams({
        docType: String(doc.docType || ""),
        docId: String(doc.docId || "")
      });
      const data = await request(`/cms/ai/rag/chunks?${params.toString()}`);
      if (!content.isConnected) return;
      const chunks = data.chunks || [];
      content.innerHTML = `
        <div class="ai-detail-summary">
          <div class="wide"><span>文档标题</span><strong>${e(data.title || doc.title || "—")}</strong></div>
          <div><span>文档类型</span><strong>${toneBadge(indexTypeLabel(data.docType), "gray")}</strong></div>
          <div><span>文档 ID</span><strong><code>${e(data.docId || doc.docId || "—")}</code></strong></div>
          <div><span>站点</span><strong>${e(data.site || "全库")}</strong></div>
          <div><span>切片数量</span><strong>${e(data.totalChunks ?? chunks.length)} 个</strong></div>
        </div>
        <h3 class="ai-detail-heading">切片明细</h3>
        <div class="ai-chunk-list">
          ${chunks.map((chunk: any) => `
            <article class="ai-chunk-card">
              <header>
                <strong>切片 #${Number(chunk.chunkIndex || 0) + 1}</strong>
                <span>索引 #${e(chunk.id)} · ${e(chunk.tokens ?? 0)} tokens · ${e(dateTime(chunk.createdAt))}</span>
              </header>
              <pre class="ai-chunk-content">${e(chunk.content || "")}</pre>
            </article>
          `).join("") || '<div class="placeholder">该文档没有可展示的切片。</div>'}
        </div>
      `;
      appendDialogActions(content, '<button type="button" class="button secondary" id="ai-index-back">返回文档列表</button>');
      const back = content.querySelector("#ai-index-back") as HTMLButtonElement | null;
      if (back) back.onclick = () => openIndexBrowser(browserState || {});
    } catch (error: any) {
      if (content.isConnected) errorIn(content, error?.message || "读取文档切片失败");
      toast(error?.message || "读取文档切片失败");
    }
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

  async function waitForJob(jobId: any, label: string) {
    for (let i = 0; i < 90; i++) {
      await new Promise(resolve => setTimeout(resolve, 1500));
      if (!current()) return { interrupted: true };
      const overview = await request("/cms/ai/platform/overview");
      if (!current()) return { interrupted: true };
      renderOverview(overview);
      const job = (overview.queue?.recent || []).find((item: any) => String(item.id) === String(jobId));
      if (job?.status === "SUCCEEDED") return { overview, job };
      if (job?.status === "FAILED" || job?.status === "DEAD") {
        throw new Error(job.last_error || `${label}失败`);
      }
      const phase = job?.status === "RUNNING" ? "正在后台执行"
        : job?.status === "QUEUED" ? "已进入队列，等待执行" : "正在后台调度";
      const attempt = Math.max(1, Number(job?.attempts || 1));
      setActionStatus("running", `${label} #${jobId}`,
        `${phase} · 第 ${attempt} 次尝试 · 已等待 ${Math.ceil((i + 1) * 1.5)} 秒`);
    }
    return { overview: latestOverview, timeout: true };
  }

  function wireAction(action: string, button: HTMLButtonElement) {
    if (!canManageAi) return;
    if (action === "rebuild") {
      button.onclick = () => busy(button, async () => {
        setPeerActionButtons(button, true);
        button.textContent = "重建中…";
        setActionStatus("running", "正在提交索引重建任务", "正在创建后台任务并准备重建向量索引。");
        const result = await request("/cms/ai/rag/rebuild", { body: {} });
        if (!current()) return;
        const job = result.job || {};
        if (job.id == null) throw new Error("后端未返回索引重建任务编号");
        setActionStatus("queued", `索引重建任务 #${job.id} 已提交`, "后台队列会自动执行，下面会持续显示任务状态。");
        toast("索引重建任务已提交");
        await loadOverview();
        const done = await waitForJob(job.id, "索引重建");
        if (!current() || done.interrupted) return;
        if (done.timeout) {
          setActionStatus("queued", `索引重建任务 #${job.id} 仍在运行`,
            "任务已超过等待时间但仍在后台执行，可点击右上角「刷新状态」查看最新进度。");
          toast("索引重建仍在后台执行");
          return;
        }
        const stats = done.overview?.rag?.lastRebuild || {};
        setActionStatus("success", "向量索引重建完成",
          `${stats.documents ?? "—"} 篇文档 · ${stats.chunks ?? "—"} 个切片 · 耗时 ${stats.rebuildMs ?? "—"} ms。`,
          '<button type="button" class="metric-action-link" data-index-browse>查看具体文档与切片</button>');
        toast("索引重建完成");
      }, message => {
        setActionStatus("error", "索引重建失败", message);
        toast(message);
      });
    } else if (action === "purge") {
      button.onclick = () => busy(button, async () => {
        setPeerActionButtons(button, true);
        button.textContent = "清空中…";
        const before = Number(latestOverview?.cache?.entries ?? 0);
        setActionStatus("running", "正在清空语义缓存", `清理前共有 ${before} 条缓存，正在执行硬清除。`);
        const stats = await request("/cms/ai/cache/purge", { body: {} });
        if (!current()) return;
        setActionStatus("success", "语义缓存已清空",
          `清理前 ${before} 条，当前剩余 ${stats.entries ?? 0} 条。`);
        toast("语义缓存已清空");
        await loadOverview();
      }, message => {
        setActionStatus("error", "清空语义缓存失败", message);
        toast(message);
      });
    } else if (action === "eval") {
      button.onclick = () => busy(button, async () => {
        setPeerActionButtons(button, true);
        button.textContent = "评测中…";
        setActionStatus("running", "正在提交 RAG 评测任务", "评测会调用模型，已切换为后台队列执行，页面不会被长时间阻塞。");
        const result = await request("/cms/ai/eval/run", { body: { queued: true } });
        if (!current()) return;
        const job = result.job || {};
        if (job.id == null) throw new Error("后端未返回评测任务编号");
        setActionStatus("queued", `RAG 评测任务 #${job.id} 已提交`, "后台队列正在安排评测，完成后会自动刷新评测历史。");
        toast("RAG 评测任务已提交");
        await loadOverview();
        const done = await waitForJob(job.id, "RAG 评测");
        if (!current() || done.interrupted) return;
        if (done.timeout) {
          setActionStatus("queued", `RAG 评测任务 #${job.id} 仍在运行`,
            "评测超过等待时间但仍在后台执行，可点击右上角「刷新状态」查看最新结果。");
          toast("RAG 评测仍在后台执行");
          return;
        }
        const latest = done.overview?.evalRuns?.[0] || {};
        setActionStatus("success", "RAG 评测完成",
          `${latest.passed ?? "—"}/${latest.cases ?? "—"} 通过（${passRateText(latest.passed, latest.cases)}）· 平均延迟 ${latest.avg_latency_ms ?? "—"} ms · 评测期间语义缓存已关闭。`);
        toast("RAG 评测已完成");
      }, message => {
        setActionStatus("error", "RAG 评测失败", message);
        toast(message);
      });
    }

    const wrapped = button.onclick;
    button.onclick = event => {
      Promise.resolve(wrapped?.call(button, event)).finally(() => {
        if (current()) setPeerActionButtons(button, false);
      });
    };
  }

  actionButtons.forEach(button => {
    wireAction(button.dataset.action || "", button);
  });
  if (!canManageAi) {
    actionButtons.forEach(button => {
      button.disabled = true;
      button.title = "仅超级管理员可执行 AI 运维操作";
    });
    setActionStatus("locked", "运维操作已锁定", "当前账号没有超级管理员权限，请切换到 root 管理员账号后再执行。");
  }
  const refresh = $("#ai-refresh", target) as HTMLButtonElement;
  if (refresh) refresh.onclick = () => busy(refresh, loadOverview);

  await loadOverview();
}
