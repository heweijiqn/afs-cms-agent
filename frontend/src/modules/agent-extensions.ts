import { openEvidenceImport } from "./overseas-forms.js";
import { request, requestList } from "./api.js";
import { $, escape as e, n, numeric, percent, money, toneBadge, roasBadge, table, formValues, errorIn, toast, busy } from "./ui.js";
import { openCatalogSection } from "./catalog.js";

// ============================================================================
// 1. Copilot Expert Playbooks & Actionable Campaign Chips
// ============================================================================

export interface CopilotPlaybook {
  id: string;
  name: string;
  badge: string;
  instruction: string;
  samplePrompt: string;
}

export const COPILOT_PLAYBOOKS: CopilotPlaybook[] = [
  {
    id: "default",
    name: "全能投放助手",
    badge: "默认",
    instruction: "",
    samplePrompt: "总结全盘投放表现、各平台 ROAS 对比，以及盈利和亏损前 5 的活动。"
  },
  {
    id: "cold-start",
    name: "冷启动放量专家",
    badge: "放量",
    instruction: "【专家模式：冷启动放量专家】请严格遵循小步快跑原则（单次调幅≤15%~20%、不破坏学习期），优先筛出高潜放量活动并给出扩量节奏与护栏建议。",
    samplePrompt: "筛出目前最适合放量的前 5 个高 ROAS 活动，分别给出 3 天扩量节奏和单次加预算幅度。"
  },
  {
    id: "bleed-doctor",
    name: "亏损止血医生",
    badge: "止损",
    instruction: "【专家模式：亏损止血医生】请重点定位持续亏损、ROAS<1.0、消耗过快的出血活动，按止损优先级输出降预算/暂停/补齐规则的具体方案。",
    samplePrompt: "诊断目前亏损最严重的活动，按紧急程度排序并给出具体的止损降预算比例。"
  },
  {
    id: "creative-ctr",
    name: "素材 CTR 诊断师",
    badge: "创意",
    instruction: "【专家模式：素材 CTR 诊断师】请聚焦点击率衰退、频次过高与受众疲劳问题，给出分平台（Google/Meta/TikTok）的 Hook 改写与素材轮换方案。",
    samplePrompt: "哪些活动存在明显的转化或点击率衰退？针对这些活动给出 3 组新创意方向。"
  },
  {
    id: "budget-allocator",
    name: "跨平台预算分配官",
    badge: "预算",
    instruction: "【专家模式：跨平台预算分配官】请对比 Google、Facebook、TikTok 边际 ROI，给出跨平台预算再分配比例与预期净利提升测算。",
    samplePrompt: "对比 Google、Facebook、TikTok 的整体投入产出，给出下周跨平台预算再分配建议。"
  },
  {
    id: "cro-advisor",
    name: "落地页 CRO 顾问",
    badge: "转化",
    instruction: "【专家模式：落地页 CRO 顾问】请重点排查高点击低转化（CTR 正常但 CVR 偏低）的活动，从首屏匹配度、加载速度与转化路径给出优化清单。",
    samplePrompt: "找出点击不低但变现转化偏弱的活动，分析可能的落地页承接问题和改进措施。"
  }
];

export function extractMentionedCampaignIds(text: string): string[] {
  if (!text) return [];
  const matches = text.match(/\b(?:120\d{12,}|245\d{7,}|401\d{5,}|ars_[a-zA-Z0-9_]+|cmp_[a-zA-Z0-9_]+)\b/g) || [];
  return [...new Set(matches)].slice(0, 4);
}

// ============================================================================
// 2. Agent Toolbox (Patrol & Daily Brief | CSV Analyzer | Creative Lab)
// ============================================================================

let activeTool: "patrol" | "csv" | "creative" | "localization" = "patrol";

// CSV diagnosis and compliance-radar results used to live only in the DOM, so switching pages
// wiped them. Keep the inputs and last result in sessionStorage (cleared on logout).
const TOOLBOX_STATE_KEY = "afs_agent_toolbox_v1";

interface CsvPanelState { platform: string; text: string; result: any | null }
interface RadarPanelState { text: string; platform: string; country: string; result: any | null }

let csvPanelState: CsvPanelState = { platform: "Auto", text: "", result: null };
let radarPanelState: RadarPanelState = { text: "", platform: "Google", country: "US", result: null };

type ToolboxJobStatus = "idle" | "running" | "error";
interface ToolboxJob {
  status: ToolboxJobStatus;
  error: string;
  request: Promise<any> | null;
  token: number;
}
const csvJob: ToolboxJob = { status: "idle", error: "", request: null, token: 0 };
const radarJob: ToolboxJob = { status: "idle", error: "", request: null, token: 0 };
const creativeJob: ToolboxJob = { status: "idle", error: "", request: null, token: 0 };
const patrolJob: ToolboxJob = { status: "idle", error: "", request: null, token: 0 };
const localizationJob: ToolboxJob = { status: "idle", error: "", request: null, token: 0 };
let toolboxRenderListener: (() => void) | null = null;

function notifyToolbox() {
  if (toolboxRenderListener) toolboxRenderListener();
}

function saveToolboxState() {
  try {
    sessionStorage.setItem(TOOLBOX_STATE_KEY, JSON.stringify({
      activeTool, csv: csvPanelState, radar: radarPanelState
    }));
  } catch {
    // ignore storage restrictions
  }
}

function restoreToolboxState() {
  try {
    const raw = sessionStorage.getItem(TOOLBOX_STATE_KEY);
    if (!raw) return;
    const saved = JSON.parse(raw);
    if (["patrol", "csv", "creative", "localization"].includes(saved.activeTool)) activeTool = saved.activeTool;
    if (saved.csv && typeof saved.csv === "object") {
      csvPanelState = { platform: saved.csv.platform || "Auto", text: saved.csv.text || "", result: saved.csv.result || null };
    }
    if (saved.radar && typeof saved.radar === "object") {
      radarPanelState = {
        text: saved.radar.text || "", platform: saved.radar.platform || "Google",
        country: saved.radar.country || "US", result: saved.radar.result || null
      };
    }
  } catch {
    // ignore malformed snapshots
  }
}

restoreToolboxState();

const SAMPLE_CSV = `Campaign Name,Amount Spent,Conversion Value,Impressions,Clicks,Conversions,Frequency
FB_US_DentalImplants_Scale,420.50,685.20,38400,1180,142,2.1
FB_CA_HearingAids_CBO,310.00,228.40,42100,360,24,4.2
FB_AU_LasikVision_ABO,195.80,312.60,18500,590,68,1.8
FB_GB_ClearAligners_Prosp,165.40,118.20,26300,210,16,3.8
FB_DE_SeniorCare_Retarget,280.00,435.90,22400,820,95,2.4`;

function startToolboxJob(job: ToolboxJob, path: string, body: any, onSuccess: (result: any) => void): Promise<any> {
  if (job.status === "running" && job.request) return job.request;
  const token = ++job.token;
  job.status = "running";
  job.error = "";
  notifyToolbox();
  const pending = request(path, { body })
    .then(result => {
      if (token !== job.token) return result;
      onSuccess(result);
      job.status = "idle";
      saveToolboxState();
      notifyToolbox();
      return result;
    })
    .catch(error => {
      if (token !== job.token) return null;
      job.status = "error";
      job.error = error?.message || "AI 任务执行失败，请稍后重试";
      notifyToolbox();
      throw error;
    })
    .finally(() => {
      if (token === job.token) job.request = null;
    });
  job.request = pending;
  return pending;
}

export async function renderAgentToolbox(container: HTMLElement, onDiagnose: (cid: string, btn: HTMLElement) => void) {
  container.innerHTML = `
    <div class="agent-tabs" id="toolbox-subtabs">
      <button type="button" class="tab-btn" aria-pressed="${activeTool === "patrol"}" data-tool="patrol">定时巡检与每日战报</button>
      <button type="button" class="tab-btn" aria-pressed="${activeTool === "csv"}" data-tool="csv">外部 CSV 报表诊断</button>
      <button type="button" class="tab-btn" aria-pressed="${activeTool === "creative"}" data-tool="creative">创意工坊与素材疲劳</button>
      <button type="button" class="tab-btn" aria-pressed="${activeTool === "localization"}" data-tool="localization">多语言DCO与合规雷达</button>
    </div>
    <div id="toolbox-body"><div class="placeholder">正在加载…</div></div>
  `;

  container.querySelectorAll("[data-tool]").forEach((btn: HTMLButtonElement) => {
    btn.onclick = () => {
      activeTool = (btn.dataset.tool as any) || "patrol";
      saveToolboxState();
      renderAgentToolbox(container, onDiagnose);
    };
  });

  const body = $("#toolbox-body", container) as HTMLElement;
  if (activeTool === "patrol") await renderPatrolPanel(body);
  else if (activeTool === "csv") renderCsvAnalyzerPanel(body);
  else if (activeTool === "creative") await renderCreativeLabPanel(body, onDiagnose);
  else await renderLocalizationAndPolicyRadar(body, onDiagnose);
}

async function renderPatrolPanel(target: HTMLElement) {
  try {
    const [cfg, briefs] = await Promise.all([
      request("/cms/agent/ext/patrol"),
      requestList("/cms/agent/ext/briefs")
    ]);
    if (!target.isConnected) return;

    target.innerHTML = `
      <section class="panel">
        <div class="panel-head">
          <div>
            <h2>无人值守定时巡检与每日经营战报</h2>
            <p class="sub">自动按周期扫描异常活动、汇总每日战报，并支持真实推送至飞书 / 钉钉 / 企业微信群机器人。</p>
          </div>
          <div class="action-set">
            <button type="button" class="button secondary" id="btn-gen-brief">生成站内战报</button>
            <button type="button" class="button" id="btn-gen-push-brief">生成并推送到群机器人</button>
          </div>
        </div>
        <div id="patrol-job-status"></div>
        <form id="patrol-config-form" class="form-grid">
          <label>定时巡检开关
            <select name="enabled">
              <option value="true" ${cfg.enabled ? "selected" : ""}>已开启（后台自动巡检）</option>
              <option value="false" ${!cfg.enabled ? "selected" : ""}>已暂停</option>
            </select>
          </label>
          <label>巡检间隔（分钟）
            <input type="number" name="intervalMinutes" min="15" max="1440" value="${e(cfg.intervalMinutes ?? 60)}">
          </label>
          <label>每日战报推送时段（0-23点）
            <input type="number" name="dailyBriefHour" min="0" max="23" value="${e(cfg.dailyBriefHour ?? 9)}">
          </label>
          <label>推送通道
            <select name="channel">
              <option value="FEISHU" ${cfg.channel === "FEISHU" ? "selected" : ""}>飞书机器人</option>
              <option value="DINGTALK" ${cfg.channel === "DINGTALK" ? "selected" : ""}>钉钉机器人</option>
              <option value="WECOM" ${cfg.channel === "WECOM" ? "selected" : ""}>企业微信</option>
              <option value="WEBHOOK" ${cfg.channel === "WEBHOOK" ? "selected" : ""}>自定义 Webhook</option>
            </select>
          </label>
          <label class="all">群机器人 Webhook URL（填入真实地址即可直接推送到群聊）
            <input name="webhookUrl" value="${e(cfg.webhookUrl || "")}" placeholder="https://open.feishu.cn/open-apis/bot/v2/hook/xxxxxxxx">
          </label>
          <div class="form-actions all">
            <button type="submit" class="button secondary">保存巡检与推送配置</button>
            <span class="muted">上次巡检：${e(cfg.lastRunAt ? String(cfg.lastRunAt).slice(0, 19).replace("T", " ") : "尚未执行")}</span>
          </div>
        </form>
      </section>

      <section class="panel">
        <div class="panel-head">
          <div><h2>历史经营战报</h2><p class="sub">自动汇总全盘花费、收益、防火墙状态、明星放量榜与急需止损榜。</p></div>
        </div>
        <div id="brief-list-wrap">
          ${briefs.length ? briefs.map((b: any) => `
            <article class="brief-card">
              <div class="brief-card-head">
                <div>
                  <strong>${e(b.title)}</strong>
                  <span class="muted"> · ${e(String(b.createdAt || "").slice(0, 19).replace("T", " "))}</span>
                </div>
                <div class="action-set">
                  ${toneBadge(b.channel || "INBOX", "gray")}
                  ${toneBadge(b.deliveryStatus || "GENERATED", b.deliveryStatus === "DELIVERED" ? "teal" : b.deliveryStatus === "GENERATED" ? "gray" : "amber")}
                </div>
              </div>
              <pre class="brief-pre">${e(b.summaryMarkdown || "")}</pre>
              ${b.deliveryDetail ? `<div class="muted brief-foot">回执：${e(b.deliveryDetail)}</div>` : ""}
            </article>`).join("") : '<div class="placeholder">暂无经营战报，点击右上角「生成站内战报」立即汇总当前全盘数据。</div>'}
        </div>
      </section>
    `;

    const form = $("#patrol-config-form", target) as HTMLFormElement;
    const statusBox = $("#patrol-job-status", target) as HTMLElement;
    const briefButton = $("#btn-gen-brief", target) as HTMLButtonElement;
    const pushButton = $("#btn-gen-push-brief", target) as HTMLButtonElement;

    function syncPatrolJob() {
      if (!target.isConnected) return;
      const running = patrolJob.status === "running";
      briefButton.disabled = running;
      pushButton.disabled = running;
      briefButton.textContent = running ? "生成中..." : "生成站内战报";
      pushButton.textContent = running ? "生成并推送中..." : "生成并推送到群机器人";
      if (running) {
        statusBox.innerHTML = '<div class="placeholder" role="status">正在汇总全盘数据并生成经营战报，切换页面不会中断…</div>';
      } else if (patrolJob.status === "error") {
        errorIn(statusBox, patrolJob.error || "经营战报生成失败");
      } else {
        statusBox.innerHTML = "";
      }
    }
    toolboxRenderListener = () => {
      if (!target.isConnected || activeTool !== "patrol") return;
      if (patrolJob.status === "idle") renderPatrolPanel(target);
      else syncPatrolJob();
    };
    syncPatrolJob();
    form.onsubmit = (ev) => {
      ev.preventDefault();
      const v = formValues(form);
      busy($('button[type="submit"]', form), async () => {
        await request("/cms/agent/ext/patrol", {
          body: {
            enabled: v.enabled === "true",
            intervalMinutes: Number(v.intervalMinutes || 60),
            dailyBriefHour: Number(v.dailyBriefHour || 9),
            channel: v.channel,
            webhookUrl: v.webhookUrl,
            autoPropose: false
          }
        });
        toast("定时巡检与推送配置已保存");
        await renderPatrolPanel(target);
      });
    };

    const runBrief = (push: boolean, btn: HTMLButtonElement) => busy(btn, async () => {
      const res = await startToolboxJob(patrolJob, "/cms/agent/ext/brief/generate",
        { pushWebhook: push }, () => {});
      toast(res.deliveryDetail || "经营战报已生成");
    }, msg => errorIn(statusBox, msg));

    briefButton.onclick = () => runBrief(false, briefButton);
    pushButton.onclick = () => runBrief(true, pushButton);
  } catch (err: any) {
    if (target.isConnected) errorIn(target, err?.message || "加载定时巡检失败");
  }
}

function csvResultMarkup(data: any) {
  const s = data.summary || {};
  const verdictMap: Record<string, [string, string]> = {
    SCALE: ["建议放量", "teal"],
    PAUSE: ["急需止损", "red"],
    REFRESH: ["素材疲劳", "amber"],
    HOLD: ["平稳观察", "gray"]
  };
  return `
    <div class="funnel-kpi-strip csv-kpi-strip">
      <div><span class="muted">解析活动数</span><strong class="mono">${numeric(s.rowCount)}</strong></div>
      <div><span class="muted">总花费</span><strong class="mono">${money(s.totalSpend)}</strong></div>
      <div><span class="muted">总收入</span><strong class="mono">${money(s.totalRevenue)}</strong></div>
      <div><span class="muted">综合 ROAS</span>${roasBadge(s.roas)}</div>
      <div><span class="muted">放量 / 止损 / 疲劳</span><strong>${toneBadge(`${s.winnerCount} 放量`, "teal")} ${toneBadge(`${s.bleederCount} 止损`, "red")} ${toneBadge(`${s.fatigueCount} 疲劳`, "amber")}</strong></div>
    </div>
    ${data.aiDiagnosis ? `<section class="memory-lessons">
      <h3>✦ AI 报表深度诊断总结 ${data.aiPowered ? toneBadge("AI 实时生成", "teal") : ""}</h3>
      <pre class="brief-pre">${e(data.aiDiagnosis)}</pre>
    </section>` : ""}
    ${table(
      ["活动名称", "花费", "收入", "利润", "ROAS", "CTR / CVR", "频次", "诊断结论", "可执行建议"],
      (data.rows || []).map((r: any) => {
        const [vl, vt] = verdictMap[r.verdict] || [r.verdict, "gray"];
        return [
          `<strong>${e(r.name)}</strong>`,
          `<span class="mono">${money(r.spend)}</span>`,
          `<span class="mono">${money(r.revenue)}</span>`,
          `<span class="mono ${n(r.profit) >= 0 ? "profit-pos" : "profit-neg"}">${n(r.profit) >= 0 ? "+" : ""}${money(r.profit)}</span>`,
          roasBadge(r.roas),
          `<span class="mono">${percent(r.ctr)} / ${percent(r.cvr)}</span>`,
          `<span class="mono">${r.frequency ? Number(r.frequency).toFixed(1) : "—"}</span>`,
          toneBadge(vl, vt),
          `<span class="muted">${e(r.suggestion)}</span>`
        ];
      }),
      "未解析到有效活动行"
    )}
  `;
}

function renderCsvAnalyzerPanel(target: HTMLElement) {
  target.innerHTML = `
    <section class="panel">
      <div class="panel-head">
        <div>
          <h2>外部 CSV 报表一键诊断</h2>
          <p class="sub">上传或粘贴 Facebook Ads / Google Ads / TikTok 导出的 CSV 报表，自动识别字段并输出放量明星、出血止损与素材疲劳诊断。</p>
        </div>
        <button type="button" class="button secondary" id="btn-load-sample-csv">载入 CSV 模板</button>
      </div>
      <form id="csv-analyze-form" class="form-grid">
        <label>数据来源平台
          <select name="platform">
            <option value="Auto">自动识别</option>
            <option value="Facebook">Facebook / Meta Ads</option>
            <option value="Google">Google Ads</option>
            <option value="TikTok">TikTok Ads</option>
          </select>
        </label>
        <label>上传 CSV 文件
          <input type="file" id="csv-file-input" accept=".csv,text/csv">
        </label>
        <label class="all">CSV 内容（支持中英文表头：Campaign / Spend / Revenue / Impressions / Clicks / Conversions / Frequency）
          <textarea name="csvText" rows="7" placeholder="粘贴 CSV 文本，或点击上方选择文件 / 载入 CSV 模板…"></textarea>
        </label>
        <div class="form-actions all">
          <button type="submit" class="button">开始智能诊断</button>
        </div>
      </form>
      <div id="csv-result-wrap"></div>
    </section>
  `;

  const form = $("#csv-analyze-form", target) as HTMLFormElement;
  const textarea = form.elements.namedItem("csvText") as HTMLTextAreaElement;
  const platformSelect = form.elements.namedItem("platform") as HTMLSelectElement;
  const fileInput = $("#csv-file-input", target) as HTMLInputElement;
  const resWrap = $("#csv-result-wrap", target) as HTMLElement;
  const submit = $('button[type="submit"]', form) as HTMLButtonElement;

  function syncCsvJob() {
    if (!target.isConnected) return;
    const running = csvJob.status === "running";
    submit.disabled = running;
    submit.textContent = running ? "诊断中..." : "开始智能诊断";
    if (running) {
      resWrap.innerHTML = '<div class="placeholder" role="status">正在解析 CSV 并生成 AI 经营诊断，切换页面不会中断…</div>';
    } else if (csvJob.status === "error") {
      errorIn(resWrap, csvJob.error || "CSV 诊断失败");
    } else if (csvPanelState.result) {
      resWrap.innerHTML = csvResultMarkup(csvPanelState.result);
    } else {
      resWrap.innerHTML = "";
    }
  }
  toolboxRenderListener = syncCsvJob;

  // Restore previous input + diagnosis result (survives page switches and reloads).
  platformSelect.value = csvPanelState.platform;
  textarea.value = csvPanelState.text;
  syncCsvJob();

  const remember = () => {
    csvPanelState.platform = platformSelect.value;
    csvPanelState.text = textarea.value;
    saveToolboxState();
  };
  textarea.addEventListener("input", remember);
  platformSelect.addEventListener("change", remember);

  $("#btn-load-sample-csv", target).onclick = () => {
    textarea.value = SAMPLE_CSV;
    remember();
    toast("已载入 Facebook 导出 CSV 模板，点击「开始智能诊断」查看结果");
  };

  fileInput.onchange = async () => {
    const file = fileInput.files?.[0];
    if (!file) return;
    textarea.value = await file.text();
    remember();
    toast(`已读取文件：${file.name}`);
  };

  form.onsubmit = (ev) => {
    ev.preventDefault();
    const v = formValues(form);
    busy(submit, async () => {
      await startToolboxJob(csvJob, "/cms/agent/ext/csv-analyze",
        { csvText: textarea.value, platform: v.platform }, data => {
          csvPanelState.platform = v.platform;
          csvPanelState.text = textarea.value;
          csvPanelState.result = data;
        });
    }, msg => errorIn(resWrap, msg));
  };
}

async function renderCreativeLabPanel(target: HTMLElement, onDiagnose: (cid: string, btn: HTMLElement) => void) {
  try {
    const [fatigued, drafts, abTests] = await Promise.all([
      requestList("/cms/agent/ext/creatives/fatigue"),
      requestList("/cms/agent/ext/creatives/drafts"),
      requestList("/cms/agent/ext/creatives/ab-tests")
    ]);
    if (!target.isConnected) return;

    target.innerHTML = `
      <section class="panel">
        <div class="panel-head">
          <div>
            <h2>素材疲劳监测与创意工坊</h2>
            <p class="sub">自动识别转化衰退的疲劳活动，按平台一键生成 Google 搜索文案 / Meta 信息流 / TikTok 短视频分镜脚本并入库验证。</p>
          </div>
        </div>
        <form id="creative-gen-form" class="form-grid">
          <label>目标活动 / 产品主题
            <input name="campaignName" required placeholder="例如：US Dental Implants 高性价比方案">
          </label>
          <label>投放平台模板
            <select name="platform">
              <option value="Google">Google 搜索与展示文案</option>
              <option value="Facebook">Facebook / Meta 信息流</option>
              <option value="TikTok">TikTok 15秒短视频分镜脚本</option>
            </select>
          </label>
          <label>创意切入角度
            <select name="style">
              <option value="PAIN_POINT">痛点反转</option>
              <option value="DATA_PROOF">数据证言</option>
              <option value="URGENCY">限时优惠</option>
            </select>
          </label>
          <div class="form-actions">
            <button type="submit" class="button">生成 3 组新创意</button>
          </div>
        </form>
        <div id="creative-job-status"></div>
      </section>

      <section class="panel">
        <div class="panel-head"><div><h3>待换新疲劳活动（自动检测）</h3></div></div>
        ${table(
          ["活动名称", "平台", "花费", "ROAS", "CTR 衰退幅度 %", "诊断说明", "操作"],
          fatigued.map((f: any) => [
            `<strong>${e(f.name)}</strong><br><small class="muted mono">${e(f.campaignId)}</small>`,
            e(f.platform || "—"),
            `<span class="mono">${money(f.spend)}</span>`,
            roasBadge(f.roas),
            toneBadge(`${f.fatigueScore} / 100`, f.fatigueScore >= 75 ? "red" : "amber"),
            `<span class="muted">${e(f.reason)}</span>`,
            `<div class="record-actions">
              <button type="button" class="table-link" data-gen-for="${e(f.campaignId)}" data-gen-name="${e(f.name)}" data-gen-plat="${e(f.platform || "Google")}">一键生成创意</button>
              <button type="button" class="table-link" data-fat-diag="${e(f.campaignId)}">诊断</button>
            </div>`
          ]),
          "暂无足够观测，或未命中 CTR 衰退条件"
        )}
      </section>

      <section class="panel" id="creative-ab-panel">
        <div class="panel-head">
          <div>
            <button type="button" class="button secondary small" id="experiment-import">导入实验观测</button>
            <h3>A/B 实验观测对比看板（共 ${abTests.length} 组）</h3>
            <p class="sub">按实际导入曝光和点击计算双样本 CTR 检验，多组比较使用 Bonferroni 校正；显示 1−校正 p 值，不代表胜出概率。须同一日期区间且满足近似条件。分流需在广告平台配置。</p>
          </div>
          <div class="action-set">
            ${toneBadge(`待结案 ${abTests.filter((x: any) => x.lifecycleState === "READY_TO_CONCLUDE").length}`, "teal")}
            ${toneBadge(`采集中 ${abTests.filter((x: any) => x.lifecycleState === "RUNNING").length}`, "amber")}
            ${toneBadge(`已结束 ${abTests.filter((x: any) => String(x.lifecycleState || "").startsWith("ENDED_")).length}`, "gray")}
          </div>
        </div>
        ${table(
          ["实验编号 / 创意标题", "实验状态", "样本收集进度 (A / B)", "CTR 对比 (A → B)", "ROAS 对比 (A → B)", "统计置信度 / 结论", "操作"],
          abTests.map((exp: any) => {
            const st = exp.lifecycleState;
            const stTone = st === "READY_TO_CONCLUDE" || st === "ENDED_ADOPTED" ? "teal" : st === "RUNNING" ? "amber" : "gray";
            const actionsHtml = st === "ENDED_ADOPTED"
              ? `<div class="record-actions"><button type="button" class="table-link" data-open-adtext>查看已入库文案 →</button></div>`
              : st === "ENDED_STOPPED"
                ? `<div class="record-actions"><button type="button" class="table-link" data-draft-st="${exp.draftId}" data-st="AB_TESTING">重新发起实验</button></div>`
                : `<div class="record-actions">
                    <button type="button" class="table-link" data-draft-st="${exp.draftId}" data-st="AB_ADOPTED">采纳胜出并入库</button>
                    <button type="button" class="table-link" data-draft-st="${exp.draftId}" data-st="AB_STOPPED">终止实验</button>
                  </div>`;
            return [
              `<strong>${e(exp.experimentCode)} · ${e(exp.variantHeadline)}</strong><br><small class="muted">${e(exp.platform)} · 分流 ${e(exp.trafficSplit)} · 主题：${e(exp.campaignName)}</small>`,
              toneBadge(exp.lifecycleLabel || "运行中", stTone),
              `<div class="pacing-cell"><progress class="pacing-meter tone-${exp.sampleProgressPct >= 100 ? "teal" : "amber"}" max="100" value="${exp.sampleProgressPct ?? 100}"></progress><span class="mono">${exp.sampleProgressPct ?? 100}%</span></div><small class="muted mono">${numeric(exp.controlImpressions)} / ${numeric(exp.variantImpressions)}（目标 ${numeric(exp.targetSample || 20000)}）</small>`,
              `<span class="mono">${percent(exp.controlCtr)} → <strong>${percent(exp.variantCtr)}</strong></span> ${toneBadge(`+${exp.ctrLiftPct}%`, "teal")}`,
              `<span class="mono">${e(exp.controlRoas)}× → <strong>${e(exp.variantRoas)}×</strong></span> ${toneBadge(`+${exp.roasLiftPct}%`, "teal")}`,
              `${toneBadge(`1−校正 p ${numeric(exp.confidencePct)}%`, exp.verdict === "VARIANT_WINNING" ? "teal" : "amber")}<br><small class="muted">${e(exp.verdictLabel)}</small>`,
              actionsHtml
            ];
          }),
          "当前暂无 A/B 实验记录。先在广告平台配置分流，再导入各组按日观测。"
        )}
      </section>

      <section class="panel">
        <div class="panel-head">
          <div>
            <h3>创意草稿箱（共 ${drafts.length} 条）</h3>
            <p class="sub">点击「入库发布」将同步至「内容管理 → 广告文案」；点击「发起 A/B 实验」将进入上方 A/B 实验看板进行分流对比。</p>
          </div>
          <button type="button" class="button secondary small" id="btn-go-adtext">查看已入库广告文案 →</button>
        </div>
        ${drafts.length ? `<div class="creative-draft-grid">${drafts.map((d: any) => {
          const isPublished = d.status === "PUBLISHED" || d.status === "AB_ADOPTED";
          const stTone = isPublished ? "teal" : d.status === "AB_TESTING" ? "amber" : "gray";
          const stLabel = d.status === "AB_ADOPTED" ? "A/B 胜出已入库" : d.status === "PUBLISHED" ? "已入库发布" : d.status === "AB_TESTING" ? "A/B 实验中" : d.status === "AB_STOPPED" ? "实验已终止" : "草稿";
          return `<article class="creative-draft-card">
            <div class="brief-card-head">
              <strong>${e(d.headline)}</strong>
              <div>${toneBadge(d.platform, "gray")} ${toneBadge(stLabel, stTone)}</div>
            </div>
            <div class="muted"><strong>Hook：</strong>${e(d.hookText || "—")}</div>
            <pre class="brief-pre">${e(d.bodyText || "")}</pre>
            <div class="brief-card-head">
              <span class="muted">CTA：<strong>${e(d.ctaText || "—")}</strong></span>
              <div class="record-actions">
                ${isPublished
                  ? `<button type="button" class="table-link" data-open-adtext>查看广告文案库 →</button>`
                  : `<button type="button" class="table-link" data-draft-st="${d.id}" data-st="PUBLISHED">入库发布</button>`}
                ${d.status === "AB_TESTING" || d.status === "AB_ADOPTED" || d.status === "AB_STOPPED"
                  ? `<button type="button" class="table-link" data-scroll-ab>查看实验详情 ↑</button>`
                  : `<button type="button" class="table-link" data-draft-st="${d.id}" data-st="AB_TESTING">发起 A/B 实验</button>`}
              </div>
            </div>
          </article>`;
        }).join("")}</div>` : '<div class="placeholder">暂无创意草稿，点击上方「生成 3 组新创意」或在疲劳活动列表点击「一键生成创意」。</div>'}
      </section>
    `;

    $("#experiment-import",target).onclick=()=>openEvidenceImport("experiments",()=>renderCreativeLabPanel(target,onDiagnose));
    const form = $("#creative-gen-form", target) as HTMLFormElement;
    const creativeStatus = $("#creative-job-status", target) as HTMLElement;
    const creativeSubmit = $('button[type="submit"]', form) as HTMLButtonElement;

    function syncCreativeJob() {
      if (!target.isConnected) return;
      const running = creativeJob.status === "running";
      creativeSubmit.disabled = running;
      creativeSubmit.textContent = running ? "AI 创意生成中..." : "生成 3 组新创意";
      target.querySelectorAll<HTMLButtonElement>("[data-gen-for]").forEach(button => {
        button.disabled = running;
      });
      if (running) {
        creativeStatus.innerHTML = '<div class="placeholder" role="status">正在生成专属创意并写入草稿箱，切换页面不会中断…</div>';
      } else if (creativeJob.status === "error") {
        errorIn(creativeStatus, creativeJob.error || "创意生成失败");
      } else {
        creativeStatus.innerHTML = "";
      }
    }
    toolboxRenderListener = () => {
      if (!target.isConnected || activeTool !== "creative") return;
      if (creativeJob.status === "idle") {
        renderCreativeLabPanel(target, onDiagnose);
      } else {
        syncCreativeJob();
      }
    };
    syncCreativeJob();
    form.onsubmit = (ev) => {
      ev.preventDefault();
      const v = formValues(form);
      busy(creativeSubmit, async () => {
        const res = await startToolboxJob(creativeJob, "/cms/agent/ext/creatives/generate",
          { campaignId: "", campaignName: v.campaignName, platform: v.platform, style: v.style }, () => {});
        toast(res.aiPowered
          ? `✦ AI 大模型已围绕「${v.campaignName}」实时生成 ${res.generated} 组专属创意`
          : `已为 ${res.platform} 生成 ${res.generated} 组结构化创意`);
      }, msg => errorIn(creativeStatus, msg));
    };

    target.querySelectorAll("[data-gen-for]").forEach((btn: HTMLButtonElement) => {
      btn.onclick = () => busy(btn, async () => {
        const res = await startToolboxJob(creativeJob, "/cms/agent/ext/creatives/generate",
          {
            campaignId: btn.dataset.genFor,
            campaignName: btn.dataset.genName,
            platform: btn.dataset.genPlat || "Google",
            style: "PAIN_POINT"
          }, () => {});
        toast(`已为 ${btn.dataset.genName} 生成 ${res.generated} 组新创意并入库草稿箱`);
      }, msg => errorIn(creativeStatus, msg));
    });

    target.querySelectorAll("[data-fat-diag]").forEach((btn: HTMLButtonElement) => {
      btn.onclick = () => onDiagnose(btn.dataset.fatDiag || "", btn);
    });

    target.querySelectorAll("[data-draft-st]").forEach((btn: HTMLButtonElement) => {
      btn.onclick = () => busy(btn, async () => {
        const nextSt = btn.dataset.st;
        await request(`/cms/agent/ext/creatives/drafts/${btn.dataset.draftSt}/status`, {
          body: { status: nextSt }
        });
        toast(nextSt === "AB_TESTING"
          ? "已登记待观测实验；请在广告平台配置分流并导入各组日报"
          : nextSt === "AB_STOPPED"
            ? "实验已结束（已手动终止）"
            : nextSt === "AB_ADOPTED"
              ? "实验已结案：胜出方案已同步至「内容管理 → 广告文案」"
              : "已入库至「内容管理 → 广告文案」");
        await renderCreativeLabPanel(target, onDiagnose);
        if (nextSt === "AB_TESTING") {
          $("#creative-ab-panel", target)?.scrollIntoView({ behavior: "smooth", block: "center" });
        }
      });
    });

    target.querySelectorAll("[data-scroll-ab]").forEach((btn: HTMLButtonElement) => {
      btn.onclick = () => $("#creative-ab-panel", target)?.scrollIntoView({ behavior: "smooth", block: "center" });
    });

    const goAdTextBtn = $("#btn-go-adtext", target);
    if (goAdTextBtn) goAdTextBtn.onclick = () => openCatalogSection("content", "copy");
    target.querySelectorAll("[data-open-adtext]").forEach((btn: HTMLButtonElement) => {
      btn.onclick = () => openCatalogSection("content", "copy");
    });
  } catch (err: any) {
    if (target.isConnected) errorIn(target, err?.message || "加载创意工坊失败");
  }
}

// ============================================================================
// Multilingual DCO & Overseas Policy Compliance Radar
// ============================================================================

const COUNTRY_LANG_MAP: Record<string, [string, string]> = {
  US: ["en-US", "美国 (Tier 1 US)"],
  DE: ["de-DE", "德国 (Germany - 严谨参数与DSGVO认证)"],
  JP: ["ja-JP", "日本 (Japan - 细腻口碑与敬语规范)"],
  ES: ["es-ES", "西班牙/拉美 (Spain/LatAm - 热情共鸣与高性价比)"],
  FR: ["fr-FR", "法国 (France - 品质审美与精致表达)"],
  SA: ["ar-SA", "沙特/阿联酋 (Middle East - 奢华尊贵与信誉保证)"],
  BR: ["pt-BR", "巴西 (Brazil - 社交热度与分期优惠)"],
  GB: ["en-GB", "英国 (UK - 务实理性与性价比)"]
};

function radarResultMarkup(res: any) {
  const score = res.riskScore ?? 95;
  const scoreClass = score >= 85 ? "score-green" : score >= 60 ? "score-amber" : "score-red";
  const levelLabel = res.riskLevel === "COMPLIANT" ? "未发现明显风险（需复核）" : res.riskLevel === "WARNING" ? "轻度风险 (WARNING)" : "严重违规 (VIOLATION)";
  const tokens = (res.flaggedTokens || []) as string[];
  return `
    <div class="radar-box">
      <div class="radar-box-head">
        <span class="radar-score-pill ${scoreClass}">风险筛查评分：${score} / 100</span>
        ${toneBadge(levelLabel, score >= 85 ? "teal" : score >= 60 ? "amber" : "red")}
      </div>
      ${tokens.length > 0 ? `
        <div>
          <span class="secondary-text">检测到的敏感/风险词汇标签：</span>
          <div class="radar-tokens">
            ${tokens.map(t => `<span class="radar-token-tag">${e(t)}</span>`).join("")}
          </div>
        </div>
      ` : '<div style="font-size:12.5px;color:#15803d;margin-bottom:6px">✓ 当前检查未命中风险；商标授权与宣称真实性须人工核实</div>'}
      <div class="radar-sugg-box">
        <strong>✦ 政策合规专家修改建议：</strong><br>
        ${e(res.notice || "")}<br>${e(res.aiRevisionSuggestion || "请人工复核资质、事实与平台政策")}
      </div>
    </div>
  `;
}

async function renderLocalizationAndPolicyRadar(target: HTMLElement, onDiagnose: (cid: string, btn: HTMLElement) => void) {
  try {
    const [camps, drafts] = await Promise.all([
      requestList("/cms/agent/campaigns?limit=25").catch(() => []),
      requestList("/cms/agent/overseas/localization/drafts").catch(() => [])
    ]);
    if (!target.isConnected) return;

    target.innerHTML = `
      <section class="panel">
        <div class="panel-head">
          <div>
            <h2>多语言 DCO 文案生成 & 海外政策合规雷达</h2>
            <p class="sub">针对出海核心痛点：结合目标市场母语习惯生产高转化文案，并在发布前即时排查 Meta / Google / TikTok / FTC 政策违规风险。</p>
          </div>
        </div>

        <div class="dashboard-grid">
          <div>
            <h3>一键生成地道多语言广告素材（AI 驱动）</h3>
            <form id="loc-gen-form" class="form-grid" style="margin-top:10px">
              <label>关联在投活动
                <select name="campaignId" id="loc-camp-select">
                  <option value="">自定义业务/商品主题（不关联活动）</option>
                  ${camps.map(c => `<option value="${e(c.campaignId)}" data-name="${e(c.name || c.campaignId)}" data-plat="${e(c.platform || "Google")}">${e(c.name || c.campaignId)} (${e(c.platform || "Google")})</option>`).join("")}
                </select>
              </label>
              <label>广告主题 / 核心品类卖点
                <input type="text" name="topic" id="loc-topic-input" placeholder="例如：跨境便携储能电源 / 高端牙科护理 / 智能手表" required>
              </label>
              <label>目标国家 / 市场
                <select name="targetCountry" id="loc-country-select">
                  ${Object.entries(COUNTRY_LANG_MAP).map(([code, [lang, label]]) => `<option value="${code}" data-lang="${lang}">${e(label)}</option>`).join("")}
                </select>
              </label>
              <label>目标语言代码
                <input type="text" name="targetLanguage" id="loc-lang-input" value="en-US" readonly class="mono">
              </label>
              <label>投放媒体平台
                <select name="platform" id="loc-platform-select">
                  <option value="Google">Google 搜索与展示广告</option>
                  <option value="Meta">Meta / Facebook 社交信息流</option>
                  <option value="TikTok">TikTok 15秒短视频分镜脚本</option>
                </select>
              </label>
              <div style="grid-column:1/-1;margin-top:4px">
                <button type="submit" class="button" id="loc-submit-btn">立即生成多语言高转化创意 (AI驱动)</button>
              </div>
            </form>
            <div id="loc-gen-status"></div>
          </div>

          <div>
            <h3>海外广告合规雷达审查（即时排雷）</h3>
            <p class="secondary-text" style="margin-bottom:8px">直接粘贴待投文案，检测绝对化夸大、虚假承诺、侵权商标、Meta 个人属性禁区等违规项。</p>
            <textarea id="radar-input-text" rows="5" class="code-editor" style="width:100%;font-size:13px;padding:8px" placeholder="粘贴广告主标题、正文或落地页承诺文案进行合规检测…"></textarea>
            <div style="margin-top:8px;display:flex;gap:10px;align-items:center">
              <button type="button" class="button secondary small" id="btn-run-radar">合规雷达扫描</button>
              <span class="secondary-text">审核标准：FTC / Meta / Google / TikTok 广告政策</span>
            </div>
            <div id="radar-result-box" style="margin-top:12px"></div>
          </div>
        </div>

        <div class="sub-section" style="margin-top:28px">
          <div class="panel-head">
            <div>
              <h3>已生成的多语言创意与合规草稿箱（共 ${drafts.length} 条）</h3>
              <p class="sub">支持一键全量入库发布到「内容管理 → 广告文案」，或直接发起双样本 A/B 实验。</p>
            </div>
            <button type="button" class="button secondary small" id="loc-go-adtext">查看内容管理中的广告文案</button>
          </div>
          <div class="creative-draft-grid">
            ${drafts.length === 0
              ? '<div class="placeholder" style="grid-column:1/-1">暂无多语言创意草稿，请在上方选择目标国家和渠道一键生成。</div>'
              : drafts.map(d => {
                  const score = d.complianceScore || 90;
                  const scoreClass = score >= 85 ? "score-green" : score >= 60 ? "score-amber" : "score-red";
                  const statusLabel = d.status === "PUBLISHED" ? "已入库发布" : d.status === "AB_TESTING" ? "A/B 实验中" : "草稿";
                  const statusTone = d.status === "PUBLISHED" ? "teal" : d.status === "AB_TESTING" ? "amber" : "gray";

                  return `
                    <div class="creative-draft-card">
                      <div style="display:flex;justify-content:space-between;align-items:center;flex-wrap:wrap;gap:6px">
                        <div style="display:flex;gap:6px;align-items:center">
                          <span class="badge gray">${e(d.targetCountry || "US")} / ${e(d.targetLanguage || "en-US")}</span>
                          <span class="badge gray">${e(d.platform || "Google")}</span>
                        </div>
                        <span class="radar-score-pill ${scoreClass}">合规度 ${score} 分</span>
                      </div>
                      <strong style="font-size:14px;margin-top:4px">${e(d.headline)}</strong>
                      ${d.hookText ? `<div class="secondary-text"><strong>Hook:</strong> ${e(d.hookText)}</div>` : ""}
                      <pre class="brief-pre" style="max-height:130px;overflow-y:auto">${e(d.bodyText)}</pre>
                      <div style="font-size:12.5px;color:var(--deep)"><strong>CTA:</strong> <code class="mono">${e(d.ctaText || "Learn More")}</code></div>
                      ${d.complianceAdvice ? `<div style="font-size:11.5px;color:#047857;background:#ecfdf5;padding:6px 8px;border-radius:6px;border:1px solid #a7f3d0"><strong>合规建议：</strong>${e(d.complianceAdvice)}</div>` : ""}
                      <div style="display:flex;justify-content:space-between;align-items:center;margin-top:auto;padding-top:8px;border-top:1px solid #f1f5f9">
                        ${toneBadge(statusLabel, statusTone as any)}
                        <div class="action-set">
                          <button type="button" class="button secondary small" data-pub-loc="${d.id}">一键入库发布</button>
                          <button type="button" class="button secondary small" data-ab-loc="${d.id}">发起 A/B 实验</button>
                        </div>
                      </div>
                    </div>
                  `;
                }).join("")}
          </div>
        </div>
      </section>
    `;

    // Wire Camp Select
    const campSel = $("#loc-camp-select", target) as HTMLSelectElement;
    const topicInput = $("#loc-topic-input", target) as HTMLInputElement;
    const platSel = $("#loc-platform-select", target) as HTMLSelectElement;
    if (campSel && topicInput) {
      campSel.onchange = () => {
        const opt = campSel.selectedOptions[0];
        if (opt && opt.value) {
          topicInput.value = opt.dataset.name || "";
          if (opt.dataset.plat) platSel.value = opt.dataset.plat;
        }
      };
    }

    // Wire Country Select to Language Input
    const countrySel = $("#loc-country-select", target) as HTMLSelectElement;
    const langInput = $("#loc-lang-input", target) as HTMLInputElement;
    if (countrySel && langInput) {
      countrySel.onchange = () => {
        const opt = countrySel.selectedOptions[0];
        if (opt) langInput.value = opt.dataset.lang || "en-US";
      };
    }

    // Wire Form Submit
    const form = $("#loc-gen-form", target) as HTMLFormElement;
    const locSubmit = $("#loc-submit-btn", target) as HTMLButtonElement;
    const locStatus = $("#loc-gen-status", target) as HTMLElement;
    function syncLocalizationJob() {
      if (!target.isConnected || !locSubmit || !locStatus) return;
      const running = localizationJob.status === "running";
      locSubmit.disabled = running;
      locSubmit.textContent = running ? "AI 多语言创意生成中..." : "立即生成多语言高转化创意 (AI驱动)";
      if (running) {
        locStatus.innerHTML = '<div class="placeholder" role="status">正在生成目标市场母语文案并评估合规性，切换页面不会中断…</div>';
      } else if (localizationJob.status === "error") {
        errorIn(locStatus, localizationJob.error || "多语言文案生成失败");
      } else {
        locStatus.innerHTML = "";
      }
    }
    if (form) {
      form.onsubmit = (ev) => {
        ev.preventDefault();
        busy(locSubmit, async () => {
          const vals = formValues(form);
          const res = await startToolboxJob(localizationJob, "/cms/agent/overseas/localization/generate",
            {
              campaignId: vals.campaignId || "",
              topic: vals.topic || "",
              targetCountry: vals.targetCountry || "US",
              targetLanguage: vals.targetLanguage || "en-US",
              platform: vals.platform || "Google"
            }, () => {});
          toast(`已为 ${vals.targetCountry} 生成 ${res.count || 3} 组地道多语言广告创意`);
        }, msg => errorIn(locStatus, msg));
      };
    }

    // Wire Radar Audit Button
    const runRadarBtn = $("#btn-run-radar", target);
    const radarInput = $("#radar-input-text", target) as HTMLTextAreaElement;
    const radarBox = $("#radar-result-box", target);
    function syncRadarJob() {
      if (!target.isConnected) return;
      const running = radarJob.status === "running";
      if (runRadarBtn) {
        (runRadarBtn as HTMLButtonElement).disabled = running;
        runRadarBtn.textContent = running ? "扫描中..." : "合规雷达扫描";
      }
      if (!radarBox) return;
      if (running) {
        radarBox.innerHTML = '<div class="placeholder" role="status">正在执行政策合规扫描与 AI 修改建议，切换页面不会中断…</div>';
      } else if (radarJob.status === "error") {
        errorIn(radarBox, radarJob.error || "合规雷达扫描失败");
      } else if (radarPanelState.result) {
        radarBox.innerHTML = radarResultMarkup(radarPanelState.result);
      } else {
        radarBox.innerHTML = "";
      }
    }
    if (radarInput) {
      radarInput.value = radarPanelState.text;
      radarInput.addEventListener("input", () => { radarPanelState.text = radarInput.value; saveToolboxState(); });
    }
    if (platSel && radarPanelState.platform) platSel.value = radarPanelState.platform;
    if (countrySel && radarPanelState.country) countrySel.value = radarPanelState.country;
    syncRadarJob();
    if (runRadarBtn && radarInput && radarBox) {
      runRadarBtn.onclick = () => {
        const txt = radarInput.value.trim();
        if (!txt) {
          toast("请先输入需要审核的文案");
          return;
        }
        radarPanelState.text = txt;
        radarPanelState.platform = platSel.value || "Google";
        radarPanelState.country = countrySel.value || "US";
        saveToolboxState();
        busy(runRadarBtn as HTMLButtonElement, async () => {
          await startToolboxJob(radarJob, "/cms/agent/overseas/localization/audit",
            {
              text: txt,
              platform: platSel.value || "Google",
              targetCountry: countrySel.value || "US"
            }, res => { radarPanelState.result = res; });
        });
      };
    }

    toolboxRenderListener = () => {
      if (!target.isConnected || activeTool !== "localization") return;
      if (localizationJob.status === "idle" && radarJob.status === "idle") {
        renderLocalizationAndPolicyRadar(target, onDiagnose);
        return;
      }
      syncLocalizationJob();
      syncRadarJob();
    };
    syncLocalizationJob();
    syncRadarJob();

    // Wire Draft Action Buttons
    target.querySelectorAll<HTMLButtonElement>("[data-pub-loc]").forEach(btn => {
      btn.onclick = () => {
        busy(btn, async () => {
          const id = Number(btn.dataset.pubLoc);
          await request(`/cms/agent/overseas/localization/drafts/${id}/status`, { body: { status: "PUBLISHED" } });
          toast("已入库发布至「内容管理 → 广告文案」");
          renderLocalizationAndPolicyRadar(target, onDiagnose);
        });
      };
    });

    target.querySelectorAll<HTMLButtonElement>("[data-ab-loc]").forEach(btn => {
      btn.onclick = () => {
        busy(btn, async () => {
          const id = Number(btn.dataset.abLoc);
          await request(`/cms/agent/overseas/localization/drafts/${id}/status`, { body: { status: "AB_TESTING" } });
          toast("已加入 A/B 实验队列");
          renderLocalizationAndPolicyRadar(target, onDiagnose);
        });
      };
    });

    const goAdTextBtn = $("#loc-go-adtext", target);
    if (goAdTextBtn) goAdTextBtn.onclick = () => openCatalogSection("content", "copy");
  } catch (err: any) {
    if (target.isConnected) errorIn(target, err?.message || "加载多语言雷达失败");
  }
}


// ============================================================================
// 3. Post-Execution Attribution & Episodic Decision Memory (Stats Tab)
// ============================================================================

export async function renderAttributionSection(container: HTMLElement) {
  try {
    const data = await request("/cms/agent/ext/attribution");
    if (!container.isConnected) return;
    const s = data.summary || {};
    const records = data.records || [];
    const lessons = data.lessons || [];

    container.innerHTML = `
      <section class="panel">
        <div class="panel-head">
          <div>
            <h2>执行后效果复盘与决策记忆</h2>
            <p class="sub">自动追踪已执行预算调整的前后 ROAS 变化与预测命中率，沉淀可复用的投放决策经验。</p>
          </div>
          ${toneBadge(`预测命中率 ${s.hitRatePct ?? 0}%`, "teal")}
        </div>
        <div class="funnel-kpi-strip">
          <div><span class="muted">已评估执行笔数</span><strong class="mono">${numeric(s.executedCount)}</strong></div>
          <div><span class="muted">决策预测命中率</span><strong class="mono">${e(s.hitRatePct ?? 0)}%</strong></div>
          <div><span class="muted">预估 3 日净利增量</span><strong class="mono ${n(s.estimatedProfitLift) >= 0 ? "profit-pos" : "profit-neg"}">${n(s.estimatedProfitLift) >= 0 ? "+" : ""}${money(s.estimatedProfitLift)}</strong></div>
          <div><span class="muted">已沉淀决策记忆</span><strong class="mono">${numeric(s.memoryLessonCount)} 条</strong></div>
        </div>
        ${table(
          ["执行时间", "活动", "动作", "预算变动", "执行前 → 后 ROAS", "复盘判定"],
          records.map((r: any) => [
            `<span class="mono muted">${e(String(r.executedAt || "").slice(0, 19).replace("T", " "))}</span>`,
            `<strong>${e(r.campaignName || r.campaignId)}</strong>`,
            toneBadge(r.actionType === "ROLLBACK" ? "已回滚" : (r.action || r.actionType), r.actionType === "ROLLBACK" ? "amber" : "gray"),
            `<span class="mono">${money(r.beforeBudget)} → ${money(r.afterBudget)}</span>`,
            `<span class="mono">${e(r.baselineRoas)}× → ${e(r.postRoas)}× (${n(r.roasDelta) >= 0 ? "+" : ""}${e(r.roasDelta)})</span>`,
            r.hit ? toneBadge("命中有效", "teal") : toneBadge("待复核", "amber")
          ]),
          "暂无已执行提案的复盘记录（在「分析与审批」批准并执行提案后自动记录）。"
        )}
        <div class="memory-lessons">
          <h3>智能体沉淀的决策记忆（Episodic Memory）</h3>
          <ul>${lessons.map((l: string) => `<li>${e(l)}</li>`).join("")}</ul>
        </div>
      </section>
    `;
  } catch { /* non-blocking */ }
}
