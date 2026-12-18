package eu.vnagy.hubstitute.core.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(HubstituteProperties.class)
public class HubstituteConfiguration {}
