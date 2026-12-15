package com.travel.planner.model;

/** 应用用户（app_user 表映射，含密保与个人资料字段）。 */
public record AppUser(
        long id,
        String username,
        String passwordHash,
        String role,
        String securityQuestion,
        String securityAnswerHash,
        String nickname,
        String avatarUrl,
        String signature,
        String bio
) {
    /** 兼容四参构造（测试或旧调用）。 */
    public AppUser(long id, String username, String passwordHash, String role) {
        this(id, username, passwordHash, role, null, null, null, null, null, null);
    }

    /** 兼容六参构造（密保阶段测试或旧调用）。 */
    public AppUser(long id, String username, String passwordHash, String role,
                   String securityQuestion, String securityAnswerHash) {
        this(id, username, passwordHash, role, securityQuestion, securityAnswerHash, null, null, null, null);
    }

    /** 是否已配置密保问题与答案。 */
    public boolean hasSecurityQuestion() {
        return securityQuestion != null && !securityQuestion.isBlank()
                && securityAnswerHash != null && !securityAnswerHash.isBlank();
    }

    /** 展示名称：优先昵称，否则回退用户名。 */
    public String displayName() {
        return (nickname != null && !nickname.isBlank()) ? nickname.trim() : username;
    }
}
