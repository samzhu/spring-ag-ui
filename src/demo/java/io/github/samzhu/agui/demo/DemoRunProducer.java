package io.github.samzhu.agui.demo;

import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.RunAgentInput;
import io.github.samzhu.agui.core.RunError;
import io.github.samzhu.agui.core.RunFinished;
import io.github.samzhu.agui.core.RunIdentity;
import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.core.RunStarted;
import io.github.samzhu.agui.core.TextMessageContent;
import io.github.samzhu.agui.core.TextMessageEnd;
import io.github.samzhu.agui.core.TextMessageStart;
import io.github.samzhu.agui.core.TextRunProducer;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Flow;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.SubmissionPublisher;

public final class DemoRunProducer implements RunProducer {
	private final TextRunProducer defaultProducer;

	DemoRunProducer(TextRunProducer defaultProducer) {
		this.defaultProducer = java.util.Objects.requireNonNull(defaultProducer, "預設 producer 不可為 null");
	}

	@Override
	public Flow.Publisher<AguiEvent> run(RunAgentInput input) {
		String scenario = scenario(input);
		if (scenario == null) return defaultProducer.run(input);
		List<String> response = responseFor(input);

		return subscriber -> {
			SubmissionPublisher<AguiEvent> events = new SubmissionPublisher<>(ForkJoinPool.commonPool(), 1);
			events.subscribe(subscriber);
			Thread.ofVirtual().start(() -> {
				try {
					String messageId = RunIdentity.availableMessageId(input);
					emit(events, new RunStarted(input.threadId(), input.runId(), "1.0"));
					if ("error".equals(scenario)) {
						emit(events, new RunError("示範情境發生錯誤", "DEMO_ERROR"));
						return;
					}
					emit(events, new TextMessageStart(messageId, "assistant"));
					for (int index = 0; index < response.size(); index++) {
						if ("slow".equals(scenario)) Thread.sleep(1_450);
						else if (index > 0) Thread.sleep(180);
						if (!events.hasSubscribers()) return;
						emit(events, new TextMessageContent(messageId, response.get(index)));
					}
					emit(events, new TextMessageEnd(messageId));
					emit(events, new RunFinished(input.threadId(), input.runId()));
				}
				catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
				}
				finally {
					events.close();
				}
			});
		};
	}

	private static void emit(SubmissionPublisher<AguiEvent> publisher, AguiEvent event) {
		if (publisher.hasSubscribers()) publisher.submit(event);
	}

	private static String scenario(RunAgentInput input) {
		Object propsValue = input.fields().get("forwardedProps");
		if (!(propsValue instanceof Map<?, ?> props)) return null;
		Object scenario = props.get("scenario");
		return scenario instanceof String value && List.of("text", "slow", "error").contains(value)
				? value : null;
	}

	private static List<String> responseFor(RunAgentInput input) {
		String prompt = input.messages().stream()
				.filter(message -> "user".equals(message.role()))
				.map(message -> message.content())
				.filter(String.class::isInstance)
				.map(String.class::cast)
				.reduce((first, second) -> second)
				.orElse("AG-UI 事件串流").strip().replaceAll("\\s+", " ");
		if (prompt.isEmpty()) prompt = "AG-UI 事件串流";
		int end = prompt.offsetByCodePoints(0, Math.min(prompt.codePointCount(0, prompt.length()), 42));
		String subject = prompt.substring(0, end);
		if (end < prompt.length()) subject += "…";
		if ("請用簡短文字介紹 AG-UI 的事件串流。".equals(prompt)) {
			return List.of(
					"RUN_STARTED 表示這次執行已開始。",
					"你正在讀的回覆分成三段，每段都由一個 TEXT_MESSAGE_CONTENT 事件送達。",
					"展開時間線上的事件，就能看到 delta 裡的文字。最後的 RUN_FINISHED 表示執行完成。"
			);
		}
		return List.of(
				"你提到「" + subject + "」。",
				"這是本機示範回應，不會呼叫模型。",
				"展開時間線上的事件，可檢視實際送出的 event JSON。"
		);
	}

	public TextRunProducer defaultProducer() { return defaultProducer; }
}
