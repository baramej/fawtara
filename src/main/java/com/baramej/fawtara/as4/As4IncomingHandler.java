package com.baramej.fawtara.as4;

import com.helger.http.header.HttpHeaderMap;
import com.helger.peppol.sbdh.PeppolSBDHData;
import com.helger.phase4.ebms3header.Ebms3UserMessage;
import com.helger.phase4.error.AS4ErrorList;
import com.helger.phase4.incoming.IAS4IncomingMessageMetadata;
import com.helger.phase4.incoming.IAS4IncomingMessageState;
import com.helger.phase4.peppol.servlet.IPhase4PeppolIncomingSBDHandlerSPI;
import lombok.extern.slf4j.Slf4j;
import org.unece.cefact.namespaces.sbdh.StandardBusinessDocument;

import javax.annotation.Nonnull;

/**
 * Handles incoming AS4 invoices when Fawtara acts as C3.
 *
 * Discovered via ServiceLoader from:
 * META-INF/services/com.helger.phase4.peppol.servlet.IPhase4PeppolIncomingSBDHandlerSPI
 *
 * No @Component — ServiceLoader requires a no-arg constructor.
 */
@Slf4j
public class As4IncomingHandler
        implements IPhase4PeppolIncomingSBDHandlerSPI {

    @Override
    public void handleIncomingSBD(
            @Nonnull IAS4IncomingMessageMetadata aMessageMetadata,
            @Nonnull HttpHeaderMap aHeaders,
            @Nonnull Ebms3UserMessage aUserMessage,
            @Nonnull byte[] aSBDBytes,
            @Nonnull StandardBusinessDocument aSBD,
            @Nonnull PeppolSBDHData aPeppolSBD,
            @Nonnull IAS4IncomingMessageState aIncomingState,
            @Nonnull AS4ErrorList aProcessingErrorMessages)
            throws Exception {

        String senderId = aPeppolSBD.getSenderScheme()
                + "::" + aPeppolSBD.getSenderValue();
        String receiverId = aPeppolSBD.getReceiverScheme()
                + "::" + aPeppolSBD.getReceiverValue();
        String docTypeId = aPeppolSBD.getDocumentTypeScheme()
                + "::" + aPeppolSBD.getDocumentTypeValue();
        String messageId = aUserMessage.getMessageInfo()
                .getMessageId();

        log.info("AS4 invoice received — messageId: {}, " +
                        "from: {}, to: {}, docType: {}",
                messageId, senderId, receiverId, docTypeId);

        log.info("SBD size: {} bytes", aSBDBytes.length);

        // TODO: Route to buyer C4 system
        // In production: forward to buyer ERP or queue for delivery
        log.info("AS4 message processed — messageId: {}. " +
                "Receipt sent automatically by phase4.", messageId);
    }

    /**
     * Called after the AS4 response message is sent back to C2.
     * Use this for MLS (Message Level Status) handling.
     */
    @Override
    public void processAS4ResponseMessage(
            @Nonnull IAS4IncomingMessageMetadata aMessageMetadata,
            @Nonnull IAS4IncomingMessageState aIncomingState,
            @Nonnull String sResponseMessageID,
            byte[] aResponseBytes,
            boolean bResponsePayloadIsAvailable,
            @Nonnull AS4ErrorList aErrorList) {

        log.info("AS4 response sent — responseMessageId: {}, " +
                        "payloadAvailable: {}, errors: {}",
                sResponseMessageID,
                bResponsePayloadIsAvailable,
                aErrorList.size());
    }
}