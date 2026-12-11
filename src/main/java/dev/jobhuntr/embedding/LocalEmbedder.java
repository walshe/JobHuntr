package dev.jobhuntr.embedding;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

/**
 * Local sentence embeddings (design D5): all-MiniLM-L6-v2 (384 dims) run with ONNX Runtime, mean-pooled
 * over the attention mask and L2-normalised, so cosine distance in pgvector compares meaning. The
 * tokenizer ships in the spring-ai-transformers jar; the model is downloaded once (checksum-verified)
 * and cached. Embedding itself makes no network or API calls.
 */
@Component
public class LocalEmbedder implements DisposableBean {

	public static final int DIMENSIONS = 384;

	/** Identifies the embedding model; changing it means re-embedding every posting. */
	public static final String MODEL = "all-MiniLM-L6-v2";

	private static final String TOKENIZER = "onnx/all-MiniLM-L6-v2/tokenizer.json";

	/** The jar holds only a Git LFS pointer for the model, so it is downloaded once and cached. */
	static final String MODEL_URI = "https://media.githubusercontent.com/media/spring-projects/spring-ai/refs/heads/main/models/spring-ai-transformers/src/main/resources/onnx/all-MiniLM-L6-v2/model.onnx";

	/** From the LFS pointer in the jar; the download is rejected if it doesn't match. */
	static final String MODEL_SHA256 = "e3dde332c13808c718680e7bf74a574e7e5d06f55bd6e1527e51509dcb8206f3";

	private static final int MAX_TOKENS = 256;

	private final Path cacheDir;

	private final OrtEnvironment env = OrtEnvironment.getEnvironment();

	private OrtSession session;

	private HuggingFaceTokenizer tokenizer;

	public LocalEmbedder(@Value("${jobhuntr.embedding.cache-dir:${user.home}/.cache/jobhuntr}") String cacheDir) {
		this.cacheDir = Path.of(cacheDir);
	}

	/** Loads the model on first use (downloading it the first time ever, ~90 MB). */
	private synchronized void load() {
		if (session != null) {
			return;
		}
		OrtSession newSession = null;
		try {
			Path model = ModelFiles.cached(MODEL_URI, MODEL_SHA256, cacheDir.resolve("all-MiniLM-L6-v2.onnx"));
			newSession = env.createSession(model.toString(), new OrtSession.SessionOptions());
			HuggingFaceTokenizer newTokenizer;
			try (InputStream in = new ClassPathResource(TOKENIZER).getInputStream()) {
				newTokenizer = HuggingFaceTokenizer.newInstance(in,
						Map.of("truncation", "true", "maxLength", String.valueOf(MAX_TOKENS), "padding", "false"));
			}
			// Only now is the embedder usable; a partial load leaves it unloaded so the next call retries.
			this.tokenizer = newTokenizer;
			this.session = newSession;
		}
		catch (IOException | OrtException | RuntimeException | LinkageError e) {
			if (newSession != null) {
				try {
					newSession.close();
				}
				catch (OrtException ignored) {
					// closing a half-built session: nothing more to do
				}
			}
			throw new IllegalStateException("Could not load the embedding model: " + e.getMessage(), e);
		}
	}

	public float[] embed(String text) {
		load();
		Encoding enc = tokenizer.encode(text == null ? "" : text);
		long[] ids = enc.getIds();
		long[] mask = enc.getAttentionMask();
		long[] types = enc.getTypeIds();
		try (OnnxTensor idT = OnnxTensor.createTensor(env, new long[][] { ids });
				OnnxTensor maskT = OnnxTensor.createTensor(env, new long[][] { mask });
				OnnxTensor typeT = OnnxTensor.createTensor(env, new long[][] { types });
				OrtSession.Result out = session
					.run(Map.of("input_ids", idT, "attention_mask", maskT, "token_type_ids", typeT))) {
			float[][] hidden = ((float[][][]) out.get(0).getValue())[0];
			return normalise(meanPool(hidden, mask));
		}
		catch (OrtException e) {
			throw new IllegalStateException("Embedding failed", e);
		}
	}

	public List<float[]> embed(List<String> texts) {
		List<float[]> result = new ArrayList<>(texts.size());
		texts.forEach(t -> result.add(embed(t)));
		return result;
	}

	static float[] meanPool(float[][] tokens, long[] mask) {
		float[] sum = new float[tokens[0].length];
		int n = 0;
		for (int t = 0; t < tokens.length; t++) {
			if (mask[t] == 0) {
				continue;
			}
			n++;
			for (int d = 0; d < sum.length; d++) {
				sum[d] += tokens[t][d];
			}
		}
		for (int d = 0; d < sum.length; d++) {
			sum[d] /= Math.max(n, 1);
		}
		return sum;
	}

	static float[] normalise(float[] v) {
		double norm = 0;
		for (float x : v) {
			norm += x * x;
		}
		norm = Math.sqrt(norm);
		if (norm > 0) {
			for (int i = 0; i < v.length; i++) {
				v[i] /= (float) norm;
			}
		}
		return v;
	}

	/** pgvector text form, e.g. "[0.1,0.2,...]". */
	public static String toPgVector(float[] v) {
		StringBuilder sb = new StringBuilder(v.length * 10).append('[');
		for (int i = 0; i < v.length; i++) {
			if (i > 0) {
				sb.append(',');
			}
			sb.append(v[i]);
		}
		return sb.append(']').toString();
	}

	@Override
	public synchronized void destroy() throws OrtException {
		if (session != null) {
			session.close();
			session = null;
		}
		if (tokenizer != null) {
			tokenizer.close();
			tokenizer = null;
		}
	}

}
