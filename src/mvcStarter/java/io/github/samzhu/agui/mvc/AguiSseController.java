package io.github.samzhu.agui.mvc;

import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.AguiJsonCodec;
import io.github.samzhu.agui.core.RunAgentInput;
import io.github.samzhu.agui.core.RunError;
import io.github.samzhu.agui.core.RunFinished;
import io.github.samzhu.agui.core.CancelledOutcome;
import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.core.ProtocolVersion;
import io.github.samzhu.agui.core.TextRunSequence;
import io.github.samzhu.agui.core.TextMessageContent;
import io.github.samzhu.agui.core.TextMessageEnd;
import io.github.samzhu.agui.core.TextMessageStart;
import io.github.samzhu.agui.wire.AguiWireCodec;
import io.github.samzhu.agui.mvc.internal.DiagnosticPublisher;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.context.request.async.CallableProcessingInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.util.DisconnectedClientHelper;

/** 透過 servlet MVC 將 AG-UI run 事件串流至 `/agent`。 */
@RestController
public final class AguiSseController {

	private static final Logger LOGGER = LoggerFactory.getLogger(AguiSseController.class);

	private final RunProducer producer;
	private final AguiJsonCodec codec;
	private final Duration heartbeatInterval;
	private final Duration timeout;
	private final AguiWireCodec wireCodec;
	private final ObservationRegistry observationRegistry;

	/**
	 * 建立 SSE endpoint。
	 *
	 * @param producer AG-UI run producer
	 * @param codec 核心事件 JSON codec
	 * @param wireCodec request schema codec
	 * @param heartbeatInterval 無事件期間的 heartbeat 間隔
	 * @param timeout 單次 response 的絕對上限
	 */
	public AguiSseController(RunProducer producer, AguiJsonCodec codec, AguiWireCodec wireCodec,
			Duration heartbeatInterval, Duration timeout) {
		this(producer, codec, wireCodec, heartbeatInterval, timeout, ObservationRegistry.NOOP);
	}

	/** 建立可選擇性使用 Micrometer Observation 的 SSE endpoint。
	 *
	 * @param producer AG-UI run producer
	 * @param codec 核心事件 JSON codec
	 * @param wireCodec request schema codec
	 * @param heartbeatInterval 無事件期間的 heartbeat 間隔
	 * @param timeout 單次 response 的絕對上限
	 * @param observationRegistry 可選 Observation registry
	 */
	public AguiSseController(RunProducer producer, AguiJsonCodec codec, AguiWireCodec wireCodec,
			Duration heartbeatInterval, Duration timeout, ObservationRegistry observationRegistry) {
		this.producer = java.util.Objects.requireNonNull(producer, "producer 不可為 null");
		this.codec = java.util.Objects.requireNonNull(codec, "codec 不可為 null");
		this.wireCodec = java.util.Objects.requireNonNull(wireCodec, "wireCodec 不可為 null");
		this.heartbeatInterval = positive(heartbeatInterval, "heartbeat-interval");
		this.timeout = positive(timeout, "timeout");
		this.observationRegistry = java.util.Objects.requireNonNull(observationRegistry, "observationRegistry 不可為 null");
		LOGGER.info("AG-UI SSE 日誌已啟用，Observation registry={} heartbeat_ms={} timeout_ms={}",
				observationRegistry == ObservationRegistry.NOOP ? "disabled" : "enabled",
				this.heartbeatInterval.toMillis(), this.timeout.toMillis());
	}

	private static Duration positive(Duration value, String name) {
		if (value == null || value.isNegative() || value.isZero()) {
			throw new IllegalArgumentException(name + " 必須大於零");
		}
		return value;
	}

	/**
	 * 接收 RunAgentInput 並回傳 AG-UI SSE response。
	 *
	 * @param requestBody RunAgentInput JSON
	 * @param request servlet MVC request
	 * @return SSE response；輸入錯誤時由 exception handler 回傳 HTTP 400
	 */
	@PostMapping(path = "/agent", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
	public ResponseEntity<StreamingResponseBody> run(@RequestBody String requestBody, NativeWebRequest request) {
		RunAgentInput input;
		try {
			input = wireCodec.decodeRunAgentInput(requestBody);
		} catch (IllegalArgumentException exception) {
			throw new InvalidRunInputException();
		}
		checkProtocolVersion(input.protocolVersion());
		String serverRunId = UUID.randomUUID().toString();
		Observation observation = Observation.createNotStarted("agui.run", observationRegistry).start();
		RunTelemetry telemetry = new RunTelemetry(serverRunId, observation);
		LOGGER.debug("AG-UI run 開始 id={}", serverRunId);
		Flow.Publisher<AguiEvent> events;
		try (Observation.Scope ignored = observation.openScope()) {
			events = producer.run(input);
			if (events == null) throw new IllegalStateException("producer 未回傳事件串流");
		} catch (RuntimeException | Error failure) {
			telemetry.recordFailure("producer_run", "startup_error", failure);
			telemetry.finishAfterScope("startup_error");
			throw failure;
		}
		var asyncManager = WebAsyncUtils.getAsyncManager(request);
		try {
			asyncManager.getAsyncWebRequest().setTimeout(timeout.plus(heartbeatInterval).toMillis());
			asyncManager.registerCallableInterceptor("agui.run." + serverRunId, new CallableProcessingInterceptor() {
				@Override
				public <T> void afterCompletion(NativeWebRequest webRequest, java.util.concurrent.Callable<T> task) {
					telemetry.finishAfterScope(telemetry.outcome());
				}
			});
		} catch (RuntimeException | Error failure) {
			telemetry.recordFailure("mvc_async_init", "startup_error", failure);
			telemetry.finishAfterScope("startup_error");
			throw failure;
		}
		return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body(output -> stream(events, output,
				request.getNativeResponse(HttpServletResponse.class), input, telemetry));
	}

	private static void checkProtocolVersion(String version) {
		if (version == null) return;
		ProtocolVersion parsed = ProtocolVersion.parse(version).orElse(null);
		if (parsed == null) {
			LOGGER.warn("無法解析 AG-UI protocolVersion，仍依相容規則處理");
			return;
		}
		if (!parsed.major().equals(java.math.BigInteger.ONE)) {
			LOGGER.warn("收到不支援的 AG-UI major version，拒絕 request");
			throw new InvalidRunInputException();
		}
		if (parsed.minor().signum() > 0) LOGGER.warn("收到較新的 AG-UI minor version，依相容規則繼續處理");
	}

	private void stream(Flow.Publisher<AguiEvent> events, OutputStream output, HttpServletResponse response,
			RunAgentInput input, RunTelemetry telemetry) throws IOException {
		String outcome = "running";
		try (Observation.Scope ignored = telemetry.observation.openScope()) {
			streamObserved(events, output, response, input, telemetry);
			outcome = telemetry.outcome();
		} catch (IOException | RuntimeException | Error failure) {
			outcome = telemetry.failureOutcome();
			if (outcome == null) {
				outcome = failure instanceof IOException && telemetry.outcome().equals("cancelled") ? "cancelled"
						: knownDisconnectedClient(failure) ? "client_disconnect" : "producer_error";
			}
			telemetry.recordFailure(telemetry.failurePhase(failure instanceof IOException ? "write" : "internal"), outcome, failure);
			throw failure;
		} finally {
			telemetry.finishAfterScope(outcome);
		}
	}

	private void streamObserved(Flow.Publisher<AguiEvent> events, OutputStream output, HttpServletResponse response,
			RunAgentInput input, RunTelemetry telemetry) throws IOException {
		StreamSubscriber subscriber = new StreamSubscriber();
		TextRunSequence sequence = new TextRunSequence(input);
		Thread requester = Thread.ofVirtual().name("agui-demand-").start(() -> {
			String requestPhase = "subscribe";
			try {
				try (Observation.Scope ignored = telemetry.observation.openScope()) {
					if (events instanceof DiagnosticPublisher diagnosticPublisher) {
						diagnosticPublisher.subscribeWithDiagnostics(subscriber, subscriber::modelFailure);
					} else events.subscribe(subscriber);
				}
				LOGGER.debug("AG-UI publisher 已訂閱 id={}", telemetry.serverRunId);
				requestPhase = "request";
				Flow.Subscription active = null;
				while (!subscriber.stopped.get()) {
					subscriber.demand.acquire();
					if (subscriber.stopped.get()) return;
					if (active == null) active = subscriber.subscriptionQueue.take();
					try (Observation.Scope ignored = telemetry.observation.openScope()) {
						if (subscriber.terminal.get()) return;
						telemetry.requested();
						active.request(1);
					}
				}
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
			} catch (Throwable failure) {
				subscriber.signalError(failure, requestPhase);
			}
		});
		subscriber.demand.release();
		long deadline = System.nanoTime() + timeout.toNanos();
		try {
			while (true) {
				long remaining = deadline - System.nanoTime();
				if (remaining <= 0) {
					telemetry.phase("local_deadline");
					telemetry.recordFailure("local_deadline", "timeout", null);
					writeEvent(output, response, new RunError("執行逾時", "PRODUCER_TIMEOUT"), telemetry);
					telemetry.outcome("timeout");
					break;
				}
				long wait = Math.min(remaining, heartbeatInterval.toNanos());
				Signal signal = subscriber.signals.poll(wait, TimeUnit.NANOSECONDS);
				if (signal == null) {
					telemetry.phase("heartbeat");
					write(output, response, ": keep-alive\n\n", telemetry);
					continue;
				}
				if (signal.failure != null) {
					telemetry.recordFailure(signal.phase, "producer_error", signal.failure);
					writeEvent(output, response, new RunError("執行失敗", "PRODUCER_ERROR"), telemetry);
					telemetry.outcome("producer_error");
					break;
				}
				if (signal.complete) {
					if (!sequence.terminal()) {
						telemetry.recordFailure("complete", "protocol_error", null);
						writeEvent(output, response, new RunError("事件串流未正常結束", "PRODUCER_ERROR"), telemetry);
						telemetry.outcome("protocol_error");
					} else if (!telemetry.outcome().equals("cancelled")) telemetry.outcome("success");
					break;
				}
				AguiEvent event = signal.event;
				if (LOGGER.isTraceEnabled()) LOGGER.trace("AG-UI event 已收到 id={} sequence={} type={}",
						telemetry.serverRunId, telemetry.receivedEvents.incrementAndGet(), eventType(event));
				try {
					sequence.accept(event);
				} catch (IllegalArgumentException exception) {
					telemetry.recordFailure("sequence", "protocol_error", exception);
					writeEvent(output, response, new RunError("事件順序不符合 AG-UI 1.0", "PRODUCER_PROTOCOL_ERROR"), telemetry);
					telemetry.outcome("protocol_error");
					break;
				}
				if (event instanceof RunError runError) {
					String eventOutcome = safeOutcome(runError.code());
					Throwable modelCause = subscriber.modelFailure.get();
					String eventPhase = eventOutcome.equals("timeout") ? "upstream_timeout"
							: modelCause == null ? "reported_error" : "model";
					telemetry.recordFailure(eventPhase, eventOutcome, modelCause);
				}
				writeEvent(output, response, event, telemetry);
				if (event instanceof RunError runError) {
					String outcome = safeOutcome(runError.code());
					telemetry.outcome(outcome);
					break;
				}
				if (event instanceof RunFinished finished) {
					telemetry.outcome(finished.outcome() instanceof CancelledOutcome ? "cancelled" : "success");
				}
				subscriber.demand.release();
			}
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			telemetry.outcome("cancelled");
			throw new IOException("SSE 回應執行緒遭到中斷", exception);
		} catch (IOException | RuntimeException | Error failure) {
			String failureOutcome = failure instanceof IOException && telemetry.outcome().equals("cancelled")
					? "cancelled" : knownDisconnectedClient(failure) ? "client_disconnect" : "producer_error";
			if (telemetry.hasFailure()) telemetry.recordSecondary(telemetry.failurePhase("internal"));
			else telemetry.recordFailure(telemetry.failurePhase("internal"), failureOutcome, failure);
			throw failure;
		} finally {
			subscriber.stop();
			requester.interrupt();
			Flow.Subscription lateSubscription = subscriber.subscription.get();
			if (lateSubscription != null && !subscriber.terminal.get()) {
				LOGGER.debug("AG-UI 上游訂閱取消 id={}", telemetry.serverRunId);
				try {
					lateSubscription.cancel();
				} catch (RuntimeException failure) {
					if (telemetry.hasFailure()) telemetry.recordSecondary("cancel");
					else telemetry.recordFailure("cancel", "producer_error", failure);
				} catch (Error failure) {
					if (telemetry.hasFailure()) telemetry.recordSecondary("cancel");
					else telemetry.recordFailure("cancel", "producer_error", failure);
					throw failure;
				}
			}
		}
	}

	private static String safeOutcome(String code) {
		if ("MODEL_ERROR".equals(code)) return "model_error";
		if ("PRODUCER_TIMEOUT".equals(code)) return "timeout";
		if ("PRODUCER_PROTOCOL_ERROR".equals(code)) return "protocol_error";
		return "producer_error";
	}

	private static boolean knownDisconnectedClient(Throwable failure) {
		try {
			return DisconnectedClientHelper.isClientDisconnectedException(failure);
		} catch (RuntimeException ignored) {
			return false;
		}
	}

	private static String eventType(AguiEvent event) {
		if (event instanceof io.github.samzhu.agui.core.RunStarted) return "RUN_STARTED";
		if (event instanceof TextMessageStart) return "TEXT_MESSAGE_START";
		if (event instanceof TextMessageContent) return "TEXT_MESSAGE_CONTENT";
		if (event instanceof TextMessageEnd) return "TEXT_MESSAGE_END";
		if (event instanceof RunFinished) return "RUN_FINISHED";
		if (event instanceof RunError) return "RUN_ERROR";
		return "UNKNOWN";
	}

	private void writeEvent(OutputStream output, HttpServletResponse response, AguiEvent event, RunTelemetry telemetry) throws IOException {
		telemetry.phase("encode");
		String encoded = codec.encode(event);
		write(output, response, "data: " + encoded + "\n\n", telemetry);
		telemetry.sent(event);
	}

	private void write(OutputStream output, HttpServletResponse response, String frame, RunTelemetry telemetry) throws IOException {
		telemetry.phase("write");
		output.write(frame.getBytes(StandardCharsets.UTF_8));
		telemetry.phase("flush");
		output.flush();
		response.flushBuffer();
	}

	/** 將已知輸入錯誤轉成 HTTP 400。
	 *
	 * @param exception 已知輸入錯誤
	 * @return HTTP 400 response
	 */
	@ExceptionHandler(InvalidRunInputException.class)
	public ResponseEntity<Void> invalidInput(InvalidRunInputException exception) {
		return ResponseEntity.badRequest().build();
	}

	/** 將串流建立前的錯誤轉成 HTTP 500。
	 *
	 * @param exception producer 建立串流前發生的錯誤
	 * @return HTTP 500 response
	 */
	@ExceptionHandler(Exception.class)
	public ResponseEntity<Void> producerStartupFailure(Exception exception) {
		return ResponseEntity.internalServerError().build();
	}

	private static final class StreamSubscriber implements Flow.Subscriber<AguiEvent> {
		private final ArrayBlockingQueue<Signal> signals = new ArrayBlockingQueue<>(2);
		private final ArrayBlockingQueue<Flow.Subscription> subscriptionQueue = new ArrayBlockingQueue<>(1);
		private final Semaphore demand = new Semaphore(0);
		private final AtomicReference<Flow.Subscription> subscription = new AtomicReference<>();
		private final AtomicReference<Throwable> modelFailure = new AtomicReference<>();
		private final AtomicBoolean stopped = new AtomicBoolean();
		private final AtomicBoolean terminal = new AtomicBoolean();

		private void modelFailure(Throwable failure) { modelFailure.compareAndSet(null, failure); }

		@Override
		public void onSubscribe(Flow.Subscription value) {
			if (!subscription.compareAndSet(null, value) || stopped.get()) {
				value.cancel();
				return;
			}
			if (!subscriptionQueue.offer(value)) {
				value.cancel();
				return;
			}
		}

		@Override
		public void onNext(AguiEvent event) {
			if (!stopped.get()) {
				try {
					signals.put(new Signal(event, null, false));
				} catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					stop();
				}
			}
		}

		@Override
		public void onError(Throwable error) {
			terminal.set(true);
			signalError(error, "on_error");
		}

		private void signalError(Throwable error, String phase) {
			if (!stopped.get()) signals.offer(new Signal(null, error, false, phase));
		}

		@Override
		public void onComplete() {
			terminal.set(true);
			if (!stopped.get()) signals.offer(new Signal(null, null, true, "complete"));
		}

		private void stop() {
			stopped.set(true);
		}
	}

	private record Signal(AguiEvent event, Throwable failure, boolean complete, String phase) {
		private Signal(AguiEvent event, Throwable failure, boolean complete) {
			this(event, failure, complete, "event");
		}
	}

	private static final class RunTelemetry {
		private final String serverRunId;
		private final Observation observation;
		private final long startedAt = System.nanoTime();
		private final AtomicLong sentEvents = new AtomicLong();
		private final AtomicLong receivedEvents = new AtomicLong();
		private final AtomicLong demandRequests = new AtomicLong();
		private final AtomicBoolean finished = new AtomicBoolean();
		private final AtomicReference<String> outcome = new AtomicReference<>("running");
		private final AtomicReference<String> phase = new AtomicReference<>("producer");
		private final AtomicReference<Failure> failure = new AtomicReference<>();

		private RunTelemetry(String serverRunId, Observation observation) {
			this.serverRunId = serverRunId;
			this.observation = observation;
		}

		private void sent(AguiEvent event) {
			long sequence = sentEvents.incrementAndGet();
			if (LOGGER.isTraceEnabled()) LOGGER.trace("AG-UI event 已送出 id={} sequence={} type={}", serverRunId, sequence, eventType(event));
		}

		private void phase(String value) { phase.set(value); }

		private void requested() {
			if (LOGGER.isTraceEnabled()) LOGGER.trace("AG-UI demand id={} sequence={} request=1",
					serverRunId, demandRequests.incrementAndGet());
		}

		private String failurePhase(String fallback) {
			String current = phase.get();
			return current.equals("producer") ? fallback : current;
		}

		private void recordFailure(String value, String result, Throwable cause) {
			failure.compareAndSet(null, new Failure(value, result, cause, null));
		}

		private void recordSecondary(String value) {
			failure.updateAndGet(primary -> primary == null || primary.secondaryPhase() != null ? primary : primary.secondary(value));
		}

		private boolean hasFailure() { return failure.get() != null; }

		private String failureOutcome() {
			Failure recorded = failure.get();
			return recorded == null ? null : recorded.outcome();
		}

		private void outcome(String value) { outcome.set(value); }

		private String outcome() { return outcome.get(); }

		private void finishAfterScope(String value) {
			if (!finished.compareAndSet(false, true)) return;
			if (value.equals("running")) value = "cancelled";
			Failure recordedFailure = failure.get();
			if (recordedFailure != null) value = recordedFailure.outcome();
			long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
			outcome.set(value);
			observation.lowCardinalityKeyValue("outcome", value);
			observation.stop();
			if (recordedFailure != null) logFailure(recordedFailure, elapsedMillis);
			boolean cancelled = value.equals("cancelled") || value.equals("client_disconnect");
			LOGGER.debug("AG-UI run 結束 id={} outcome={} sent_events={} duration_ms={} cancelled={}",
					serverRunId, value, sentEvents.get(), elapsedMillis, cancelled);
		}

		private void logFailure(Failure recordedFailure, long elapsedMillis) {
			FailureLog.write(LOGGER, serverRunId, recordedFailure.phase(), recordedFailure.outcome(),
				recordedFailure.cause(), recordedFailure.secondaryPhase(), sentEvents.get(), elapsedMillis);
		}
	}

	private record Failure(String phase, String outcome, Throwable cause, String secondaryPhase) {
		private Failure secondary(String value) { return new Failure(phase, outcome, cause, value); }
	}

	/** 表示 request JSON 或 protocolVersion 不符合 endpoint 條件。 */
	public static final class InvalidRunInputException extends RuntimeException {
		private static final long serialVersionUID = 1L;

		/** 建立輸入驗證例外。 */
		public InvalidRunInputException() { }
	}
}
