package com.epam.aidial.evaluation.web.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.epam.aidial.evaluation.service.domain.exception.DatasetVisibilityErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.DatasetVisibilityRuleException;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetErrorCode;
import com.epam.aidial.evaluation.service.domain.exception.MetricSetRuleException;
import java.sql.SQLException;
import org.jooq.exception.DataAccessException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;

@DisplayName("DefaultExceptionHandler — private-binding guard backstop")
class DefaultExceptionHandlerTest {

    private static final String JOOQ_MESSAGE = "SQL [update \"test_suites\" set \"dataset_id\" = ? where \"id\" = ?]; "
            + "ERROR: PRIVATE_DATASET_ALREADY_BOUND";

    private final DefaultExceptionHandler handler = new DefaultExceptionHandler();

    @Test
    @DisplayName("jOOQ DataAccessException carrying SQL state P0001 becomes 409 PRIVATE_DATASET_ALREADY_BOUND"
            + " with no SQL in the message")
    void jooqPrivateBindingViolationBecomes409() {
        DataAccessException ex = new DataAccessException(
                JOOQ_MESSAGE, new SQLException("ERROR: PRIVATE_DATASET_ALREADY_BOUND", "P0001"));

        ResponseEntity<ErrorView> response = handler.handleGeneralError(request(), ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.PRIVATE_DATASET_ALREADY_BOUND.name());
        assertThat(response.getBody().getMessage())
                .isEqualTo(DatasetVisibilityRuleException.PRIVATE_DATASET_ALREADY_BOUND_MESSAGE)
                .doesNotContain("SQL [", "update \"test_suites\"");
    }

    @Test
    @DisplayName("DATASET_FIELD_RENAME_FORBIDDEN maps to HTTP 409 with the same wire code")
    void datasetFieldRenameForbiddenBecomes409() {
        ResponseEntity<ErrorView> response = handler.handleDatasetVisibilityRuleError(
                request(),
                new DatasetVisibilityRuleException(DatasetVisibilityErrorCode.DATASET_FIELD_RENAME_FORBIDDEN, "no"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.DATASET_FIELD_RENAME_FORBIDDEN.name());
    }

    @Test
    @DisplayName("DATASET_FIELD_REMOVAL_FORBIDDEN maps to HTTP 409 with the same wire code")
    void datasetFieldRemovalForbiddenBecomes409() {
        ResponseEntity<ErrorView> response = handler.handleDatasetVisibilityRuleError(
                request(),
                new DatasetVisibilityRuleException(DatasetVisibilityErrorCode.DATASET_FIELD_REMOVAL_FORBIDDEN, "no"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.DATASET_FIELD_REMOVAL_FORBIDDEN.name());
    }

    @Test
    @DisplayName("An unrelated exception still yields 500 INTERNAL_ERROR")
    void unrelatedExceptionStillYields500() {
        ResponseEntity<ErrorView> response = handler.handleGeneralError(request(), new IllegalStateException("boom"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.INTERNAL_ERROR.name());
        assertThat(response.getBody().getMessage()).isEqualTo("boom");
    }

    @Test
    @DisplayName("Spring DataAccessException with SQL state P0001 becomes 409 without echoing the DB message")
    void springPrivateBindingViolationBecomes409() {
        DataIntegrityViolationException ex = new DataIntegrityViolationException(
                JOOQ_MESSAGE, new SQLException("ERROR: PRIVATE_DATASET_ALREADY_BOUND", "P0001"));

        ResponseEntity<ErrorView> response = handler.handleDataAccessException(request(), ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getMessage())
                .isEqualTo(DatasetVisibilityRuleException.PRIVATE_DATASET_ALREADY_BOUND_MESSAGE);
    }

    @Test
    @DisplayName("A non-P0001 DataAccessException is rethrown so the 23505 → UNIQUE_CONSTRAINT_VIOLATION mapping"
            + " stays untouched")
    void unrelatedDataAccessExceptionIsRethrown() {
        DataIntegrityViolationException ex =
                new DataIntegrityViolationException("dup", new SQLException("duplicate key", "23505"));

        assertThatThrownBy(() -> handler.handleDataAccessException(request(), ex))
                .isSameAs(ex);
    }

    @Test
    @DisplayName("P0001 from an unrelated RAISE (PL/pgSQL's default errcode) is not mislabelled as a binding conflict")
    void unrelatedP0001StillYields500() {
        DataAccessException ex = new DataAccessException(
                "SQL [select 1]; ERROR: something else went wrong",
                new SQLException("ERROR: something else went wrong", "P0001"));

        ResponseEntity<ErrorView> response = handler.handleGeneralError(request(), ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.INTERNAL_ERROR.name());
    }

    @Test
    @DisplayName(
            "jOOQ P0001 from the metric-set trigger (PRIVATE set already attached) becomes 409 with a fixed message")
    void metricSetPrivateAlreadyAttachedTriggerBecomes409() {
        DataAccessException ex = new DataAccessException(
                "SQL [insert into \"test_suite_metric_sets\" ...]; ERROR: PRIVATE_METRIC_SET_ALREADY_ATTACHED",
                new SQLException("ERROR: PRIVATE_METRIC_SET_ALREADY_ATTACHED", "P0001"));

        ResponseEntity<ErrorView> response = handler.handleGeneralError(request(), ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.PRIVATE_METRIC_SET_ALREADY_ATTACHED.name());
        assertThat(response.getBody().getMessage())
                .isEqualTo(MetricSetRuleException.PRIVATE_METRIC_SET_ALREADY_ATTACHED_MESSAGE)
                .doesNotContain("SQL [", "insert into");
    }

    @Test
    @DisplayName("jOOQ P0001 from the metric-set trigger (suite already has a PRIVATE set) becomes 409 with a fixed"
            + " message")
    void suiteAlreadyHasPrivateMetricSetTriggerBecomes409() {
        DataAccessException ex = new DataAccessException(
                "SQL [insert into \"test_suite_metric_sets\" ...]; ERROR: SUITE_ALREADY_HAS_PRIVATE_METRIC_SET",
                new SQLException("ERROR: SUITE_ALREADY_HAS_PRIVATE_METRIC_SET", "P0001"));

        ResponseEntity<ErrorView> response = handler.handleGeneralError(request(), ex);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().getCode()).isEqualTo(ErrorCode.SUITE_ALREADY_HAS_PRIVATE_METRIC_SET.name());
        assertThat(response.getBody().getMessage())
                .isEqualTo(MetricSetRuleException.SUITE_ALREADY_HAS_PRIVATE_METRIC_SET_MESSAGE);
    }

    @ParameterizedTest(name = "{0} -> HTTP {1}")
    @CsvSource({
        "PRIVATE_METRIC_SET_REQUIRES_SUITE_BINDING, 400",
        "PUBLIC_METRIC_SET_FORBIDS_SUITE_BINDING, 400",
        "VALIDATION_ERROR, 400",
        "PRIVATE_METRIC_SET_ALREADY_ATTACHED, 409",
        "SUITE_ALREADY_HAS_PRIVATE_METRIC_SET, 409",
        "METRIC_SET_METRIC_IN_USE, 409",
        "METRIC_NAME_COLLISION, 409"
    })
    @DisplayName("Every MetricSetRuleException code maps to its HTTP status and the same wire code")
    void metricSetRuleExceptionsMapToStatusAndWireCode(MetricSetErrorCode code, int status) {
        ResponseEntity<ErrorView> response =
                handler.handleMetricSetRuleError(request(), new MetricSetRuleException(code, "rule"));

        assertThat(response.getStatusCode().value()).isEqualTo(status);
        assertThat(response.getBody().getCode()).isEqualTo(code.name());
        assertThat(response.getBody().getMessage()).isEqualTo("rule");
    }

    private static MockHttpServletRequest request() {
        MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/api/v1/test-suites/1");
        request.setServletPath("/api/v1/test-suites/1");
        return request;
    }
}
