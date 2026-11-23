package com.baramej.fawtara.as4;

import com.helger.base.io.iface.IHasInputStream;
import com.helger.http.header.HttpHeaderMap;
import com.helger.mime.IMimeType;
import com.helger.phase4.crypto.IAS4CryptoFactory;
import com.helger.phase4.incoming.AS4IncomingMessageMetadata;
import com.helger.phase4.incoming.AS4RequestHandler;
import com.helger.phase4.incoming.AS4ServerInitializer;
import com.helger.phase4.incoming.IAS4ResponseAbstraction;
import com.helger.phase4.peppol.servlet.Phase4PeppolDefaultReceiverConfiguration;
import com.helger.web.scope.mgr.WebScopeManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;

@RestController
@RequestMapping("/as4")
@RequiredArgsConstructor
@Slf4j
public class As4ReceivingController {

    private final IAS4CryptoFactory as4CryptoFactory;
    private final com.baramej.fawtara.config.PeppolProperties peppolProperties;

    @jakarta.annotation.PostConstruct
    public void initPhase4() {
        try {
            WebScopeManager.onGlobalBegin(
                    new org.springframework.mock.web.MockServletContext());
            AS4ServerInitializer.initAS4Server();

            Phase4PeppolDefaultReceiverConfiguration.setReceiverCheckEnabled(false);

            log.info("Phase4 4.3.0 AS4 server initialised — endpoint ready at /as4");
        } catch (Exception e) {
            log.error("Phase4 init failed: {}", e.getMessage(), e);
        }
    }

    @PostMapping(consumes = "*/*")
    public ResponseEntity<byte[]> receiveAs4Message(
            HttpServletRequest request) {

        try {
            // ── Read request body ─────────────────────────────────
            byte[] requestBody = request.getInputStream()
                    .readAllBytes();

            String remoteAddr = request.getRemoteAddr();
            String contentType = request.getContentType();

            log.info("AS4 POST — Content-Type: {}, from: {}, " +
                            "size: {} bytes",
                    contentType, remoteAddr, requestBody.length);

            if (requestBody.length == 0) {
                return ResponseEntity.badRequest()
                        .body("Empty AS4 request"
                                .getBytes(StandardCharsets.UTF_8));
            }

            // ── Build header map ──────────────────────────────────
            HttpHeaderMap headerMap = new HttpHeaderMap();
            Enumeration<String> headerNames =
                    request.getHeaderNames();
            while (headerNames.hasMoreElements()) {
                String name = headerNames.nextElement();
                Enumeration<String> values =
                        request.getHeaders(name);
                while (values.hasMoreElements()) {
                    headerMap.addHeader(name, values.nextElement());
                }
            }

            // ── Message metadata ──────────────────────────────────
            AS4IncomingMessageMetadata metadata =
                    AS4IncomingMessageMetadata
                            .createForRequest()
                            .setRemoteAddr(remoteAddr);

            // ── Response state ────────────────────────────────────
            final byte[][] responseBytes   = {new byte[0]};
            final String[] responseType    =
                    {"text/xml; charset=UTF-8"};
            final int[]    responseStatus  = {200};

            IAS4ResponseAbstraction response =
                    new IAS4ResponseAbstraction() {
                        @Override
                        public void setStatus(int n) {
                            responseStatus[0] = n;
                        }
                        @Override
                        public void setMimeType(IMimeType m) {
                            if (m != null)
                                responseType[0] = m.getAsString();
                        }
                        @Override
                        public void setContent(
                                byte[] b, Charset c) {
                            responseBytes[0] =
                                    b != null ? b : new byte[0];
                        }
                        @Override
                        public void setContent(
                                HttpHeaderMap h,
                                IHasInputStream s) {
                            try {
                                if (s != null) {
                                    ByteArrayOutputStream buf =
                                            new ByteArrayOutputStream();
                                    try (var is = s.getInputStream()) {
                                        if (is != null)
                                            is.transferTo(buf);
                                    }
                                    responseBytes[0] = buf.toByteArray();
                                    if (h != null) {
                                        String ct = h.getFirstHeaderValue(
                                                "Content-Type");
                                        if (ct != null)
                                            responseType[0] = ct;
                                    }
                                }
                            } catch (IOException e) {
                                log.error("AS4 setContent error: {}",
                                        e.getMessage(), e);
                            }
                        }
                    };

            // ── Process ───────────────────────────────────────────
            try (AS4RequestHandler handler = new AS4RequestHandler(metadata)) {
                handler.setCryptoFactory(as4CryptoFactory);
                handler.setIncomingAttachmentFactory(
                        com.helger.phase4.attachment.IAS4IncomingAttachmentFactory
                                .DEFAULT_INSTANCE);
                handler.setIncomingSecurityConfiguration(
                        com.helger.phase4.incoming.crypto
                                .AS4IncomingSecurityConfiguration
                                .createDefaultInstance());
                handler.setIncomingProfileSelector(
                        new com.helger.phase4.incoming
                                .AS4IncomingProfileSelectorConstant("peppol"));
                handler.setPModeResolver(
                        new com.helger.phase4.model.pmode.resolve
                                .AS4DefaultPModeResolver("peppol"));
                handler.setIncomingReceiverConfiguration(peppolProperties::getApEndpointUrl);
                handler.handleRequest(
                        new ByteArrayInputStream(requestBody),
                        headerMap,
                        response);
            }

            log.info("AS4 handled — status: {}, " +
                            "response: {} bytes",
                    responseStatus[0], responseBytes[0].length);

            return ResponseEntity
                    .status(responseStatus[0])
                    .header("Content-Type", responseType[0])
                    .body(responseBytes[0]);

        } catch (Exception e) {
            log.error("AS4 error: {}", e.getMessage(), e);
            return ResponseEntity
                    .status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(("AS4 error: " + e.getMessage())
                            .getBytes(StandardCharsets.UTF_8));
        }
    }

    @GetMapping
    public ResponseEntity<String> as4Status() {
        return ResponseEntity.ok(
                "<html><body>" +
                        "<h2>✅ Fawtara AS4 Endpoint — ONLINE</h2>" +
                        "<p><b>Participant:</b> 0248:POM001182</p>" +
                        "<p><b>Certificate:</b> " +
                        "PEPPOL ACCESS POINT TEST CA - G3</p>" +
                        "</body></html>");
    }
}