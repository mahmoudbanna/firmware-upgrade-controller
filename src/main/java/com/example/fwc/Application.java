package com.example.fwc;

import com.example.fwc.web.FwcProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.EnableScheduling;

/** In the root package so component, entity and repository scanning cover web and persistence. */
@SpringBootApplication
@EnableScheduling
@EnableConfigurationProperties(FwcProperties.class)
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
