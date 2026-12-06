package com.alvestx.platform;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
public class TimeConfiguration {
    @Bean
    Clock applicationClock() { return Clock.systemUTC(); }

    @Bean
    RestClient.Builder restClientBuilder() { return RestClient.builder(); }
}
