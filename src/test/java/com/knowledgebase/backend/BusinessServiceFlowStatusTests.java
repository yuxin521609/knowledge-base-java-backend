package com.knowledgebase.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class BusinessServiceFlowStatusTests {

    @Test
    void returnsTheCurrentFlowStepInKnowledgeViews() throws IOException {
        BusinessService service = new BusinessService(null, null);
        Map<String, Object> unit = new HashMap<>(Map.of(
                "id", "C1", "type", "研判案例", "title", "示例", "lib", "福建",
                "stage", "p", "lv", 2, "log", new ArrayList<>()));
        BusinessStore.Context context = new BusinessStore.Context(
                Map.of("access", Map.of(), "expertQueue", List.of()),
                List.of(unit), Map.of("role", "hq", "username", "tester"), List.of("C1"));

        assertEquals("后验验证", Jsons.object(service.unitDetail(context, "C1")).get("flowStatus"));
        unit.put("lv", 3);
        assertEquals("申请共享", Jsons.object(service.unitDetail(context, "C1")).get("flowStatus"));
        unit.put("stage", "g");
        assertEquals("入通用库", Jsons.object(service.unitDetail(context, "C1")).get("flowStatus"));
    }
}
