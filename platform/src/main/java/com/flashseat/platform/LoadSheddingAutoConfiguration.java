package com.flashseat.platform;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@ConditionalOnProperty(name = "flashseat.load-shedding.enabled", matchIfMissing = true)
@EnableConfigurationProperties(LoadSheddingProperties.class)
public class LoadSheddingAutoConfiguration {

    @Bean
    FilterRegistrationBean<LoadSheddingFilter> loadSheddingFilter(LoadSheddingProperties properties, MeterRegistry metrics) {
        FilterRegistrationBean<LoadSheddingFilter> registration =
                new FilterRegistrationBean<>(new LoadSheddingFilter(properties, metrics));
        // Right after the metrics and tracing filter, so turned-away requests still show up as 503s on the dashboards.
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
