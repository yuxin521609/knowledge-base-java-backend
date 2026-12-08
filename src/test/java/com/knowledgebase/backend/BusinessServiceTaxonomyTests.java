package com.knowledgebase.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BusinessServiceTaxonomyTests {
    private BusinessService service;
    private Map<String, Object> state;
    private List<Map<String, Object>> units;

    @BeforeEach
    void setUp() throws IOException {
        service = new BusinessService(null, null);
        state = Jsons.map("taxonomy", Jsons.map("文档类型", new ArrayList<>(List.of("常规报告")),
                "九大类因素", new ArrayList<>(List.of("气象气候")), "场景", new ArrayList<>(List.of("迎峰度夏"))),
                "extensions", new ArrayList<>(), "taxonomyVersions", new ArrayList<>(),
                "typeTemplates", Jsons.map(), "documents", new ArrayList<>());
        units = new ArrayList<>();
    }

    private BusinessStore.Context as(String role, String province, String city) {
        return new BusinessStore.Context(state, units, Jsons.map("role", role, "username", "tester",
                "provinceName", province, "provinceCode", province.equals("福建") ? "FJ" : "MD",
                "cityName", city, "cityCode", city.isEmpty() ? "" : "CITY"), List.of());
    }

    private Map<String, Object> tag(String name, String province, String status) {
        var tag = Jsons.map("t", name, "parent", "气象气候", "unit", province, "prov", province, "st", status, "n", 2);
        Jsons.array(state.get("extensions")).add(tag);
        return tag;
    }

    @Test
    void cityTagCanBeConfirmedRequestedAndIncludedByHeadquarters() {
        service.taxonomyAction(as("city", "福建", "泉州"), Jsons.map("action", "add-extension", "name", " 新标签 ", "group", "气象气候"));
        var tag = Jsons.object(Jsons.array(state.get("extensions")).getFirst());
        assertEquals("新标签", tag.get("t"));
        assertEquals("待省确认", tag.get("st"));
        service.taxonomyAction(as("province", "福建", ""), Jsons.map("action", "confirm-extension", "name", "新标签"));
        assertEquals("本省可用", tag.get("st"));
        service.taxonomyAction(as("province", "福建", ""), Jsons.map("action", "request-unified", "name", "新标签"));
        assertEquals("申请纳入统一", tag.get("st"));
        var todo = service.todos(as("hq", "", "")).stream().filter(item -> "新标签".equals(item.get("sourceId"))).findFirst().orElseThrow();
        assertEquals("福建", todo.get("province"));
        service.taxonomyAction(as("hq", "", ""), Jsons.map("action", "include-unified", "name", "新标签", "province", "福建"));
        assertEquals("已纳入统一", tag.get("st"));
        assertTrue(Jsons.array(Jsons.object(state.get("taxonomy")).get("场景")).contains("新标签"));
        assertEquals(1, Jsons.array(state.get("taxonomyVersions")).size());
    }

    @Test
    void sameNamedTagsAreResolvedWithinProvinceAndHeadquartersMustDisambiguate() {
        var other = tag("同名标签", "蒙东", "本省可用");
        var local = tag("同名标签", "福建", "本省可用");
        service.taxonomyAction(as("province", "福建", ""), Jsons.map("action", "request-unified", "name", "同名标签"));
        assertEquals("本省可用", other.get("st"));
        assertEquals("申请纳入统一", local.get("st"));
        assertEquals(400, assertThrows(ApiException.class, () -> service.taxonomyAction(as("hq", "", ""),
                Jsons.map("action", "include-unified", "name", "同名标签"))).status());
        service.taxonomyAction(as("hq", "", ""), Jsons.map("action", "include-unified", "name", "同名标签", "province", "福建"));
        assertEquals("已纳入统一", local.get("st"));
        assertEquals("本省可用", other.get("st"));
    }

    @Test
    void rejectsEmptyNamesInvalidParentsDuplicatesAndInvalidActionsWithoutChanges() {
        var province = as("province", "福建", "");
        String before = Jsons.write(state);
        assertEquals(400, assertThrows(ApiException.class, () -> service.taxonomyAction(province,
                Jsons.map("action", "add-extension", "name", " ", "group", "气象气候"))).status());
        assertEquals(400, assertThrows(ApiException.class, () -> service.taxonomyAction(province,
                Jsons.map("action", "add-extension", "name", "新标签", "group", "不存在的分类"))).status());
        assertEquals(before, Jsons.write(state));
        tag("已有标签", "福建", "本省可用");
        assertEquals(400, assertThrows(ApiException.class, () -> service.taxonomyAction(province,
                Jsons.map("action", "add-extension", "name", "已有标签", "group", "气象气候"))).status());
        assertEquals(400, assertThrows(ApiException.class, () -> service.taxonomyAction(province,
                Jsons.map("action", "invalid", "name", "已有标签"))).status());
    }

    @Test
    void rejectsCrossProvinceCityAndExpertApprovalsAndRepeatedSubmissions() {
        var pending = tag("待确认标签", "福建", "待省确认");
        assertEquals(403, assertThrows(ApiException.class, () -> service.taxonomyAction(as("province", "蒙东", ""),
                Jsons.map("action", "confirm-extension", "name", "待确认标签", "province", "福建"))).status());
        assertEquals(403, assertThrows(ApiException.class, () -> service.tagDecision(as("city", "福建", "泉州"), "待确认标签",
                Jsons.map("action", "confirm"))).status());
        assertEquals(403, assertThrows(ApiException.class, () -> service.taxonomyAction(as("ex", "福建", ""),
                Jsons.map("action", "confirm-extension", "name", "待确认标签"))).status());
        assertEquals("待省确认", pending.get("st"));
        service.tagDecision(as("province", "福建", ""), "待确认标签", Jsons.map("action", "confirm"));
        service.taxonomyAction(as("province", "福建", ""), Jsons.map("action", "request-unified", "name", "待确认标签"));
        assertThrows(ApiException.class, () -> service.taxonomyAction(as("province", "福建", ""),
                Jsons.map("action", "request-unified", "name", "待确认标签")));
    }

    @Test
    void mergeTransfersCountsAndReferencesAndRecordsTargetWithinOwnProvince() {
        var source = tag("待合并", "福建", "待省确认");
        var target = tag("已有标签", "福建", "本省可用");
        Jsons.array(state.get("documents")).add(Jsons.map("lib", "福建", "provinceCode", "FJ", "tags", List.of("待合并", "已有标签")));
        Jsons.array(state.get("documents")).add(Jsons.map("lib", "蒙东", "provinceCode", "MD", "tags", List.of("待合并")));
        units.add(Jsons.map("lib", "福建", "provinceCode", "FJ", "scope", "福建 · 待合并、待合并案例"));
        service.tagDecision(as("province", "福建", ""), "待合并", Jsons.map("action", "merge", "target", "已有标签"));
        assertEquals("已合并", source.get("st"));
        assertEquals("已有标签", source.get("mergedInto"));
        assertEquals(4, target.get("n"));
        assertEquals(List.of("已有标签"), Jsons.object(Jsons.array(state.get("documents")).getFirst()).get("tags"));
        assertEquals(List.of("待合并"), Jsons.object(Jsons.array(state.get("documents")).get(1)).get("tags"));
        assertEquals("福建 · 已有标签、待合并案例", units.getFirst().get("scope"));
    }

    @Test
    void unknownDecisionDoesNotConfirmPendingTag() {
        var tag = tag("待确认标签", "福建", "待省确认");
        assertEquals(400, assertThrows(ApiException.class, () -> service.tagDecision(as("province", "福建", ""),
                "待确认标签", Jsons.map("action", "unknown"))).status());
        assertEquals("待省确认", tag.get("st"));
    }
}
