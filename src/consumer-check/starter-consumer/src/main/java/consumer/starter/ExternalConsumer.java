package consumer.starter;

import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.RunAgentInput;
import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.core.TextRunProducer;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;

@SpringBootApplication
public class ExternalConsumer {
	public static void main(String[] args) throws Exception {
		SpringApplication application = new SpringApplication(ExternalConsumer.class);
		application.setDefaultProperties(Map.of("server.port", "0", "server.address", "127.0.0.1"));
		try (ConfigurableApplicationContext context = application.run(args)) {
			int port = ((WebServerApplicationContext) context).getWebServer().getPort();
			HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/agent"))
				.timeout(Duration.ofSeconds(10))
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"thread\",\"runId\":\"run\",\"protocolVersion\":\"1.0\",\"messages\":[]}"))
				.build();
			HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
			String contentType = response.headers().firstValue("content-type").orElse("");
			String typePrefix = "data: {\"type\":\"";
			List<String> eventTypes = response.body().lines()
				.filter(line -> line.startsWith("data: {\"type\":"))
				.map(line -> {
					int typeEnd = line.indexOf('"', typePrefix.length());
					return typeEnd < 0 ? "INVALID_TYPE" : line.substring(typePrefix.length(), typeEnd);
				})
				.toList();
			List<String> expected = List.of("RUN_STARTED", "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "RUN_FINISHED");
			if (response.statusCode() != 200 || !contentType.startsWith("text/event-stream") || !eventTypes.equals(expected)) {
				throw new AssertionError("starter POST 驗證失敗：status=" + response.statusCode()
					+ ", contentType=" + contentType + ", eventTypes=" + eventTypes + ", expected=" + expected);
			}
			System.out.println("獨立 consumer HTTP POST 通過：status=200, SSE frames=" + eventTypes.size()
				+ ", events=" + String.join(",", eventTypes));
		}
	}

	@Bean
	RunProducer runProducer() {
		TextRunProducer text = new TextRunProducer(input -> "external consumer response");
		return new RunProducer() {
			@Override
			public Flow.Publisher<AguiEvent> run(RunAgentInput input) {
				return text.run(input);
			}
		};
	}
}
