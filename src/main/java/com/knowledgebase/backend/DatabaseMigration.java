package com.knowledgebase.backend;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;

import javax.sql.DataSource;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.stereotype.Component;

/**
 * ???????????? SQL ???? FILES ???? PostgreSQL ??????
 */
@Component
@ConditionalOnProperty(name = "app.migrations.enabled", havingValue = "true", matchIfMissing = true)
public class DatabaseMigration implements ApplicationRunner {

    private static final String[] FILES = {
            "001_initial.sql", "002_business.sql", "003_units_pagination.sql",
            "004_knowledge_enums.sql", "005_unit_stage_enums.sql", "006_organizations.sql"
    };

    private final DataSource dataSource;

    /**
     * ??????????
     */
    public DatabaseMigration(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * ????????????????????????????????????
     */
    @Override
    public void run(ApplicationArguments args) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("CREATE TABLE IF NOT EXISTS schema_migrations "
                            + "(name text PRIMARY KEY, applied_at timestamptz NOT NULL DEFAULT now())");
                }
                for (String file : FILES) {
                    // 每个文件只执行一次，执行成功后才把文件名写入迁移记录。
                    try (PreparedStatement check = connection.prepareStatement(
                            "SELECT 1 FROM schema_migrations WHERE name = ?")) {
                        check.setString(1, file);
                        try (ResultSet result = check.executeQuery()) {
                            if (result.next()) {
                                continue;
                            }
                        }
                    }
                    ScriptUtils.executeSqlScript(connection, new EncodedResource(
                            new ClassPathResource("db/migration/" + file), StandardCharsets.UTF_8));
                    try (PreparedStatement record = connection.prepareStatement(
                            "INSERT INTO schema_migrations (name) VALUES (?)")) {
                        record.setString(1, file);
                        record.executeUpdate();
                    }
                }
                connection.commit();
            } catch (Exception error) {
                connection.rollback();
                throw error;
            }
        }
    }
}
