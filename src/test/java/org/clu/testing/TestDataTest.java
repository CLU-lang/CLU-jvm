package org.clu.testing;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class TestDataTest {

    @Test
    void testDataIsComplete() {
        assertEquals(252, TestData.corpusSources().size(), "corpus programs");
        assertEquals(222, TestData.goldenSources().size(), "golden cases");
    }
}
