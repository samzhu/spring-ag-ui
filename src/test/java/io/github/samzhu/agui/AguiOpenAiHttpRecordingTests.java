package io.github.samzhu.agui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import io.github.samzhu.agui.core.RunProducer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		classes = AguiOpenAiHttpRecordingTests.Application.class)
class AguiOpenAiHttpRecordingTests {

	private static final ObjectMapper JSON = new ObjectMapper();
	private static final Gateway GATEWAY = new Gateway();
	private static final HttpClient CLIENT = HttpClient.newHttpClient();
	private static final String UTF8_INPUT = "[{\"id\":\"u1\",\"role\":\"user\",\"content\":\"短い日本語と中文🙂\"}]";
	private static final String MULTI_TURN_INPUT = "[{\"id\":\"system\",\"role\":\"system\",\"content\":\"回答簡短。\"},"
			+ "{\"id\":\"u1\",\"role\":\"user\",\"content\":\"第一回合\"},"
			+ "{\"id\":\"a1\",\"role\":\"assistant\",\"content\":\"我記下第一回合。\"},"
			+ "{\"id\":\"u2\",\"role\":\"user\",\"content\":\"接續上一回合\"}]";

	@SpringBootConfiguration
	@EnableAutoConfiguration
	@ImportAutoConfiguration(io.github.samzhu.agui.autoconfigure.AguiAutoConfiguration.class)
	static class Application {
		@Bean ChatModel openAiChatModel() {
			OpenAiChatOptions options = OpenAiChatOptions.builder().apiKey("local-test-value")
					.baseUrl("http://127.0.0.1:" + GATEWAY.port() + "/v1")
					.model("gpt-4.1-mini").maxCompletionTokens(128).maxRetries(0).build();
			return OpenAiChatModel.builder().options(options).build();
		}
		@Bean ChatClient chatClient(ChatModel chatModel) { return ChatClient.create(chatModel); }
	}

	@LocalServerPort int port;
	@Autowired RunProducer producer;
	@Autowired ChatModel chatModel;
	@Autowired ChatClient chatClient;

	@Test
	void offlineFixtureReplayMatchesBothHttpExchangesByteForByte() throws Exception {
		assertTrue(producer instanceof io.github.samzhu.agui.springai.ChatClientRunProducer);
		assertTrue(chatModel instanceof org.springframework.ai.openai.OpenAiChatModel);
		assertTrue(chatClient != null);
		for (String scenario : new String[] {"utf8", "multi-turn"}) {
			ExchangePair fixture = readFixture(scenario);
			GATEWAY.useFixture(fixture.model);
			ExchangePair first = postFixture(fixture, fixture.agent.requestBody);
			assertEquals(fixture, first);
			assertCompleteTextRun(first.agent.responseBody);
			assertEquals(modelTextDeltas(fixture.model.responseBody), textDeltas(first.agent.responseBody));
			if (isSynthetic(fixture.source) && scenario.equals("utf8")) {
				assertRichUpstreamFixture(first.model.responseBody);
				assertEquals(List.of("收到 ", "UTF-8：你好🙂"), textDeltas(first.agent.responseBody));
			}
			else if (isSynthetic(fixture.source)) assertEquals(List.of("回合已接續。"), textDeltas(first.agent.responseBody));
			GATEWAY.replay(fixture.model);
			ExchangePair replay = postFixture(fixture, fixture.agent.requestBody);
			assertEquals(first, replay);
		}
	}

	@Test
	void mapsSyntheticProviderFailureAndAbortedSseToRunError() throws Exception {
		GATEWAY.setResponse(429, Map.of("content-type", "application/json"), "provider-private".getBytes(StandardCharsets.UTF_8));
		HttpResponse<byte[]> rejected = post("error-run", "[{\"id\":\"u\",\"role\":\"user\",\"content\":\"錯誤測試\"}]");
		String errorBody = new String(rejected.body(), StandardCharsets.UTF_8);
		assertEquals(200, rejected.statusCode());
		assertTrue(errorBody.contains("RUN_ERROR"));
		assertTrue(!errorBody.contains("provider-private"));

		byte[] partial = "data: {\"id\":\"mock-abort\",\"choices\":[{\"delta\":{\"content\":\"part\"}}]}\n\ndata: {".getBytes(StandardCharsets.UTF_8);
		GATEWAY.setAbort(partial);
		HttpResponse<byte[]> aborted = post("abort-run", "[{\"id\":\"u\",\"role\":\"user\",\"content\":\"中止測試\"}]");
		String abortBody = new String(aborted.body(), StandardCharsets.UTF_8);
		assertEquals(200, aborted.statusCode());
		assertTrue(abortBody.contains("RUN_ERROR"));
		assertTrue(!abortBody.contains("RUN_FINISHED"));
	}

	@Test
	void preservesSyntheticModelTextThatDiffersFromTheFixtureDefault() throws Exception {
		ExchangePair fixture = readFixture("utf8");
		GATEWAY.setResponse(200, Map.of("content-type", "text/event-stream"),
				Gateway.openAiSse(List.of("這是不同的合成回答。"), "gpt-4.1-mini"));
		HttpResponse<byte[]> response = post(fixture.agent.requestBody.getBytes(StandardCharsets.UTF_8));
		String output = new String(response.body(), StandardCharsets.UTF_8);
		assertEquals(200, response.statusCode());
		assertCompleteTextRun(output);
		assertEquals(modelTextDeltas(GATEWAY.captured().responseBody), textDeltas(output));
		assertEquals(List.of("這是不同的合成回答。"), textDeltas(output));
		assertTrue(!textDeltas(output).contains("收到 "));
	}

	@Test
	@Tag("openai-live")
	void recordsTwoShortTextRunsAndReplaysThemBeforePromotingFixtures() throws Exception {
		String mode = System.getProperty("agui.openai.mode", "");
		assertTrue(mode.equals("dry-run") || mode.equals("live"), "openAiLiveTest requires explicit dry-run or live mode");
		ExchangePair utf8 = record("utf8", "dry-utf8", UTF8_INPUT);
		ExchangePair multiTurn = record("multi-turn", "dry-turn", MULTI_TURN_INPUT);
		assertCompleteTextRun(utf8.agent.responseBody);
		assertCompleteTextRun(multiTurn.agent.responseBody);
		assertTrue(utf8.model.requestBody.contains("\"stream\":true"));
		assertTrue(utf8.model.requestBody.contains("gpt-4.1-mini"));
		assertTrue(multiTurn.model.requestBody.contains("我記下第一回合。"));
		assertTrue(utf8.model.responseBody.contains("[DONE]"));
		assertTrue(multiTurn.model.responseBody.contains("[DONE]"));
		assertEquals(modelTextDeltas(utf8.model.responseBody), textDeltas(utf8.agent.responseBody));
		assertEquals(modelTextDeltas(multiTurn.model.responseBody), textDeltas(multiTurn.agent.responseBody));
		if (mode.equals("dry-run")) {
			assertRichUpstreamFixture(utf8.model.responseBody);
			assertEquals(List.of("收到 ", "UTF-8：你好🙂"), textDeltas(utf8.agent.responseBody));
		}
		String source = mode.equals("live") ? "live-openai-through-user-loopback-proxy" : "synthetic-local-dry-run";
		ExchangePair recordedUtf8 = new ExchangePair(source, utf8.scenario, utf8.agent, utf8.model);
		ExchangePair recordedMultiTurn = new ExchangePair(source, multiTurn.scenario, multiTurn.agent, multiTurn.model);
		ExchangePair storedUtf8 = readRecordedFixture("utf8");
		ExchangePair storedMultiTurn = readRecordedFixture("multi-turn");
		assertEquals(recordedUtf8, storedUtf8);
		assertEquals(recordedMultiTurn, storedMultiTurn);
		assertEquals(storedUtf8, replay(storedUtf8));
		assertEquals(storedMultiTurn, replay(storedMultiTurn));
		if (mode.equals("live")) {
			writeFixture(storedUtf8, Path.of("src", "test", "resources", "openai-recordings"));
			writeFixture(storedMultiTurn, Path.of("src", "test", "resources", "openai-recordings"));
		}
	}

	private ExchangePair record(String scenario, String runId, String messages) throws Exception {
		GATEWAY.clearCaptured();
		byte[] requestBody = agentRequest(runId, messages);
		HttpResponse<byte[]> response = post(requestBody);
		assertEquals(200, response.statusCode(), "AG-UI HTTP status " + response.statusCode());
		ExchangeRecord model = GATEWAY.captured();
		if (model.status != 200) throw new AssertionError("OpenAI proxy HTTP status " + model.status);
		ExchangeRecord agent = agentExchange(requestBody, response);
		ExchangePair recorded = new ExchangePair(sourceType(), scenario, agent, model);
		writeFixture(recorded, Path.of("build", "openai-recordings"));
		assertEquals(modelTextDeltas(model.responseBody), textDeltas(agent.responseBody));
		return recorded;
	}

	private ExchangePair replay(ExchangePair pair) throws Exception {
		GATEWAY.replay(pair.model);
		HttpResponse<byte[]> response = post(pair.agent.requestBody.getBytes(StandardCharsets.UTF_8));
		return new ExchangePair(pair.source, pair.scenario, agentExchange(pair.agent.requestBody.getBytes(StandardCharsets.UTF_8), response), GATEWAY.captured());
	}

	private ExchangePair postFixture(ExchangePair fixture, String requestBody) throws Exception {
		GATEWAY.clearCaptured();
		HttpResponse<byte[]> response = post(requestBody.getBytes(StandardCharsets.UTF_8));
		return new ExchangePair(fixture.source, fixture.scenario, agentExchange(requestBody.getBytes(StandardCharsets.UTF_8), response), GATEWAY.captured());
	}

	private static String sourceType() {
		return switch (System.getProperty("agui.openai.mode", "mock")) {
			case "live" -> "live-openai-through-user-loopback-proxy";
			case "dry-run" -> "synthetic-local-dry-run";
			default -> "synthetic-local-http-mock";
		};
	}

	private static boolean isSynthetic(String source) {
		return source.startsWith("synthetic-local-");
	}

	private HttpResponse<byte[]> post(String runId, String messages) throws Exception {
		return post(agentRequest(runId, messages));
	}

	private HttpResponse<byte[]> post(byte[] requestBody) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/agent"))
				.header("Content-Type", "application/json").header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofByteArray(requestBody)).build();
		return CLIENT.send(request, HttpResponse.BodyHandlers.ofByteArray());
	}

	private static byte[] agentRequest(String runId, String messages) {
		return ("{\"threadId\":\"record-thread\",\"runId\":\"" + runId + "\",\"protocolVersion\":\"1.0\",\"messages\":" + messages + "}")
				.getBytes(StandardCharsets.UTF_8);
	}

	private static ExchangeRecord agentExchange(byte[] requestBody, HttpResponse<byte[]> response) {
		return new ExchangeRecord("POST", "/agent", response.statusCode(),
				Map.of("Content-Type", "application/json", "Accept", "text/event-stream"),
				Map.of("Content-Type", headerType(response.headers().firstValue("content-type").orElse(""))),
				new String(requestBody, StandardCharsets.UTF_8), new String(response.body(), StandardCharsets.UTF_8));
	}

	private static String headerType(String value) { return value.split(";", 2)[0]; }

	private static ExchangePair readFixture(String scenario) throws IOException {
		Path path = Path.of("src", "test", "resources", "openai-recordings", scenario + ".json");
		return JSON.readValue(Files.readString(path, StandardCharsets.UTF_8), ExchangePair.class);
	}

	private static ExchangePair readRecordedFixture(String scenario) throws IOException {
		Path path = Path.of("build", "openai-recordings", scenario + ".json");
		return JSON.readValue(Files.readString(path, StandardCharsets.UTF_8), ExchangePair.class);
	}

	private static void writeFixture(ExchangePair pair, Path directory) throws IOException {
		Files.createDirectories(directory);
		Files.writeString(directory.resolve(pair.scenario + ".json"), JSON.writerWithDefaultPrettyPrinter().writeValueAsString(pair) + "\n", StandardCharsets.UTF_8);
	}

	private static List<String> textDeltas(String sse) throws IOException {
		List<String> deltas = new ArrayList<>();
		for (JsonNode event : aguiEvents(sse)) {
			if (event.path("type").asText().equals("TEXT_MESSAGE_CONTENT")) deltas.add(event.path("delta").asText());
		}
		return deltas.stream().filter(value -> !value.isEmpty()).toList();
	}

	private static List<String> modelTextDeltas(String sse) throws IOException {
		List<String> deltas = new ArrayList<>();
		for (String frame : sse.split("\\n\\n")) {
			for (String line : frame.split("\\n")) {
				if (!line.startsWith("data:") || line.substring(5).strip().equals("[DONE]")) continue;
				JsonNode chunk = JSON.readTree(line.substring(5).strip());
				JsonNode choices = chunk.path("choices");
				if (!choices.isArray() || choices.isEmpty()) continue;
				JsonNode content = choices.get(0).path("delta").path("content");
				if (content.isTextual() && !content.asText().isEmpty()) deltas.add(content.asText());
			}
		}
		return deltas;
	}

	private static void assertCompleteTextRun(String sse) throws IOException {
		List<JsonNode> events = aguiEvents(sse);
		List<String> types = events.stream().map(event -> event.path("type").asText()).toList();
		assertEquals("RUN_STARTED", types.getFirst());
		assertTrue(types.contains("TEXT_MESSAGE_START"));
		assertTrue(!textDeltas(sse).isEmpty(), "AG-UI run must contain a non-empty text delta");
		assertTrue(types.contains("TEXT_MESSAGE_END"));
		assertEquals("RUN_FINISHED", types.getLast());
		assertEquals(1L, types.stream().filter("RUN_FINISHED"::equals).count());
		assertTrue(!types.contains("RUN_ERROR"));
	}

	private static List<JsonNode> aguiEvents(String sse) throws IOException {
		List<JsonNode> events = new ArrayList<>();
		for (String frame : sse.split("\\n\\n")) {
			for (String line : frame.split("\\n")) {
				if (line.startsWith("data:")) events.add(JSON.readTree(line.substring(5).strip()));
			}
		}
		return events;
	}

	private static void assertRichUpstreamFixture(String sse) throws IOException {
		List<String> data = new ArrayList<>();
		for (String frame : sse.split("\\n\\n")) {
			for (String line : frame.split("\\n")) if (line.startsWith("data:")) data.add(line.substring(5).strip());
		}
		assertEquals(6, data.size());
		JsonNode role = JSON.readTree(data.get(0));
		assertEquals("assistant", role.at("/choices/0/delta/role").asText());
		assertTrue(!role.at("/choices/0/delta").has("content"));
		assertEquals("收到 ", JSON.readTree(data.get(1)).at("/choices/0/delta/content").asText());
		assertEquals("UTF-8：你好🙂", JSON.readTree(data.get(2)).at("/choices/0/delta/content").asText());
		assertEquals("stop", JSON.readTree(data.get(3)).at("/choices/0/finish_reason").asText());
		JsonNode usage = JSON.readTree(data.get(4));
		assertEquals(0, usage.path("choices").size());
		assertTrue(usage.path("usage").isObject());
		assertEquals("[DONE]", data.get(5));
	}

	private record ExchangePair(String source, String scenario, ExchangeRecord agent, ExchangeRecord model) { }
	private record ExchangeRecord(String method, String path, int status, Map<String, String> requestHeaders,
			Map<String, String> responseHeaders, String requestBody, String responseBody) { }

	private static final class Gateway {
		private final HttpServer server;
		private final HttpClient upstreamClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
		private final AtomicReference<ExchangeRecord> fixture = new AtomicReference<>();
		private final AtomicReference<ExchangeRecord> replay = new AtomicReference<>();
		private final AtomicReference<ExchangeRecord> captured = new AtomicReference<>();
		private volatile Response override;
		private final URI upstream;

		private Gateway() {
			try {
				String mode = System.getProperty("agui.openai.mode", "mock");
				if (mode.equals("live")) upstream = validateProxy(System.getProperty("agui.openai.record-proxy-url", ""));
				else if (mode.equals("dry-run")) upstream = startSyntheticUpstream();
				else upstream = null;
				server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
				server.createContext("/v1/chat/completions", exchange -> {
					byte[] requestBody = exchange.getRequestBody().readAllBytes();
					String method = exchange.getRequestMethod();
					String path = exchange.getRequestURI().toString();
					Map<String, String> requestHeaders = requestHeaders(exchange.getRequestHeaders());
					ExchangeRecord replayRecord = replay.getAndSet(null);
					Response selected;
					if (replayRecord != null) {
						if (!replayRecord.method.equals(method) || !replayRecord.path.equals(path) || !replayRecord.requestBody.equals(new String(requestBody, StandardCharsets.UTF_8))) {
							throw new IllegalStateException("重播上游 request 原文不一致");
						}
						selected = new Response(replayRecord.status, replayRecord.responseHeaders, replayRecord.responseBody.getBytes(StandardCharsets.UTF_8), false);
					}
					else if (override != null) selected = override;
					else if (upstream != null) selected = forward(upstream, requestBody, requestHeaders);
					else {
						ExchangeRecord expected = java.util.Objects.requireNonNull(fixture.get(), "Offline exchange fixture is not set.");
						if (!expected.requestBody.equals(new String(requestBody, StandardCharsets.UTF_8))) {
							throw new IllegalStateException("重播上游 request 原文不一致");
						}
						selected = new Response(expected.status, expected.responseHeaders, expected.responseBody.getBytes(StandardCharsets.UTF_8), false);
					}
					Map<String, String> responseHeaders = lowerCase(selected.headers);
					captured.set(new ExchangeRecord(method, path, selected.status, requestHeaders, responseHeaders,
							new String(requestBody, StandardCharsets.UTF_8), new String(selected.body, StandardCharsets.UTF_8)));
					selected.headers.forEach((name, value) -> exchange.getResponseHeaders().set(name, value));
					exchange.sendResponseHeaders(selected.status, selected.abort ? selected.body.length + 32 : selected.body.length);
					exchange.getResponseBody().write(selected.body);
					exchange.close();
				});
				server.start();
			}
			catch (Exception exception) {
				throw new IllegalStateException("無法啟動本機 OpenAI HTTP gateway", exception);
			}
		}

		private static URI validateProxy(String value) {
			if (value.isBlank()) throw new IllegalStateException("live 模式需要 AGUI_OPENAI_RECORD_PROXY_URL");
			URI uri = URI.create(value);
			if (!"http".equalsIgnoreCase(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost())
					|| !"/v1/chat/completions".equals(uri.getPath()) || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) {
				throw new IllegalArgumentException("轉送 URL 必須指向 127.0.0.1 的 Chat Completions endpoint");
			}
			return uri;
		}

		private static URI startSyntheticUpstream() throws IOException {
			HttpServer fake = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
			fake.createContext("/v1/chat/completions", exchange -> {
				byte[] request = exchange.getRequestBody().readAllBytes();
				String content = new String(request, StandardCharsets.UTF_8).contains("接續上一回合") ? "回合已接續。" : "收到 UTF-8：你好🙂";
				byte[] response = openAiSse(content);
				exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
				exchange.getResponseHeaders().set("x-request-id", "synthetic-request");
				exchange.getResponseHeaders().set("openai-version", "synthetic-version");
				exchange.sendResponseHeaders(200, response.length);
				exchange.getResponseBody().write(response);
				exchange.close();
			});
			fake.start();
			return URI.create("http://127.0.0.1:" + fake.getAddress().getPort() + "/v1/chat/completions");
		}

		private static byte[] openAiSse(String content) {
			if (content.equals("收到 UTF-8：你好🙂")) return openAiSse(List.of("收到 ", "UTF-8：你好🙂"), "gpt-4.1-mini");
			return openAiSse(List.of(content), "gpt-4.1-mini");
		}

		private static byte[] openAiSse(List<String> chunks, String model) {
			StringBuilder response = new StringBuilder();
			response.append("data: {\"id\":\"synthetic\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"")
					.append(model).append("\",\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\"},\"finish_reason\":null}]}\n\n");
		for (String content : chunks) {
			try {
				response.append("data: {\"id\":\"synthetic\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"")
						.append(model).append("\",\"choices\":[{\"index\":0,\"delta\":{\"content\":")
						.append(JSON.writeValueAsString(content)).append("},\"finish_reason\":null}]}\n\n");
			}
			catch (IOException exception) {
				throw new IllegalStateException(exception);
			}
		}
		response.append("data: {\"id\":\"synthetic\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"")
				.append(model).append("\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n")
				.append("data: {\"id\":\"synthetic\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"")
				.append(model).append("\",\"choices\":[],\"usage\":{\"prompt_tokens\":5,\"completion_tokens\":3,\"total_tokens\":8}}\n\n")
				.append("data: [DONE]\n\n");
		return response.toString().getBytes(StandardCharsets.UTF_8);
		}

		private Response forward(URI uri, byte[] body, Map<String, String> headers) throws IOException {
			HttpRequest.Builder builder = HttpRequest.newBuilder(uri).POST(HttpRequest.BodyPublishers.ofByteArray(body));
			headers.forEach(builder::header);
			HttpResponse<byte[]> result;
			try {
				result = upstreamClient.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
			}
			catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IOException("Interrupted while forwarding the local test request.", exception);
			}
			Map<String, String> responseHeaders = new LinkedHashMap<>();
			for (String name : new String[] {"content-type", "x-request-id", "openai-version"}) {
				result.headers().firstValue(name).ifPresent(value -> responseHeaders.put(name, value));
			}
			return new Response(result.statusCode(), responseHeaders, result.body(), false);
		}

		private static Map<String, String> requestHeaders(com.sun.net.httpserver.Headers headers) {
			Map<String, String> values = new LinkedHashMap<>();
			for (String name : new String[] {"Content-Type", "Accept", "X-Client-Request-Id"}) {
				String value = headers.getFirst(name);
				if (value != null) values.put(name, value);
			}
			return values;
		}

		private static Map<String, String> lowerCase(Map<String, String> headers) {
			Map<String, String> values = new LinkedHashMap<>();
			headers.forEach((name, value) -> values.put(name.toLowerCase(Locale.ROOT), value));
			return values;
		}

		int port() { return server.getAddress().getPort(); }
		void useFixture(ExchangeRecord value) { fixture.set(value); override = null; replay.set(null); }
		void replay(ExchangeRecord value) { replay.set(value); override = null; }
		void clearCaptured() { captured.set(null); }
		ExchangeRecord captured() { return java.util.Objects.requireNonNull(captured.get()); }
		void setResponse(int status, Map<String, String> headers, byte[] body) { override = new Response(status, headers, body, false); fixture.set(null); replay.set(null); }
		void setAbort(byte[] body) { override = new Response(200, Map.of("content-type", "text/event-stream"), body, true); fixture.set(null); replay.set(null); }
	}

	private record Response(int status, Map<String, String> headers, byte[] body, boolean abort) { }
}
