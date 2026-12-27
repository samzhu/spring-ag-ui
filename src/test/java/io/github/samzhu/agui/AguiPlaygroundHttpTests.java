package io.github.samzhu.agui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = AguiApplication.class)
class AguiPlaygroundHttpTests {
	@LocalServerPort int port;

	@Test
	void servesThePlaygroundFromTheDemoStaticResourceDirectory() throws Exception {
		assertTrue(new ClassPathResource("static/index.html").exists());
		HttpResponse<String> response = HttpClient.newHttpClient().send(
				HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/")).GET().build(),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(200, response.statusCode());
		assertTrue(response.headers().firstValue("content-type").orElse("").startsWith("text/html"));
		assertTrue(response.body().contains("Spring AG-UI Playground"));
	}

	@Test
	void streamsSeveralRealTextDeltasForTheTextScenario() throws Exception {
		List<String> events = eventJson(post("text", "請用簡短文字介紹 AG-UI 的事件串流。"));
		assertEquals(List.of("RUN_STARTED", "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_CONTENT",
				"TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "RUN_FINISHED"), eventTypes(events));
		assertEquals(List.of("RUN_STARTED 表示這次執行已開始。",
				"你正在讀的回覆分成三段，每段都由一個 TEXT_MESSAGE_CONTENT 事件送達。",
				"展開時間線上的事件，就能看到 delta 裡的文字。最後的 RUN_FINISHED 表示執行完成。"), deltas(events));
	}

	@Test
	void responseUsesTheCurrentMultibyteUserInput() throws Exception {
		List<String> events = eventJson(post("text", "自訂問題：請解釋 🚀 與事件順序"));
		assertEquals("你提到「自訂問題：請解釋 🚀 與事件順序」。", deltas(events).getFirst());
		assertEquals("這是本機示範回應，不會呼叫模型。", deltas(events).get(1));
	}

	@Test
	void keepsTheOriginalFiveFrameResponseWhenNoScenarioIsForwarded() throws Exception {
		HttpResponse<String> response = HttpClient.newHttpClient().send(
				requestWithoutScenario(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(200, response.statusCode());
		assertEquals(5, response.body().split("\\n\\n", -1).length - 1);
		assertTrue(response.body().contains("AG-UI run legacy-run 已完成。"));
	}

	@Test
	void errorScenarioEndsWithRunErrorAndAResubmissionCanFinish() throws Exception {
		String failed = post("error", "錯誤情境");
		assertTrue(failed.contains("\"type\":\"RUN_ERROR\""));
		assertTrue(!failed.contains("RUN_FINISHED"));
		String successful = post("text", "重新執行");
		assertTrue(successful.contains("RUN_FINISHED"), successful);
	}

	@Test
	void closingASlowRunConnectionAllowsTheNextRunToComplete() throws Exception {
		HttpResponse<java.io.InputStream> response = HttpClient.newHttpClient().send(
				request("slow", "slow-run"), HttpResponse.BodyHandlers.ofInputStream());
		assertEquals(200, response.statusCode());
		BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
		assertTrue(reader.readLine().contains("RUN_STARTED"));
		response.body().close();
		String successful = post("text", "after-stop");
		assertTrue(successful.contains("\"runId\":\"test-run\""));
		assertTrue(successful.contains("RUN_FINISHED"), successful);
	}

	private String post(String scenario, String prompt) throws Exception {
		HttpResponse<String> response = HttpClient.newHttpClient().send(request(scenario, "test-run", prompt),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(200, response.statusCode());
		assertTrue(response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream"));
		return response.body();
	}

	private List<String> eventJson(String body) {
		return Arrays.stream(body.split("\\n\\n"))
				.filter(frame -> frame.startsWith("data:"))
				.map(frame -> frame.substring("data:".length()).strip())
				.toList();
	}

	private List<String> eventTypes(List<String> events) {
		return events.stream().map(json -> json.split("\\\"type\\\":\\\"", 2)[1].split("\\\"", 2)[0]).toList();
	}

	private List<String> deltas(List<String> events) {
		return events.stream().filter(json -> json.contains("\"type\":\"TEXT_MESSAGE_CONTENT\""))
				.map(json -> json.split("\\\"delta\\\":\\\"", 2)[1].split("\\\"", 2)[0])
				.toList();
	}

	private HttpRequest request(String scenario, String runId) {
		return request(scenario, runId, "請介紹 AG-UI");
	}

	private HttpRequest request(String scenario, String runId, String prompt) {
		String json = "{\"threadId\":\"playground-thread\",\"runId\":\"" + runId
				+ "\",\"protocolVersion\":\"1.0\",\"messages\":[{\"id\":\"u\",\"role\":\"user\",\"content\":\"" + prompt
				+ "\"}],\"forwardedProps\":{\"scenario\":\"" + scenario + "\"}}";
		return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.timeout(Duration.ofSeconds(12))
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
				.build();
	}

	private HttpRequest requestWithoutScenario() {
		return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"legacy\",\"runId\":\"legacy-run\",\"protocolVersion\":\"1.0\",\"messages\":[]}"))
				.build();
	}
}
