package io.github.samzhu.agui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.mockito.ArgumentMatchers;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import io.github.samzhu.agui.core.RunProducer;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import reactor.core.publisher.Flux;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		classes = AguiChatClientAutoConfigurationHttpTests.Application.class)
class AguiChatClientAutoConfigurationHttpTests {

	@SpringBootConfiguration
	@EnableAutoConfiguration
	static class Application {
		@Bean ChatModel chatModel() {
			ChatModel model = mock(ChatModel.class, Answers.CALLS_REAL_METHODS);
			doReturn(Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("mock model reply"))))))
					.when(model).stream(ArgumentMatchers.any(Prompt.class));
			return model;
		}
		@Bean ChatClient chatClient(ChatModel model) { return ChatClient.create(model); }
	}

	@LocalServerPort int port;
	@Autowired RunProducer producer;

	@Test
	void autoConfiguredChatClientProducerHandlesHttpPost() throws Exception {
		assertTrue(producer instanceof io.github.samzhu.agui.springai.ChatClientRunProducer);
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"http\",\"runId\":\"chat-run\",\"messages\":["
						+ "{\"id\":\"user-1\",\"role\":\"user\",\"content\":\"hello\"}]}"))
				.build();
		HttpResponse<String> response = HttpClient.newHttpClient().send(request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(200, response.statusCode());
		assertTrue(response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream"));
		assertTrue(response.body().contains("\"type\":\"RUN_STARTED\",\"threadId\":\"http\",\"runId\":\"chat-run\",\"protocolVersion\":\"1.0\""));
		assertTrue(response.body().contains("\"delta\":\"mock model reply\""));
		assertTrue(response.body().contains("\"type\":\"RUN_FINISHED\",\"threadId\":\"http\",\"runId\":\"chat-run\""));
	}
}
