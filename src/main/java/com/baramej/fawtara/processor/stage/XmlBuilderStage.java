package com.baramej.fawtara.processor.stage;

import com.baramej.fawtara.entity.Invoice;
import com.baramej.fawtara.entity.InvoiceLine;
import com.baramej.fawtara.entity.InvoiceVatBreakdown;
import com.baramej.fawtara.processor.ProcessingContext;
import com.helger.ubl21.UBL21Marshaller;
import lombok.extern.slf4j.Slf4j;
import oasis.names.specification.ubl.schema.xsd.commonaggregatecomponents_21.*;
import oasis.names.specification.ubl.schema.xsd.commonbasiccomponents_21.*;
import oasis.names.specification.ubl.schema.xsd.invoice_21.InvoiceType;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.util.List;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.OffsetDateTime;
import java.time.OffsetTime;

/**
 * Stage 4  UBL 2.1 Invoice XML Builder.
 *
 * using ph-ubl21 typed Java classes generated from the
 * official UBL 2.1 XSD schemas.
 *
 * https://test-docs.peppol.eu/pint/pint-om/2026-Q2-MR/
 */
@Component
@Slf4j
public class XmlBuilderStage {

    //PINT-OM fixed values

    /**
     * IBT-024 Specification identifier.
     * Fixed for PINT OM Billing invoices.
     */
    private static final String CUSTOMIZATION_ID =
            "urn:peppol:pint:billing-1@om-1";

    /**
     * IBT-023Business process type.
     */
    private static final String PROFILE_ID =
            "urn:peppol:bis:billing";

    /**
     * IBT-034-1 / IBT-049-1 Oman Electronic Address Scheme.
     */
    private static final String EAS_SCHEME = "0248";

    /**
     * IBT-118-1 Tax scheme. Always VAT for Oman.
     */
    private static final String TAX_SCHEME = "VAT";


    public void execute(ProcessingContext ctx) {

        Invoice inv = ctx.getInvoice();
        List<InvoiceLine> lines = ctx.getLines();
        List<InvoiceVatBreakdown> vatBreakdown = ctx.getVatBreakdown();

        try {
            InvoiceType invoice = new InvoiceType();

            // IBT-024  Specification identifier
            invoice.setCustomizationID(
                    new CustomizationIDType(CUSTOMIZATION_ID));

            // IBT-023  Business process type
            invoice.setProfileID(new ProfileIDType(PROFILE_ID));

            //  IBT-001  Invoice number
            invoice.setID(new IDType(inv.getInvoiceNumber()));

            // BTOM-002 Invoice UUID v5
            invoice.setUUID(new UUIDType(ctx.getInvoiceUuidV5()));

            //  IBT-002 Issue date
            invoice.setIssueDate(new IssueDateType(inv.getIssueDate()));
            // IBT-168 Issue time
            if (inv.getIssueTime() != null) {
                        invoice.setIssueTime(new IssueTimeType(OffsetTime.of(LocalTime.parse(inv.getIssueTime()),ZoneOffset.UTC).toLocalTime()));
            }

            // IBT-009  Payment due date
            if (inv.getPaymentDueDate() != null) {
                invoice.setDueDate(new DueDateType(inv.getPaymentDueDate()));
            }

            // IBT-003  Invoice type code
            invoice.setInvoiceTypeCode(
                    new InvoiceTypeCodeType(inv.getInvoiceTypeCode()));

            // IBT-022 Invoice note
            if (inv.getInvoiceNote() != null) {
                invoice.addNote(new NoteType(inv.getInvoiceNote()));
            }

            // IBT-007  Tax point date
            if (inv.getTaxPointDate() != null) {
                invoice.setTaxPointDate(
                        new TaxPointDateType(inv.getTaxPointDate()));
            }

            // IBT-005  Document currency code
            invoice.setDocumentCurrencyCode(
                    new DocumentCurrencyCodeType(inv.getCurrencyCode()));

            //  IBT-006  Tax accounting currency
            if (inv.getTaxAccountingCurrency() != null) {
                invoice.setTaxCurrencyCode(
                        new TaxCurrencyCodeType(
                                inv.getTaxAccountingCurrency()));
            }

            //  IBT-010 — Buyer reference
            if (inv.getBuyerReference() != null) {
                invoice.setBuyerReference(
                        new BuyerReferenceType(inv.getBuyerReference()));
            }

            //  IBT-013  Order reference
            if (inv.getPurchaseOrderRef() != null) {
                OrderReferenceType orderRef = new OrderReferenceType();
                orderRef.setID(new IDType(inv.getPurchaseOrderRef()));
                invoice.setOrderReference(orderRef);
            }

            //  IBT-012  Contract reference
            if (inv.getContractReference() != null) {
                DocumentReferenceType contractRef =
                        new DocumentReferenceType();
                contractRef.setID(new IDType(inv.getContractReference()));
                invoice.addContractDocumentReference(contractRef);
            }

            //  IBG-03  Preceding invoice (credit notes)
            if (inv.getPrecedingInvoiceNumber() != null) {
                BillingReferenceType billingRef =
                        new BillingReferenceType();
                DocumentReferenceType docRef =
                        new DocumentReferenceType();
                docRef.setID(new IDType(
                        inv.getPrecedingInvoiceNumber()));
                if (inv.getPrecedingInvoiceDate() != null) {
                    docRef.setIssueDate(
                            new IssueDateType(inv.getPrecedingInvoiceDate()));
                }
                billingRef.setInvoiceDocumentReference(docRef);
                invoice.addBillingReference(billingRef);
            }

            //  IBG-04  SELLER
            invoice.setAccountingSupplierParty(
                    buildSellerParty(inv));

            //  IBG-07  BUYER
            invoice.setAccountingCustomerParty(
                    buildBuyerParty(inv));

            //  IBG-16  Payment means
            if (inv.getPaymentMeansCode() != null) {
                PaymentMeansType paymentMeans = new PaymentMeansType();
                paymentMeans.setPaymentMeansCode(
                        new PaymentMeansCodeType(
                                inv.getPaymentMeansCode()));
                if (inv.getPaymentAccountId() != null) {
                    FinancialAccountType account =
                            new FinancialAccountType();
                    account.setID(new IDType(inv.getPaymentAccountId()));
                    if (inv.getPaymentAccountName() != null) {
                        account.setName(new NameType(
                                inv.getPaymentAccountName()));
                    }
                    paymentMeans.setPayeeFinancialAccount(account);
                }
                invoice.addPaymentMeans(paymentMeans);
            }

            //  IBT-020  Payment terms
            if (inv.getPaymentTerms() != null) {
                PaymentTermsType paymentTerms = new PaymentTermsType();
                paymentTerms.addNote(new NoteType(inv.getPaymentTerms()));
                invoice.addPaymentTerms(paymentTerms);
            }

            //  IBG-23  Tax total
            invoice.addTaxTotal(
                    buildTaxTotal(inv, vatBreakdown));

            //  IBG-22  Document totals
            invoice.setLegalMonetaryTotal(
                    buildLegalMonetaryTotal(inv));

            //  IBG-25  Invoice lines
            for (InvoiceLine line : lines) {
                invoice.addInvoiceLine(
                        buildInvoiceLine(line, inv.getCurrencyCode()));
            }

            //  Serialise to XML string
            String xml = UBL21Marshaller.invoice()
                    .setFormattedOutput(true)
                    .getAsString(invoice);

            if (xml == null) {
                throw new RuntimeException(
                        "UBL21Writer returned null  " +
                                "invoice object may be invalid");
            }

            ctx.setUnsignedXml(xml);

            log.info("UBL XML built — uuid: {}, length: {} chars",
                    inv.getInvoiceUuid(), xml.length());

        } catch (Exception e) {
            ctx.setShouldContinue(false);
            ctx.setFailureStatus("XML_BUILD_FAILED");
            ctx.setFailureReason(
                    "UBL XML build failed: " + e.getMessage());
            log.error("UBL XML build failed — uuid: {}",
                    inv.getInvoiceUuid(), e);
        }
    }

    //  IBG-04  Seller party

    private SupplierPartyType buildSellerParty(Invoice inv) {

        SupplierPartyType supplierParty = new SupplierPartyType();
        PartyType party = new PartyType();

        // IBT-034  Seller electronic address (schemeID = 0248)
        EndpointIDType endpointID =
                new EndpointIDType(inv.getSellerVatin());
        endpointID.setSchemeID(EAS_SCHEME);
        party.setEndpointID(endpointID);

        // IBT-028  Seller trading name
        PartyNameType partyName = new PartyNameType();
        partyName.setName(new NameType(
                inv.getSellerTradingName() != null
                        ? inv.getSellerTradingName()
                        : inv.getSellerName()));
        party.addPartyName(partyName);

        // IBG-05  Seller postal address
        party.setPostalAddress(buildAddress(
                inv.getSellerAddressLine1(),
                inv.getSellerAddressLine2(),
                inv.getSellerAddressLine3(),
                inv.getSellerCity(),
                inv.getSellerPostCode(),
                inv.getSellerCountrySubdivision(),
                inv.getSellerCountryCode()));

        // IBT-031  Seller VAT identifier
        PartyTaxSchemeType partyTaxScheme = new PartyTaxSchemeType();
        partyTaxScheme.setCompanyID(
                new CompanyIDType(inv.getSellerVatin()));
        partyTaxScheme.setTaxScheme(buildTaxScheme());
        party.addPartyTaxScheme(partyTaxScheme);

        // IBT-027  Seller legal registration name
        PartyLegalEntityType partyLegal = new PartyLegalEntityType();
        partyLegal.setRegistrationName(
                new RegistrationNameType(inv.getSellerName()));
        party.addPartyLegalEntity(partyLegal);

        // IBG-06  Seller contact (optional)
        if (inv.getSellerContactName() != null
                || inv.getSellerContactEmail() != null
                || inv.getSellerContactPhone() != null) {
            party.setContact(buildContact(
                    inv.getSellerContactName(),
                    inv.getSellerContactPhone(),
                    inv.getSellerContactEmail()));
        }

        supplierParty.setParty(party);
        return supplierParty;
    }

    //  IBG-07  Buyer party

    private CustomerPartyType buildBuyerParty(Invoice inv) {

        CustomerPartyType customerParty = new CustomerPartyType();
        PartyType party = new PartyType();

        // IBT-049  Buyer electronic address (schemeID = 0248)
        EndpointIDType endpointID =
                new EndpointIDType(inv.getBuyerVatin());
        endpointID.setSchemeID(EAS_SCHEME);
        party.setEndpointID(endpointID);

        // IBT-044  Buyer name
        PartyNameType partyName = new PartyNameType();
        partyName.setName(new NameType(inv.getBuyerName()));
        party.addPartyName(partyName);

        // IBG-08  Buyer postal address
        // B2C: use fixed values if not provided
        String line1 = inv.getBuyerAddressLine1() != null
                ? inv.getBuyerAddressLine1() : "N/A";
        String city = inv.getBuyerCity() != null
                ? inv.getBuyerCity() : "Muscat";
        String postCode = inv.getBuyerPostCode() != null
                ? inv.getBuyerPostCode() : "100";
        String country = inv.getBuyerCountryCode() != null
                ? inv.getBuyerCountryCode() : "OM";

        party.setPostalAddress(buildAddress(
                line1, inv.getBuyerAddressLine2(),
                inv.getBuyerAddressLine3(),
                city, postCode,
                inv.getBuyerCountrySubdivision(), country));

        // IBT-048  Buyer VAT identifier
        // Not added for B2C dummy PID
        if (inv.getBuyerVatin() != null
                && !"997770000099".equals(inv.getBuyerVatin())) {
            PartyTaxSchemeType partyTaxScheme =
                    new PartyTaxSchemeType();
            partyTaxScheme.setCompanyID(
                    new CompanyIDType(inv.getBuyerVatin()));
            partyTaxScheme.setTaxScheme(buildTaxScheme());
            party.addPartyTaxScheme(partyTaxScheme);
        }

        // IBT-044  Buyer legal entity name
        PartyLegalEntityType partyLegal = new PartyLegalEntityType();
        partyLegal.setRegistrationName(
                new RegistrationNameType(inv.getBuyerName()));
        party.addPartyLegalEntity(partyLegal);

        // IBG-09  Buyer contact (optional)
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

    //  IBG-05/08  Postal address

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

    //  IBG-06/09  Contact

    private ContactType buildContact(
            String name, String phone, String email) {

        ContactType contact = new ContactType();
        if (name != null) {
            contact.setName(new NameType(name));
        }
        if (phone != null) {
            contact.setTelephone(new TelephoneType(phone));
        }
        if (email != null) {
            contact.setElectronicMail(new ElectronicMailType(email));
        }
        return contact;
    }

    //  IBG-23  Tax total

    private TaxTotalType buildTaxTotal(
            Invoice inv,
            List<InvoiceVatBreakdown> vatBreakdown) {

        TaxTotalType taxTotal = new TaxTotalType();

        // IBT-110  Total tax amount
        TaxAmountType totalTaxAmt =
                new TaxAmountType(inv.getTotalTaxAmount());
        totalTaxAmt.setCurrencyID(inv.getCurrencyCode());
        taxTotal.setTaxAmount(totalTaxAmt);

        // IBG-23  One TaxSubtotal per VAT category
        for (InvoiceVatBreakdown vat : vatBreakdown) {

            TaxSubtotalType subtotal = new TaxSubtotalType();

            // IBT-116  Taxable amount
            TaxableAmountType taxableAmt =
                    new TaxableAmountType(vat.getTaxableAmount());
            taxableAmt.setCurrencyID(inv.getCurrencyCode());
            subtotal.setTaxableAmount(taxableAmt);

            // IBT-117  Tax amount
            TaxAmountType taxAmt =
                    new TaxAmountType(vat.getTaxAmount());
            taxAmt.setCurrencyID(inv.getCurrencyCode());
            subtotal.setTaxAmount(taxAmt);

            // IBT-118  VAT category
            TaxCategoryType taxCategory = new TaxCategoryType();
            taxCategory.setID(new IDType(vat.getVatCategoryCode()));

            // IBT-119  VAT rate
            if (vat.getVatRate() != null) {
                taxCategory.setPercent(
                        new PercentType(vat.getVatRate()));
            }

            // IBT-120  Exemption reason text
            if (vat.getExemptionReasonText() != null) {
                taxCategory.addTaxExemptionReason(
                        new TaxExemptionReasonType(
                                vat.getExemptionReasonText()));
            }

            // IBT-121  Exemption reason code
            if (vat.getExemptionReasonCode() != null) {
                taxCategory.setTaxExemptionReasonCode(
                        new TaxExemptionReasonCodeType(
                                vat.getExemptionReasonCode()));
            }

            // IBT-118-1  Tax scheme (always VAT)
            taxCategory.setTaxScheme(buildTaxScheme());

            subtotal.setTaxCategory(taxCategory);
            taxTotal.addTaxSubtotal(subtotal);
        }

        return taxTotal;
    }

    //  IBG-22  Document totals

    private MonetaryTotalType buildLegalMonetaryTotal(Invoice inv) {

        MonetaryTotalType lmt = new MonetaryTotalType();
        String currency = inv.getCurrencyCode();

        // IBT-106  Sum of line net amounts
        LineExtensionAmountType lineExt =
                new LineExtensionAmountType(
                        inv.getSumOfLineNetAmounts());
        lineExt.setCurrencyID(currency);
        lmt.setLineExtensionAmount(lineExt);

        // IBT-109  Invoice total without TAX
        TaxExclusiveAmountType taxExcl =
                new TaxExclusiveAmountType(
                        inv.getTotalAmountWithoutTax());
        taxExcl.setCurrencyID(currency);
        lmt.setTaxExclusiveAmount(taxExcl);

        // IBT-112  Invoice total with TAX
        TaxInclusiveAmountType taxIncl =
                new TaxInclusiveAmountType(
                        inv.getTotalAmountWithTax());
        taxIncl.setCurrencyID(currency);
        lmt.setTaxInclusiveAmount(taxIncl);

        // IBT-107  Sum of allowances (optional)
        if (inv.getSumOfAllowances() != null) {
            AllowanceTotalAmountType allowances =
                    new AllowanceTotalAmountType(
                            inv.getSumOfAllowances());
            allowances.setCurrencyID(currency);
            lmt.setAllowanceTotalAmount(allowances);
        }

        // IBT-108  Sum of charges (optional)
        if (inv.getSumOfCharges() != null) {
            ChargeTotalAmountType charges =
                    new ChargeTotalAmountType(inv.getSumOfCharges());
            charges.setCurrencyID(currency);
            lmt.setChargeTotalAmount(charges);
        }

        // IBT-115  Amount due for payment
        PayableAmountType payable =
                new PayableAmountType(inv.getAmountDueForPayment());
        payable.setCurrencyID(currency);
        lmt.setPayableAmount(payable);

        return lmt;
    }

    //  IBG-25  Invoice line

    private InvoiceLineType buildInvoiceLine(
            InvoiceLine line, String currency) {

        InvoiceLineType invoiceLine = new InvoiceLineType();

        // IBT-126  Line ID
        invoiceLine.setID(new IDType(line.getLineId()));

        // IBT-127  Line note (optional)
        if (line.getLineNote() != null) {
            invoiceLine.addNote(new NoteType(line.getLineNote()));
        }

        // IBT-129  Invoiced quantity
        InvoicedQuantityType qty =
                new InvoicedQuantityType(line.getQuantity());
        qty.setUnitCode(line.getUnitCode());
        invoiceLine.setInvoicedQuantity(qty);

        // IBT-131  Line net amount
        LineExtensionAmountType lineExt =
                new LineExtensionAmountType(line.getLineNetAmount());
        lineExt.setCurrencyID(currency);
        invoiceLine.setLineExtensionAmount(lineExt);

        // IBG-26  Line period (optional)
        if (line.getLinePeriodStartDate() != null
                || line.getLinePeriodEndDate() != null) {
            PeriodType period = new PeriodType();
            if (line.getLinePeriodStartDate() != null) {
                period.setStartDate(
                        new StartDateType(line.getLinePeriodStartDate()));
            }
            if (line.getLinePeriodEndDate() != null) {
                period.setEndDate(
                        new EndDateType(line.getLinePeriodEndDate()));
            }
            invoiceLine.addInvoicePeriod(period);
        }

        // IBT-132  Order line reference (optional)
        if (line.getPurchaseOrderLineRef() != null) {
            OrderLineReferenceType orderLineRef =
                    new OrderLineReferenceType();
            orderLineRef.setLineID(
                    new LineIDType(line.getPurchaseOrderLineRef()));
            invoiceLine.addOrderLineReference(orderLineRef);
        }

        // IBG-31  Item information
        ItemType item = new ItemType();

        // IBT-154  Item description (optional)
        if (line.getItemDescription() != null) {
            item.addDescription(
                    new DescriptionType(line.getItemDescription()));
        }

        // IBT-153  Item name (mandatory)
        item.setName(new NameType(line.getItemName()));

        // IBT-155  Seller item ID (optional)
        if (line.getSellerItemId() != null) {
            ItemIdentificationType sellersId =
                    new ItemIdentificationType();
            sellersId.setID(new IDType(line.getSellerItemId()));
            item.setSellersItemIdentification(sellersId);
        }

        // IBG-30  Classified tax category
        TaxCategoryType classifiedTax = new TaxCategoryType();
        classifiedTax.setID(
                new IDType(line.getVatCategoryCode()));
        if (line.getVatRate() != null) {
            classifiedTax.setPercent(
                    new PercentType(line.getVatRate()));
        }
        classifiedTax.setTaxScheme(buildTaxScheme());
        item.addClassifiedTaxCategory(classifiedTax);

        invoiceLine.setItem(item);

        // IBG-29  Price details
        PriceType price = new PriceType();
        PriceAmountType priceAmt =
                new PriceAmountType(line.getUnitPrice());
        priceAmt.setCurrencyID(currency);
        price.setPriceAmount(priceAmt);

        // IBT-147  Price discount (optional)
        if (line.getPriceDiscount() != null) {
            AllowanceChargeType allowance = new AllowanceChargeType();
            allowance.setChargeIndicator(
                    new ChargeIndicatorType(false));
            AmountType amt = new AmountType(line.getPriceDiscount());
            amt.setCurrencyID(currency);
            allowance.setAmount(amt);
            price.addAllowanceCharge(allowance);
        }

        invoiceLine.setPrice(price);

        return invoiceLine;
    }

    //  Tax scheme helper

    private TaxSchemeType buildTaxScheme() {
        TaxSchemeType taxScheme = new TaxSchemeType();
        taxScheme.setID(new IDType(TAX_SCHEME));
        return taxScheme;
    }
}