package io.github.samzhu.agui.springai;

import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.RunAgentInput;
import io.github.samzhu.agui.core.RunError;
import io.github.samzhu.agui.core.RunFinished;
import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.core.RunIdentity;
import io.github.samzhu.agui.core.RunStarted;
import io.github.samzhu.agui.core.TextMessageContent;
import io.github.samzhu.agui.core.TextMessageEnd;
import io.github.samzhu.agui.core.TextMessageStart;
import io.github.samzhu.agui.mvc.internal.DiagnosticPublisher;
import java.util.concurrent.Flow;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.client.ChatClient;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;
import java.util.Map;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 將 Spring AI ChatClient 的文字串流轉成 AG-UI run 事件。 */
public final class ChatClientRunProducer implements RunProducer {

	private static final Logger LOGGER = LoggerFactory.getLogger(ChatClientRunProducer.class);

	private final ChatClient chatClient;

	/**
	 * 建立 producer；事件排程依 ChatClient 的 Reactor publisher 決定。
	 *
	 * @param chatClient Spring AI ChatClient
	 */
	public ChatClientRunProducer(ChatClient chatClient) {
		this.chatClient = java.util.Objects.requireNonNull(chatClient, "chatClient 不可為 null");
	}

	/** 回傳惰性文字事件串流；訂閱取消會傳遞至上游 publisher。 */
	@Override
	public Flow.Publisher<AguiEvent> run(RunAgentInput input) {
		String messageId = RunIdentity.availableMessageId(input);
		return new DiagnosticPublisher() {
			@Override public void subscribeWithDiagnostics(Flow.Subscriber<? super AguiEvent> subscriber,
					Consumer<Throwable> failures) {
				Flux<AguiEvent> response = Flux.defer(() -> chatClient.prompt()
						.messages(input.messages().stream().map(ChatClientRunProducer::toMessage).filter(java.util.Objects::nonNull).toList())
						.stream().content()
						.map(text -> (AguiEvent) new TextMessageContent(messageId, text)));
				Flux<AguiEvent> events = Flux.concat(
						Flux.just(new RunStarted(input.threadId(), input.runId(), "1.0")),
						Flux.just(new TextMessageStart(messageId, "assistant")), response,
						Flux.just(new TextMessageEnd(messageId), new RunFinished(input.threadId(), input.runId())))
					.onErrorResume(error -> {
						failures.accept(error);
						return Flux.just(new TextMessageEnd(messageId), new RunError("模型回應失敗", "MODEL_ERROR"));
					});
				JdkFlowAdapter.publisherToFlowPublisher(events).subscribe(subscriber);
			}
		};
	}

	private static Message toMessage(RunAgentInput.Message message) {
		return switch (message.role()) {
			case "system", "developer" -> new SystemMessage(textContent(message));
			case "user" -> new UserMessage(textContent(message));
			case "assistant" -> new AssistantMessage(message.content() == null ? "" : message.content().toString());
			default -> {
				LOGGER.warn("略過 Spring AI 文字路徑無法使用的 message role");
				yield null;
			}
		};
	}

	private static String textContent(RunAgentInput.Message message) {
		if (message.content() instanceof String text) return text;
		if (!(message.content() instanceof java.util.List<?> parts)) return "";
		StringBuilder text = new StringBuilder();
		for (Object part : parts) {
			if (part instanceof Map<?, ?> map && "text".equals(map.get("type")) && map.get("text") instanceof String value) {
				text.append(value);
			}
			else LOGGER.warn("略過 Spring AI 文字路徑無法使用的 content part");
		}
		return text.toString();
	}
}
