package com.epam.aidial.evaluation.web.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.epam.aidial.evaluation.runner.dto.PageResponseDto;
import com.epam.aidial.evaluation.service.domain.analytics.SuiteRunTrendService;
import com.epam.aidial.evaluation.web.handler.DefaultExceptionHandler;
import com.epam.aidial.evaluation.web.pagination.FilterParamArgumentResolver;
import com.epam.aidial.evaluation.web.pagination.PaginationParamResolver;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@DisplayName("SuiteRunTrendController")
class SuiteRunTrendControllerTest {

    private static final String PATH = "/api/v1/analytics/test-suites/run-trends";

    private SuiteRunTrendService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(SuiteRunTrendService.class);
        PaginationParamResolver pagination = mock(PaginationParamResolver.class);
        when(pagination.resolvePage(any())).thenReturn(0);
        when(pagination.resolveSize(any())).thenReturn(20);
        when(service.getTrends(anyInt(), anyInt(), any(), any(), any())).thenReturn(new PageResponseDto<>());
        mockMvc = MockMvcBuilders.standaloneSetup(new SuiteRunTrendController(service, pagination))
                .setControllerAdvice(new DefaultExceptionHandler())
                .setCustomArgumentResolvers(new FilterParamArgumentResolver())
                .setMessageConverters(new JacksonJsonHttpMessageConverter())
                .build();
    }

    @Test
    @DisplayName("passes from and to as epoch milliseconds to the service")
    void bindsRange() throws Exception {
        mockMvc.perform(get(PATH).param("from", "1000").param("to", "5000")).andExpect(status().isOk());

        verify(service).getTrends(0, 20, List.of(), 1000L, 5000L);
    }

    @Test
    @DisplayName("passes null bounds when from and to are omitted")
    void omittedRangeIsNull() throws Exception {
        mockMvc.perform(get(PATH)).andExpect(status().isOk());

        verify(service).getTrends(0, 20, List.of(), null, null);
    }

    @Test
    @DisplayName("an open-ended range passes only the given bound")
    void openEndedRange() throws Exception {
        mockMvc.perform(get(PATH).param("to", "5000")).andExpect(status().isOk());

        verify(service).getTrends(eq(0), eq(20), eq(List.of()), eq(null), eq(5000L));
    }

    @Test
    @DisplayName("returns 400 when the service rejects from greater than or equal to to")
    void returns400ForInvertedRange() throws Exception {
        when(service.getTrends(0, 20, List.of(), 5000L, 1000L))
                .thenThrow(new IllegalArgumentException("'from' must be less than 'to'"));

        mockMvc.perform(get(PATH).param("from", "5000").param("to", "1000")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("returns 400 when from is not a number")
    void returns400ForNonNumericBound() throws Exception {
        mockMvc.perform(get(PATH).param("from", "yesterday")).andExpect(status().isBadRequest());
    }
}
