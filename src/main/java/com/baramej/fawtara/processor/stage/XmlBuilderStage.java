package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.entity.InvoiceVatBreakdown;
import com.baramej.fawtara.processor.ProcessingContext;
import com.helger.ubl21.UBL21Marshaller;
import lombok.extern.slf4j.Slf4j;
import oasis.names.specification.ubl.schema.xsd.commonaggregatecomponents_21.*;
import oasis.names.specification.ubl.schema.xsd.commonbasiccomponents_21.*;
import oasis.names.specification.ubl.schema.xsd.creditnote_21.CreditNoteType;
import oasis.names.specification.ubl.schema.xsd.invoice_21.InvoiceType;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

/**
 * Stage 4 — UBL 2.1 XML Builder.
 *
 * Builds either:
 *   - InvoiceType  for 380 (Tax Invoice) and 389 (Self-Billing)
 *   - CreditNoteType for 381 (Credit Note)
 *
 * All dummy values removed. Production rules applied.
 */
@Component
@Slf4j
public class XmlBuilderStage {

    private static final String CUSTOMIZATION_ID_BILLING = "urn:peppol:pint:billing-1@om-1";
    private static final String PROFILE_ID_BILLING        = "urn:peppol:bis:billing";
    private static final String CUSTOMIZATION_ID_SELFBILLING = "urn:peppol:pint:selfbilling-1@om-1";
    private static final String PROFILE_ID_SELFBILLING        = "urn:peppol:bis:selfbilling";

    private String customizationId(Invoice inv) {
        return isSelfBilling(inv) ? CUSTOMIZATION_ID_SELFBILLING : CUSTOMIZATION_ID_BILLING;
    }
    private String profileId(Invoice inv) {
        return isSelfBilling(inv) ? PROFILE_ID_SELFBILLING : PROFILE_ID_BILLING;
    }
    private boolean isSelfBilling(Invoice inv) {
        String t = inv.getInvoiceTypeCode();
        return "389".equals(t) || "261".equals(t);
    }
    private static final String EAS_SCHEME = "0248";
    private static final String TAX_SCHEME = "VAT";

    public void execute(ProcessingContext ctx) {
        Invoice inv = ctx.getInvoice();
        try {
            boolean isCreditNote = "381".equals(inv.getInvoiceTypeCode()) || "261".equals(inv.getInvoiceTypeCode());
            String xml = isCreditNote ? buildCreditNote(ctx) : buildInvoice(ctx);

            if (xml == null) {
                throw new RuntimeException("Marshaller returned null");
            }

            ctx.setUnsignedXml(xml);
            log.info("UBL XML built — uuid: {}, type: {}, length: {}",
                    inv.getInvoiceUuid(),
                    inv.getInvoiceTypeCode(),
                    xml.length());

        } catch (Exception e) {
            ctx.setShouldContinue(true);
            ctx.setFailureStatus("XML_BUILD_FAILED");
            ctx.setFailureReason("UBL XML build failed: " + e.getMessage());
            log.error("UBL XML build failed — uuid: {}",
                    inv.getInvoiceUuid(), e);
        }
    }

    // ── Invoice (380 / 389) ───────────────────────────────────────

    private String buildInvoice(ProcessingContext ctx) {
        Invoice inv = ctx.getInvoice();
        List<InvoiceLine> lines = ctx.getLines();
        List<InvoiceVatBreakdown> vatBreakdown = ctx.getVatBreakdown();

        InvoiceType invoice = new InvoiceType();
        invoice.setCustomizationID(
                new CustomizationIDType(customizationId(inv)));
        invoice.setProfileID(new ProfileIDType(profileId(inv)));
        invoice.setID(new IDType(inv.getInvoiceNumber()));

        // BTOM-002 — Invoice UUID v5 (computed in Stage 3, NOT random)
        invoice.setUUID(new UUIDType(inv.getInvoiceUuidV5()));

        invoice.setIssueDate(new IssueDateType(inv.getIssueDate()));

        if (inv.getIssueTime() != null) {
            invoice.setIssueTime(new IssueTimeType(
                    OffsetTime.of(LocalTime.parse(inv.getIssueTime()),
                            ZoneOffset.UTC).toLocalTime()));
        }

        if (inv.getPaymentDueDate() != null) {
            invoice.setDueDate(
                    new DueDateType(inv.getPaymentDueDate()));
        }

        // IBT-003 + BTOM-001
        InvoiceTypeCodeType typeCode =
                new InvoiceTypeCodeType(inv.getInvoiceTypeCode());
        typeCode.setName(
                buildTransactionTypeBitmap(inv.getTransactionType(), isSelfBilling(inv)));
        invoice.setInvoiceTypeCode(typeCode);

        if (inv.getInvoiceNote() != null) {
            invoice.addNote(new NoteType(inv.getInvoiceNote()));
        }

        if (inv.getTaxPointDate() != null) {
            invoice.setTaxPointDate(
                    new TaxPointDateType(inv.getTaxPointDate()));
        }

        invoice.setDocumentCurrencyCode(
                new DocumentCurrencyCodeType(inv.getCurrencyCode()));

        if (inv.getTaxAccountingCurrency() != null) {
            invoice.setTaxCurrencyCode(
                    new TaxCurrencyCodeType(
                            inv.getTaxAccountingCurrency()));
        }

        if (inv.getBuyerReference() != null) {
            invoice.setBuyerReference(
                    new BuyerReferenceType(inv.getBuyerReference()));
        }

        if (inv.getPurchaseOrderRef() != null) {
            OrderReferenceType orderRef = new OrderReferenceType();
            orderRef.setID(new IDType(inv.getPurchaseOrderRef()));
            invoice.setOrderReference(orderRef);
        }

        if (inv.getContractReference() != null) {
            DocumentReferenceType contractRef =
                    new DocumentReferenceType();
            contractRef.setID(new IDType(inv.getContractReference()));
            invoice.addContractDocumentReference(contractRef);
        }

        if (inv.getPrecedingInvoiceNumber() != null) {
            invoice.addBillingReference(
                    buildBillingReference(inv));
        }

        invoice.setAccountingSupplierParty(buildSellerParty(inv));
        invoice.setAccountingCustomerParty(buildBuyerParty(inv));

        DeliveryType delivery = buildDelivery(inv);
        if (delivery != null) {
            invoice.addDelivery(delivery);   // or creditNote.addDelivery(delivery);
        }

        if (inv.getPaymentMeansCode() != null) {
            invoice.addPaymentMeans(buildPaymentMeans(inv));
        }

        if (inv.getPaymentTerms() != null) {
            PaymentTermsType pt = new PaymentTermsType();
            pt.addNote(new NoteType(inv.getPaymentTerms()));
            invoice.addPaymentTerms(pt);
        }

        invoice.addTaxTotal(buildTaxTotal(inv, vatBreakdown));
        invoice.setLegalMonetaryTotal(buildLegalMonetaryTotal(inv));

        for (InvoiceLine line : lines) {
            invoice.addInvoiceLine(
                    buildInvoiceLine(line, inv.getCurrencyCode()));
        }

        return UBL21Marshaller.invoice()
                .setFormattedOutput(true)
                .getAsString(invoice);
    }

    // ── Credit Note (381) ─────────────────────────────────────────

    private String buildCreditNote(ProcessingContext ctx) {
        Invoice inv = ctx.getInvoice();
        List<InvoiceLine> lines = ctx.getLines();
        List<InvoiceVatBreakdown> vatBreakdown = ctx.getVatBreakdown();

        CreditNoteType creditNote = new CreditNoteType();
        creditNote.setCustomizationID(
                new CustomizationIDType(customizationId(inv)));
        creditNote.setProfileID(new ProfileIDType(profileId(inv)));
        creditNote.setID(new IDType(inv.getInvoiceNumber()));

        // BTOM-002 — UUID v5 (same algorithm as invoice)
        creditNote.setUUID(new UUIDType(inv.getInvoiceUuidV5()));

        creditNote.setIssueDate(
                new IssueDateType(inv.getIssueDate()));

        if (inv.getIssueTime() != null) {
            creditNote.setIssueTime(new IssueTimeType(
                    OffsetTime.of(LocalTime.parse(inv.getIssueTime()),
                            ZoneOffset.UTC).toLocalTime()));
        }

        // CreditNoteTypeCode + BTOM-001
        CreditNoteTypeCodeType cnTypeCode =
                new CreditNoteTypeCodeType(inv.getInvoiceTypeCode());
        cnTypeCode.setName(
                buildTransactionTypeBitmap(inv.getTransactionType(), isSelfBilling(inv)));
        creditNote.setCreditNoteTypeCode(cnTypeCode);

        if (inv.getInvoiceNote() != null) {
            creditNote.addNote(new NoteType(inv.getInvoiceNote()));
        }

        creditNote.setDocumentCurrencyCode(
                new DocumentCurrencyCodeType(inv.getCurrencyCode()));

        if (inv.getTaxAccountingCurrency() != null) {
            creditNote.setTaxCurrencyCode(
                    new TaxCurrencyCodeType(
                            inv.getTaxAccountingCurrency()));
        }

        // IBG-03 — Preceding invoice (MANDATORY for credit notes)
        if (inv.getPrecedingInvoiceNumber() != null) {
            creditNote.addBillingReference(
                    buildBillingReference(inv));
        }

        if (inv.getContractReference() != null) {
            DocumentReferenceType contractRef =
                    new DocumentReferenceType();
            contractRef.setID(new IDType(inv.getContractReference()));
            creditNote.addContractDocumentReference(contractRef);
        }

        creditNote.setAccountingSupplierParty(buildSellerParty(inv));
        creditNote.setAccountingCustomerParty(buildBuyerParty(inv));

        creditNote.addTaxTotal(buildTaxTotal(inv, vatBreakdown));
        creditNote.setLegalMonetaryTotal(buildLegalMonetaryTotal(inv));

        for (InvoiceLine line : lines) {
            creditNote.addCreditNoteLine(
                    buildCreditNoteLine(line, inv.getCurrencyCode()));
        }

        return UBL21Marshaller.creditNote()
                .setFormattedOutput(true)
                .getAsString(creditNote);
    }

    // ── BTOM-001 Transaction type bitmap ─────────────────────────
    // 20-char string of  'X'
    // Position 1 = Full Tax Invoice (B2B, B2G)
    // Position 2 = Simplified Invoice (B2C)

    private String buildTransactionTypeBitmap(String transactionType, boolean isSelfBilling) {
        char[] bitmap = new char[20];
        Arrays.fill(bitmap, '0');
        if ("B2C".equals(transactionType)) {
            bitmap[1] = '1'; // Position 2 — Simplified Invoice
        } else {
            bitmap[0] = '1'; // Position 1 — Full Tax Invoice
        }
        if (isSelfBilling) {
            bitmap[2] = '1'; // Position 3 — Self-Billed (additive, not exclusive)
        }
        return new String(bitmap);
    }

    // ── Billing reference (IBG-03) ────────────────────────────────

    private BillingReferenceType buildBillingReference(Invoice inv) {
        BillingReferenceType billingRef = new BillingReferenceType();
        DocumentReferenceType docRef = new DocumentReferenceType();

        // IBT-025 — Preceding invoice number
        docRef.setID(new IDType(inv.getPrecedingInvoiceNumber()));

        // IBT-026 — Preceding invoice issue date
        if (inv.getPrecedingInvoiceDate() != null) {
            docRef.setIssueDate(new IssueDateType(
                    inv.getPrecedingInvoiceDate()));
        }

        // BTOM-031 — Preceding invoice UUID v5 (MANDATORY for 381)
        if (inv.getPrecedingInvoiceUuid() != null) {
            docRef.setUUID(new UUIDType(inv.getPrecedingInvoiceUuid()));
        }

        // BTOM-032 — Credit note reason code (MANDATORY for 381)
        // Maps to cbc:DocumentStatusCode per Schematron XPath
        if (inv.getPrecedingReasonCode() != null) {
            docRef.setDocumentStatusCode(
                    new DocumentStatusCodeType(
                            inv.getPrecedingReasonCode()));
        }

        billingRef.setInvoiceDocumentReference(docRef);
        return billingRef;
    }

    // ── Seller party (IBG-04) ─────────────────────────────────────

    private SupplierPartyType buildSellerParty(Invoice inv) {
        SupplierPartyType supplierParty = new SupplierPartyType();
        // BTOM-004 — Seller UUID, required when buyer VATIN = 997770000099
        if (inv.getSellerUuid() != null && !inv.getSellerUuid().isBlank()) {
            supplierParty.addAdditionalAccountID(
                    new AdditionalAccountIDType(inv.getSellerUuid()));
        }

        PartyType party = new PartyType();

        EndpointIDType endpointID =
                new EndpointIDType(inv.getSellerVatin());
        endpointID.setSchemeID(EAS_SCHEME);
        party.setEndpointID(endpointID);

        PartyNameType partyName = new PartyNameType();
        partyName.setName(new NameType(
                inv.getSellerTradingName() != null
                        ? inv.getSellerTradingName()
                        : inv.getSellerName()));
        party.addPartyName(partyName);

        // IBR-010-OM — all 3 address lines required, no fallbacks
        party.setPostalAddress(buildAddress(
                inv.getSellerAddressLine1(),
                inv.getSellerAddressLine2(),
                inv.getSellerAddressLine3(),
                inv.getSellerCity(),
                inv.getSellerPostCode(),
                inv.getSellerCountrySubdivision(),
                inv.getSellerCountryCode()));

        PartyTaxSchemeType partyTaxScheme = new PartyTaxSchemeType();
        partyTaxScheme.setCompanyID(
                new CompanyIDType(inv.getSellerVatin()));
        partyTaxScheme.setTaxScheme(buildTaxScheme());
        party.addPartyTaxScheme(partyTaxScheme);

        PartyLegalEntityType partyLegal = new PartyLegalEntityType();
        partyLegal.setRegistrationName(
                new RegistrationNameType(inv.getSellerName()));
        party.addPartyLegalEntity(partyLegal);

        // IBR-011-OM — phone mandatory, validated in Stage 2
        party.setContact(buildContact(
                inv.getSellerContactName(),
                inv.getSellerContactPhone(),
                inv.getSellerContactEmail()));

        supplierParty.setParty(party);
        return supplierParty;
    }

    // ── Buyer party (IBG-07) ──────────────────────────────────────

    private CustomerPartyType buildBuyerParty(Invoice inv) {
        CustomerPartyType customerParty = new CustomerPartyType();
        PartyType party = new PartyType();

        // IBT-049 — routing decides: real buyer PID, explicit foreign PID or substitute 99777000009x
        String epScheme = EAS_SCHEME;
        String epValue  = inv.getBuyerVatin();
        String rp = inv.getReceiverParticipantId();
        if (rp != null && rp.indexOf(':') > 0) {
            epScheme = rp.substring(0, rp.indexOf(':'));
            epValue  = rp.substring(rp.indexOf(':') + 1);
        }
        EndpointIDType endpointID = new EndpointIDType(epValue);
        endpointID.setSchemeID(epScheme);
        party.setEndpointID(endpointID);

        PartyNameType partyName = new PartyNameType();
        partyName.setName(new NameType(inv.getBuyerName()));
        party.addPartyName(partyName);

        // B2C defaults already applied in InvoiceService
        // Line2/Line3 default to N/A for B2C (set in InvoiceService)
        String line1 = inv.getBuyerAddressLine1() != null
                ? inv.getBuyerAddressLine1() : "N/A";
        String line2 = inv.getBuyerAddressLine2() != null
                ? inv.getBuyerAddressLine2() : "N/A";
        String line3 = inv.getBuyerAddressLine3() != null
                ? inv.getBuyerAddressLine3() : "N/A";
        String city = inv.getBuyerCity() != null
                ? inv.getBuyerCity() : "Muscat";
        String postCode = inv.getBuyerPostCode() != null
                ? inv.getBuyerPostCode() : "100";
        String country = inv.getBuyerCountryCode() != null
                ? inv.getBuyerCountryCode() : "OM";

        party.setPostalAddress(buildAddress(
                line1, line2, line3, city, postCode,
                inv.getBuyerCountrySubdivision(), country));

        // Do not add VAT scheme for B2C dummy VATIN
        if (inv.getBuyerVatin() != null
                && !"997770000099".equals(inv.getBuyerVatin())) {
            PartyTaxSchemeType partyTaxScheme =
                    new PartyTaxSchemeType();
            partyTaxScheme.setCompanyID(
                    new CompanyIDType(inv.getBuyerVatin()));
            partyTaxScheme.setTaxScheme(buildTaxScheme());
            party.addPartyTaxScheme(partyTaxScheme);
        }

        PartyLegalEntityType partyLegal = new PartyLegalEntityType();
        partyLegal.setRegistrationName(
                new RegistrationNameType(inv.getBuyerName()));
        party.addPartyLegalEntity(partyLegal);

        if (inv.getBuyerContactName() != null
                || inv.getBuyerContactEmail() != null
                || inv.getBuyerContactPhone() != null) {
            party.setContact(buildContact(
                    inv.getBuyerContactName(),
                    inv.getBuyerContactPhone(),
                    inv.getBuyerContactEmail()));
        }

        customerParty.setParty(party);
        return customerParty;
    }

    // ── Address ───────────────────────────────────────────────────

    private AddressType buildAddress(
            String line1, String line2, String line3,
            String city, String postCode,
            String countrySubdivision, String countryCode) {

        AddressType address = new AddressType();

        if (line1 != null) {
            address.setStreetName(new StreetNameType(line1));
        }
        if (line2 != null) {
            address.setAdditionalStreetName(
                    new AdditionalStreetNameType(line2));
        }
        if (line3 != null) {
            AddressLineType addressLine = new AddressLineType();
            addressLine.setLine(new LineType(line3));
            address.addAddressLine(addressLine);
        }
        if (city != null) {
            address.setCityName(new CityNameType(city));
        }
        if (postCode != null) {
            address.setPostalZone(new PostalZoneType(postCode));
        }
        if (countrySubdivision != null) {
            address.setCountrySubentity(
                    new CountrySubentityType(countrySubdivision));
        }

        CountryType country = new CountryType();
        country.setIdentificationCode(
                new IdentificationCodeType(
                        countryCode != null ? countryCode : "OM"));
        address.setCountry(country);

        return address;
    }

    // ── Contact ───────────────────────────────────────────────────

    private ContactType buildContact(
            String name, String phone, String email) {
        ContactType contact = new ContactType();
        if (name != null) contact.setName(new NameType(name));
        if (phone != null) contact.setTelephone(new TelephoneType(phone));
        if (email != null) contact.setElectronicMail(
                new ElectronicMailType(email));
        return contact;
    }

    // ── Payment means ─────────────────────────────────────────────

    private PaymentMeansType buildPaymentMeans(Invoice inv) {
        PaymentMeansType paymentMeans = new PaymentMeansType();
        paymentMeans.setPaymentMeansCode(
                new PaymentMeansCodeType(inv.getPaymentMeansCode()));
        if (inv.getPaymentAccountId() != null) {
            FinancialAccountType account = new FinancialAccountType();
            account.setID(new IDType(inv.getPaymentAccountId()));
            if (inv.getPaymentAccountName() != null) {
                account.setName(
                        new NameType(inv.getPaymentAccountName()));
            }
            paymentMeans.setPayeeFinancialAccount(account);
        }
        return paymentMeans;
    }

    // ── Tax total (IBG-23) ────────────────────────────────────────

    private TaxTotalType buildTaxTotal(
            Invoice inv,
            List<InvoiceVatBreakdown> vatBreakdown) {

        TaxTotalType taxTotal = new TaxTotalType();

        TaxAmountType totalTaxAmt = new TaxAmountType(
                inv.getTotalTaxAmount().setScale(2, RoundingMode.HALF_UP));
        totalTaxAmt.setCurrencyID(inv.getCurrencyCode());
        taxTotal.setTaxAmount(totalTaxAmt);

        for (InvoiceVatBreakdown vat : vatBreakdown) {
            TaxSubtotalType subtotal = new TaxSubtotalType();

            TaxableAmountType taxableAmt = new TaxableAmountType(
                    vat.getTaxableAmount().setScale(2, RoundingMode.HALF_UP));
            taxableAmt.setCurrencyID(inv.getCurrencyCode());
            subtotal.setTaxableAmount(taxableAmt);

            TaxAmountType taxAmt = new TaxAmountType(
                    vat.getTaxAmount().setScale(2, RoundingMode.HALF_UP));
            taxAmt.setCurrencyID(inv.getCurrencyCode());
            subtotal.setTaxAmount(taxAmt);

            TaxCategoryType taxCategory = new TaxCategoryType();
            taxCategory.setID(new IDType(vat.getVatCategoryCode()));
            if (vat.getVatRate() != null) {
                taxCategory.setPercent(new PercentType(vat.getVatRate()));
            }
            if (vat.getExemptionReasonText() != null) {
                taxCategory.addTaxExemptionReason(
                        new TaxExemptionReasonType(
                                vat.getExemptionReasonText()));
            }
            if (vat.getExemptionReasonCode() != null) {
                taxCategory.setTaxExemptionReasonCode(
                        new TaxExemptionReasonCodeType(
                                vat.getExemptionReasonCode()));
            }
            taxCategory.setTaxScheme(buildTaxScheme());
            subtotal.setTaxCategory(taxCategory);
            taxTotal.addTaxSubtotal(subtotal);
        }

        return taxTotal;
    }

    // ── Document totals (IBG-22) ──────────────────────────────────

    private MonetaryTotalType buildLegalMonetaryTotal(Invoice inv) {
        MonetaryTotalType lmt = new MonetaryTotalType();
        String currency = inv.getCurrencyCode();

        LineExtensionAmountType lineExt = new LineExtensionAmountType(
                inv.getSumOfLineNetAmounts()
                        .setScale(2, RoundingMode.HALF_UP));
        lineExt.setCurrencyID(currency);
        lmt.setLineExtensionAmount(lineExt);

        TaxExclusiveAmountType taxExcl = new TaxExclusiveAmountType(
                inv.getTotalAmountWithoutTax()
                        .setScale(2, RoundingMode.HALF_UP));
        taxExcl.setCurrencyID(currency);
        lmt.setTaxExclusiveAmount(taxExcl);

        TaxInclusiveAmountType taxIncl = new TaxInclusiveAmountType(
                inv.getTotalAmountWithTax()
                        .setScale(2, RoundingMode.HALF_UP));
        taxIncl.setCurrencyID(currency);
        lmt.setTaxInclusiveAmount(taxIncl);

        if (inv.getSumOfAllowances() != null) {
            AllowanceTotalAmountType allowances =
                    new AllowanceTotalAmountType(
                            inv.getSumOfAllowances()
                                    .setScale(2, RoundingMode.HALF_UP));
            allowances.setCurrencyID(currency);
            lmt.setAllowanceTotalAmount(allowances);
        }

        if (inv.getSumOfCharges() != null) {
            ChargeTotalAmountType charges =
                    new ChargeTotalAmountType(
                            inv.getSumOfCharges()
                                    .setScale(2, RoundingMode.HALF_UP));
            charges.setCurrencyID(currency);
            lmt.setChargeTotalAmount(charges);
        }

        PayableAmountType payable = new PayableAmountType(
                inv.getAmountDueForPayment()
                        .setScale(2, RoundingMode.HALF_UP));
        payable.setCurrencyID(currency);
        lmt.setPayableAmount(payable);

        return lmt;
    }

    // ── Invoice line (IBG-25) ─────────────────────────────────────

    private InvoiceLineType buildInvoiceLine(
            InvoiceLine line, String currency) {

        InvoiceLineType invoiceLine = new InvoiceLineType();
        invoiceLine.setID(new IDType(line.getLineId()));

        if (line.getLineNote() != null) {
            invoiceLine.addNote(new NoteType(line.getLineNote()));
        }

        InvoicedQuantityType qty =
                new InvoicedQuantityType(line.getQuantity());
        qty.setUnitCode(line.getUnitCode());
        invoiceLine.setInvoicedQuantity(qty);

        LineExtensionAmountType lineExt =
                new LineExtensionAmountType(line.getLineNetAmount());
        lineExt.setCurrencyID(currency);
        invoiceLine.setLineExtensionAmount(lineExt);

        if (line.getLinePeriodStartDate() != null
                || line.getLinePeriodEndDate() != null) {
            PeriodType period = new PeriodType();
            if (line.getLinePeriodStartDate() != null) {
                period.setStartDate(new StartDateType(
                        line.getLinePeriodStartDate()));
            }
            if (line.getLinePeriodEndDate() != null) {
                period.setEndDate(new EndDateType(
                        line.getLinePeriodEndDate()));
            }
            invoiceLine.addInvoicePeriod(period);
        }

        if (line.getPurchaseOrderLineRef() != null) {
            OrderLineReferenceType orderLineRef =
                    new OrderLineReferenceType();
            orderLineRef.setLineID(
                    new LineIDType(line.getPurchaseOrderLineRef()));
            invoiceLine.addOrderLineReference(orderLineRef);
        }

        invoiceLine.setItem(buildItem(line));
        invoiceLine.setPrice(buildPrice(line, currency));
        invoiceLine.setItemPriceExtension(
                buildPriceExtension(line));

        return invoiceLine;
    }

    // ── Credit note line ──────────────────────────────────────────

    private CreditNoteLineType buildCreditNoteLine(
            InvoiceLine line, String currency) {

        CreditNoteLineType cnLine = new CreditNoteLineType();
        cnLine.setID(new IDType(line.getLineId()));

        if (line.getLineNote() != null) {
            cnLine.addNote(new NoteType(line.getLineNote()));
        }

        // CreditedQuantity instead of InvoicedQuantity
        CreditedQuantityType qty =
                new CreditedQuantityType(line.getQuantity());
        qty.setUnitCode(line.getUnitCode());
        cnLine.setCreditedQuantity(qty);

        LineExtensionAmountType lineExt =
                new LineExtensionAmountType(line.getLineNetAmount());
        lineExt.setCurrencyID(currency);
        cnLine.setLineExtensionAmount(lineExt);

        cnLine.setItem(buildItem(line));
        cnLine.setPrice(buildPrice(line, currency));
        cnLine.setItemPriceExtension(buildPriceExtension(line));

        return cnLine;
    }

    // ── Delivery (IBG-13) ─────────────────────────────────────────

    private DeliveryType buildDelivery(Invoice inv) {
        String deliveryCountry = inv.getDeliveryCountryCode() != null
                ? inv.getDeliveryCountryCode()
                : inv.getBuyerCountryCode();

        if (deliveryCountry == null
                && inv.getActualDeliveryDate() == null
                && inv.getDeliverToPartyName() == null) {
            return null;
        }

        DeliveryType delivery = new DeliveryType();

        if (inv.getActualDeliveryDate() != null) {
            delivery.setActualDeliveryDate(
                    new ActualDeliveryDateType(inv.getActualDeliveryDate()));
        }

        if (inv.getDeliverToPartyName() != null) {
            PartyType deliveryParty = new PartyType();
            PartyNameType partyName = new PartyNameType();
            partyName.setName(new NameType(inv.getDeliverToPartyName()));
            deliveryParty.addPartyName(partyName);
            delivery.setDeliveryParty(deliveryParty);
        }

        if (deliveryCountry != null) {
            oasis.names.specification.ubl.schema.xsd.commonaggregatecomponents_21.LocationType
                    deliveryLocation =
                    new oasis.names.specification.ubl.schema.xsd.commonaggregatecomponents_21.LocationType();
            AddressType address = buildAddress(
                    inv.getDeliveryAddressLine1(),
                    inv.getDeliveryAddressLine2(),
                    inv.getDeliveryAddressLine3(),
                    inv.getDeliveryCity(),
                    inv.getDeliveryPostCode(),
                    null,
                    deliveryCountry);
            deliveryLocation.setAddress(address);
            delivery.setDeliveryLocation(deliveryLocation);
        }

        return delivery;
    }

    // ── Item (IBG-31) — shared by invoice and credit note lines ───

    private ItemType buildItem(InvoiceLine line) {
        ItemType item = new ItemType();

        if (line.getItemDescription() != null) {
            item.addDescription(new DescriptionType(line.getItemDescription()));
        }

        item.setName(new NameType(line.getItemName()));

        String itemType = line.getItemType() != null ? line.getItemType() : "SERVICES";
        boolean isGoods = "GOODS".equalsIgnoreCase(itemType);

        // CommodityClassification — HS for goods (IBR-079-OM/IBR-174-OM), MP for services
        if (isGoods && line.getHsCode() != null) {
            CommodityClassificationType classification = new CommodityClassificationType();
            ItemClassificationCodeType classCode = new ItemClassificationCodeType(line.getHsCode());
            classCode.setListID("HS");
            classification.setItemClassificationCode(classCode);
            item.addCommodityClassification(classification);
        } else if (!isGoods && line.getServiceTypeCode() != null) {
            CommodityClassificationType classification = new CommodityClassificationType();
            ItemClassificationCodeType classCode = new ItemClassificationCodeType(line.getServiceTypeCode());
            classCode.setListID("MP");
            classification.setItemClassificationCode(classCode);
            item.addCommodityClassification(classification);
        }

        if (line.getSellerItemId() != null) {
            ItemIdentificationType sellersId = new ItemIdentificationType();
            sellersId.setID(new IDType(line.getSellerItemId()));
            item.setSellersItemIdentification(sellersId);
        }

        // BTOM-019 — Item type (G=Goods, S=Services)
        ItemPropertyType itemTypeProp = new ItemPropertyType();
        itemTypeProp.setName(new NameType("BTOM-019"));
        itemTypeProp.setValue(new ValueType(isGoods ? "G" : "S"));
        item.addAdditionalItemProperty(itemTypeProp);

        // ItemSpecificationDocumentReference — required for IBR-078-OM regardless of goods/services
// For goods, this MP-scheme slot isn't a real service type, so use the
// PINT-OM "not applicable" sentinel from the CL-12-OM codelist rather than the ISIC code
        String classificationId = isGoods ? "00000000" : line.getServiceTypeCode();
        if (classificationId != null) {
            DocumentReferenceType itemSpecRef = new DocumentReferenceType();
            IDType specId = new IDType(classificationId);
            specId.setSchemeName("MP");
            itemSpecRef.setID(specId);
            itemSpecRef.setDocumentTypeCode(new DocumentTypeCodeType(isGoods ? "G" : "S"));
            item.addItemSpecificationDocumentReference(itemSpecRef);
        }

        // ISIC additional identification
        if (line.getIsicCode() != null) {
            ItemIdentificationType isic = new ItemIdentificationType();
            IDType isicId = new IDType(line.getIsicCode());
            isicId.setSchemeName("CC");
            isic.setID(isicId);
            item.addAdditionalItemIdentification(isic);
        }

        // Classified tax category
        TaxCategoryType classifiedTax = new TaxCategoryType();
        classifiedTax.setID(new IDType(line.getVatCategoryCode()));
        if (line.getVatRate() != null) {
            classifiedTax.setPercent(new PercentType(line.getVatRate()));
        }
        classifiedTax.setTaxScheme(buildTaxScheme());
        item.addClassifiedTaxCategory(classifiedTax);

        return item;
    }

    // ── Price (IBG-29) ────────────────────────────────────────────

    private PriceType buildPrice(InvoiceLine line, String currency) {
        PriceType price = new PriceType();
        PriceAmountType priceAmt =
                new PriceAmountType(line.getUnitPrice());
        priceAmt.setCurrencyID(currency);
        price.setPriceAmount(priceAmt);

        if (line.getPriceDiscount() != null) {
            AllowanceChargeType allowance = new AllowanceChargeType();
            allowance.setChargeIndicator(
                    new ChargeIndicatorType(false));
            AmountType amt = new AmountType(line.getPriceDiscount());
            amt.setCurrencyID(currency);
            allowance.setAmount(amt);
            price.addAllowanceCharge(allowance);
        }

        return price;
    }

    // ── Price extension (BTOM-016 + BTOM-017) ────────────────────

    private PriceExtensionType buildPriceExtension(InvoiceLine line) {
        PriceExtensionType ext = new PriceExtensionType();

        BigDecimal lineVatAmount = line.getVatAmount() != null
                ? line.getVatAmount() : BigDecimal.ZERO;

        // BTOM-017 — line total including VAT in OMR
        BigDecimal lineTotalWithVat = line.getLineNetAmount()
                .add(lineVatAmount)
                .setScale(2, RoundingMode.HALF_UP);
        AmountType lineTotal = new AmountType(lineTotalWithVat);
        lineTotal.setCurrencyID("OMR");
        ext.setAmount(lineTotal);

        // BTOM-016 — line VAT amount in OMR
        TaxTotalType lineTaxTotal = new TaxTotalType();
        TaxAmountType lineTaxAmt = new TaxAmountType(
                lineVatAmount.setScale(2, RoundingMode.HALF_UP));
        lineTaxAmt.setCurrencyID("OMR");
        lineTaxTotal.setTaxAmount(lineTaxAmt);
        ext.addTaxTotal(lineTaxTotal);

        return ext;
    }

    // ── Tax scheme ────────────────────────────────────────────────

    private TaxSchemeType buildTaxScheme() {
        TaxSchemeType taxScheme = new TaxSchemeType();
        taxScheme.setID(new IDType(TAX_SCHEME));
        return taxScheme;
    }
}