package com.afs.controller.filter;

import com.afs.dao.model.User;
import lombok.Data;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

public class KiwiContext {

    private static ThreadLocal<Context> kiwiContext = new ThreadLocal<>();

    public static void setContext(Context context) {
        kiwiContext.set(context);
    }

    public static void clear() {
        kiwiContext.remove();
    }

    public static User getUser() {
        return kiwiContext.get().getUser();
    }

    public static Context getContext() {
        return kiwiContext.get();
    }

    /** The authenticated account established by AuthInterceptor for this request. */
    public static User requireUser() {
        Context context = kiwiContext.get();
        User user = context == null ? null : context.getUser();
        if (user == null || user.getStatus() != User.StatusValid) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "账号不存在或已停用");
        }
        return user;
    }

    @Data
    public static class Context {
        private User user;
    }
}
