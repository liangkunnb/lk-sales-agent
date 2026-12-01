package com.lk.sale.security;

public class UserContext {

    private static final ThreadLocal<UserInfo> HOLDER = new ThreadLocal<>();

    public record UserInfo(Long userId, String username, String role, Long regionId, Long repId) {}

    public static void set(UserInfo info) { HOLDER.set(info); }
    public static UserInfo get() { return HOLDER.get(); }
    public static void clear() { HOLDER.remove(); }

    public static boolean isDirector() {
        UserInfo u = get();
        return u != null && "SALES_DIRECTOR".equals(u.role());
    }

    public static boolean isManager() {
        UserInfo u = get();
        return u != null && "SALES_MANAGER".equals(u.role());
    }

    public static boolean isRep() {
        UserInfo u = get();
        return u != null && "SALES_REP".equals(u.role());
    }

    /**
     * 数据可见范围标识：用于缓存 key，避免不同权限用户命中同一缓存条目造成越权。
     * 未登录（工具直调 / 测试）返回 "anon"。
     */
    public static String scopeKey() {
        UserInfo u = get();
        return u == null ? "anon" : u.userId() + ":" + u.role();
    }
}