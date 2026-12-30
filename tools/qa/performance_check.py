"""Cold-path latency and full-coverage guard for the live local CRM/agent APIs."""
from __future__ import annotations

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from client import CmsClient

OUT = Path(__file__).resolve().parent / "out"
OUT.mkdir(exist_ok=True)
c = CmsClient()
checks: list[dict] = []


def check(name: str, ok: bool, detail: object) -> None:
    checks.append({"name": name, "ok": bool(ok), "detail": detail})
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {detail}")


def as_rows(value) -> list:
    if isinstance(value, list):
        return value
    if isinstance(value, dict):
        return value.get("list") or value.get("items") or []
    return []


campaigns = c.get("/cms/agent/campaigns?limit=10000")
campaign_rows = as_rows(campaigns.data)
active_rows = [row for row in campaign_rows if str(row.get("state", "")).upper() == "PASS"]
check("campaign endpoint returns the complete book", campaigns.code == 0 and len(campaign_rows) > 250,
      {"rows": len(campaign_rows), "active": len(active_rows), "ms": round(campaigns.elapsed_ms)})

scan = c.post("/cms/agent/scan", {})
scan_data = scan.data or {}
check("anomaly scan covers every active campaign", scan_data.get("scannedCampaigns") == len(active_rows),
      {"scanned": scan_data.get("scannedCampaigns"), "active": len(active_rows),
       "ms": round(scan.elapsed_ms)})

fatigue = c.get("/cms/agent/ext/creatives/fatigue")
check("creative fatigue cold path is fast", fatigue.code == 0 and fatigue.elapsed_ms < 1500,
      {"items": len(as_rows(fatigue.data)), "ms": round(fatigue.elapsed_ms)})

pacing = c.get("/cms/agent/ops/pacing")
pacing_data = pacing.data or {}
summary = pacing_data.get("summary") or {}
check("budget pacing cold path is fast", pacing.code == 0 and pacing.elapsed_ms < 1500,
      {"items": len(pacing_data.get("items") or []), "observed": summary.get("observedCampaigns"),
       "ms": round(pacing.elapsed_ms)})

funnel = c.get("/cms/agent/ops/funnel")
funnel_data = funnel.data or {}
check("conversion funnel covers every active campaign",
      funnel_data.get("campaignCount") == len(active_rows) and funnel.elapsed_ms < 1500,
      {"campaigns": funnel_data.get("campaignCount"), "ms": round(funnel.elapsed_ms)})

payload = {"checks": checks, "passed": sum(1 for row in checks if row["ok"]), "total": len(checks)}
(OUT / "performance.json").write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")
failed = len(checks) - payload["passed"]
print(f"\n{payload['passed']}/{len(checks)} performance checks passed")
raise SystemExit(1 if failed else 0)
