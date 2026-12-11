package dev.jobhuntr.normalise;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code jobhuntr.normalisation.*}: FX table and the locations of the alias and region tables. */
@ConfigurationProperties("jobhuntr.normalisation")
public class NormalisationProperties {

	/** USD per one unit of each currency (static, design D7). Overridable per key in config. */
	private Map<String, Double> usdPer = new LinkedHashMap<>(Map.ofEntries(Map.entry("USD", 1.0),
			Map.entry("EUR", 1.08), Map.entry("GBP", 1.27), Map.entry("CHF", 1.13), Map.entry("CAD", 0.73),
			Map.entry("AUD", 0.66), Map.entry("NZD", 0.60), Map.entry("SEK", 0.095), Map.entry("NOK", 0.093),
			Map.entry("DKK", 0.145), Map.entry("PLN", 0.25), Map.entry("CZK", 0.044), Map.entry("SGD", 0.75),
			Map.entry("INR", 0.012), Map.entry("JPY", 0.0067), Map.entry("BRL", 0.18), Map.entry("MXN", 0.055),
			Map.entry("ZAR", 0.055)));

	private String skillAliases = "classpath:normalisation/skill-aliases.yaml";

	private String regions = "classpath:normalisation/regions.yaml";

	public Map<String, Double> getUsdPer() {
		return usdPer;
	}

	public void setUsdPer(Map<String, Double> usdPer) {
		this.usdPer = usdPer;
	}

	public String getSkillAliases() {
		return skillAliases;
	}

	public void setSkillAliases(String skillAliases) {
		this.skillAliases = skillAliases;
	}

	public String getRegions() {
		return regions;
	}

	public void setRegions(String regions) {
		this.regions = regions;
	}

}
