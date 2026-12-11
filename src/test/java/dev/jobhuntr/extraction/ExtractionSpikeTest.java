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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Spike 2 (tasks 2.3/2.4): runs the draft extractor over hand-labelled fixtures for each model and
 * scores it. Makes paid OpenRouter calls, so it only runs when asked:
 *
 * <pre>./mvnw test -Dtest=ExtractionSpikeTest -Dspike=true -Dspike.models=a/b,c/d</pre>
 *
 * Writes a markdown report and per-document JSON to target/spike/.
 */
@EnabledIfSystemProperty(named = "spike", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestcontainersConfiguration.class)
class ExtractionSpikeTest {

	private static final Path FIXTURES = Path.of("src/test/resources/fixtures/extraction");

	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Autowired
	LlmExtractor extractor;

	@Test
	void compareModels() throws Exception {
		JsonNode labels = JSON.readTree(FIXTURES.resolve("labels.json").toFile());
		List<Path> files;
		try (Stream<Path> s = Files.list(FIXTURES)) {
			files = s.filter(p -> p.toString().endsWith(".json") && !p.endsWith("labels.json")).sorted().toList();
		}
		String[] models = System.getProperty("spike.models", "anthropic/claude-haiku-5.5").split(",");
		Path outDir = Files.createDirectories(Path.of("target/spike"));
		StringBuilder report = new StringBuilder("# Extraction spike results (" + Instant.now() + ")\n\n");
		report.append("Prompt: ").append(LlmExtractor.PROMPT_VERSION).append(", documents: ").append(files.size()).append("\n\n");
		report.append("| model | parse fail | retries | is_job | engagement | work_mode | remote_scope | regions | rate | avg in tok | avg out tok | avg s |\n");
		report.append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
		StringBuilder details = new StringBuilder();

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
			report.append(sc.row(model.trim(), outcomes.values())).append("\n");
		}
		report.append("\n### Misses\n").append(details);
		Files.writeString(outDir.resolve("report.md"), report.toString());
		System.out.println(report);
	}

	private Map<String, LlmExtractor.Outcome> runAll(List<Path> files, String model) throws Exception {
		Map<String, LlmExtractor.Outcome> out = new LinkedHashMap<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
			Map<String, Future<LlmExtractor.Outcome>> futures = new LinkedHashMap<>();
			for (Path f : files) {
				JsonNode j = JSON.readTree(f.toFile());
				RawDocument doc = new RawDocument(j.path("source").asString(), j.path("source_ref").asString(),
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

		String row(String model, java.util.Collection<LlmExtractor.Outcome> outcomes) {
			double in = outcomes.stream().mapToLong(LlmExtractor.Outcome::promptTokens).average().orElse(0);
			double out = outcomes.stream().mapToLong(LlmExtractor.Outcome::completionTokens).average().orElse(0);
			double secs = outcomes.stream().mapToLong(LlmExtractor.Outcome::millis).average().orElse(0) / 1000.0;
			StringBuilder sb = new StringBuilder("| ").append(model).append(" | ").append(parseFail).append("/")
				.append(outcomes.size()).append(" | ").append(retries);
			for (String f : List.of("is_job", "engagement", "work_mode", "remote_scope", "regions", "rate")) {
				int[] c = fields.getOrDefault(f, new int[2]);
				sb.append(" | ").append(c[0]).append("/").append(c[1]);
			}
			return sb.append(String.format(Locale.ROOT, " | %.0f | %.0f | %.1f |", in, out, secs)).toString();
		}

	}

}
