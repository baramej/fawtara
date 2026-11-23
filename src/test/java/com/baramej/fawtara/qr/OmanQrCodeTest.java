package com.baramej.fawtara.qr;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;

/** Golden vectors — Oman Solution Architecture v1.0.3, §4.2 and Appendix D. */
class OmanQrCodeTest {

    private static final OmanQrCode.Fields B2C = OmanQrCode.standard(
            "INVOICE-01", "بائع", "OM1234567891", "2026-05-13", "18:31:00", "302.340", "14.520");

    private static final OmanQrCode.Fields PM = OmanQrCode.profitMargin(
            "INVOICE-01", "بائع", "OM1234567892", "2026-05-13", "18:30:00", "1032.210");

    @Test
    void sellerUuid_b2c_matchesSpec() {
        assertEquals("1.1|01|INVOICE-01|بائع|OM1234567891|2026-05-13|18:31:00|302.340|14.520",
                OmanQrCode.sellerUuidInput(B2C));
        assertEquals("454cb7ea-f1f7-5b69-9e0b-756f002efa52", OmanQrCode.sellerUuid(B2C));
    }

    @Test
    void sellerUuid_profitMargin_matchesSpec() {
        assertEquals("9724a780-2360-502a-b6a2-201bf0f068c6", OmanQrCode.sellerUuid(PM));
    }

    @Test
    void sellerUuid_isUppercased() {
        var lower = OmanQrCode.standard("inv-01", "Acme llc", "OM1234567891",
                "2026-05-13", "18:31:00", "1.000", "0.050");
        var upper = OmanQrCode.standard("INV-01", "ACME LLC", "OM1234567891",
                "2026-05-13", "18:31:00", "1.000", "0.050");
        assertEquals(OmanQrCode.sellerUuid(upper), OmanQrCode.sellerUuid(lower));
    }

    @Test
    void tlv_profitMargin_byteIdenticalToSpecBase64() {
        // Spec App. D "Example TLV Building - Profit Margin PINT Invoice", Step 2 result
        String spec = "AQMxLjECAjAyAwpJTlZPSUNFLTAxBAjYqNin2KbYuQUMT00xMjM0NTY3ODkyBgoyMDI2LTA1LTEzBwgxODozMDowMAgIMTAzMi4yMTAJJDk3MjRhNzgwLTIzNjAtNTAyYS1iNmEyLTIwMWJmMGYwNjhjNg==";
        assertEquals(spec, OmanQrCode.tlvBase64(PM, OmanQrCode.sellerUuid(PM)));
    }

    @Test
    void tlv_b2c_followsSpecFieldTable() {
        // Built from the spec field table (the printed B2C Base64 in App. D is internally inconsistent)
        String expected = "AQMxLjECAjAxAwpJTlZPSUNFLTAxBAjYqNin2KbYuQUMT00xMjM0NTY3ODkxBgoyMDI2LTA1LTEzBwgxODozMTowMAgHMzAyLjM0MAkGMTQuNTIwCiQ0NTRjYjdlYS1mMWY3LTViNjktOWUwYi03NTZmMDAyZWZhNTI=";
        assertEquals(expected, OmanQrCode.tlvBase64(B2C, OmanQrCode.sellerUuid(B2C)));
    }

    @Test
    void tlv_tagsInOrder_b2c() {
        byte[] b = Base64.getDecoder().decode(OmanQrCode.tlvBase64(B2C, OmanQrCode.sellerUuid(B2C)));
        int pos = 0, expectedTag = 1;
        while (pos < b.length) {
            assertEquals(expectedTag++, b[pos]);
            pos += 2 + (b[pos + 1] & 0xff);
        }
        assertEquals(11, expectedTag, "B2C QR must contain exactly tags 1..10");
    }

    @Test
    void tlv_rejectsOver700Chars() {
        var huge = OmanQrCode.standard("X".repeat(200), "Y".repeat(250), "OM1234567891",
                "2026-05-13", "18:31:00", "1.000", "0.050");
        assertThrows(IllegalArgumentException.class, () -> OmanQrCode.tlvBase64(huge, OmanQrCode.sellerUuid(huge)));
    }
}