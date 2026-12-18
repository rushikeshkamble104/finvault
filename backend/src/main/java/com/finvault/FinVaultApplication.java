package com.finvault;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class FinVaultApplication {

    public static void main(String[] args) {
        SpringApplication.run(FinVaultApplication.class, args);
    }
}
