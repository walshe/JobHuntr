package dev.jobhuntr.ingestion;

import java.time.Clock;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ SourcesProperties.class, dev.jobhuntr.normalise.NormalisationProperties.class })
@EnableScheduling
class IngestionConfig {

	@Bean
	Clock clock() {
		return Clock.systemUTC();
	}

	@Bean
	Pacer pacer() {
		return Pacer.SLEEP;
	}

}
