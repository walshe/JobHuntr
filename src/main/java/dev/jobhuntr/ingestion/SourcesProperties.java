package dev.jobhuntr.ingestion;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Source configuration under {@code jobhuntr.sources.*}. */
@ConfigurationProperties("jobhuntr.sources")
public class SourcesProperties {

	private final Remotive remotive = new Remotive();

	private final Hn hn = new Hn();

	private final Getwork getwork = new Getwork();

	/** RSS sources by id (design D3a): one id per site, any number of feeds. */
	private final Map<String, Rss> rss = new LinkedHashMap<>();

	public Remotive getRemotive() {
		return remotive;
	}

	public Hn getHn() {
		return hn;
	}

	public Getwork getGetwork() {
		return getwork;
	}

	public Map<String, Rss> getRss() {
		return rss;
	}

	public static class Remotive {

		private boolean enabled = true;

		/** Remotive category slugs, see https://remotive.com/api/remote-jobs/categories. */
		private List<String> categories = new ArrayList<>(
				List.of("software-development", "devops", "data", "artificial-intelligence"));

		/** Gap between category requests; Remotive treats more than 2 requests a minute as excessive. */
		private Duration requestSpacing = Duration.ofSeconds(35);

		/**
		 * Minimum time between fetches; Remotive advises at most 4 fetches a day. Shorter than the 6h
		 * schedule on purpose: equal values would skip every other scheduled run on timing jitter.
		 */
		private Duration minInterval = Duration.ofHours(5);

		public boolean isEnabled() {
			return enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

		public List<String> getCategories() {
			return categories;
		}

		public void setCategories(List<String> categories) {
			this.categories = categories;
		}

		public Duration getRequestSpacing() {
			return requestSpacing;
		}

		public void setRequestSpacing(Duration requestSpacing) {
			this.requestSpacing = requestSpacing;
		}

		public Duration getMinInterval() {
			return minInterval;
		}

		public void setMinInterval(Duration minInterval) {
			this.minInterval = minInterval;
		}

	}

	public static class Hn {

		private boolean enabled = true;

		public boolean isEnabled() {
			return enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

	}

	/** getwork.dev searches: remote jobs per country and per region, limited to the roles. */
	public static class Getwork {

		private boolean enabled = true;

		/** getwork.dev regions: europe, global, north_america, latam, apac, mea. */
		private List<String> regions = new ArrayList<>(List.of("europe", "global"));

		/** Countries searched one by one, ISO alpha-2: a region search can hide a role's posting for one country. */
		private List<String> countries = new ArrayList<>(List.of("IE", "GB", "FR", "BE", "NL", "PL", "IL", "AE", "HK"));

		/** getwork.dev role families; empty means all roles. */
		private List<String> roles = new ArrayList<>(List.of("backend", "software", "fullstack", "ml"));

		/** Company slugs read whatever their work mode: the site marks their country-wide jobs as on-site. */
		private List<String> anyModeCompanies = new ArrayList<>(List.of("elastic"));

		/** Pause before every request. */
		private Duration requestSpacing = Duration.ofSeconds(1);

		public boolean isEnabled() {
			return enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

		public List<String> getRegions() {
			return regions;
		}

		public void setRegions(List<String> regions) {
			this.regions = regions;
		}

		public List<String> getCountries() {
			return countries;
		}

		public void setCountries(List<String> countries) {
			this.countries = countries;
		}

		public List<String> getRoles() {
			return roles;
		}

		public void setRoles(List<String> roles) {
			this.roles = roles;
		}

		public List<String> getAnyModeCompanies() {
			return anyModeCompanies;
		}

		public void setAnyModeCompanies(List<String> anyModeCompanies) {
			this.anyModeCompanies = anyModeCompanies;
		}

		public Duration getRequestSpacing() {
			return requestSpacing;
		}

		public void setRequestSpacing(Duration requestSpacing) {
			this.requestSpacing = requestSpacing;
		}

	}

	public static class Rss {

		private boolean enabled = true;

		/**
		 * Feed URLs; personal/tokenised URLs should come from env vars, never committed config. Bind each
		 * as an indexed property ({@code feeds[0]=...}): a plain {@code feeds=...} value is split on commas,
		 * which breaks URLs containing commas.
		 */
		private List<String> feeds = new ArrayList<>();

		public boolean isEnabled() {
			return enabled;
		}

		public void setEnabled(boolean enabled) {
			this.enabled = enabled;
		}

		public List<String> getFeeds() {
			return feeds;
		}

		public void setFeeds(List<String> feeds) {
			this.feeds = feeds;
		}

		/** Configured feeds with blanks removed (an unset env var yields a blank entry). */
		public List<String> usableFeeds() {
			return feeds.stream().filter(f -> f != null && !f.isBlank()).map(String::trim).toList();
		}

	}

}
