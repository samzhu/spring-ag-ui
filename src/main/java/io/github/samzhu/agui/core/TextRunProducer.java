package io.github.samzhu.agui.core;

import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/** 以 JDK Flow 提供單一文字 run；{@code request} 會在呼叫執行緒產生事件。 */
public final class TextRunProducer implements RunProducer {

	private final TextGenerator generator;

	/**
	 * 建立 producer；generator 在訊息開始事件需要 demand 時執行。
	 *
	 * @param generator 同步產生 assistant 文字的函式
	 */
	public TextRunProducer(TextGenerator generator) {
		this.generator = java.util.Objects.requireNonNull(generator, "generator 不可為 null");
	}

	/** 回傳此輸入的惰性事件串流。 */
	@Override
	public Flow.Publisher<AguiEvent> run(RunAgentInput input) {
		java.util.Objects.requireNonNull(input, "input 不可為 null");
		return subscriber -> {
			java.util.Objects.requireNonNull(subscriber, "subscriber 不可為 null");
			TextSubscription subscription = new TextSubscription(subscriber, input);
			subscriber.onSubscribe(subscription);
		};
	}

	private final class TextSubscription implements Flow.Subscription {
		private final Flow.Subscriber<? super AguiEvent> subscriber;
		private final RunAgentInput input;
		private final AtomicLong demand = new AtomicLong();
		private final AtomicInteger draining = new AtomicInteger();
		private final AtomicReference<Throwable> invalidDemand = new AtomicReference<>();
		private volatile boolean cancelled;
		private volatile boolean terminated;
		private volatile Thread generatorThread;
		private int stage;
		private String messageId;
		private String generatedText;

		private TextSubscription(Flow.Subscriber<? super AguiEvent> subscriber, RunAgentInput input) {
			this.subscriber = subscriber;
			this.input = input;
		}

		@Override
		public void request(long count) {
			if (cancelled || terminated) return;
			if (count <= 0) {
				invalidDemand.compareAndSet(null, new IllegalArgumentException("需求數必須大於零"));
				drain();
				return;
			}
			addDemand(count);
			drain();
		}

		private void addDemand(long count) {
			for (;;) {
				long current = demand.get();
				long updated = current + count;
				if (updated < 0) updated = Long.MAX_VALUE;
				if (demand.compareAndSet(current, updated)) return;
			}
		}

		private void drain() {
			if (draining.getAndIncrement() != 0) return;
			int missed = 1;
			do {
				while (!cancelled && !terminated) {
					Throwable invalid = invalidDemand.get();
					if (invalid != null) {
						terminated = true;
						subscriber.onError(invalid);
						break;
					}
					if (demand.get() == 0) break;
					AguiEvent event;
					try {
						event = next();
					} catch (Exception exception) {
						if (cancelled) break;
						event = new RunError("執行失敗", "PRODUCER_ERROR");
						stage = 6;
					}
					if (cancelled) break;
					if (event == null) {
						terminated = true;
						subscriber.onComplete();
						break;
					}
					if (demand.get() != Long.MAX_VALUE) demand.decrementAndGet();
					try {
						subscriber.onNext(event);
					} catch (Throwable subscriberFailure) {
						cancel();
						break;
					}
					if (event instanceof RunFinished || event instanceof RunError) {
						terminated = true;
						if (!cancelled) subscriber.onComplete();
						break;
					}
				}
				missed = draining.addAndGet(-missed);
			} while (missed != 0);
		}

		private AguiEvent next() throws Exception {
			return switch (stage++) {
				case 0 -> new RunStarted(input.threadId(), input.runId(), "1.0");
				case 1 -> {
					generatorThread = Thread.currentThread();
					try {
						generatedText = java.util.Objects.requireNonNull(generator.generate(input), "文字產生器不可回傳 null");
					} finally {
						generatorThread = null;
					}
						messageId = RunIdentity.availableMessageId(input);
					yield new TextMessageStart(messageId, "assistant");
				}
				case 2 -> new TextMessageContent(messageId, generatedText);
				case 3 -> new TextMessageEnd(messageId);
				case 4 -> new RunFinished(input.threadId(), input.runId());
				default -> null;
			};
		}

		@Override
		public void cancel() {
			cancelled = true;
			Thread thread = generatorThread;
			if (thread != null) thread.interrupt();
		}
	}

	/** 產生 assistant 文字；例外會轉為經清理的 RUN_ERROR。 */
	@FunctionalInterface
	public interface TextGenerator {
		/**
		 * 同步產生文字；執行緒由 demand 呼叫端決定，取消會中斷執行中的呼叫。
		 *
		 * @param input run 輸入
		 * @return assistant 訊息文字
		 * @throws Exception 產生文字失敗時；producer 會送出清理後的 RUN_ERROR
		 */
		String generate(RunAgentInput input) throws Exception;
	}
}
