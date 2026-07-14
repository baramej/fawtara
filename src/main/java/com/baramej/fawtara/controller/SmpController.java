package com.baramej.fawtara.controller;

import com.baramej.fawtara.smp.SmpRegistrationClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/smp")
@RequiredArgsConstructor
@Slf4j
public class SmpController {

    private final SmpRegistrationClient smpClient;

    @PostMapping("/register/ap")
    public Mono<ResponseEntity<Map<String, String>>> registerAp() {
        return Mono.fromCallable(() -> {
            smpClient.registerAp();
            return ResponseEntity.ok(Map.of(
                    "status", "registered",
                    "participantId", "0248:POM001182",
                    "docTypes", "Invoice, CreditNote, MLS"
            ));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @PostMapping("/register/{vatin}")
    public Mono<ResponseEntity<Map<String, String>>> register(
            @PathVariable String vatin) {
        return Mono.fromCallable(() -> {
            smpClient.registerParticipant(vatin);
            return ResponseEntity.ok(Map.of(
                    "status", "registered",
                    "participantId", "0230:" + vatin
            ));
        }).subscribeOn(Schedulers.boundedElastic());
    }

    @DeleteMapping("/deregister/{vatin}")
    public Mono<ResponseEntity<Map<String, String>>> deregister(
            @PathVariable String vatin) {
        return Mono.fromCallable(() -> {
            smpClient.deregisterParticipant(vatin);
            return ResponseEntity.ok(Map.of(
                    "status", "deregistered",
                    "participantId", "0230:" + vatin
            ));
        }).subscribeOn(Schedulers.boundedElastic());
    }
}