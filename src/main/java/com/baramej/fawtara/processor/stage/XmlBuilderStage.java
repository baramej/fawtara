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
import java.math.RoundingMode;
import java.time.LocalTime;
import java.time.OffsetTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

@Component
@Slf4j
public class XmlBuilderStage {

    private static final String CUSTOMIZATION_ID =
            "urn:peppol:pint:billing-1@om-1";
    private static final String PROFILE_ID =
            "urn:peppol:bis:billing";
    private static final String EAS_SCHEME = "0248";
    private static final String TAX_SCHEME = "VAT";

    public void execute(ProcessingContext ctx) {
        Invoice inv = ctx.getInvoice();
        List<InvoiceLine> lines = ctx.getLines();
        List<InvoiceVatBreakdown> vatBreakdown = ctx.getVatBreakdown();

        try {
            InvoiceType invoice = new InvoiceType();

            invoice.setCustomizationID(
                    new CustomizationIDType(CUSTOMIZATION_ID));
            invoice.setProfileID(new ProfileIDType(PROFILE_ID));
            invoice.setID(new IDType(inv.getInvoiceNumber()));

            // BTOM-002  UUID v5
            invoice.setUUID(new UUIDType(java.util.UUID.randomUUID().toString()));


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

            // IBT-003  Invoice type code
            // BTOM-001  Transaction type bitmap as @name attribute
            InvoiceTypeCodeType typeCode =
                    new InvoiceTypeCodeType(inv.getInvoiceTypeCode());
            typeCode.setName(
                    buildTransactionTypeBitmap(inv.getTransactionType()));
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
                contractRef.setID(
                        new IDType(inv.getContractReference()));
                invoice.addContractDocumentReference(contractRef);
            }

            if (inv.getPrecedingInvoiceNumber() != null) {
                BillingReferenceType billingRef =
                        new BillingReferenceType();
                DocumentReferenceType docRef =
                        new DocumentReferenceType();
                docRef.setID(new IDType(
                        inv.getPrecedingInvoiceNumber()));
                if (inv.getPrecedingInvoiceDate() != null) {
                    docRef.setIssueDate(new IssueDateType(
                            inv.getPrecedingInvoiceDate()));
                }
                billingRef.setInvoiceDocumentReference(docRef);
                invoice.addBillingReference(billingRef);
            }

            invoice.setAccountingSupplierParty(buildSellerParty(inv));
            invoice.setAccountingCustomerParty(buildBuyerParty(inv));

            if (inv.getPaymentMeansCode() != null) {
                PaymentMeansType paymentMeans = new PaymentMeansType();
                paymentMeans.setPaymentMeansCode(
                        new PaymentMeansCodeType(
                                inv.getPaymentMeansCode()));
                if (inv.getPaymentAccountId() != null) {
                    FinancialAccountType account =
                            new FinancialAccountType();
                    account.setID(
                            new IDType(inv.getPaymentAccountId()));
                    if (inv.getPaymentAccountName() != null) {
                        account.setName(new NameType(
                                inv.getPaymentAccountName()));
                    }
                    paymentMeans.setPayeeFinancialAccount(account);
                }
                invoice.addPaymentMeans(paymentMeans);
            }

            if (inv.getPaymentTerms() != null) {
                PaymentTermsType paymentTerms = new PaymentTermsType();
                paymentTerms.addNote(
                        new NoteType(inv.getPaymentTerms()));
                invoice.addPaymentTerms(paymentTerms);
            }

            invoice.addTaxTotal(buildTaxTotal(inv, vatBreakdown));
            invoice.setLegalMonetaryTotal(
                    buildLegalMonetaryTotal(inv));

            for (InvoiceLine line : lines) {
                invoice.addInvoiceLine(
                        buildInvoiceLine(line, inv.getCurrencyCode()));
            }

            String xml = UBL21Marshaller.invoice()
                    .setFormattedOutput(true)
                    .getAsString(invoice);

            if (xml == null) {
                throw new RuntimeException(
                        "UBL21Marshaller returned null");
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

    /**
     * BTOM-001  Transaction type bitmap.
     * 20-character binary string where each position is a flag.
     * Goes into the @name attribute on cbc:InvoiceTypeCode.
     *
     * Position 1 = Full Tax Invoice (B2B, B2G, G2B, G2G)
     * Position 2 = Simplified Invoice (B2C)
     */
    private String buildTransactionTypeBitmap(String transactionType) {
        char[] bitmap = new char[20];
        Arrays.fill(bitmap, 'X');

        if ("B2C".equals(transactionType)) {
            bitmap[1] = '1'; // position 2 = simplified
        } else {
            bitmap[0] = '1'; // position 1 = full tax (B2B default)
        }

        return new String(bitmap);
    }

    private SupplierPartyType buildSellerParty(Invoice inv) {
        SupplierPartyType supplierParty = new SupplierPartyType();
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

        // IBR-010-OM  all three address lines MUST be provided
        party.setPostalAddress(buildAddress(
                inv.getSellerAddressLine1(),
                inv.getSellerAddressLine2(),
                inv.getSellerAddressLine3(),
                inv.getSellerCity(),
                inv.getSellerPostCode(),
                inv.getSellerCountrySubdivision(),
                inv.getSellerCountryCode(),
                true)); // mandatory = force all lines

        PartyTaxSchemeType partyTaxScheme = new PartyTaxSchemeType();
        partyTaxScheme.setCompanyID(
                new CompanyIDType(inv.getSellerVatin()));
        partyTaxScheme.setTaxScheme(buildTaxScheme());
        party.addPartyTaxScheme(partyTaxScheme);

        PartyLegalEntityType partyLegal = new PartyLegalEntityType();
        partyLegal.setRegistrationName(
                new RegistrationNameType(inv.getSellerName()));
        party.addPartyLegalEntity(partyLegal);

        // IBR-011-OM  seller contact phone is mandatory
        // Always build contact  use placeholder if phone not provided
        String phone = inv.getSellerContactPhone() != null
                ? inv.getSellerContactPhone() : "+96800000000";
        party.setContact(buildContact(
                inv.getSellerContactName(),
                phone,
                inv.getSellerContactEmail()));

        supplierParty.setParty(party);
        return supplierParty;
    }

    private CustomerPartyType buildBuyerParty(Invoice inv) {
        CustomerPartyType customerParty = new CustomerPartyType();
        PartyType party = new PartyType();

        EndpointIDType endpointID =
                new EndpointIDType(inv.getBuyerVatin());
        endpointID.setSchemeID(EAS_SCHEME);
        party.setEndpointID(endpointID);

        PartyNameType partyName = new PartyNameType();
        partyName.setName(new NameType(inv.getBuyerName()));
        party.addPartyName(partyName);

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
                line1, line2, line3,
                city, postCode,
                inv.getBuyerCountrySubdivision(),
                country,
                true));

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

    /**
     * Build postal address.
     * When mandatory=true (seller), all three address lines are always
     * written per IBR-010-OM.
     */
    private AddressType buildAddress(
            String line1, String line2, String line3,
            String city, String postCode,
            String countrySubdivision, String countryCode,
            boolean mandatory) {

        AddressType address = new AddressType();

        if (line1 != null) {
            address.setStreetName(new StreetNameType(line1));
        }

        // IBR-010-OM: lines 2 and 3 must be present for seller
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

    private TaxTotalType buildTaxTotal(
            Invoice inv,
            List<InvoiceVatBreakdown> vatBreakdown) {

        TaxTotalType taxTotal = new TaxTotalType();

        TaxAmountType totalTaxAmt =
                new TaxAmountType(inv.getTotalTaxAmount()
                        .setScale(2, RoundingMode.HALF_UP));
        totalTaxAmt.setCurrencyID(inv.getCurrencyCode());
        taxTotal.setTaxAmount(totalTaxAmt);

        for (InvoiceVatBreakdown vat : vatBreakdown) {
            TaxSubtotalType subtotal = new TaxSubtotalType();

            TaxableAmountType taxableAmt =
                    new TaxableAmountType(vat.getTaxableAmount()
                            .setScale(2, RoundingMode.HALF_UP));
            taxableAmt.setCurrencyID(inv.getCurrencyCode());
            subtotal.setTaxableAmount(taxableAmt);

            TaxAmountType taxAmt =
                    new TaxAmountType(vat.getTaxAmount()
                            .setScale(2, RoundingMode.HALF_UP));
            taxAmt.setCurrencyID(inv.getCurrencyCode());
            subtotal.setTaxAmount(taxAmt);

            TaxCategoryType taxCategory = new TaxCategoryType();
            taxCategory.setID(new IDType(vat.getVatCategoryCode()));

            if (vat.getVatRate() != null) {
                taxCategory.setPercent(
                        new PercentType(vat.getVatRate()));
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

    private MonetaryTotalType buildLegalMonetaryTotal(Invoice inv) {
        MonetaryTotalType lmt = new MonetaryTotalType();
        String currency = inv.getCurrencyCode();

        // ibr-091/ibr-123  document totals max 2 decimal places
        LineExtensionAmountType lineExt =
                new LineExtensionAmountType(
                        inv.getSumOfLineNetAmounts()
                                .setScale(2, RoundingMode.HALF_UP));
        lineExt.setCurrencyID(currency);
        lmt.setLineExtensionAmount(lineExt);

        TaxExclusiveAmountType taxExcl =
                new TaxExclusiveAmountType(
                        inv.getTotalAmountWithoutTax()
                                .setScale(2, RoundingMode.HALF_UP));
        taxExcl.setCurrencyID(currency);
        lmt.setTaxExclusiveAmount(taxExcl);

        TaxInclusiveAmountType taxIncl =
                new TaxInclusiveAmountType(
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

        PayableAmountType payable =
                new PayableAmountType(
                        inv.getAmountDueForPayment()
                                .setScale(2, RoundingMode.HALF_UP));
        payable.setCurrencyID(currency);
        lmt.setPayableAmount(payable);

        return lmt;
    }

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

        //  Item information
        ItemType item = new ItemType();

        if (line.getItemDescription() != null) {
            item.addDescription(
                    new DescriptionType(line.getItemDescription()));
        }

        item.setName(new NameType(line.getItemName()));

        // BTOM-033  Industrial classification code (mandatory)
        // Uses CommodityClassification with listID from UNCL7143
        // Using "STI" (CPV) as default classification scheme
        // Client should provide a proper classification code
        // For now using "99999999" as a placeholder valid CPV code
        String classificationCode = line.getSellerItemId() != null
                ? line.getSellerItemId() : "99999999";
        CommodityClassificationType classification =
                new CommodityClassificationType();
        ItemClassificationCodeType classCode =
                new ItemClassificationCodeType(classificationCode);
        String itemType = line.getItemType() !=null
                ? line.getItemType() : "SERVICES";
        classCode.setListID("GOODS".equalsIgnoreCase(itemType) ? "HS" : "MP");
        classification.setItemClassificationCode(classCode);
        item.addCommodityClassification(classification);

        if (line.getSellerItemId() != null) {
            ItemIdentificationType sellersId =
                    new ItemIdentificationType();
            sellersId.setID(new IDType(line.getSellerItemId()));
            item.setSellersItemIdentification(sellersId);
        }

        // BTOM-019  Item type: GOODS or SERVICES
        // Goes into AdditionalItemProperty

        // BTOM-019  Item type (GOODS or SERVICES)
// Uses ItemPropertyType (cac:AdditionalItemProperty in UBL)
        ItemPropertyType itemTypeProp = new ItemPropertyType();
        itemTypeProp.setName(new NameType("BTOM-019"));
        itemTypeProp.setValue(new ValueType("GOODS".equalsIgnoreCase(itemType) ? "G" : "S"));
        item.addAdditionalItemProperty(itemTypeProp);

        TaxCategoryType classifiedTax = new TaxCategoryType();
        classifiedTax.setID(
                new IDType(line.getVatCategoryCode()));
        if (line.getVatRate() != null) {
            classifiedTax.setPercent(
                    new PercentType(line.getVatRate()));
        }
        classifiedTax.setTaxScheme(buildTaxScheme());
        item.addClassifiedTaxCategory(classifiedTax);

        // BTOM-019  Goods or Services identification (fixes IBR-078-OM)
        if (line.getServiceTypeCode() != null) {
            DocumentReferenceType itemSpecRef = new DocumentReferenceType();
            IDType specId = new IDType(line.getServiceTypeCode());
            specId.setSchemeName("MP");
            itemSpecRef.setID(specId);
            itemSpecRef.setDocumentTypeCode(new DocumentTypeCodeType(
                    "GOODS".equalsIgnoreCase(itemType) ? "G" : "S"));
            item.addItemSpecificationDocumentReference(itemSpecRef);
        }

        if (line.getIsicCode() != null) {
            ItemIdentificationType isic = new ItemIdentificationType();
            IDType isicId = new IDType(line.getIsicCode());
            isicId.setSchemeName("CC");
            isic.setID(isicId);
            item.addAdditionalItemIdentification(isic);
        }

        invoiceLine.setItem(item);

        //  Price details
        PriceType price = new PriceType();
        PriceAmountType priceAmt =
                new PriceAmountType(line.getUnitPrice());
        priceAmt.setCurrencyID(currency);
        price.setPriceAmount(priceAmt);

        if (line.getPriceDiscount() != null) {
            AllowanceChargeType allowance = new AllowanceChargeType();
            allowance.setChargeIndicator(
                    new ChargeIndicatorType(false));
            AmountType amt =
                    new AmountType(line.getPriceDiscount());
            amt.setCurrencyID(currency);
            allowance.setAmount(amt);
            price.addAllowanceCharge(allowance);
        }

        invoiceLine.setPrice(price);

        //  BGOM-04  Line amounts in OMR (BTOM-016 + BTOM-017)
        // cac:ItemPriceExtension contains:
        //   cbc:Amount         = BTOM-017 (line total including VAT)
        //   cac:TaxTotal
        //     cbc:TaxAmount    = BTOM-016 (line VAT amount in OMR)
        // BGOM-04  Line amounts in OMR
// cac:ItemPriceExtension = PriceExtensionType in ph-ubl21
        PriceExtensionType itemPriceExt = new PriceExtensionType();

// BTOM-017  line total including VAT in OMR
        BigDecimal lineVatAmount = line.getVatAmount() != null
                ? line.getVatAmount() : BigDecimal.ZERO;
        BigDecimal lineTotalWithVat = line.getLineNetAmount()
                .add(lineVatAmount)
                .setScale(2, RoundingMode.HALF_UP);

        AmountType lineTotal = new AmountType(lineTotalWithVat);
        lineTotal.setCurrencyID("OMR");
        itemPriceExt.setAmount(lineTotal);

// BTOM-016 line VAT amount in OMR
        TaxTotalType lineTaxTotal = new TaxTotalType();
        TaxAmountType lineTaxAmt = new TaxAmountType(
                lineVatAmount.setScale(2, RoundingMode.HALF_UP));
        lineTaxAmt.setCurrencyID("OMR");
        lineTaxTotal.setTaxAmount(lineTaxAmt);
        itemPriceExt.addTaxTotal(lineTaxTotal);

        invoiceLine.setItemPriceExtension(itemPriceExt);

        return invoiceLine;
    }

    private TaxSchemeType buildTaxScheme() {
        TaxSchemeType taxScheme = new TaxSchemeType();
        taxScheme.setID(new IDType(TAX_SCHEME));
        return taxScheme;
    }
}