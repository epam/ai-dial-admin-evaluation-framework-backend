package com.epam.aidial.evaluation.client.dialcore.dto;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ValueDeserializer;

/**
 * Lenient parser for the {@code interfaces} array of DIAL Core deployment payloads. DIAL Core is an external contract
 * that may introduce new interface values at any time; a value this version does not know is skipped (WARN logged once
 * per distinct value) so a single new value cannot fail the whole deployment list. Strict parsing of user input stays
 * in {@link InterfaceType#fromValue(String)}.
 */
@Slf4j
public class LenientInterfaceTypeListDeserializer extends ValueDeserializer<List<InterfaceType>> {

    /** Upper bound on remembered unknown values so a misbehaving upstream cannot grow the set unbounded. */
    static final int MAX_REMEMBERED_UNKNOWN_VALUES = 64;

    /** Package-private so tests in this package ({@code LenientInterfaceTypeListDeserializerTest}, {@code DialCoreDeploymentDtoDeserializationTest}) can reset it between cases. */
    static final Set<String> WARNED_UNKNOWN_VALUES = ConcurrentHashMap.newKeySet();

    @Override
    public List<InterfaceType> deserialize(JsonParser p, DeserializationContext ctxt) {
        if (p.currentToken() == JsonToken.VALUE_NULL) {
            return null;
        }
        final JsonNode tree = p.readValueAsTree();
        if (!tree.isArray()) {
            return ctxt.reportInputMismatch(
                    this, "Cannot deserialize interfaces: expected array, got %s", tree.getNodeType());
        }
        final List<InterfaceType> result = new ArrayList<>(tree.size());
        for (JsonNode element : tree) {
            if (!element.isString()) {
                continue;
            }
            final String value = element.asString();
            InterfaceType.findByValue(value).ifPresentOrElse(result::add, () -> warnOnce(value));
        }
        return result;
    }

    @Override
    public List<InterfaceType> getNullValue(DeserializationContext ctxt) {
        return null;
    }

    private static void warnOnce(String value) {
        if (WARNED_UNKNOWN_VALUES.size() < MAX_REMEMBERED_UNKNOWN_VALUES && WARNED_UNKNOWN_VALUES.add(value)) {
            log.warn("Ignoring unknown DIAL Core interface type '{}'", value);
        }
    }
}
