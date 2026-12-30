"""End-to-end RBAC check using real password login and signed session tokens.

The probe account is kept disabled after the run so it cannot be used accidentally.
"""
from __future__ import annotations

import json
import secrets
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from client import CmsClient

OUT = Path(__file__).resolve().parent / "out"
OUT.mkdir(exist_ok=True)
USER = "qa-rbac-probe"
admin = CmsClient()
checks: list[dict] = []


def check(name: str, ok: bool, detail: object) -> None:
    checks.append({"name": name, "ok": bool(ok), "detail": detail})
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {detail}")


def login(name: str, password: str):
    result = admin.post("/cms/user/login", {"name": name, "password": password})
    token = ((result.data or {}).get("sessionToken") if isinstance(result.data, dict) else None)
    return result, token


def user_client(name: str, token: str) -> CmsClient:
    return CmsClient(name=name, secret=token, session=token)


listing = admin.get("/cms/admin/users")
data = listing.data or {}
sites = data.get("sites") or ["cccooperate"]
existing = next((row for row in data.get("users") or [] if row.get("name") == USER), None)
password1 = "Qa1!" + secrets.token_urlsafe(12)
password2 = "Qa2!" + secrets.token_urlsafe(12)
payload = {
    "name": USER,
    "displayName": "RBAC QA Probe",
    "email": "qa-rbac-probe@afs-media.com",
    "phone": "",
    "department": "QA",
    "jobTitle": "权限回归探针",
    "partner": "AFS Media",
    "desc": "Automated RBAC probe; disabled after test.",
    "avatarColor": "teal",
    "timezone": "Asia/Shanghai",
    "root": 0,
    "status": 1,
    "siteList": [sites[0]],
    "autoArticle": False,
    "autoCampaign": False,
    "showMaterial": False,
}
if existing:
    reset = admin.post(f"/cms/admin/users/{USER}/password", {"password": password1})
    saved = admin.post(f"/cms/admin/users/{USER}", payload)
else:
    saved = admin.post("/cms/admin/users", {**payload, "password": password1})
check("admin can create or reactivate a scoped user", saved.code == 0 and saved.status == 200,
      {"status": saved.status, "code": saved.code})

login_result, token = login(USER, password1)
profile = login_result.data or {}
check("scoped user logs in with password", login_result.code == 0 and bool(token) and profile.get("root") == 0,
      {"status": login_result.status, "root": profile.get("root") if isinstance(profile, dict) else None})
user = user_client(USER, token or "")
allowed = user.get("/cms/agent/campaigns?limit=5")
check("scoped user can use normal business APIs", allowed.code == 0 and allowed.status == 200,
      {"status": allowed.status})
for name, method, path, body in [
    ("user management list is admin-only", "GET", "/cms/admin/users", None),
    ("user management create is admin-only", "POST", "/cms/admin/users", {"name": "forbidden-user"}),
    ("safety policy is admin-only", "POST", "/cms/agent/safety", {"safetyMode": "AUTONOMOUS"}),
    ("rule mutation is admin-only", "POST", "/cms/ad/resource/rule/add", {}),
]:
    response = user.get(path) if method == "GET" else user.post(path, body)
    check(name, response.status == 403, {"status": response.status})

reset = admin.post(f"/cms/admin/users/{USER}/password", {"password": password2})
revoked = user.get("/cms/agent/campaigns?limit=5")
check("password reset revokes the old session", reset.code == 0 and revoked.status == 401,
      {"reset": reset.status, "oldSession": revoked.status})
login2, token2 = login(USER, password2)
user2 = user_client(USER, token2 or "")
check("new password creates a valid session", login2.code == 0 and
      user2.get("/cms/agent/campaigns?limit=5").code == 0,
      {"status": login2.status})

disabled_payload = {**payload, "status": 0}
disabled = admin.post(f"/cms/admin/users/{USER}", disabled_payload)
after_disable = user2.get("/cms/agent/campaigns?limit=5")
check("disable immediately blocks access", disabled.code == 0 and after_disable.status == 401,
      {"update": disabled.status, "session": after_disable.status})

summary = {"checks": checks, "passed": sum(1 for row in checks if row["ok"]), "total": len(checks)}
(OUT / "rbac.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
failed = len(checks) - summary["passed"]
print(f"\n{summary['passed']}/{len(checks)} RBAC checks passed")
raise SystemExit(1 if failed else 0)
