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
 * ?????????? Node ???????????????? Token ????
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
     * ?? JDBC ?????????????????
     */
    public AuthService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /**
     * ????????????????????????????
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
     * ????????? 32 ???? Token???? SHA-256 ?????? 7 ?????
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
     * ?? Bearer Token ?????????????????????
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
     * ?????? salt:hash ?????? scrypt????????????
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
     * ???? Token ? SHA-256 ??????????? Token ???
     */
    private String sha256(String token) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception error) { throw new IllegalStateException(error); }
    }
}
