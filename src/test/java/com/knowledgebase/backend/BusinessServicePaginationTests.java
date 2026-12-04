package com.knowledgebase.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class BusinessServicePaginationTests {

    @Test
    void supportsTheFrontendPageSizesAndRejectsLargerRequests() throws IOException {
        BusinessService service = new BusinessService(null, null);

        Map<String, Object> first = Jsons.object(service.samples("units", Map.of("page", 1, "pageSize", 20)));
        Map<String, Object> second = Jsons.object(service.samples("units", Map.of("page", 2, "pageSize", 20)));
        Map<String, Object> largest = Jsons.object(service.samples("units", Map.of("page", 1, "pageSize", 50)));

        assertEquals(20, first.get("pageSize"));
        assertEquals(Math.min(20, (int) first.get("total")), ((List<?>) first.get("items")).size());
        assertEquals(2, second.get("page"));
        assertEquals(50, largest.get("pageSize"));
        assertThrows(ApiException.class, () -> service.samples("units", Map.of("pageSize", 51)));
    }
}
