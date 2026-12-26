package com.example.fwc;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * One program, two roles: API instances ({@code fwc.api-enabled}) and scheduler instances
 * ({@code fwc.scheduler-enabled}). With both on, the default, one process does everything.
 */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(FwcProperties.class)
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
