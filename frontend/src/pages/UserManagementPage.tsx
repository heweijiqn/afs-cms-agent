import React, { useCallback, useEffect, useMemo, useState } from "react";
import { BootstrapContext, UserAccount } from "../types/cms";
import { request } from "../modules/api";
import { busy, closeDialog, dialog, errorIn, escape as e, toast } from "../modules/ui";
import { getAvatarColorClass, getAvatarInitial } from "./ProfilePage";

interface AdminUser {
  name: string;
  displayName: string;
  root: number;
  roleLabel: string;
  status: number;
  partner: string;
  email: string;
  phone: string;
  department: string;
  jobTitle: string;
  desc: string;
  avatarColor: string;
  siteList: string[];
  autoArticle: boolean;
  autoCampaign: boolean;
  showMaterial: boolean;
  lastLoginAt: string;
  ctime: string;
}

interface PermissionDefinition {
  key: "autoArticle" | "autoCampaign" | "showMaterial";
  label: string;
  description: string;
}

interface UsersPayload {
  users: AdminUser[];
  sites: string[];
  permissions: PermissionDefinition[];
}

interface UserManagementPageProps {
  context: BootstrapContext;
  onProfileUpdated: (updated: UserAccount) => void;
}

const PAGE_SIZE = 8;

export const UserManagementPage: React.FC<UserManagementPageProps> = ({ context, onProfileUpdated }) => {
  const [data, setData] = useState<UsersPayload>({ users: [], sites: [], permissions: [] });
  const [loading, setLoading] = useState(true);
  const [query, setQuery] = useState("");
  const [page, setPage] = useState(1);

  const loadUsers = useCallback(async () => {
    setLoading(true);
    try {
      const payload = (await request("/cms/admin/users")) as UsersPayload;
      setData({
        users: payload.users || [],
        sites: payload.sites || [],
        permissions: payload.permissions || []
      });
    } catch (error) {
      toast(error instanceof Error ? error.message : "加载用户失败");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    loadUsers();
  }, [loadUsers]);

  const filtered = useMemo(() => {
    const keyword = query.trim().toLowerCase();
    if (!keyword) return data.users;
    return data.users.filter(user =>
      [user.name, user.displayName, user.roleLabel, user.department, user.email, ...(user.siteList || [])]
        .some(value => String(value || "").toLowerCase().includes(keyword)));
  }, [data.users, query]);

  const pageCount = Math.max(1, Math.ceil(filtered.length / PAGE_SIZE));
  const safePage = Math.min(Math.max(1, page), pageCount);
  const visible = filtered.slice((safePage - 1) * PAGE_SIZE, safePage * PAGE_SIZE);
  const enabledCount = data.users.filter(user => user.status === 1).length;
  const adminCount = data.users.filter(user => user.root === 1).length;
  const disabledCount = data.users.length - enabledCount;

  useEffect(() => {
    if (page !== safePage) setPage(safePage);
  }, [page, safePage]);

  const siteOptionsHtml = (selected: string[]) => data.sites.map(site => `
    <label class="user-check-item">
      <input type="checkbox" name="sites" value="${e(site)}" ${selected.includes(site) ? "checked" : ""}>
      <span>${e(site)}</span>
    </label>
  `).join("");

  const permissionOptionsHtml = (user?: AdminUser) => data.permissions.map(permission => `
    <label class="user-permission-item">
      <input type="checkbox" name="${e(permission.key)}" ${user?.[permission.key] ? "checked" : ""}>
      <span><strong>${e(permission.label)}</strong><small>${e(permission.description)}</small></span>
    </label>
  `).join("");

  const openEditor = (existing?: AdminUser) => {
    const content = dialog(existing ? `编辑用户 · ${existing.displayName}` : "新增用户", `
      <form id="user-admin-form">
        <div class="user-editor-grid">
          <label>
            <span>登录账号 *</span>
            <input name="name" required maxlength="64" value="${e(existing?.name || "")}"
              ${existing ? "readonly" : ""} placeholder="例如：ops.zhang">
          </label>
          <label>
            <span>显示姓名 *</span>
            <input name="displayName" required maxlength="120" value="${e(existing?.displayName || "")}" placeholder="例如：张运营">
          </label>
          <label>
            <span>角色 *</span>
            <select name="root">
              <option value="0" ${existing?.root === 1 ? "" : "selected"}>普通用户</option>
              <option value="1" ${existing?.root === 1 ? "selected" : ""}>管理员</option>
            </select>
          </label>
          <label>
            <span>账号状态 *</span>
            <select name="status">
              <option value="1" ${existing?.status === 0 ? "" : "selected"}>启用</option>
              <option value="0" ${existing?.status === 0 ? "selected" : ""}>停用</option>
            </select>
          </label>
          ${existing ? "" : `
            <label>
              <span>初始密码 *</span>
              <input type="password" name="password" required minlength="8" maxlength="72" autocomplete="new-password" placeholder="至少 8 位">
            </label>`}
          <label>
            <span>工作邮箱</span>
            <input type="email" name="email" maxlength="200" value="${e(existing?.email || "")}" placeholder="name@afs-media.com">
          </label>
          <label>
            <span>所属部门</span>
            <input name="department" maxlength="120" value="${e(existing?.department || "海外买量运营部")}">
          </label>
          <label>
            <span>职位</span>
            <input name="jobTitle" maxlength="120" value="${e(existing?.jobTitle || "商业化投放优化师")}">
          </label>
          <label>
            <span>所属合作方</span>
            <input name="partner" maxlength="128" value="${e(existing?.partner || "AFS Media")}">
          </label>
          <label class="wide">
            <span>备注</span>
            <input name="desc" maxlength="512" value="${e(existing?.desc || "")}" placeholder="职责或账号用途">
          </label>
        </div>

        <div id="user-permission-fields">
          <div class="user-permission-section">
            <div class="user-permission-head">
              <div><strong>授权站点</strong><small>普通用户只能访问所选站点；管理员默认拥有全部站点</small></div>
              <div class="user-mini-actions">
                <button type="button" class="button secondary small" data-site-all>全选</button>
                <button type="button" class="button secondary small" data-site-none>清空</button>
              </div>
            </div>
            <div class="user-site-grid">${siteOptionsHtml(existing?.siteList || [])}</div>
          </div>
          <div class="user-permission-section">
            <div class="user-permission-head">
              <div><strong>业务权限</strong><small>控制普通用户可以执行的高风险操作</small></div>
            </div>
            <div class="user-permission-grid">${permissionOptionsHtml(existing)}</div>
          </div>
        </div>
        <div id="user-admin-feedback" aria-live="polite"></div>
        <div class="form-actions">
          <button type="submit" class="button">${existing ? "保存修改" : "创建用户"}</button>
          <button type="button" class="button secondary" id="user-admin-cancel">取消</button>
        </div>
      </form>
    `) as HTMLElement;

    const form = content.querySelector("#user-admin-form") as HTMLFormElement | null;
    const role = form?.querySelector<HTMLSelectElement>("select[name=root]") || null;
    const feedback = content.querySelector("#user-admin-feedback") as HTMLElement | null;
    if (!form || !role) return;

    const syncRolePermissions = () => {
      const admin = role.value === "1";
      const fields = content.querySelector("#user-permission-fields") as HTMLElement | null;
      fields?.classList.toggle("is-admin", admin);
      content.querySelectorAll<HTMLInputElement>("input[name=sites]").forEach(input => {
        input.disabled = admin;
        if (admin) input.checked = false;
      });
      content.querySelectorAll<HTMLInputElement>("input[name=autoArticle],input[name=autoCampaign],input[name=showMaterial]")
        .forEach(input => {
          input.disabled = admin;
          if (admin) input.checked = true;
        });
      content.querySelectorAll<HTMLButtonElement>("[data-site-all],[data-site-none]").forEach(button => {
        button.disabled = admin;
      });
    };
    role.addEventListener("change", syncRolePermissions);
    syncRolePermissions();

    content.querySelector("[data-site-all]")?.addEventListener("click", () => {
      content.querySelectorAll<HTMLInputElement>("input[name=sites]").forEach(input => { input.checked = true; });
    });
    content.querySelector("[data-site-none]")?.addEventListener("click", () => {
      content.querySelectorAll<HTMLInputElement>("input[name=sites]").forEach(input => { input.checked = false; });
    });
    content.querySelector("#user-admin-cancel")?.addEventListener("click", closeDialog);

    form.onsubmit = event => {
      event.preventDefault();
      const submit = form.querySelector<HTMLButtonElement>('button[type="submit"]');
      if (!submit) return;
      busy(submit, async () => {
        const field = (name: string) => (form.elements.namedItem(name) as HTMLInputElement | HTMLSelectElement | null)?.value.trim() || "";
        const admin = field("root") === "1";
        const checked = (name: string) =>
          Boolean(form.querySelector<HTMLInputElement>(`input[name="${name}"]`)?.checked);
        const payload: Record<string, unknown> = {
          name: field("name"),
          displayName: field("displayName"),
          root: Number(field("root")),
          status: Number(field("status")),
          email: field("email"),
          department: field("department"),
          jobTitle: field("jobTitle"),
          partner: field("partner"),
          desc: field("desc"),
          siteList: admin ? [] : Array.from(form.querySelectorAll<HTMLInputElement>("input[name=sites]:checked"))
            .map(input => input.value),
          autoArticle: admin || checked("autoArticle"),
          autoCampaign: admin || checked("autoCampaign"),
          showMaterial: admin || checked("showMaterial")
        };
        if (!existing) payload.password = field("password");
        const saved = (await request(
          existing ? `/cms/admin/users/${encodeURIComponent(existing.name)}` : "/cms/admin/users",
          { body: payload }
        )) as AdminUser;
        closeDialog();
        toast(existing ? "用户权限已更新" : `用户 ${saved.name} 已创建`);
        await loadUsers();
        if (existing?.name === context.account?.name) {
          onProfileUpdated({
            ...(context.account || { name: saved.name }),
            displayName: saved.displayName,
            email: saved.email,
            department: saved.department,
            jobTitle: saved.jobTitle,
            partner: saved.partner,
            desc: saved.desc
          });
        }
      }, message => {
        if (feedback) errorIn(feedback, message);
        toast(message);
      });
    };
  };

  const openPasswordReset = (user: AdminUser) => {
    const content = dialog(`重置密码 · ${user.displayName}`, `
      <form id="user-password-form">
        <div class="user-password-summary">
          账号：<strong>${e(user.name)}</strong>。重置后该用户现有登录会话会立即失效。
        </div>
        <div class="user-editor-grid">
          <label>
            <span>新密码 *</span>
            <input type="password" name="password" required minlength="8" maxlength="72" autocomplete="new-password">
          </label>
          <label>
            <span>确认新密码 *</span>
            <input type="password" name="confirm" required minlength="8" maxlength="72" autocomplete="new-password">
          </label>
        </div>
        <div id="user-password-feedback" aria-live="polite"></div>
        <div class="form-actions">
          <button type="submit" class="button">确认重置密码</button>
          <button type="button" class="button secondary" id="user-password-cancel">取消</button>
        </div>
      </form>
    `) as HTMLElement;
    const form = content.querySelector("#user-password-form") as HTMLFormElement | null;
    const feedback = content.querySelector("#user-password-feedback") as HTMLElement | null;
    content.querySelector("#user-password-cancel")?.addEventListener("click", closeDialog);
    if (!form) return;
    form.onsubmit = event => {
      event.preventDefault();
      const password = form.querySelector<HTMLInputElement>("input[name=password]")?.value || "";
      const confirm = form.querySelector<HTMLInputElement>("input[name=confirm]")?.value || "";
      const submit = form.querySelector<HTMLButtonElement>('button[type="submit"]');
      if (!submit) return;
      if (password !== confirm) {
        if (feedback) errorIn(feedback, "两次输入的密码不一致");
        return;
      }
      busy(submit, async () => {
        await request(`/cms/admin/users/${encodeURIComponent(user.name)}/password`, {
          body: { password }
        });
        closeDialog();
        toast(`已重置 ${user.name} 的登录密码`);
      }, message => {
        if (feedback) errorIn(feedback, message);
        toast(message);
      });
    };
  };

  const toggleStatus = (user: AdminUser, button: HTMLButtonElement) => busy(button, async () => {
    const nextStatus = user.status === 1 ? 0 : 1;
    await request(`/cms/admin/users/${encodeURIComponent(user.name)}`, {
      body: { root: user.root, status: nextStatus }
    });
    toast(nextStatus === 1 ? `已启用 ${user.name}` : `已停用 ${user.name}`);
    await loadUsers();
  }, message => toast(message));

  return (
    <div className="user-admin-page">
      <header className="page-head">
        <div>
          <p className="eyebrow">系统与权限</p>
          <h1>用户管理</h1>
          <p className="sub">管理系统账号、管理员角色、授权站点和业务操作权限。仅管理员可访问和修改。</p>
        </div>
        <div className="action-set">
          <button type="button" className="button secondary" onClick={loadUsers} disabled={loading}>
            {loading ? "正在刷新…" : "刷新用户"}
          </button>
          <button type="button" className="button" id="user-admin-new" onClick={() => openEditor()}>新增用户</button>
        </div>
      </header>

      <section className="cards" aria-label="用户概览">
        <article className="metric"><div className="metric-label">全部用户</div><div className="metric-value">{data.users.length}</div><div className="metric-extra">包含管理员与普通用户</div></article>
        <article className="metric"><div className="metric-label">已启用</div><div className="metric-value">{enabledCount}</div><div className="metric-extra">可正常登录控制台</div></article>
        <article className="metric"><div className="metric-label">管理员</div><div className="metric-value">{adminCount}</div><div className="metric-extra">拥有用户管理与全部权限</div></article>
        <article className="metric"><div className="metric-label">已停用</div><div className="metric-value">{disabledCount}</div><div className="metric-extra">无法登录且现有会话失效</div></article>
      </section>

      <section className="panel">
        <div className="panel-head">
          <div>
            <h2>系统用户与权限</h2>
            <p className="sub">管理员拥有全部站点与功能权限；普通用户按站点和业务权限访问。</p>
          </div>
        </div>
        <div className="toolbar user-admin-toolbar">
          <label>
            搜索账号、姓名、部门或站点
            <input type="search" value={query} onChange={event => { setQuery(event.target.value); setPage(1); }}
              placeholder="输入关键词…" />
          </label>
          <span className="sub">共 {filtered.length} 个用户</span>
        </div>
        <div className="table-wrap" tabIndex={0}>
          <table className="user-admin-table">
            <thead>
              <tr>
                <th>用户</th><th>角色</th><th>状态</th><th>授权范围</th><th>业务权限</th><th>最近登录</th><th>操作</th>
              </tr>
            </thead>
            <tbody>
              {visible.map(user => (
                <tr key={user.name} data-user-row={user.name}>
                  <td>
                    <div className="user-admin-identity">
                      <span className={`avatar-badge avatar-sm ${getAvatarColorClass(user.avatarColor)}`} aria-hidden="true">
                        {getAvatarInitial({ name: user.name, displayName: user.displayName }, user.name)}
                      </span>
                      <span>
                        <strong>{user.displayName}</strong>
                        <small>@{user.name === "local-admin" ? "admin" : user.name} · {user.department || "未设置部门"}</small>
                      </span>
                    </div>
                  </td>
                  <td><span className={`badge ${user.root === 1 ? "teal" : "gray"}`}>{user.root === 1 ? "管理员" : "普通用户"}</span></td>
                  <td><span className={`badge ${user.status === 1 ? "teal" : "red"}`}>{user.status === 1 ? "已启用" : "已停用"}</span></td>
                  <td>
                    {user.root === 1
                      ? <span className="user-scope-full">全部站点</span>
                      : user.siteList.length
                        ? <span className="user-site-tags" title={user.siteList.join("、")}>
                            <span>{user.siteList.slice(0, 2).join("、")}</span>
                            {user.siteList.length > 2 && <small>+{user.siteList.length - 2}</small>}
                          </span>
                        : <span className="muted">未授权站点</span>}
                  </td>
                  <td>
                    {user.root === 1
                      ? <span className="badge teal">全部权限</span>
                      : <div className="user-permission-tags">
                          {user.autoArticle && <span>文章审核</span>}
                          {user.autoCampaign && <span>活动审批</span>}
                          {user.showMaterial && <span>查看素材</span>}
                          {!user.autoArticle && !user.autoCampaign && !user.showMaterial && <span className="muted">仅基础访问</span>}
                        </div>}
                  </td>
                  <td><span className="mono user-login-time">{user.lastLoginAt || "从未登录"}</span></td>
                  <td>
                    <div className="action-set user-row-actions">
                      <button type="button" className="table-link" data-user-edit={user.name} onClick={() => openEditor(user)}>编辑</button>
                      <button type="button" className="table-link" data-user-password={user.name} onClick={() => openPasswordReset(user)}
                        disabled={user.name === context.account?.name}>重置密码</button>
                      <button type="button" data-user-status={user.name} className={`table-link ${user.status === 1 ? "danger-link" : ""}`}
                        onClick={event => toggleStatus(user, event.currentTarget)}
                        disabled={user.name === context.account?.name}>
                        {user.status === 1 ? "停用" : "启用"}
                      </button>
                    </div>
                  </td>
                </tr>
              ))}
              {!visible.length && (
                <tr><td colSpan={7}><div className="placeholder">{loading ? "正在读取用户…" : "没有匹配的用户"}</div></td></tr>
              )}
            </tbody>
          </table>
        </div>
        {pageCount > 1 && (
          <div className="pagination">
            <button type="button" className="button secondary small" disabled={safePage <= 1} onClick={() => setPage(safePage - 1)}>上一页</button>
            <span>第 {safePage} / {pageCount} 页 · 每页 {PAGE_SIZE} 条 · 共 {filtered.length} 条</span>
            <button type="button" className="button secondary small" disabled={safePage >= pageCount} onClick={() => setPage(safePage + 1)}>下一页</button>
          </div>
        )}
      </section>
    </div>
  );
};
