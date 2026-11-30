package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.client.scheduler.DialSchedulerClient;
import com.epam.aidial.evaluation.data.db.model.TestSuiteSchedule;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteScheduleRepository;
import com.epam.aidial.evaluation.runner.client.dialcore.DialCoreClientException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;

@DisplayName("TestSuiteScheduleCleanupService")
@ExtendWith(MockitoExtension.class)
class TestSuiteScheduleCleanupServiceTest {

    private static final UUID SUITE_ID = UUID.randomUUID();

    @Mock
    private DialSchedulerClient schedulerClient;

    @Mock
    private TestSuiteScheduleRepository repository;

    @InjectMocks
    private TestSuiteScheduleCleanupService service;

    @Test
    @DisplayName("shouldDeleteEverySchedulerScheduleOfTheSuiteAndItsMappingRow")
    void shouldDeleteAllSchedulesOfSuite() {
        when(repository.findAllByTestSuiteId(SUITE_ID)).thenReturn(List.of(link("sch-1"), link("sch-2")));

        service.deleteAllForSuite(SUITE_ID);

        final InOrder order = inOrder(schedulerClient, repository);
        order.verify(schedulerClient).delete("sch-1");
        order.verify(repository).deleteById("sch-1");
        order.verify(schedulerClient).delete("sch-2");
        order.verify(repository).deleteById("sch-2");
    }

    @Test
    @DisplayName("shouldNotCallTheSchedulerWhenTheSuiteHasNoSchedules")
    void shouldDoNothingWithoutSchedules() {
        when(repository.findAllByTestSuiteId(SUITE_ID)).thenReturn(List.of());

        service.deleteAllForSuite(SUITE_ID);

        verifyNoInteractions(schedulerClient);
    }

    @Test
    @DisplayName("shouldKeepTheMappingRowWhenTheSchedulerAnswersNotFoundBecauseItCannotTellAbsentFromNotOwned")
    void shouldKeepRowOnNotFound() {
        when(repository.findAllByTestSuiteId(SUITE_ID)).thenReturn(List.of(link("sch-1")));
        doThrow(new DialCoreClientException(HttpStatus.NOT_FOUND, "not found"))
                .when(schedulerClient)
                .delete("sch-1");

        assertThatCode(() -> service.deleteAllForSuite(SUITE_ID)).doesNotThrowAnyException();

        verify(repository, never()).deleteById(any());
    }

    @Test
    @DisplayName("shouldRethrowNotFoundAndKeepTheMappingRowWhenDeletingASingleSchedule")
    void shouldRethrowNotFoundOnSingleScheduleDelete() {
        doThrow(new DialCoreClientException(HttpStatus.NOT_FOUND, "not found"))
                .when(schedulerClient)
                .delete("sch-1");

        assertThatThrownBy(() -> service.deleteSchedule("sch-1")).isInstanceOf(DialCoreClientException.class);

        verify(repository, never()).deleteById(any());
    }

    @Test
    @DisplayName("shouldContinueWithTheRemainingSchedulesAndNotThrowWhenOneScheduleCannotBeRemoved")
    void shouldContinueOnSchedulerError() {
        when(repository.findAllByTestSuiteId(SUITE_ID)).thenReturn(List.of(link("sch-1"), link("sch-2")));
        doThrow(new DialCoreClientException(HttpStatus.SERVICE_UNAVAILABLE, "down"))
                .when(schedulerClient)
                .delete("sch-1");

        assertThatCode(() -> service.deleteAllForSuite(SUITE_ID)).doesNotThrowAnyException();

        verify(schedulerClient).delete("sch-2");
        verify(repository).deleteById("sch-2");
        verify(repository, never()).deleteById("sch-1");
    }

    @Test
    @DisplayName("shouldStillRethrowASchedulerFailureWhenDeletingASingleSchedule")
    void shouldRethrowOnSingleScheduleDelete() {
        doThrow(new DialCoreClientException(HttpStatus.INTERNAL_SERVER_ERROR, "boom"))
                .when(schedulerClient)
                .delete("sch-1");

        assertThatThrownBy(() -> service.deleteSchedule("sch-1")).isInstanceOf(DialCoreClientException.class);

        verify(repository, never()).deleteById(any());
    }

    private static TestSuiteSchedule link(String scheduleId) {
        return TestSuiteSchedule.builder()
                .scheduleId(scheduleId)
                .testSuiteId(SUITE_ID)
                .build();
    }
}
