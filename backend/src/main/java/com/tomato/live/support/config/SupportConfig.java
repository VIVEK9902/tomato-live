package com.tomato.live.support.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;

@Configuration
@EnableConfigurationProperties({AiProperties.class, DelaySlaProperties.class})
public class SupportConfig {

    @Bean
    public Clock supportClock() {
        return Clock.systemUTC();
    }

    @Bean(name = "aiProviderRestClient")
    public RestClient aiProviderRestClient(AiProperties aiProperties, DelaySlaProperties delaySlaProperties) {
        aiProperties.validate();
        delaySlaProperties.validate();

        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(aiProperties.connectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMillis(aiProperties.readTimeoutMs()));

        return RestClient.builder()
                .requestFactory(requestFactory)
                .build();
    }
}
