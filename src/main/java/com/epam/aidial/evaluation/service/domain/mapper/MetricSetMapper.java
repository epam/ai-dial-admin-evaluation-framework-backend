package com.epam.aidial.evaluation.service.domain.mapper;

import com.epam.aidial.evaluation.data.db.model.MetricSet;
import com.epam.aidial.evaluation.data.db.model.MetricSetDependent;
import com.epam.aidial.evaluation.runner.config.logging.LogExecution;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetDependentSuiteDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetRequestDto;
import com.epam.aidial.evaluation.service.domain.dto.MetricSetResponseDto;
import org.springframework.stereotype.Component;

@Component
@LogExecution
public class MetricSetMapper {

    public MetricSetResponseDto toDto(MetricSet entity) {
        if (entity == null) {
            return null;
        }
        return MetricSetResponseDto.builder()
                .id(entity.getId())
                .name(entity.getName())
                .description(entity.getDescription())
                .visibility(entity.getVisibility())
                .version(entity.getVersion())
                .createdBy(entity.getCreatedBy())
                .createdAt(entity.getCreatedAt())
                .updatedAt(entity.getUpdatedAt())
                .build();
    }

    public MetricSet toEntity(MetricSetRequestDto dto, String createdBy) {
        if (dto == null) {
            return null;
        }
        return MetricSet.builder()
                .name(dto.getName())
                .description(dto.getDescription())
                .visibility(dto.getVisibility())
                .createdBy(createdBy)
                .build();
    }

    /** Applies the editable fields of a PUT; visibility is deliberately not touched. */
    public void update(MetricSet entity, MetricSetRequestDto dto) {
        if (entity == null || dto == null) {
            return;
        }
        entity.setName(dto.getName());
        entity.setDescription(dto.getDescription());
    }

    public MetricSetDependentSuiteDto toDependentDto(MetricSetDependent dependent) {
        return MetricSetDependentSuiteDto.builder()
                .id(dependent.getId())
                .name(dependent.getName())
                .description(dependent.getDescription())
                .build();
    }
}
