package dev.jobhuntr.pack;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Machine settings for application packs (design D9): where packs go ({@code JOBHUNTR_APPLICATIONS_DIR})
 * and the LibreOffice used for PDFs ({@code JOBHUNTR_SOFFICE}). LibreOffice gets a profile of its own
 * under the applications folder, so a LibreOffice window the user has open is neither used nor changed.
 */
@Configuration(proxyBeanMethods = false)
public class PackConfig {

	/** The packs' root folder, absolute, with {@code ~} expanded. */
	public record ApplicationsDir(Path path) {
	}

	@Bean
	ApplicationsDir applicationsDir(@Value("${jobhuntr.applications.dir:}") String configured) {
		return new ApplicationsDir(PackFolder.root(configured));
	}

	@Bean
	PdfRenderer pdfRenderer(ApplicationsDir dir, @Value("${jobhuntr.soffice.path:}") String soffice,
			@Value("${jobhuntr.soffice.timeout:120s}") Duration timeout) {
		return new PdfRenderer(soffice, dir.path().resolve(".jobhuntr").resolve("libreoffice-profile"), timeout);
	}

}
