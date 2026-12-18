package dev.jobhuntr.authserver;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * JobHuntr's optional authorization server (mcp-oauth change, design D1): logs the user in with GitHub,
 * admits allowlisted GitHub IDs only, and issues tokens for JobHuntr's MCP endpoint.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class AuthServerApplication {

	public static void main(String[] args) {
		SpringApplication.run(AuthServerApplication.class, args);
	}

}
