package com.epam.aidial.evaluation.client.dialcore.dto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.ObjectMapper;

@DisplayName("LenientInterfaceTypeListDeserializer")
class LenientInterfaceTypeListDeserializerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final Logger deserializerLogger = (Logger) LogManager.getLogger(LenientInterfaceTypeListDeserializer.class);
    private CapturingAppender appender;
    private Level originalLevel;

    @BeforeEach
    void attachAppender() {
        LenientInterfaceTypeListDeserializer.WARNED_UNKNOWN_VALUES.clear();
        originalLevel = deserializerLogger.getLevel();
        deserializerLogger.setLevel(Level.INFO);
        appender = new CapturingAppender();
        appender.start();
        deserializerLogger.addAppender(appender);
    }

    @AfterEach
    void detachAppender() {
        deserializerLogger.removeAppender(appender);
        appender.stop();
        deserializerLogger.setLevel(originalLevel);
        LenientInterfaceTypeListDeserializer.WARNED_UNKNOWN_VALUES.clear();
    }

    private List<LogEvent> warnings() {
        return appender.events.stream()
                .filter(event -> event.getLevel() == Level.WARN)
                .toList();
    }

    private DialCoreModelDto parse(String interfacesJson) {
        String json = "{\"object\":\"model\",\"id\":\"m1\"" + interfacesJson + "}";
        return objectMapper.readValue(json, DialCoreModelDto.class);
    }

    @Test
    @DisplayName("known values including typesafeSystemOne are kept in order")
    void keepsKnownValues() {
        DialCoreModelDto dto = parse(",\"interfaces\":[\"chat\",\"typesafeSystemOne\"]");

        assertThat(dto.getInterfaces()).containsExactly(InterfaceType.CHAT, InterfaceType.TYPESAFE_SYSTEM_ONE);
    }

    @Test
    @DisplayName("an unknown value among known ones is skipped and the rest are kept")
    void skipsUnknownAmongKnown() {
        DialCoreModelDto dto = parse(",\"interfaces\":[\"chat\",\"brand-new\",\"mcp\"]");

        assertThat(dto.getInterfaces()).containsExactly(InterfaceType.CHAT, InterfaceType.MCP);
    }

    @Test
    @DisplayName("only unknown values yield an empty list")
    void onlyUnknownYieldsEmptyList() {
        DialCoreModelDto dto = parse(",\"interfaces\":[\"brand-new\"]");

        assertThat(dto.getInterfaces()).isEmpty();
    }

    @Test
    @DisplayName("absent and explicit null interfaces stay null")
    void absentAndNullStayNull() {
        assertThat(parse("").getInterfaces()).isNull();
        assertThat(parse(",\"interfaces\":null").getInterfaces()).isNull();
    }

    @Test
    @DisplayName("null array elements are skipped")
    void skipsNullElements() {
        DialCoreModelDto dto = parse(",\"interfaces\":[null,\"chat\"]");

        assertThat(dto.getInterfaces()).containsExactly(InterfaceType.CHAT);
    }

    @Test
    @DisplayName("openaiDecisions and geminiDecisions are known values")
    void keepsDecisionsValues() {
        DialCoreModelDto dto = parse(",\"interfaces\":[\"openaiDecisions\",\"geminiDecisions\"]");

        assertThat(dto.getInterfaces())
                .containsExactly(InterfaceType.OPEN_AI_DECISIONS, InterfaceType.GEMINI_DECISIONS);
    }

    @Test
    @DisplayName("non-string array elements are skipped silently without a warning")
    void skipsNonStringElementsSilently() {
        DialCoreModelDto dto = parse(",\"interfaces\":[1,{\"a\":1},true,\"chat\"]");

        assertThat(dto.getInterfaces()).containsExactly(InterfaceType.CHAT);
        assertThat(warnings()).isEmpty();
    }

    @Test
    @DisplayName("a non-array interfaces value fails with a mismatch error")
    void nonArrayInterfacesFails() {
        assertThatThrownBy(() -> parse(",\"interfaces\":\"chat\""))
                .isInstanceOf(DatabindException.class)
                .hasMessageContaining("expected array");
    }

    @Test
    @DisplayName("an unknown value is WARN-logged once however many times it appears")
    void warnsOncePerDistinctUnknownValue() {
        parse(",\"interfaces\":[\"brand-new\",\"brand-new\"]");
        parse(",\"interfaces\":[\"brand-new\",\"other-new\"]");

        assertThat(warnings())
                .extracting(event -> event.getMessage().getFormattedMessage())
                .containsExactly(
                        "Ignoring unknown DIAL Core interface type 'brand-new'",
                        "Ignoring unknown DIAL Core interface type 'other-new'");
    }

    @Test
    @DisplayName("no more than MAX_REMEMBERED_UNKNOWN_VALUES distinct unknown values are ever warned about")
    void capsRememberedUnknownValues() {
        int cap = LenientInterfaceTypeListDeserializer.MAX_REMEMBERED_UNKNOWN_VALUES;
        for (int i = 0; i < cap + 5; i++) {
            parse(",\"interfaces\":[\"unknown-" + i + "\"]");
        }

        assertThat(warnings()).hasSize(cap);
        assertThat(LenientInterfaceTypeListDeserializer.WARNED_UNKNOWN_VALUES).hasSize(cap);
    }

    /** The project logs through Log4j2, so the captured events come from a Log4j2 appender. */
    private static final class CapturingAppender extends AbstractAppender {

        private final List<LogEvent> events = new ArrayList<>();

        private CapturingAppender() {
            super("capturing", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            events.add(event.toImmutable());
        }
    }
}
