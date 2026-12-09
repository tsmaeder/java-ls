/**
 * Copyright 2026 by Castle Ridge Software GmbH
 *
 * Author: Thomas Mäder, Castle Ridge Software
 *
 */
package ch.castleridge.javals.indexing.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class StringTableTest {

    @Test
    void internNullIsZero() {
        assertEquals(0, StringTable.intern(null));
        assertNull(StringTable.get(0));
    }

    @Test
    void internIsStable() {
        int a = StringTable.intern("java/lang/Object");
        int b = StringTable.intern("java/lang/Object");
        assertEquals(a, b);
        assertEquals("java/lang/Object", StringTable.get(a));
        assertTrue(a > 0);
    }

    @Test
    void formatStatsIncludesImpl() {
        StringTable.intern("stats-probe-" + System.nanoTime());
        String stats = StringTable.formatStats();
        assertTrue(stats.startsWith("StringTable["), stats);
        assertTrue(stats.contains("internCalls="), stats);
        assertTrue(stats.contains("backendCalls="), stats);
    }

    @Test
    void repeatedInternSameThreadSharesId() {
        String key = "tl-cache-probe-" + System.nanoTime();
        int a = StringTable.intern(key);
        int b = StringTable.intern(key);
        assertEquals(a, b);
        assertEquals(key, StringTable.get(a));
    }
}
