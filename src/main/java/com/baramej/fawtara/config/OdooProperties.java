package com.baramej.fawtara.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "fawtara.odoo")
public class OdooProperties {
    private String url;
    private String database;
    private String username;
    private String password;
    private boolean enabled;
}