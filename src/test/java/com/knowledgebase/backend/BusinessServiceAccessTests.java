package com.knowledgebase.backend;

import static org.junit.jupiter.api.Assertions.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class BusinessServiceAccessTests {
    private BusinessService service;
    private Map<String, Object> state;
    private List<Map<String, Object>> units;

    @BeforeEach
    void setUp() throws IOException {
        service = new BusinessService(null, null);
        state = Jsons.map("access", Jsons.map(), "documentAccess", Jsons.map(), "expertQueue", new ArrayList<>(),
                "documents", new ArrayList<>(), "feedback", new ArrayList<>(), "evaluationCount", 0);
        units = new ArrayList<>();
    }

    private BusinessStore.Context as(String role, String province, String city) {
        return new BusinessStore.Context(state, units, Jsons.map("role", role, "username", "audit",
                "provinceName", province, "provinceCode", province.equals("福建") ? "FJ" : "MD",
                "cityName", city, "cityCode", city.isEmpty() ? "" : "FJ-QZ"), List.of());
    }

    private Map<String, Object> unit(String id, String type, String stage) {
        var value = Jsons.map("id", id, "type", type, "title", "测试", "content", "正文", "scope", "福建", "src", "测试来源",
                "by", "audit", "lib", "福建", "provinceCode", "FJ", "cityCode", "FJ-QZ", "stage", stage,
                "lv", 1, "cites", 0, "log", new ArrayList<>());
        units.add(value);
        return value;
    }

    @Test
    void grantedKnowledgeUnlocksWithoutGrantingManagementRights() {
        unit("access-test", "因素机理", "p");
        service.unitAction(as("md", "蒙东", ""), "access-test", Jsons.map("action", "request-access"));
        service.accessDecision(as("fj", "福建", ""), "md:access-test", Jsons.map("granted", true));
        var view = Jsons.object(service.unitDetail(as("md", "蒙东", ""), "access-test"));
        assertEquals(false, view.get("locked"));
        assertEquals("正文", view.get("content"));
        assertFalse(Jsons.array(view.get("actions")).contains("request-expert"));
    }

    @Test
    void qaCannotAdoptInvisibleDraftOrCiteLockedKnowledgeOrPublishAsExpert() {
        var draft = unit("draft", "问答对", "c0");
        assertEquals(403, assertThrows(ApiException.class, () -> service.unitAction(as("md", "蒙东", ""), "draft",
                Jsons.map("action", "request-access"))).status());
        assertEquals(403, assertThrows(ApiException.class, () -> service.qaAction(as("fj", "福建", ""),
                Jsons.map("action", "adopt", "unitId", "draft"))).status());
        var other = unit("other", "因素机理", "p");
        assertEquals(403, assertThrows(ApiException.class, () -> service.qaAction(as("md", "蒙东", ""),
                Jsons.map("action", "good", "referenceIds", List.of("other")))).status());
        assertEquals(0, other.get("cites"));
        assertEquals(0, draft.get("cites"));
        assertEquals(403, assertThrows(ApiException.class, () -> service.qaAction(as("ex", "", ""),
                Jsons.map("action", "confirm", "question", "测试", "content", "回答"))).status());
    }

    @Test
    void candidatesRejectBlankContentAndChangesAfterCompletion() {
        var candidate = Jsons.map("id", "C", "status", "pending", "content", "正文");
        var doc = Jsons.map("id", "D", "lib", "福建", "provinceCode", "FJ", "status", "待逐条校核",
                "candidates", new ArrayList<>(List.of(candidate)));
        Jsons.array(state.get("documents")).add(doc);
        assertEquals(400, assertThrows(ApiException.class, () -> service.reviewCandidate(as("fj", "福建", ""), "D", "C",
                Jsons.map("action", "confirm", "content", " "))).status());
        doc.put("status", "已抽取");
        candidate.put("status", "confirmed");
        assertEquals(400, assertThrows(ApiException.class, () -> service.reviewCandidate(as("fj", "福建", ""), "D", "C",
                Jsons.map("action", "undo"))).status());
    }
}
