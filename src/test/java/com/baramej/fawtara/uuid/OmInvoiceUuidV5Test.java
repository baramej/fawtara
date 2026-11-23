package com.baramej.fawtara.uuid;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OmInvoiceUuidV5Test {

    @Test
    void goldenVector_confirmedVariant() {
        assertDoesNotThrow(OmInvoiceUuidV5::selfTest);
        assertEquals("0248 OM1122334455 380 INV-2026-69 2026-07-08 100.00 2100.00",
                OmInvoiceUuidV5.buildName("0248", "OM1122334455", "380", "INV-2026-69",
                        "2026-07-08", "100.00", "2100.00", null));
    }

    @Test
    void profitMargin_appendsTotalDue() {
        String name = OmInvoiceUuidV5.buildName("0248", "OM1122334455", "380", "PM-1",
                "2026-07-08", "0.00", "1000.00", "1050.00");
        assertTrue(name.endsWith(" 1050.00"));
    }

    @Test
    void trimsWhitespace() {
        assertEquals(
                OmInvoiceUuidV5.generate("0248", "OM1122334455", "380", "INV-1", "2026-07-08", "5.00", "105.00"),
                OmInvoiceUuidV5.generate(" 0248", "OM1122334455\t", "380", " INV-1 ", "2026-07-08", "5.00", "105.00 "));
    }

    @Test
    void missingMandatory_throws() {
        assertThrows(IllegalArgumentException.class, () ->
                OmInvoiceUuidV5.generate("0248", "OM1122334455", "380", "", "2026-07-08", "5.00", "105.00"));
    }
}