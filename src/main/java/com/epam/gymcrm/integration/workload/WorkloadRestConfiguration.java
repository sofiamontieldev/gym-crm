package com.epam.gymcrm.integration.workload;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

import java.time.Duration;

@Configuration
@Profile("task2")
@EnableScheduling
class WorkloadRestConfiguration {

    @Bean
    @LoadBalanced
    RestClient.Builder workloadRestClientBuilder() {
        return RestClient.builder();
    }

    @Bean
    RestClient workloadHttpClient(
            @Qualifier("workloadRestClientBuilder") RestClient.Builder builder,
            @Value("${gym.workload.service-id:gym-workload}") String serviceId,
            @Value("${gym.workload.connect-timeout:400ms}") Duration connectTimeout,
            @Value("${gym.workload.read-timeout:1200ms}") Duration readTimeout) {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeout);
        factory.setReadTimeout(readTimeout);
        return builder.baseUrl("http://" + serviceId).requestFactory(factory).build();
    }
}
