package com.epam.aidial.evaluation.configuration;

import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.web.pagination.FilterParam;
import io.swagger.v3.oas.models.parameters.Parameter;
import org.springdoc.core.customizers.ParameterCustomizer;
import org.springframework.core.MethodParameter;
import org.springframework.stereotype.Component;

/**
 * Marks {@link FilterParam} query parameters as optional in the OpenAPI spec. {@code @FilterParam} is not a
 * Spring {@code @RequestParam}, so springdoc cannot see that an absent {@code filter} is accepted and would
 * otherwise document it as required.
 */
@Component
@LogExecution
public class OpenApiFilterParamCustomizer implements ParameterCustomizer {

    @Override
    public Parameter customize(Parameter parameterModel, MethodParameter methodParameter) {
        if (parameterModel != null && methodParameter.hasParameterAnnotation(FilterParam.class)) {
            parameterModel.setRequired(false);
        }
        return parameterModel;
    }
}
