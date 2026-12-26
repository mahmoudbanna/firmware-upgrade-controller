package com.example.fwc;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.CampaignStore;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the engine, which knows nothing about Spring, to its store and settings. */
@Configuration
class EngineConfig {
    @Bean
    CampaignEngine engine(CampaignStore store, FwcProperties props) {
        return new CampaignEngine(store, props.settings(), Clock.systemUTC());
    }
}
