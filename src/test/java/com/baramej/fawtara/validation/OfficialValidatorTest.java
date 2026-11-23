package com.baramej.fawtara.validation;

import com.baramej.fawtara.validation.OfficialValidator.Profile;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** Golden tests: the official OTA examples must pass, known defects must be caught. */
class OfficialValidatorTest {

    private static OfficialValidator validator;

    @BeforeAll
    static void setUp() {
        validator = new OfficialValidator();
        validator.init();
    }

    private static String res(String name) throws Exception {
        try (var in = OfficialValidatorTest.class.getResourceAsStream("/validation-examples/" + name)) {
            assertNotNull(in, "missing test resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void officialFullInvoice_isValid() throws Exception {
        var r = validator.validate(Profile.BILLING, res("FullInvoice.xml"));
        assertTrue(r.isValid(), () -> "unexpected: " + r.findings());
    }

    @Test
    void officialSimplifiedInvoice_isValid() throws Exception {
        var r = validator.validate(Profile.BILLING, res("SimplifiedTaxInvoice.xml"));
        assertTrue(r.isValid(), () -> "unexpected: " + r.findings());
    }

    @Test
    void officialTdd_isValid() throws Exception {
        var r = validator.validate(Profile.TDD, res("standard-invoice-tdd.xml"));
        assertTrue(r.isValid(), () -> "unexpected: " + r.findings());
    }

    @Test
    void missingIssueTime_isRejected() throws Exception {
        String bad = res("FullInvoice.xml").replaceFirst("<cbc:IssueTime>[^<]*</cbc:IssueTime>", "");
        var r = validator.validate(Profile.BILLING, bad);
        assertFalse(r.isValid());
        assertTrue(r.findings().stream().anyMatch(f -> "ALIGNED-IBRP-016-OM".equals(f.ruleId())));
    }

    @Test
    void billingInvoice_failsSelfBillingRules() throws Exception {
        var r = validator.validate(Profile.SELF_BILLING, res("FullInvoice.xml"));
        assertTrue(r.findings().stream().anyMatch(f -> "ALIGNED-IBRP-001-OM".equals(f.ruleId())));
    }

    @Test
    void notWellFormed_isFatal() {
        var r = validator.validate(Profile.BILLING, "<Invoice>");
        assertFalse(r.isValid());
    }
}