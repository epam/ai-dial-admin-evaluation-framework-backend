package com.epam.aidial.evaluation.client.dialcore.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("InterfaceType")
class InterfaceTypeTest {

    @Test
    @DisplayName("fromValue stays strict and lists valid values for an unknown value")
    void fromValueRejectsUnknown() {
        assertThatThrownBy(() -> InterfaceType.fromValue("brand-new"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Invalid interface type: brand-new")
                .hasMessageContaining("typesafeSystemOne");
    }

    @Test
    @DisplayName("fromValue resolves typesafeSystemOne")
    void fromValueResolvesNewValue() {
        assertThat(InterfaceType.fromValue("typesafeSystemOne")).isEqualTo(InterfaceType.TYPESAFE_SYSTEM_ONE);
    }

    @Test
    @DisplayName("findByValue is empty for an unknown or null value")
    void findByValueEmptyForUnknown() {
        assertThat(InterfaceType.findByValue("brand-new")).isEmpty();
        assertThat(InterfaceType.findByValue(null)).isEmpty();
    }
}
