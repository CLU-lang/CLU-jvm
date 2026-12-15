package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class JsonTest {

    @Test
    void parsesEveryKindOfValue() {
        Object v = Json.parse(" {\"a\": [1, -2, 3.5, 1e3, true, false, null], \"b\": {\"c\": \"x\"}, \"d\": []} ");
        Map<String, Object> want = new LinkedHashMap<>();
        want.put("a", Arrays.asList(1L, -2L, 3.5, 1000.0, true, false, null));
        want.put("b", Map.of("c", "x"));
        want.put("d", List.of());
        assertEquals(want, v);
    }

    @Test
    void parsesEscapes() {
        assertEquals("q\" b\\ s/ \b\f\n\r\t \u00e9 \u20ac", Json.parse("\"q\\\" b\\\\ s\\/ \\b\\f\\n\\r\\t \\u00e9 \\u20AC\""));
    }

    @Test
    void largeIntegersBecomeDoubles() {
        assertEquals(Long.MAX_VALUE, Json.parse("9223372036854775807"));
        assertEquals(1e19, Json.parse("10000000000000000000"));
    }

    @Test
    void writesWhatItParses() {
        String text = "{\"id\":7,\"s\":\"a\\\"b\\\\c\\n\\u0001\u00e4\",\"l\":[1,2.5,true,null],\"o\":{}}";
        assertEquals(text, Json.write(Json.parse(text)));
    }

    @Test
    void writesWholeDoublesAsIntegers() {
        assertEquals("[3,3.25,-0.5]", Json.write(List.of(3.0, 3.25, -0.5)));
    }

    @Test
    void objectLeavesOutNullValues() {
        assertEquals("{\"a\":1}", Json.write(Json.object("a", 1, "b", null)));
    }

    @Test
    void rejectsMalformedText() {
        for (String bad : List.of("", "{", "[1,]", "{\"a\" 1}", "\"abc", "tru", "1 2", "{\"a\":1,}", "\"\\x\"",
                "\"a\nb\"", "-", "[" .repeat(1000))) {
            assertThrows(Json.JsonException.class, () -> Json.parse(bad), bad);
        }
    }
}
