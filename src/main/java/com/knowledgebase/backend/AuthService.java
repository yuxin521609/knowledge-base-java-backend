package com.knowledgebase.backend;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import org.bouncycastle.crypto.generators.SCrypt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 负责用户登录、密码校验和会话令牌认证。
 */
@Service
public class AuthService {
    private static final String USER_COLUMNS = "u.id, u.username, u.role, u.organization_code AS \"organizationCode\", "
            + "o.name AS \"organizationName\", coalesce(p.code, o.code) AS \"provinceCode\", "
            + "coalesce(p.name, o.name) AS \"provinceName\", "
            + "CASE WHEN o.kind = 'city' THEN o.code END AS \"cityCode\", "
            + "CASE WHEN o.kind = 'city' THEN o.name END AS \"cityName\"";
    private final JdbcTemplate jdbc;
    private final SecureRandom random = new SecureRandom();

    /**
     * 注入数据库访问器，用于查询账号、组织及会话。
     */
    public AuthService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /**
     * 将数据库查询结果映射为前端使用的用户与地域信息。
     */
    private Map<String, Object> user(ResultSet row, int ignored) throws SQLException {
        Map<String, Object> value = Jsons.map(
                "id", row.getString("id"), "username", row.getString("username"),
                "role", row.getString("role"), "organizationCode", row.getString("organizationCode"),
                "organizationName", row.getString("organizationName"), "provinceCode", row.getString("provinceCode"),
                "provinceName", row.getString("provinceName"));
        if (row.getString("cityCode") != null) {
            value.put("cityCode", row.getString("cityCode"));
            value.put("cityName", row.getString("cityName"));
        }
        return value;
    }

    /**
     * 校验账号密码，生成随机令牌；数据库只保存摘要，会话有效期为七天。
     */
    public Map<String, Object> login(String username, String password) {
        List<Map<String, Object>> users = jdbc.query("SELECT " + USER_COLUMNS + ", u.password_hash "
                        + "FROM users u JOIN organizations o ON o.code = u.organization_code "
                        + "LEFT JOIN organizations p ON p.code = o.parent_code WHERE u.username = ?",
                (row, index) -> {
                    Map<String, Object> value = user(row, index);
                    value.put("password_hash", row.getString("password_hash"));
                    return value;
                }, username);
        if (users.isEmpty() || !verify(password, Jsons.str(users.getFirst(), "password_hash")))
            throw new ApiException(401, "用户名或密码错误");
        Map<String, Object> account = users.getFirst();
        account.remove("password_hash");
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        // 明文 Token 只返回给客户端；数据库中的会话使用摘要作为查找键。
        jdbc.update("INSERT INTO sessions (token_hash, user_id, expires_at) VALUES (?, ?, now() + interval '7 days')",
                sha256(token), Long.parseLong(Jsons.str(account, "id")));
        return Jsons.map("token", token, "user", account);
    }

    /**
     * 校验请求中的 Bearer 令牌及过期时间，返回当前用户信息。
     */
    public Map<String, Object> authenticate(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer "))
            throw new ApiException(401, "请先登录");
        List<Map<String, Object>> users = jdbc.query("SELECT " + USER_COLUMNS + " FROM sessions s "
                        + "JOIN users u ON u.id = s.user_id JOIN organizations o ON o.code = u.organization_code "
                        + "LEFT JOIN organizations p ON p.code = o.parent_code "
                        + "WHERE s.token_hash = ? AND s.expires_at > now()",
                this::user, sha256(authorization.substring(7)));
        if (users.isEmpty()) throw new ApiException(401, "登录已过期");
        return users.getFirst();
    }

    /**
     * 按数据库保存的盐值重新计算密码散列，并安全比较结果。
     */
    private boolean verify(String password, String stored) {
        String[] parts = stored.split(":", 2);
        if (parts.length != 2) return false;
        try {
            byte[] expected = HexFormat.of().parseHex(parts[1]);
            byte[] actual = SCrypt.generate(password.getBytes(StandardCharsets.UTF_8),
                    parts[0].getBytes(StandardCharsets.UTF_8), 16384, 8, 1, expected.length);
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException error) { return false; }
    }

    /**
     * 计算令牌的摘要，避免在数据库保存明文令牌。
     */
    private String sha256(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception error) { throw new IllegalStateException(error); }
    }
}
