package org.clu.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class LineMapTest {

    @Test
    void everyKindOfLineBreakEndsALine() {
        LineMap m = new LineMap("ab\ncd\r\nef\rgh");
        assertEquals(4, m.lineCount());
        assertEquals(0, m.offset(0, 0));
        assertEquals(3, m.offset(1, 0));
        assertEquals(7, m.offset(2, 0));
        assertEquals(10, m.offset(3, 0));
        for (int offset = 0; offset <= m.text().length(); offset++) {
            int line = m.line(offset);
            int character = m.character(offset);
            boolean inBreak = offset == 5 + 1; // between \r and \n
            if (!inBreak) {
                assertEquals(offset, m.offset(line, character), "offset " + offset);
            }
        }
        assertEquals(1, m.line(6));
        assertEquals(2, m.character(6));
    }

    @Test
    void clampsPositionsPastTheEnd() {
        LineMap m = new LineMap("abc\ndef\n");
        assertEquals(3, m.lineCount());
        assertEquals(3, m.offset(0, 99));
        assertEquals(8, m.offset(2, 5));
        assertEquals(8, m.offset(17, 0));
        assertEquals(0, m.offset(-1, 3));
        assertEquals(2, m.line(8));
        assertEquals(0, m.character(8));
        assertEquals(2, m.line(100));
    }

    @Test
    void emptyText() {
        LineMap m = new LineMap("");
        assertEquals(1, m.lineCount());
        assertEquals(0, m.offset(0, 4));
        assertEquals(0, m.line(0));
    }

    @Test
    void charactersAreUtf16Units() {
        LineMap m = new LineMap("a\uD83D\uDE00b");
        assertEquals(3, m.character(3));
        assertEquals(3, m.offset(0, 3));
    }
}
