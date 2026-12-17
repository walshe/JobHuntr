package dev.jobhuntr.extraction;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

import dev.jobhuntr.TestcontainersConfiguration;
import dev.jobhuntr.ingestion.RawDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.jupiter.api.Assertions.fail;

/**
 * Extraction eval: runs {@link LlmExtractor} over a hand-labelled golden dataset
 * ({@code src/test/resources/eval/extraction/}, ground truth in {@code labels.json}) for one or more
 * models, scores each field by deterministic matching, and fails if any model falls below the pass
 * marks in {@link #MIN_ACCURACY} / {@link #MAX_PARSE_FAILURE_RATE}. Makes paid OpenRouter calls, so it
 * only runs when asked:
 *
 * <pre>./mvnw test -Dtest=ExtractionEvalTest -Deval=true -Deval.models=a/b,c/d</pre>
 *
 * Add {@code -Deval.gate=false} to compare models without failing the build. Writes a markdown report
 * and per-document JSON to target/eval/.
 */
@EnabledIfSystemProperty(named = "eval", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
class ExtractionEvalTest {

	private static final Path DATASET = Path.of("src/test/resources/eval/extraction");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	static final List<String> FIELDS = List.of("is_job", "engagement", "work_mode", "remote_scope", "regions", "rate");

	/**
	 * Minimum share of labelled values each field must get right. is_job gates whether a posting is
	 * kept at all, so it allows at most one miss in 32; the other fields allow about three.
	 */
	static final Map<String, Double> MIN_ACCURACY = Map.of("is_job", 0.95, "engagement", 0.90, "work_mode", 0.90,
			"remote_scope", 0.90, "regions", 0.90, "rate", 0.90);

	/** Documents that still fail to parse after the retry are marked extraction_failed and lost to search. */
	static final double MAX_PARSE_FAILURE_RATE = 0.05;

	@Autowired
	LlmExtractor extractor;

	/** The app's configured extraction model: what a plain {@code -Deval=true} run tests. */
	@Value("${spring.ai.openai.chat.options.model}")
	String configuredModel;

	@Test
	void extractionMeetsPassMarks() throws Exception {
		JsonNode labels = JSON.readTree(DATASET.resolve("labels.json").toFile());
		List<Path> files;
		try (Stream<Path> s = Files.list(DATASET)) {
			files = s.filter(p -> p.toString().endsWith(".json") && !p.endsWith("labels.json")).sorted().toList();
		}
		String[] models = System.getProperty("eval.models", configuredModel).split(",");
		boolean gate = !"false".equals(System.getProperty("eval.gate"));
		Path outDir = Files.createDirectories(Path.of("target/eval"));
		StringBuilder report = new StringBuilder("# Extraction eval results (" + Instant.now() + ")\n\n");
		report.append("Prompt: ").append(LlmExtractor.PROMPT_VERSION).append(", documents: ").append(files.size())
			.append(", pass marks: parse fail ≤ ").append(pct(MAX_PARSE_FAILURE_RATE)).append(", is_job ≥ ")
			.append(pct(MIN_ACCURACY.get("is_job"))).append(", other fields ≥ ").append(pct(MIN_ACCURACY.get("rate")))
			.append("\n\n");
		report.append("| model | result | parse fail | retries | is_job | engagement | work_mode | remote_scope | regions | rate | avg in tok | avg out tok | $ / 1000 docs | avg s |\n");
		report.append("|---|---|---|---|---|---|---|---|---|---|---|---|---|---|\n");
		Map<String, double[]> prices = openRouterPrices();
		StringBuilder details = new StringBuilder();
		List<String> failures = new ArrayList<>();

		for (String model : models) {
			Map<String, LlmExtractor.Outcome> outcomes = runAll(files, model.trim());
			Score sc = new Score();
			details.append("\n## ").append(model).append("\n\n");
			Map<String, Object> dump = new LinkedHashMap<>();
			for (Path f : files) {
				String name = f.getFileName().toString();
				LlmExtractor.Outcome o = outcomes.get(name);
				dump.put(name, o);
				List<String> misses = sc.score(name, labels.path(name), o);
				if (!misses.isEmpty()) {
					details.append("- `").append(name).append("`: ").append(String.join("; ", misses)).append("\n");
				}
			}
			Files.writeString(outDir.resolve(model.trim().replace('/', '_') + ".json"),
					JSON.writerWithDefaultPrettyPrinter().writeValueAsString(dump));
			List<String> below = sc.belowPassMarks(files.size());
			below.forEach(b -> failures.add(model.trim() + ": " + b));
			report.append(sc.row(model.trim(), below.isEmpty(), outcomes.values(), prices.get(model.trim()))).append("\n");
		}
		report.append("\n### Misses\n").append(details);
		if (!failures.isEmpty()) {
			report.append("\n### Below pass marks\n\n");
			failures.forEach(f -> report.append("- ").append(f).append("\n"));
		}
		Files.writeString(outDir.resolve("report.md"), report.toString());
		System.out.println(report);
		if (gate && !failures.isEmpty()) {
			fail("Extraction eval below pass marks (report: target/eval/report.md):\n  " + String.join("\n  ", failures));
		}
	}

	/**
	 * Per-token list prices (prompt, completion) by model id, from OpenRouter's public model list, so
	 * the report shows what each model actually costs on this workload rather than its list price.
	 * Empty if the list can't be fetched; the cost column then shows "?".
	 */
	static Map<String, double[]> openRouterPrices() {
		Map<String, double[]> prices = new java.util.HashMap<>();
		try (java.net.http.HttpClient http = java.net.http.HttpClient.newHttpClient()) {
			java.net.http.HttpRequest req = java.net.http.HttpRequest
				.newBuilder(java.net.URI.create("https://openrouter.ai/api/v1/models"))
				.timeout(java.time.Duration.ofSeconds(15))
				.build();
			String body = http.send(req, java.net.http.HttpResponse.BodyHandlers.ofString()).body();
			for (JsonNode m : JSON.readTree(body).path("data")) {
				// One malformed entry must not lose the prices of the rest: skip it.
				String id = m.path("id").asString(null);
				double in = m.path("pricing").path("prompt").asDouble(-1);
				double out = m.path("pricing").path("completion").asDouble(-1);
				if (id != null && in >= 0 && out >= 0) {
					prices.put(id, new double[] { in, out });
				}
			}
		}
		catch (Exception e) {
			System.err.println("No OpenRouter prices, cost column will show '?': " + e);
		}
		return prices;
	}

	static String pct(double v) {
		return String.format(Locale.ROOT, "%.0f%%", v * 100);
	}

	private Map<String, LlmExtractor.Outcome> runAll(List<Path> files, String model) throws Exception {
		Map<String, LlmExtractor.Outcome> out = new LinkedHashMap<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
			Map<String, Future<LlmExtractor.Outcome>> futures = new LinkedHashMap<>();
			for (Path f : files) {
				JsonNode j = JSON.readTree(f.toFile());
				RawDocument doc = RawDocument.of(j.path("source").asString(), j.path("source_ref").asString(),
						j.path("url").asString(), Instant.now(), j.path("content_type").asString(),
						j.path("body").asString());
				futures.put(f.getFileName().toString(), pool.submit(() -> extractor.extract(doc, model)));
			}
			for (var e : futures.entrySet()) {
				out.put(e.getKey(), e.getValue().get());
			}
		}
		return out;
	}

	/** Field-level accuracy against labels.json; each field is only counted where a label exists. */
	static final class Score {

		final Map<String, int[]> fields = new LinkedHashMap<>(); // name -> {correct, total}

		int parseFail;

		int retries;

		List<String> score(String name, JsonNode label, LlmExtractor.Outcome o) {
			List<String> misses = new ArrayList<>();
			if (label.isMissingNode()) {
				return List.of("no label");
			}
			if (o == null || !o.ok()) {
				parseFail++;
				misses.add("FAILED: " + (o == null ? "no outcome" : o.error()));
				return misses;
			}
			if (o.attempts() > 1) {
				retries++;
			}
			ExtractedPosting p = o.posting();
			check("is_job", label.path("is_job").asBoolean() == p.isJobPosting(), misses,
					"is_job=" + p.isJobPosting());
			if (!label.path("is_job").asBoolean() || !p.isJobPosting()) {
				return misses;
			}
			oneOf("engagement", label, String.valueOf(p.engagement()), misses);
			oneOf("work_mode", label, String.valueOf(p.workMode()), misses);
			if (p.workMode() == dev.jobhuntr.domain.WorkMode.REMOTE) {
				oneOf("remote_scope", label, String.valueOf(p.remoteScope()), misses);
			}
			if (label.has("regions_any")) {
				List<String> got = p.allowedRegions() == null ? List.of()
						: p.allowedRegions().stream().map(r -> r.toUpperCase(Locale.ROOT).replace("UK", "GB")).toList();
				boolean hit = false;
				for (JsonNode r : label.path("regions_any")) {
					hit |= got.contains(r.asString());
				}
				check("regions", hit, misses, "regions=" + got);
			}
			if (label.has("rate")) {
				JsonNode r = label.path("rate");
				boolean ok;
				String got = p.rateMin() + "-" + p.rateMax() + " " + p.currency() + "/" + p.ratePeriod() + " "
						+ p.rateConfidence();
				if (r.isNull()) {
					ok = p.rateMin() == null && p.rateMax() == null;
				}
				else {
					ok = r.path("currency").asString().equalsIgnoreCase(String.valueOf(p.currency()));
					if (r.has("period")) {
						boolean per = false;
						for (JsonNode x : r.path("period")) {
							per |= x.asString().equals(String.valueOf(p.ratePeriod()));
						}
						ok &= per;
					}
					if (r.has("max")) {
						Double v = p.rateMax() != null ? p.rateMax() : p.rateMin();
						ok &= v != null && Math.abs(v - r.path("max").asDouble()) <= r.path("max").asDouble() * 0.01;
					}
				}
				check("rate", ok, misses, "rate=" + got);
			}
			return misses;
		}

		private void oneOf(String field, JsonNode label, String got, List<String> misses) {
			if (!label.has(field)) {
				return;
			}
			boolean ok = false;
			for (Iterator<JsonNode> it = label.path(field).iterator(); it.hasNext();) {
				ok |= it.next().asString().equals(got);
			}
			check(field, ok, misses, field + "=" + got + " (want " + label.path(field) + ")");
		}

		private void check(String field, boolean ok, List<String> misses, String detail) {
			int[] c = fields.computeIfAbsent(field, k -> new int[2]);
			c[1]++;
			if (ok) {
				c[0]++;
			}
			else {
				misses.add(detail);
			}
		}

		/** One line per pass mark this model missed; empty if it passed. */
		List<String> belowPassMarks(int documents) {
			List<String> below = new ArrayList<>();
			if (parseFail > documents * MAX_PARSE_FAILURE_RATE) {
				below.add("parse failures " + parseFail + "/" + documents + " > " + pct(MAX_PARSE_FAILURE_RATE));
			}
			for (String f : FIELDS) {
				int[] c = fields.getOrDefault(f, new int[2]);
				double min = MIN_ACCURACY.get(f);
				if (c[1] > 0 && c[0] < c[1] * min) {
					below.add(f + " " + c[0] + "/" + c[1] + " < " + pct(min));
				}
			}
			return below;
		}

		String row(String model, boolean passed, java.util.Collection<LlmExtractor.Outcome> outcomes, double[] price) {
			// Tokens and cost per document are averaged over calls that used tokens: a call that failed
			// before reaching the model (connection error, 429) costs nothing but processed nothing either,
			// so counting it as a $0 document would make an unreliable model look cheaper.
			List<LlmExtractor.Outcome> used = outcomes.stream().filter(o -> o.promptTokens() > 0).toList();
			double in = used.stream().mapToLong(LlmExtractor.Outcome::promptTokens).average().orElse(0);
			double out = used.stream().mapToLong(LlmExtractor.Outcome::completionTokens).average().orElse(0);
			double secs = outcomes.stream().mapToLong(LlmExtractor.Outcome::millis).average().orElse(0) / 1000.0;
			StringBuilder sb = new StringBuilder("| ").append(model).append(" | ").append(passed ? "PASS" : "FAIL")
				.append(" | ").append(parseFail).append("/").append(outcomes.size()).append(" | ").append(retries);
			for (String f : FIELDS) {
				int[] c = fields.getOrDefault(f, new int[2]);
				sb.append(" | ").append(c[0]).append("/").append(c[1]);
			}
			String cost = price == null || used.isEmpty() ? "?" : String.format(Locale.ROOT, "%.2f", (in * price[0] + out * price[1]) * 1000);
			return sb.append(String.format(Locale.ROOT, " | %.0f | %.0f | %s | %.1f |", in, out, cost, secs)).toString();
		}

	}

}
