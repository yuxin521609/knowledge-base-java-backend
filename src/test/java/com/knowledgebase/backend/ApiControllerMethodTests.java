package com.knowledgebase.backend;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import com.fasterxml.jackson.databind.ObjectMapper;

class ApiControllerMethodTests {
    @Test
    void getCannotStartExtractionWhenAiIsConfigured() throws Exception {
        var auth = mock(AuthService.class);
        var store = mock(BusinessStore.class);
        var business = mock(BusinessService.class);
        var user = Jsons.map("role", "fj");
        var context = new BusinessStore.Context(Jsons.map(), new ArrayList<>(), user, List.of());
        when(auth.authenticate("Bearer test")).thenReturn(user);
        when(business.aiConfigured()).thenReturn(true);
        when(store.run(anyMap(), any())).thenAnswer(invocation -> {
            Function<BusinessStore.Context, Object> action = invocation.getArgument(1);
            return action.apply(context);
        });
        var controller = new ApiController(auth, store, business, null, new ObjectMapper());
        var request = new MockHttpServletRequest("GET", "/api/knowledge/documents/D/extractions");
        assertEquals(404, assertThrows(ApiException.class, () -> controller.knowledge(request, "Bearer test")).status());
        verify(business, never()).aiCandidates(anyMap(), anyMap(), anyString());
        verify(business, never()).extraction(any(), anyString(), anyMap(), any());
    }
}
