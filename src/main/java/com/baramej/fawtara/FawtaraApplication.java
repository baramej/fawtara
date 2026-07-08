package com.baramej.fawtara;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class FawtaraApplication {

	public static void main(String[] args) {
		SpringApplication.run(FawtaraApplication.class, args);
	}

}
