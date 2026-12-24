package com.epam.aidial.evaluation.mcp.model;

import static org.assertj.core.api.Assertions.assertThat;

import com.epam.aidial.evaluation.client.dialcore.dto.InterfaceType;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("DeploymentInterface parity with InterfaceType")
class DeploymentInterfaceParityTest {

    @Test
    @DisplayName("DeploymentInterface exposes exactly the wire values of InterfaceType")
    void wireValuesMatchInterfaceType() {
        List<String> coreValues = Arrays.stream(InterfaceType.values())
                .map(InterfaceType::getValue)
                .toList();
        List<String> mcpValues = Arrays.stream(DeploymentInterface.values())
                .map(DeploymentInterface::getWireValue)
                .toList();

        assertThat(mcpValues).containsExactlyInAnyOrderElementsOf(coreValues);
    }
}
