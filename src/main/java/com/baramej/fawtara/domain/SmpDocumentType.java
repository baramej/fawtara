package com.baramej.fawtara.domain;

/** Receiving capabilities registered on the Oman SMP (SA §6.1.1, §10.2). */
public enum SmpDocumentType {

    INVOICE("peppol-doctype-wildcard",
            "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##urn:peppol:pint:billing-1@om-1::2.1",
            "urn:peppol:bis:billing", true, "PINT-OM Invoice"),
    CREDIT_NOTE("peppol-doctype-wildcard",
            "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2::CreditNote##urn:peppol:pint:billing-1@om-1::2.1",
            "urn:peppol:bis:billing", true, "PINT-OM Credit Note"),
    SB_INVOICE("peppol-doctype-wildcard",
            "urn:oasis:names:specification:ubl:schema:xsd:Invoice-2::Invoice##urn:peppol:pint:selfbilling-1@om-1::2.1",
            "urn:peppol:bis:selfbilling", false, "PINT-OM Self-Billing Invoice"),
    SB_CREDIT_NOTE("peppol-doctype-wildcard",
            "urn:oasis:names:specification:ubl:schema:xsd:CreditNote-2::CreditNote##urn:peppol:pint:selfbilling-1@om-1::2.1",
            "urn:peppol:bis:selfbilling", false, "PINT-OM Self-Billing Credit Note"),
    /** Service-provider capability (our AP only, SA §5.1.1) — never for clients */
    MLS("busdox-docid-qns",
            "urn:oasis:names:specification:ubl:schema:xsd:ApplicationResponse-2::ApplicationResponse##urn:peppol:edec:mls:1.0::2.1",
            "urn:peppol:edec:mls", false, "Peppol MLS");

    public static final String PROCESS_SCHEME = "cenbii-procid-ubl";

    public final String scheme;
    public final String value;
    public final String processId;
    /** Mandatory for every domestic taxpayer (SA §6.1.1) */
    public final boolean mandatory;
    public final String description;

    SmpDocumentType(String scheme, String value, String processId, boolean mandatory, String description) {
        this.scheme = scheme;
        this.value = value;
        this.processId = processId;
        this.mandatory = mandatory;
        this.description = description;
    }

    public String fullId() { return scheme + "::" + value; }

    public boolean isClientType() { return this != MLS; }
}