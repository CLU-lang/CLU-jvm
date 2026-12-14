package org.clu.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.junit.jupiter.api.Test;

class NamesTest {

    @Test
    void lowerCaseNamesStayReadable() {
        assertEquals("clu.i.u$2estart_up", Names.className("u.start_up"));
    }

    @Test
    void namesDifferEvenWhenCaseIsIgnored() {
        List<String> keys = List.of("u.Foo", "u.foo", "u.FOO", "u.f^oo", "u.$46oo", "u.stack[int]$push",
                "u.stack[@int]$push", "l.table[string,int]$lookup", "u.f[\"a,b\"]", "u.f[\"a\",\"b\"]");
        Set<String> folded = new HashSet<>();
        for (String k : keys) {
            String name = Names.className(k);
            assertTrue(name.chars().noneMatch(c -> c >= 'A' && c <= 'Z'), name);
            assertTrue(folded.add(name.toLowerCase(Locale.ROOT)), "two keys give " + name);
        }
    }

    @Test
    void keysAreReadBackFromNames() {
        List<String> keys = List.of("u.Foo", "u.f^oo", "u.$46oo", "u.stack[int]$push", "l.table[string,int]$lookup",
                "u.f[\"a,b\u00e9\"]", "c.u.upto|b.u.start_up#0", "g.j.array[@Thing]$print", "u.f['\u0100']");
        for (String k : keys) {
            assertEquals(k, Names.key(Names.className(k)));
        }
        String hashed = Names.className("u.f[" + "array[".repeat(60) + "int" + "]".repeat(60) + "]");
        assertTrue(Names.isHashed(hashed), hashed);
        assertEquals(null, Names.key(hashed));
        assertTrue(!Names.isHashed(Names.className("u.h")));
    }

    @Test
    void longKeysAreHashed() {
        String key = "u.f[" + "array[".repeat(60) + "int" + "]".repeat(60) + "]";
        String name = Names.className(key);
        assertTrue(name.length() < 50, name);
        assertNotEquals(name, Names.className(key + " "));
        assertEquals(name, Names.className(key));
    }
}
