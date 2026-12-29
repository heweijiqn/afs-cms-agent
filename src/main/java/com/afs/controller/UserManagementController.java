package com.afs.controller;

import com.afs.controller.filter.RootAuth;
import com.afs.dao.UserMapper;
import com.afs.dao.model.User;
import com.afs.service.PasswordService;
import com.afs.service.SessionTokenService;
import com.afs.utils.Consts;
import com.afs.utils.JsonUtils;
import com.afs.utils.ResponseUtils;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Root-only account administration: create users, assign roles, site scopes and operational permissions. */
@RestController
@RequestMapping("/cms/admin/users")
public class UserManagementController {
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{2,63}");
    private static final Set<String> AVATAR_COLORS = Set.of("teal", "indigo", "amber", "rose", "violet");
    private static final Set<String> AVAILABLE_SITES = new LinkedHashSet<>(SiteController.sites());

    private final UserMapper users;
    private final PasswordService passwords;
    private final SessionTokenService sessions;

    public UserManagementController(UserMapper users, PasswordService passwords, SessionTokenService sessions) {
        this.users = users;
        this.passwords = passwords;
        this.sessions = sessions;
    }

    @RootAuth
    @GetMapping
    public ResponseUtils.Result list() {
        List<Map<String, Object>> rows = users.listAll().stream().map(this::toView).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("users", rows);
        result.put("sites", SiteController.sites());
        result.put("permissions", List.of(
                Map.of("key", "autoArticle", "label", "文章自动审核", "description", "允许自动通过符合规则的文章"),
                Map.of("key", "autoCampaign", "label", "活动自动审批", "description", "允许自动审批符合条件的投放活动"),
                Map.of("key", "showMaterial", "label", "查看广告素材", "description", "允许查看与下载广告素材")
        ));
        return ResponseUtils.result(result);
    }

    @RootAuth
    @PostMapping
    public ResponseUtils.Result create(@RequestHeader(Consts.HeaderUserName) String actor,
                                       @RequestBody UserPayload body) {
        if (body == null) throw bad("缺少用户信息");
        String name = body.name() == null ? "" : body.name().strip();
        if (!USERNAME.matcher(name).matches()) {
            throw bad("账号需为 3-64 位字母、数字、点、下划线或连字符");
        }
        if (users.get(name) != null) throw new ResponseStatusException(HttpStatus.CONFLICT, "账号已存在");
        validatePassword(body.password());
        User user = new User();
        user.setName(name);
        user.setPassword(passwords.encode(body.password()));
        user.setRoot(User.CommonUser);
        user.setStatus(User.StatusValid);
        user.setSiteList("[]");
        user.setAdAccountList("[]");
        applyPayload(user, body, true);
        users.adminAdd(user);
        return ResponseUtils.result(toView(users.get(name)));
    }

    @RootAuth
    @PostMapping("/{name}")
    public ResponseUtils.Result update(@PathVariable String name,
                                       @RequestHeader(Consts.HeaderUserName) String actor,
                                       @RequestBody UserPayload body) {
        User user = requireUser(name);
        if (body == null) throw bad("缺少用户信息");
        int previousRoot = user.getRoot();
        int previousStatus = user.getStatus();
        int requestedRoot = body.root() == null ? previousRoot : body.root();
        int requestedStatus = body.status() == null ? previousStatus : body.status();
        if (requestedRoot != User.RootUser && requestedRoot != User.CommonUser) throw bad("无效的角色");
        if (requestedStatus != User.StatusValid && requestedStatus != User.StatusInvalid) throw bad("无效的账号状态");
        if (actor != null && actor.equals(name)) {
            if (requestedRoot != User.RootUser) throw bad("不能取消自己的管理员权限");
            if (requestedStatus != User.StatusValid) throw bad("不能停用当前登录账号");
        }
        if (previousRoot == User.RootUser && previousStatus == User.StatusValid
                && (requestedRoot != User.RootUser || requestedStatus != User.StatusValid)
                && !hasAnotherActiveAdmin(name)) {
            throw bad("至少保留一个启用的管理员账号");
        }
        applyPayload(user, body, false);
        users.adminUpdate(user);
        if (requestedStatus == User.StatusInvalid) sessions.revokeUser(name);
        return ResponseUtils.result(toView(users.get(name)));
    }

    @RootAuth
    @PostMapping("/{name}/password")
    public ResponseUtils.Result resetPassword(@PathVariable String name,
                                              @RequestHeader(Consts.HeaderUserName) String actor,
                                              @RequestBody PasswordPayload body) {
        requireUser(name);
        if (actor != null && actor.equals(name)) {
            throw bad("当前账号请在个人资料中心修改自己的密码");
        }
        String password = body == null ? null : body.password();
        validatePassword(password);
        users.updatePassword(name, passwords.encode(password));
        sessions.revokeUser(name);
        return ResponseUtils.result(Map.of("updated", true));
    }

    private void applyPayload(User user, UserPayload body, boolean creating) {
        int root = body.root() == null ? user.getRoot() : body.root();
        int status = body.status() == null ? user.getStatus() : body.status();
        if (root != User.RootUser && root != User.CommonUser) throw bad("无效的角色");
        if (status != User.StatusValid && status != User.StatusInvalid) throw bad("无效的账号状态");
        user.setRoot(root);
        user.setStatus(status);
        user.setPartner(clean(body.partner(), defaultString(user.getPartner(), "AFS Media"), 128));
        user.setDesc(clean(body.desc(), defaultString(user.getDesc(), ""), 512));
        user.setDisplayName(clean(body.displayName(), defaultString(user.getDisplayName(), user.getName()), 120));
        user.setEmail(clean(body.email(), defaultString(user.getEmail(), user.getName() + "@afs-media.com"), 200));
        user.setPhone(clean(body.phone(), defaultString(user.getPhone(), ""), 48));
        user.setDepartment(clean(body.department(), defaultString(user.getDepartment(), "海外买量运营部"), 120));
        user.setJobTitle(clean(body.jobTitle(),
                defaultString(user.getJobTitle(), root == User.RootUser ? "系统管理员" : "商业化投放优化师"), 120));
        user.setTimezone(clean(body.timezone(), defaultString(user.getTimezone(), "Asia/Shanghai"), 64));
        String color = clean(body.avatarColor(), defaultString(user.getAvatarColor(), "teal"), 24);
        user.setAvatarColor(AVATAR_COLORS.contains(color) ? color : "teal");

        boolean admin = root == User.RootUser;
        user.setAutoArticle(admin || Boolean.TRUE.equals(
                body.autoArticle() == null ? user.getAutoArticle() : body.autoArticle()));
        user.setAutoCampaign(admin || Boolean.TRUE.equals(
                body.autoCampaign() == null ? user.getAutoCampaign() : body.autoCampaign()));
        user.setShowMaterial(admin || Boolean.TRUE.equals(
                body.showMaterial() == null ? user.getShowMaterial() : body.showMaterial()));
        if (creating && user.getAdAccountList() == null) user.setAdAccountList("[]");
        if (admin) {
            user.setSiteList("[]");
        } else if (body.siteList() != null) {
            List<String> selected = new ArrayList<>();
            for (String site : body.siteList()) {
                String value = site == null ? "" : site.strip();
                if (!AVAILABLE_SITES.contains(value)) throw bad("包含无效站点：" + value);
                if (!selected.contains(value)) selected.add(value);
            }
            user.setSiteList(JsonUtils.toJsonString(selected));
        } else if (user.getSiteList() == null) {
            user.setSiteList("[]");
        }
    }

    private boolean hasAnotherActiveAdmin(String name) {
        return users.listAll().stream().anyMatch(item -> !item.getName().equals(name)
                && item.getRoot() == User.RootUser && item.getStatus() == User.StatusValid);
    }

    private User requireUser(String name) {
        User user = users.get(name);
        if (user == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "用户不存在");
        return user;
    }

    private void validatePassword(String password) {
        if (password == null || password.length() < 8
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw bad("密码长度需在 8 到 72 字节之间");
        }
    }

    private Map<String, Object> toView(User user) {
        Map<String, Object> row = new LinkedHashMap<>();
        boolean admin = user.getRoot() == User.RootUser;
        row.put("name", user.getName());
        row.put("displayName", defaultString(user.getDisplayName(), user.getName()));
        row.put("root", user.getRoot());
        row.put("roleLabel", admin ? "管理员" : "普通用户");
        row.put("status", user.getStatus());
        row.put("partner", defaultString(user.getPartner(), admin ? "AFS Media HQ" : "AFS Media"));
        row.put("email", defaultString(user.getEmail(), user.getName() + "@afs-media.com"));
        row.put("phone", defaultString(user.getPhone(), ""));
        row.put("department", defaultString(user.getDepartment(), admin ? "海外商业化增长中心" : "海外买量运营部"));
        row.put("jobTitle", defaultString(user.getJobTitle(), admin ? "系统管理员" : "商业化投放优化师"));
        row.put("desc", defaultString(user.getDesc(), ""));
        row.put("avatarColor", defaultString(user.getAvatarColor(), "teal"));
        row.put("siteList", admin ? SiteController.sites() : parseSites(user.getSiteList()));
        row.put("autoArticle", admin || Boolean.TRUE.equals(user.getAutoArticle()));
        row.put("autoCampaign", admin || Boolean.TRUE.equals(user.getAutoCampaign()));
        row.put("showMaterial", admin || Boolean.TRUE.equals(user.getShowMaterial()));
        row.put("lastLoginAt", date(user.getLastLoginAt()));
        row.put("ctime", date(user.getCtime()));
        return row;
    }

    private static List<String> parseSites(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        try {
            return JsonUtils.toList(raw, String.class);
        } catch (Exception ignored) {
            return List.of();
        }
    }

    private static String clean(String value, String fallback, int maxLength) {
        String text = value == null ? fallback : value.strip();
        if (text == null) text = "";
        return text.length() <= maxLength ? text : text.substring(0, maxLength);
    }

    private static String defaultString(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String date(Date value) {
        return value == null ? "" : new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(value);
    }

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public record UserPayload(String name, String password, String displayName, String email, String phone,
                              String department, String jobTitle, String partner, String desc, String avatarColor,
                              String timezone, Integer root, Integer status, List<String> siteList,
                              Boolean autoArticle, Boolean autoCampaign, Boolean showMaterial) {}

    public record PasswordPayload(String password) {}
}
