package dev.toonformat.jtoon;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.node.DoubleNode;

/**
 * Tests that NaN and the infinities become null wherever they are.
 */
@Tag("unit")
class NonFiniteNumbersTest {

    record Reading(String sensor, double value, float limit) {
    }

    record Report(List<Reading> readings) {
    }

    @ParameterizedTest
    @ValueSource(doubles = {Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY})
    @DisplayName("in a record")
    void inRecord(final double value) {
        assertEquals("sensor: a\nvalue: null\nlimit: null",
            JToon.encode(new Reading("a", value, (float) value)));
    }

    @Test
    @DisplayName("in a table of records")
    void inTable() {
        final Report report = new Report(List.of(new Reading("a", 1.5, 2), new Reading("b", Double.NaN, 2)));
        assertEquals("readings[2]{sensor,value,limit}:\n  a,1.5,2\n  b,null,2", JToon.encode(report));
    }

    @Test
    @DisplayName("a record is written like a map with the same values")
    void sameAsMap() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("sensor", "a");
        map.put("value", Double.NaN);
        map.put("limit", Float.POSITIVE_INFINITY);
        assertEquals(JToon.encode(map), JToon.encode(new Reading("a", Double.NaN, Float.POSITIVE_INFINITY)));
    }

    @Test
    @DisplayName("as a JsonNode")
    void asJsonNode() {
        assertEquals("null", JToon.encode(DoubleNode.valueOf(Double.NaN)));
    }
}
