package com.epam.aidial.evaluation.service.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

import com.epam.aidial.evaluation.data.db.exception.OptimisticLockException;
import com.epam.aidial.evaluation.data.db.repository.TestSuiteRepository;
import com.epam.aidial.evaluation.data.db.transaction.timestamp.TransactionTimestampContext;
import com.epam.aidial.evaluation.service.domain.exception.EntityNotFoundException;
import com.epam.aidial.evaluation.service.domain.exception.VersionConflictException;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
@DisplayName("TestSuiteConcurrencyControl")
class TestSuiteConcurrencyControlTest {

    private static final UUID SUITE_ID = UUID.randomUUID();

    @Mock
    private TestSuiteRepository testSuiteRepository;

    @Mock
    private TransactionTimestampContext transactionTimestampContext;

    @InjectMocks
    private TestSuiteConcurrencyControl control;

    @Test
    @DisplayName("Locking a missing suite is a 404")
    void lock_missingSuite_notFound() {
        when(testSuiteRepository.lockById(SUITE_ID)).thenReturn(false);

        assertThatThrownBy(() -> control.lock(SUITE_ID)).isInstanceOf(EntityNotFoundException.class);
    }

    @Test
    @DisplayName("The bump returns the new version and stamps the transaction timestamp")
    void bumpVersion_returnsNewVersion() {
        when(transactionTimestampContext.getTimestamp()).thenReturn(42L);
        when(testSuiteRepository.bumpVersion(SUITE_ID, 3L, 42L)).thenReturn(4L);

        assertThat(control.bumpVersion(SUITE_ID, 3L)).isEqualTo(4L);
    }

    @Test
    @DisplayName("A stale expected version is a version conflict (HTTP 409)")
    void bumpVersion_staleVersion_conflict() {
        when(transactionTimestampContext.getTimestamp()).thenReturn(42L);
        when(testSuiteRepository.bumpVersion(SUITE_ID, 3L, 42L)).thenThrow(new OptimisticLockException("stale"));

        assertThatThrownBy(() -> control.bumpVersion(SUITE_ID, 3L)).isInstanceOf(VersionConflictException.class);
    }
}
