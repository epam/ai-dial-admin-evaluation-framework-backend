package com.epam.aidial.evaluation.web.controller;

import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.exception.ValidationException;
import org.springframework.stereotype.Component;

/**
 * Optimistic-concurrency headers carrying an entity {@code version}: parses {@code If-Match} (a bare or quoted
 * number) and formats {@code ETag} (a quoted number).
 */
@Component
@LogExecution
public class EntityVersionHeaders {

    /**
     * The version in an optional {@code If-Match} header; {@code null} when the header is absent or blank.
     *
     * @throws ValidationException the header is present but not a (quoted) number (HTTP 400)
     */
    public Long parseOptionalIfMatch(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            return null;
        }
        final String trimmed = ifMatch.trim().replaceAll("^\"|\"$", "");
        try {
            return Long.parseLong(trimmed);
        } catch (NumberFormatException e) {
            throw new ValidationException("If-Match must be a version number (or quoted version), got: " + ifMatch);
        }
    }

    /**
     * The version in a mandatory {@code If-Match} header.
     *
     * @throws ValidationException the header is absent, blank or not a (quoted) number (HTTP 400)
     */
    public Long parseRequiredIfMatch(String ifMatch) {
        final Long version = parseOptionalIfMatch(ifMatch);
        if (version == null) {
            throw new ValidationException("If-Match header is required for update");
        }
        return version;
    }

    /** The {@code ETag} value for a version; {@code null} (no header) when the version is unknown. */
    public String etag(Long version) {
        return version == null ? null : "\"" + version + "\"";
    }
}
