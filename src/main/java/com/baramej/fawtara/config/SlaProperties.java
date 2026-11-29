package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** OTA operational SLAs (SA §3.4) — Oman weekend is Friday + Saturday. */
@Data
@Component
@ConfigurationProperties(prefix = "fawtara.sla")
public class SlaProperties {
    private int registerWorkingDays = 3;
    private int deregisterWorkingDays = 1;
    /** Warn this many hours before a deadline */
    private int warnHoursBefore = 24;
    /** Public holidays (ISO dates) — not counted as working days */
    private List<LocalDate> holidays = new ArrayList<>();
}