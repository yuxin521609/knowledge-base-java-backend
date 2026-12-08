package com.knowledgebase.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class BusinessServiceOperationsTests {
    private JdbcTemplate jdbc;
    private BusinessService service;

    @BeforeEach
    void setUp() throws IOException {
        jdbc = new JdbcTemplate(new DriverManagerDataSource("jdbc:h2:mem:ops-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", ""));
        jdbc.execute("CREATE TABLE knowledge_rules (id varchar PRIMARY KEY, data varchar NOT NULL)");
        jdbc.execute("CREATE TABLE organizations (code varchar PRIMARY KEY, name varchar, kind varchar)");
        jdbc.update("INSERT INTO organizations VALUES ('FJ', '福建', 'province'), ('MD', '蒙东', 'province')");
        for (int index = 0; index < 12; index++) {
            jdbc.update("INSERT INTO knowledge_rules VALUES (?, ?)", "R" + index,
                    Jsons.write(Jsons.map("id", "R" + index, "name", "规则" + index, "expression", "x = 1")));
        }
        service = new BusinessService(jdbc, null);
    }

    private Map<String, Object> unit(String id, String province, String stage, int level, String hit) {
        return Jsons.map("id", id, "title", id, "type", "研判案例", "lib", province.equals("FJ") ? "福建" : "蒙东",
                "provinceCode", province, "cityCode", province.equals("FJ") ? "FJ-QZ" : "MD-CF", "city", province.equals("FJ") ? "泉州" : "赤峰",
                "stage", stage, "lv", level, "by", province + "贡献人", "cites", 3, "hit", hit, "log", new ArrayList<>());
    }

    private BusinessStore.Context context(String role, List<Map<String, Object>> units) {
        Map<String, Object> state = Jsons.map("evaluationCount", 7, "documents", List.of(Jsons.map("id", "D1", "lib", "福建")),
                "operationResults", Jsons.map(), "taxonomy", Jsons.map());
        Map<String, Object> user = Jsons.map("role", role, "username", "tester", "provinceCode", "FJ", "provinceName", "福建",
                "cityCode", role.equals("city") ? "FJ-QZ" : "", "cityName", role.equals("city") ? "泉州" : "");
        return new BusinessStore.Context(state, units, user, units.stream().map(unit -> Jsons.str(unit, "id")).toList());
    }

    @Test
    void overviewCountsComeFromCurrentBusinessAndRuleRows() {
        var context = context("province", List.of(unit("local", "FJ", "p", 3, "90%"), unit("private", "MD", "c0", 0, "")));
        var home = Jsons.object(Jsons.object(service.operations(context)).get("home"));
        assertEquals("福建省公司 · 我的库房", home.get("title"));
        assertEquals(1L, home.get("unitCount"));
        assertEquals(1, home.get("documentCount"));
        assertEquals(12L, home.get("ruleCount"));
        jdbc.update("INSERT INTO knowledge_rules VALUES ('new-rule', '{}')");
        assertEquals(13L, Jsons.object(Jsons.object(service.operations(context)).get("home")).get("ruleCount"));
    }

    @Test
    void remindersRespectProvinceAndCityPermissions() {
        var units = List.of(unit("share", "FJ", "p", 3, "90%"), unit("review", "FJ", "c1", 1, ""), unit("private", "MD", "c0", 0, ""));
        var reminders = service.operationReminders(context("province", units));
        assertTrue(reminders.stream().anyMatch(item -> "share".equals(item.get("action")) && "share".equals(item.get("sourceId"))));
        assertTrue(reminders.stream().anyMatch(item -> "review".equals(item.get("sourceId"))));
        assertFalse(reminders.stream().anyMatch(item -> "private".equals(item.get("sourceId"))));
        var city = service.operationReminders(context("city", units));
        assertFalse(city.stream().anyMatch(item -> "share".equals(item.get("action"))));
        assertTrue(city.stream().anyMatch(item -> "unit".equals(item.get("action")) && "review".equals(item.get("sourceId"))));
    }

    @Test
    void ruleDirectoryUsesDatabaseAndReturnsOnlyRequestedPage() {
        var context = context("province", List.of());
        var first = Jsons.object(service.operationList(context, "rules", Map.of("page", 1, "pageSize", 10)));
        var second = Jsons.object(service.operationList(context, "rules", Map.of("page", 2, "pageSize", 10)));
        assertEquals(12, first.get("total"));
        assertEquals(10, Jsons.array(first.get("items")).size());
        assertEquals(2, Jsons.array(second.get("items")).size());
        assertFalse(Jsons.array(first.get("items")).contains(Jsons.array(second.get("items")).getFirst()));
        assertEquals(12L, jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_rules", Long.class));
    }

    @Test
    void libraryCountsAndPermissionsFollowCurrentRole() {
        var units = List.of(unit("local", "FJ", "p", 3, "90%"), unit("other", "MD", "p", 2, ""));
        var libraries = Jsons.array(Jsons.object(service.overviewList(context("province", units), Map.of())).get("items"));
        var local = libraries.stream().map(Jsons::object).filter(item -> "福建".equals(item.get("name"))).findFirst().orElseThrow();
        var other = libraries.stream().map(Jsons::object).filter(item -> "蒙东".equals(item.get("name"))).findFirst().orElseThrow();
        assertEquals(true, local.get("mine"));
        assertEquals("维护", local.get("permission"));
        assertEquals(1, local.get("units"));
        assertEquals(1L, local.get("verified"));
        assertEquals("目录可见 · 内容需授权", other.get("permission"));
        var cityLibraries = Jsons.array(Jsons.object(service.overviewList(context("city", units), Map.of())).get("items"));
        assertTrue(cityLibraries.stream().map(Jsons::object).anyMatch(item -> "本市上传 · 全省可读".equals(item.get("permission"))));
    }

    @Test
    void contributionStatisticsDoNotUsePrototypeTotals() {
        var context = context("province", List.of(unit("one", "FJ", "p", 3, "90%"), unit("two", "FJ", "p", 3, "80%")));
        var operations = Jsons.object(service.operations(context));
        var rank = Jsons.array(operations.get("rank"));
        assertEquals(1, rank.size());
        assertEquals(2, Jsons.object(rank.getFirst()).get("count"));
        assertEquals(6, Jsons.object(rank.getFirst()).get("cites"));
        assertEquals("85%", Jsons.object(rank.getFirst()).get("hit"));
        var kpis = Jsons.array(operations.get("kpis"));
        assertEquals("2", Jsons.object(kpis.getFirst()).get("value"));
        assertEquals("100%", Jsons.object(kpis.get(2)).get("value"));
    }
}
