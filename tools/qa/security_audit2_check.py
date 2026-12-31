"""Live regression for the second security audit: tenant IDOR and legacy MD5 rejection."""
from __future__ import annotations

import hashlib
import hmac
import json
import secrets
import sys
import time
import uuid
from pathlib import Path
from urllib import error, parse, request

sys.path.insert(0, str(Path(__file__).resolve().parent))
from client import CmsClient, read_local_key

OUT = Path(__file__).resolve().parent / "out"
OUT.mkdir(exist_ok=True)
admin = CmsClient()
checks: list[dict] = []
users = {
    "qa-tenant-a": "QA Tenant A",
    "qa-tenant-b": "QA Tenant B",
}


def check(name: str, ok: bool, detail: object) -> None:
    checks.append({"name": name, "ok": bool(ok), "detail": detail})
    print(f"{'PASS' if ok else 'FAIL'}  {name}  {detail}")


def ensure_user(name: str, partner: str, password: str) -> None:
    listing = admin.get("/cms/admin/users").data or {}
    sites = listing.get("sites") or ["cccooperate"]
    existing = next((row for row in listing.get("users") or [] if row.get("name") == name), None)
    payload = {
        "name": name, "displayName": name, "email": f"{name}@afs-media.com",
        "phone": "", "department": "QA", "jobTitle": "租户隔离探针",
        "partner": partner, "desc": "Automated tenant isolation probe.",
        "avatarColor": "teal", "timezone": "Asia/Shanghai", "root": 0, "status": 1,
        "siteList": [sites[0]], "autoArticle": True, "autoCampaign": False, "showMaterial": False,
    }
    if existing:
        admin.post(f"/cms/admin/users/{name}/password", {"password": password})
        admin.post(f"/cms/admin/users/{name}", payload)
    else:
        admin.post("/cms/admin/users", {**payload, "password": password})


def session_client(name: str, password: str) -> CmsClient:
    login = admin.post("/cms/user/login", {"name": name, "password": password})
    token = ((login.data or {}).get("sessionToken") if isinstance(login.data, dict) else None)
    if not token:
        raise RuntimeError(f"login failed for {name}: {login.status}")
    return CmsClient(name=name, secret=token, session=token)


def rows(result: CmsClient) -> list:
    data = result.data
    if isinstance(data, list):
        return data
    return (data or {}).get("list") or [] if isinstance(data, dict) else []


def legacy_md5_requests() -> tuple[int, int]:
    base = "http://127.0.0.1:9901"
    key = read_local_key()
    get_headers = {
        "admin-console": "1", "admin-name": "local-admin",
        "admin-nonce": str(uuid.uuid4()), "admin-timestamp": str(int(time.time() * 1000)),
        "admin-signature": "0" * 32,
    }
    req = request.Request(base + "/cms/agent/campaigns?limit=1", headers=get_headers, method="GET")
    try:
        with request.urlopen(req, timeout=10) as response:
            legacy_get = response.status
    except error.HTTPError as exc:
        legacy_get = exc.code

    body = b"{}"
    headers = {
        "admin-console": "1", "admin-name": "local-admin",
        "admin-nonce": str(uuid.uuid4()), "admin-timestamp": str(int(time.time() * 1000)),
        "admin-body-md5": "0" * 32,
    }
    canonical = "/cms/agent/scan&POST&" + "".join(
        f"{name}={value}&" for name, value in sorted(headers.items())) + key + "&"
    headers["admin-signature-v2"] = hmac.new(
        key.encode(), canonical.encode(), hashlib.sha256).hexdigest()
    headers["Content-Type"] = "application/json"
    req2 = request.Request(base + "/cms/agent/scan", data=body, headers=headers, method="POST")
    try:
        with request.urlopen(req2, timeout=10) as response:
            legacy_body = response.status
    except error.HTTPError as exc:
        legacy_body = exc.code
    return legacy_get, legacy_body


password_a = "QaA!" + secrets.token_urlsafe(12)
password_b = "QaB!" + secrets.token_urlsafe(12)
article_id: str | None = None
try:
    ensure_user("qa-tenant-a", users["qa-tenant-a"], password_a)
    ensure_user("qa-tenant-b", users["qa-tenant-b"], password_b)
    user_a = session_client("qa-tenant-a", password_a)
    user_b = session_client("qa-tenant-b", password_b)

    created = user_b.post("/cms/article/add", {
        "title": "Tenant B protected article", "textList": "[]", "category": "qa",
        "lang": "en", "insideShow": 1, "terms": "tenant isolation", "firstP": "Protected",
    })
    article_id = ((created.data or {}).get("articleId") if isinstance(created.data, dict) else None)
    check("tenant B can create its own article", created.code == 0 and bool(article_id),
          {"status": created.status, "articleId": article_id})

    hidden = user_a.get("/cms/article/search/info?articleId=" + parse.quote(article_id or ""))
    check("tenant A cannot enumerate tenant B article", hidden.code == 0 and not rows(hidden),
          {"status": hidden.status, "rows": len(rows(hidden))})

    edit = {"articleId": article_id, "title": "hijacked", "textList": "[]", "lang": "en",
            "insideShow": 1, "terms": "tampered", "firstP": "Tampered", "category": "qa"}
    for name, path, body in [
        ("cross-tenant edit is forbidden", "/cms/article/edit", edit),
        ("cross-tenant delete is forbidden", "/cms/article/del", {"articleId": article_id}),
        ("cross-tenant cancel is forbidden", "/cms/article/cancel/update", {"articleId": article_id}),
        ("cross-tenant on/off is forbidden", "/cms/article/update/onOff", {"articleId": article_id, "onOff": 0}),
        ("cross-tenant archive is forbidden", "/cms/article/archive", {"articleId": article_id}),
    ]:
        result = user_a.post(path, body)
        check(name, result.status == 403 and result.code == 403,
              {"status": result.status, "code": result.code})

    own_edit = user_b.post("/cms/article/edit", {
        **edit, "title": "Tenant B updated safely",
    })
    check("tenant B can still edit its own article", own_edit.code == 0,
          {"status": own_edit.status, "code": own_edit.code})
    visible = user_b.get("/cms/article/search/info?articleId=" + parse.quote(article_id or ""))
    check("own article update remained intact",
          any(row.get("title") == "Tenant B updated safely" for row in rows(visible)),
          {"rows": len(rows(visible))})

    deleted = user_b.post("/cms/article/del", {"articleId": article_id})
    check("tenant B can delete its own article", deleted.code == 0,
          {"status": deleted.status, "code": deleted.code})
    article_id = None

    legacy_get, legacy_body = legacy_md5_requests()
    check("legacy MD5 signature is rejected", legacy_get == 401, {"status": legacy_get})
    check("legacy MD5 body digest is rejected", legacy_body == 401, {"status": legacy_body})
finally:
    if article_id:
        try:
            user_b.post("/cms/article/del", {"articleId": article_id})
        except Exception:
            pass
    for name, partner in users.items():
        try:
            existing = next((row for row in ((admin.get("/cms/admin/users").data or {}).get("users") or [])
                             if row.get("name") == name), None)
            if existing:
                admin.post(f"/cms/admin/users/{name}", {
                    "name": name, "displayName": name, "partner": partner,
                    "email": f"{name}@afs-media.com", "root": 0, "status": 0, "siteList": [],
                    "autoArticle": True, "autoCampaign": False, "showMaterial": False,
                })
        except Exception:
            pass

summary = {"checks": checks, "passed": sum(1 for row in checks if row["ok"]), "total": len(checks)}
(OUT / "security-audit2.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
failed = len(checks) - summary["passed"]
print(f"\n{summary['passed']}/{len(checks)} second-audit checks passed")
raise SystemExit(1 if failed else 0)
