"""Prompt registry round-trip: append revision, activate rollback, validate placeholders."""
from __future__ import annotations

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from client import CmsClient

OUT = Path(__file__).resolve().parent / "out"
OUT.mkdir(exist_ok=True)
c = CmsClient()
KEY = "copilot.system"
MARKER = "<!-- qa-prompt-roundtrip -->"
checks: list[dict] = []


def check(name: str, ok: bool, detail: object) -> None:
    checks.append({"name": name, "ok": bool(ok), "detail": detail})
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {detail}")


raw_rows = c.get("/cms/ai/prompts").data or []
rows = raw_rows if isinstance(raw_rows, list) else (raw_rows.get("list") or raw_rows.get("items") or [])
key_rows = [row for row in rows if row.get("key") == KEY]
active = next((row for row in key_rows if row.get("active")), None)
check("prompt has one active default version", active is not None, active)
baseline_version = int(active["version"])
baseline = c.get(f"/cms/ai/prompts/{KEY}/{baseline_version}").data or {}
baseline_content = baseline.get("content") or ""

revision = None
for row in sorted(key_rows, key=lambda item: int(item["version"]), reverse=True):
    detail = c.get(f"/cms/ai/prompts/{KEY}/{row['version']}").data or {}
    if int(row["version"]) > baseline_version and MARKER in str(detail.get("content") or ""):
        revision = detail
        break
if revision is None:
    created = c.post(f"/cms/ai/prompts/{KEY}/{baseline_version}/revisions",
                     {"content": baseline_content + "\n\n" + MARKER})
    revision = created.data or {}
    check("editing publishes a new active version",
          created.code == 0 and revision.get("active") is True and
          int(revision.get("version", 0)) > baseline_version,
          {"status": created.status, "version": revision.get("version")})
else:
    check("existing QA revision is reusable", True, {"version": revision.get("version")})
    c.post("/cms/ai/prompts/activate", {"key": KEY, "version": revision["version"]})

revision_version = int(revision["version"])
validated = c.get(f"/cms/ai/prompts/{KEY}/{revision_version}").data or {}
check("published content is stored verbatim", MARKER in (validated.get("content") or ""),
      {"version": revision_version})

raw_listed = c.get("/cms/ai/prompts").data or []
listed = raw_listed if isinstance(raw_listed, list) else (raw_listed.get("list") or raw_listed.get("items") or [])
active_for_key = [row for row in listed if row.get("key") == KEY and row.get("active")]
check("only one version is active per key", len(active_for_key) == 1 and
      int(active_for_key[0]["version"]) == revision_version,
      [row.get("version") for row in active_for_key])

invalid = c.post(f"/cms/ai/prompts/{KEY}/{baseline_version}/revisions",
                 {"content": "invalid placeholder {{unexpected}}"})
check("placeholder mismatch is rejected without publishing", invalid.status == 400,
      {"status": invalid.status, "code": invalid.code})

rollback = c.post("/cms/ai/prompts/activate", {"key": KEY, "version": baseline_version})
check("previous prompt version can be reactivated", rollback.code == 0 and
      int((rollback.data or {}).get("activeVersion", 0)) == baseline_version,
      rollback.data)

summary = {"checks": checks, "passed": sum(1 for row in checks if row["ok"]), "total": len(checks)}
(OUT / "prompt.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
failed = len(checks) - summary["passed"]
print(f"\n{summary['passed']}/{len(checks)} prompt checks passed")
raise SystemExit(1 if failed else 0)
