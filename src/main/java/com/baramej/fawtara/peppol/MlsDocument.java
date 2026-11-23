package com.baramej.fawtara.peppol;

import java.util.List;

/** Parsed Peppol MLS (ApplicationResponse, urn:peppol:edec:mls:1.0). */
public record MlsDocument(
        String mlsId,
        String responseCode,       // AP / AB / RE
        String referencedId,       // DocumentReference/ID = SBDH InstanceIdentifier of OUR transmission
        String description,
        String senderEndpointId,
        List<Line> lines) {

    public record Line(String lineId, String statusReasonCode, String description) {}
}