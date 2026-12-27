package io.github.samzhu.agui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.core.AguiJsonCodec;
import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.RunFinished;
import io.github.samzhu.agui.core.RunStarted;
import io.github.samzhu.agui.core.TextMessageContent;
import io.github.samzhu.agui.core.TextMessageEnd;
import io.github.samzhu.agui.core.TextMessageStart;
import io.github.samzhu.agui.core.TextRunProducer;
import io.github.samzhu.agui.core.RunError;
import io.github.samzhu.agui.core.CancelledOutcome;
import io.github.samzhu.agui.springai.ChatClientRunProducer;
import io.github.samzhu.agui.mvc.AguiSseController;
import io.github.samzhu.agui.wire.AguiWireCodec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.core.instrument.observation.DefaultMeterObservationHandler;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.Message;
import reactor.core.publisher.Flux;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;
import org.mockito.ArgumentMatchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.async.StandardServletAsyncWebRequest;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        classes = AguiHttpTests.ExternalApplication.class,
        properties = { "agui.sse.heartbeat-interval=100ms", "agui.sse.timeout=800ms" })
@Import(AguiHttpTests.Configuration.class)
class AguiHttpTests {
	@SpringBootConfiguration
	@EnableAutoConfiguration
	static class ExternalApplication { }

	@LocalServerPort int port;
	@Autowired HttpControl control;
	@Autowired ObservationRecorder observations;
	@Autowired SimpleMeterRegistry meterRegistry;

	@Test
	void acceptsUnknownInputFieldsAndStopsOnDisconnectAfterTheFirstFrame() throws Exception {
		observations.clear();
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"slow\",\"runId\":\"r\",\"messages\":[],\"futureField\":{\"x\":1}}"))
				.build();
		HttpResponse<java.io.InputStream> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
		assertEquals(200, response.statusCode());
		assertTrue(response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream"));
		BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
		String firstLine = reader.readLine();
		assertTrue(firstLine.contains("RUN_STARTED"));
		assertTrue(control.generatorEntered.await(2, TimeUnit.SECONDS));
		String heartbeat = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
			try {
				String next;
				while ((next = reader.readLine()) != null && !next.startsWith(":")) { }
				return next;
			} catch (java.io.IOException exception) { throw new java.util.concurrent.CompletionException(exception); }
		}).get(2, TimeUnit.SECONDS);
		assertEquals(": keep-alive", heartbeat);
		response.body().close();
		assertTrue(control.generatorInterrupted.await(2, TimeUnit.SECONDS));
		assertTrue(observations.awaitOutcome("client_disconnect", 3, TimeUnit.SECONDS));
	}

	@Test
	void streamsCompleteUtf8FramesAndSanitizesProducerFailure() throws Exception {
		String successful = readBody("{\"threadId\":\"text\",\"runId\":\"unicode\",\"messages\":[]}");
		assertTrue(successful.contains("data: {\"type\":\"RUN_STARTED\""));
		assertTrue(successful.contains("data: {\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"unicode-message\",\"delta\":\"繁體中文🙂\"}\n\n"));
		assertTrue(successful.endsWith("data: {\"type\":\"RUN_FINISHED\",\"threadId\":\"text\",\"runId\":\"unicode\"}\n\n"));
		String failed = readBody("{\"threadId\":\"failure\",\"runId\":\"failure-run\",\"messages\":[]}");
		assertTrue(failed.contains("data: {\"type\":\"RUN_ERROR\",\"message\":\"執行失敗\",\"code\":\"PRODUCER_ERROR\"}\n\n"));
		assertTrue(!failed.contains("private-http-secret"));
	}

	@Test
	void keepsParallelRunsIsolatedAcrossSuccessFailureAndDisconnect() throws Exception {
		observations.clear();
		HttpClient client = HttpClient.newHttpClient();
		java.util.concurrent.CompletableFuture<HttpResponse<String>> successful = client.sendAsync(
				request("parallel-success", "parallel-success", "[]"), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		java.util.concurrent.CompletableFuture<HttpResponse<String>> failed = client.sendAsync(
				request("failure", "parallel-failure", "[]"), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		java.util.concurrent.CompletableFuture<HttpResponse<String>> modelFailed = client.sendAsync(
				request("chat", "parallel-model-error", "[{\"id\":\"m\",\"role\":\"user\",\"content\":\"fail\"}]"),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		java.util.concurrent.CompletableFuture<HttpResponse<java.io.InputStream>> disconnected = client.sendAsync(
				request("slow", "parallel-disconnect", "[]"), HttpResponse.BodyHandlers.ofInputStream());

		String successfulBody = successful.get(3, TimeUnit.SECONDS).body();
		String failedBody = failed.get(3, TimeUnit.SECONDS).body();
		String modelFailedBody = modelFailed.get(3, TimeUnit.SECONDS).body();
		HttpResponse<java.io.InputStream> disconnectResponse = disconnected.get(3, TimeUnit.SECONDS);
		BufferedReader reader = new BufferedReader(new InputStreamReader(disconnectResponse.body(), StandardCharsets.UTF_8));
		String firstLine = reader.readLine();
		disconnectResponse.body().close();

		assertTrue(successfulBody.contains("\"threadId\":\"parallel-success\",\"runId\":\"parallel-success\""));
		assertTrue(failedBody.contains("\"threadId\":\"failure\",\"runId\":\"parallel-failure\""));
		assertTrue(failedBody.contains("PRODUCER_ERROR"));
		assertTrue(modelFailedBody.contains("parallel-model-error"));
		assertTrue(modelFailedBody.contains("MODEL_ERROR"));
		assertTrue(firstLine.contains("parallel-disconnect"));
		assertTrue(control.generatorInterrupted.await(2, TimeUnit.SECONDS));
		assertTrue(observations.awaitOutcome("client_disconnect", 3, TimeUnit.SECONDS));
		assertEquals(4, observations.outcomes().size());
		assertTrue(observations.outcomes().containsAll(List.of("success", "producer_error", "model_error", "client_disconnect")));
		assertTrue(!successfulBody.contains("parallel-failure"));
		assertTrue(!failedBody.contains("parallel-success"));
	}

	@Test
	void convertsIllegalCustomProducerSequencesToRunError() throws Exception {
		String contentBeforeStart = readBody("{\"threadId\":\"invalid-content\",\"runId\":\"r\",\"messages\":[]}");
		assertEquals(1, contentBeforeStart.split("data: ", -1).length - 1);
		assertTrue(contentBeforeStart.contains("RUN_ERROR"));
		assertTrue(!contentBeforeStart.contains("TEXT_MESSAGE_CONTENT"));
		String endBeforeStart = readBody("{\"threadId\":\"invalid-end\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(endBeforeStart.contains("RUN_ERROR"));
		assertTrue(!endBeforeStart.contains("TEXT_MESSAGE_END"));

		String missingVersion = readBody("{\"threadId\":\"missing-version\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(missingVersion.contains("RUN_ERROR"));
		assertTrue(!missingVersion.contains("RUN_STARTED"));
		String unsupportedVersion = readBody("{\"threadId\":\"unsupported-version\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(unsupportedVersion.contains("RUN_ERROR"));
		assertTrue(!unsupportedVersion.contains("RUN_STARTED"));

		String wrongIdentity = readBody("{\"threadId\":\"wrong-identity\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(wrongIdentity.contains("RUN_ERROR"));
		assertTrue(!wrongIdentity.contains("RUN_STARTED"));

		String openMessage = readBody("{\"threadId\":\"open-message\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(openMessage.contains("TEXT_MESSAGE_START"));
		assertTrue(openMessage.contains("RUN_ERROR"));
		assertTrue(!openMessage.contains("RUN_FINISHED"));

		String mismatchedFinish = readBody("{\"threadId\":\"mismatched-finish\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(mismatchedFinish.contains("RUN_ERROR"));
		assertTrue(!mismatchedFinish.contains("RUN_FINISHED"));

		String duplicateStart = readBody("{\"threadId\":\"duplicate-start\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(duplicateStart.contains("RUN_ERROR"));
		assertTrue(!duplicateStart.contains("TEXT_MESSAGE_CONTENT"));

		String initialError = readBody("{\"threadId\":\"initial-error\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(initialError.contains("RUN_ERROR"));
		assertTrue(!initialError.contains("PRODUCER_PROTOCOL_ERROR"));

		String unterminated = readBody("{\"threadId\":\"unterminated\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(unterminated.contains("RUN_ERROR"));
		assertTrue(!unterminated.contains("RUN_FINISHED"));
	}

	@Test
	void publisherFailureLeavesOpenMessageUnfinishedAndEndsWithRunError() throws Exception {
		String body = readBody("{\"threadId\":\"publisher-error\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(body.contains("TEXT_MESSAGE_START"));
		assertTrue(body.contains("RUN_ERROR"));
		assertTrue(!body.contains("TEXT_MESSAGE_END"));
		assertTrue(!body.contains("RUN_FINISHED"));
	}

	@Test
	void publisherFailureAfterRunFinishedRemainsAProtocolFailure() throws Exception {
		String body = readBody("{\"threadId\":\"publisher-error-after-finish\",\"runId\":\"r\",\"messages\":[]}");
		assertTrue(body.contains("RUN_FINISHED"));
		assertTrue(body.contains("RUN_ERROR"));
		assertTrue(!body.contains("PRODUCER_PROTOCOL_ERROR"));
	}

	@Test
	void identifiesSubscribeRequestAndOnErrorFailuresWithoutLoggingInput() throws Exception {
		Logger logger = (Logger) LoggerFactory.getLogger("io.github.samzhu.agui.mvc.AguiSseController");
		Level previous = logger.getLevel();
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.setLevel(Level.TRACE);
		logger.addAppender(appender);
		try {
			readBody("{\"threadId\":\"subscribe-throw\",\"runId\":\"private-subscribe-id\",\"messages\":[]}");
			readBody("{\"threadId\":\"request-throw\",\"runId\":\"private-request-id\",\"messages\":[]}");
			readBody("{\"threadId\":\"publisher-error\",\"runId\":\"private-onerror-id\",\"messages\":[]}");
			readBody("{\"threadId\":\"chat\",\"runId\":\"private-model-id\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":\"fail\"}]}");
			List<String> failures = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
				.filter(message -> message.startsWith("AG-UI 串流失敗 id=")).toList();
			assertEquals(4, failures.size());
			assertTrue(failures.stream().anyMatch(message -> message.contains("phase=subscribe outcome=producer_error exception=IllegalStateException")));
			assertTrue(failures.stream().anyMatch(message -> message.contains("phase=request outcome=producer_error exception=IllegalStateException")));
			assertTrue(failures.stream().anyMatch(message -> message.contains("phase=on_error outcome=producer_error exception=IllegalStateException")));
			assertTrue(failures.stream().anyMatch(message -> message.contains(
					"phase=model outcome=model_error exception=IllegalStateException")));
			assertTrue(control.requestThrowCancelled.await(2, TimeUnit.SECONDS));
			for (String failure : failures) {
				assertTrue(failure.matches(".*id=[0-9a-f-]{36} phase=.* sent_events=[0-9]+ duration_ms=[0-9]+.*"));
				assertTrue(!failure.contains("private-"));
				assertTrue(!failure.contains("secret"));
				assertTrue(!failure.contains("chat-secret"));
			}
		}
		finally {
			logger.detachAppender(appender);
			logger.setLevel(previous);
			appender.stop();
		}
	}

	@Test
	void doesNotRequestAgainAfterSynchronousCompletion() throws Exception {
		control.syncCompletionRequests.set(0);
		String body = readBody("{\"threadId\":\"sync-complete\",\"runId\":\"sync\",\"messages\":[]}");
		assertTrue(body.contains("RUN_STARTED"));
		assertTrue(body.contains("RUN_ERROR"));
		assertEquals(1, control.syncCompletionRequests.get());
	}

	@Test
	void safelyClassifiesCyclicAndThrowingCauseChains() throws Exception {
		Logger logger = (Logger) LoggerFactory.getLogger("io.github.samzhu.agui.mvc.AguiSseController");
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			readBody("{\"threadId\":\"cause-deep\",\"runId\":\"deep\",\"messages\":[]}");
			readBody("{\"threadId\":\"cause-cycle\",\"runId\":\"cycle\",\"messages\":[]}");
			readBody("{\"threadId\":\"cause-throws\",\"runId\":\"throws\",\"messages\":[]}");
			List<String> failures = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
				.filter(message -> message.startsWith("AG-UI 串流失敗 id=")).toList();
			assertEquals(3, failures.size());
			assertEquals(2, failures.stream().filter(message -> message.contains("cause=unknown")).count());
			assertTrue(failures.stream().anyMatch(message -> message.contains("cause=IllegalArgumentException")));
			assertTrue(failures.stream().noneMatch(message -> message.contains("cause-secret")));
		}
		finally {
			logger.detachAppender(appender);
			appender.stop();
		}
	}

	@Test
	void logsOnlyKnownDisconnectsAtDebugAndKeepsUnknownIoAsIoFailure() throws Exception {
		Logger logger = (Logger) LoggerFactory.getLogger("io.github.samzhu.agui.mvc.AguiSseController");
		Level previous = logger.getLevel();
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.setLevel(Level.DEBUG);
		logger.addAppender(appender);
		try {
			writeWithFailure(new java.io.IOException("Broken pipe"));
			writeWithFailure(new java.io.IOException("private-io-detail"));
			List<ILoggingEvent> failures = appender.list.stream()
				.filter(event -> event.getFormattedMessage().startsWith("AG-UI 串流失敗 id=")).toList();
			assertEquals(2, failures.size());
			assertTrue(failures.stream().anyMatch(event -> event.getLevel() == Level.DEBUG
					&& event.getFormattedMessage().contains("phase=write outcome=client_disconnect")));
			assertTrue(failures.stream().anyMatch(event -> event.getLevel() == Level.ERROR
					&& event.getFormattedMessage().contains("phase=write outcome=producer_error exception=IOException")));
			assertTrue(failures.stream().noneMatch(event -> event.getFormattedMessage().contains("private-io-detail")));
		}
		finally {
			logger.detachAppender(appender);
			logger.setLevel(previous);
			appender.stop();
		}
	}

	@Test
	void recordsWriteFailureBeforeCancellationFailureAndKeepsOneSanitizedPrimary() throws Exception {
		Logger logger = (Logger) LoggerFactory.getLogger("io.github.samzhu.agui.mvc.AguiSseController");
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		List<String> outcomes = new CopyOnWriteArrayList<>();
		ObservationRegistry registry = ObservationRegistry.create();
		registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
			@Override public void onStop(Observation.Context context) {
				outcomes.add(context.getLowCardinalityKeyValue("outcome").getValue());
			}
			@Override public boolean supportsContext(Observation.Context context) { return true; }
		});
		try {
			AguiSseController controller = new AguiSseController(input -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
				private int index;
				@Override public void request(long count) {
					if (index++ == 0) subscriber.onNext(new RunStarted(input.threadId(), input.runId(), "1.0"));
					else subscriber.onNext(new RunFinished(input.threadId(), input.runId()));
				}
				@Override public void cancel() { throw new IllegalStateException("private-cancel-secret"); }
			}), new AguiJsonCodec(), new AguiWireCodec(), java.time.Duration.ofSeconds(5),
					java.time.Duration.ofSeconds(5), registry);
			MockHttpServletRequest request = new MockHttpServletRequest();
			MockHttpServletResponse response = new MockHttpServletResponse();
			WebAsyncUtils.getAsyncManager(request).setAsyncWebRequest(new StandardServletAsyncWebRequest(request, response));
			StreamingResponseBody body = controller.run("{\"threadId\":\"private-thread\",\"runId\":\"private-run\",\"messages\":[]}",
					new ServletWebRequest(request, response)).getBody();
			AtomicInteger writes = new AtomicInteger();
			java.io.IOException writeFailure = new java.io.IOException("private-write-secret");
			try {
				body.writeTo(new java.io.OutputStream() {
					@Override public void write(int value) { }
					@Override public void write(byte[] bytes, int offset, int length) throws java.io.IOException {
						if (writes.incrementAndGet() == 2) throw writeFailure;
					}
				});
				throw new AssertionError("expected IOException");
			} catch (java.io.IOException expected) {
				assertEquals(writeFailure, expected);
			}
			List<String> failures = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
				.filter(message -> message.startsWith("AG-UI 串流失敗 id=")).toList();
			assertEquals(1, failures.size());
			assertTrue(failures.getFirst().contains("phase=write outcome=producer_error exception=IOException"));
			assertTrue(failures.getFirst().contains("sent_events=1"));
			assertTrue(failures.getFirst().contains("secondary_phase=cancel"));
			assertTrue(!failures.getFirst().contains("private-"));
			assertEquals(List.of("producer_error"), outcomes);
		}
		finally {
			logger.detachAppender(appender);
			appender.stop();
		}
	}

	@Test
	void doesNotSwallowFatalErrorFromCancellation() throws Exception {
		AguiSseController controller = new AguiSseController(input -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
			private boolean sent;
			@Override public void request(long count) {
				if (!sent) { sent = true; subscriber.onNext(new RunStarted(input.threadId(), input.runId(), "1.0")); }
			}
			@Override public void cancel() { throw new AssertionError("cancel-error"); }
		}), new AguiJsonCodec(), new AguiWireCodec(), java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5));
		MockHttpServletRequest request = new MockHttpServletRequest();
		MockHttpServletResponse response = new MockHttpServletResponse();
		WebAsyncUtils.getAsyncManager(request).setAsyncWebRequest(new StandardServletAsyncWebRequest(request, response));
		StreamingResponseBody body = controller.run("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[]}",
				new ServletWebRequest(request, response)).getBody();
		org.junit.jupiter.api.Assertions.assertThrows(AssertionError.class, () -> body.writeTo(new java.io.OutputStream() {
			@Override public void write(int value) throws java.io.IOException { throw new java.io.IOException("write-failure"); }
		}));
	}

	@Test
	void keepsFirstSecondaryWhenErrorEventWriteAndCancellationBothFail() throws Exception {
		Logger logger = (Logger) LoggerFactory.getLogger("io.github.samzhu.agui.mvc.AguiSseController");
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		AguiSseController controller = new AguiSseController(input -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
			private int index;
			@Override public void request(long count) {
				if (index++ == 0) subscriber.onNext(new RunStarted(input.threadId(), input.runId(), "1.0"));
				else subscriber.onNext(new RunError("safe", "PRODUCER_ERROR"));
			}
			@Override public void cancel() { throw new IllegalStateException("private-cancel-secret"); }
		}), new AguiJsonCodec(), new AguiWireCodec(), java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5));
		MockHttpServletRequest request = new MockHttpServletRequest();
		MockHttpServletResponse response = new MockHttpServletResponse();
		WebAsyncUtils.getAsyncManager(request).setAsyncWebRequest(new StandardServletAsyncWebRequest(request, response));
		StreamingResponseBody body = controller.run("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[]}",
				new ServletWebRequest(request, response)).getBody();
		AtomicInteger writes = new AtomicInteger();
		try {
			org.junit.jupiter.api.Assertions.assertThrows(java.io.IOException.class, () -> body.writeTo(new java.io.OutputStream() {
				@Override public void write(int value) { }
				@Override public void write(byte[] bytes, int offset, int length) throws java.io.IOException {
					if (writes.incrementAndGet() == 2) throw new java.io.IOException("private-write-secret");
				}
			}));
			List<String> failures = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
				.filter(message -> message.startsWith("AG-UI 串流失敗 id=")).toList();
			assertEquals(1, failures.size());
			assertTrue(failures.getFirst().contains("phase=reported_error outcome=producer_error"));
			assertTrue(failures.getFirst().contains("sent_events=1"));
			assertTrue(failures.getFirst().contains("secondary_phase=write"));
			assertTrue(!failures.getFirst().contains("secondary_phase=cancel"));
			assertTrue(!failures.getFirst().contains("private-"));
		}
		finally {
			logger.detachAppender(appender);
			appender.stop();
		}
	}

	@Test
	void cancellationFailureSetsObservationOutcomeToProducerError() throws Exception {
		List<String> outcomes = new CopyOnWriteArrayList<>();
		ObservationRegistry registry = ObservationRegistry.create();
		registry.observationConfig().observationHandler(new ObservationHandler<Observation.Context>() {
			@Override public void onStop(Observation.Context context) {
				outcomes.add(context.getLowCardinalityKeyValue("outcome").getValue());
			}
			@Override public boolean supportsContext(Observation.Context context) { return true; }
		});
		AguiSseController controller = new AguiSseController(input -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
			private int index;
			@Override public void request(long count) {
				if (index++ == 0) subscriber.onNext(new RunStarted(input.threadId(), input.runId(), "1.0"));
				else if (index == 2) subscriber.onNext(new RunFinished(input.threadId(), input.runId()));
				else throw new IllegalStateException("private-request-secret");
			}
			@Override public void cancel() { throw new IllegalStateException("private-cancel-secret"); }
		}), new AguiJsonCodec(), new AguiWireCodec(), java.time.Duration.ofSeconds(5),
				java.time.Duration.ofSeconds(5), registry);
		MockHttpServletRequest request = new MockHttpServletRequest();
		MockHttpServletResponse response = new MockHttpServletResponse();
		WebAsyncUtils.getAsyncManager(request).setAsyncWebRequest(new StandardServletAsyncWebRequest(request, response));
		StreamingResponseBody body = controller.run("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[]}",
				new ServletWebRequest(request, response)).getBody();
		body.writeTo(new java.io.ByteArrayOutputStream());
		assertEquals(List.of("producer_error"), outcomes, outcomes.toString());
	}

	private static void writeWithFailure(java.io.IOException failure) throws Exception {
		AguiSseController controller = new AguiSseController(input -> subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
			private boolean sent;
			@Override public void request(long count) {
				if (!sent) { sent = true; subscriber.onNext(new RunStarted(input.threadId(), input.runId(), "1.0")); }
			}
			@Override public void cancel() { }
		}), new AguiJsonCodec(), new AguiWireCodec(), java.time.Duration.ofSeconds(5), java.time.Duration.ofSeconds(5));
		MockHttpServletRequest request = new MockHttpServletRequest();
		MockHttpServletResponse response = new MockHttpServletResponse();
		WebAsyncUtils.getAsyncManager(request).setAsyncWebRequest(new StandardServletAsyncWebRequest(request, response));
		StreamingResponseBody body = controller.run("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[]}",
				new ServletWebRequest(request, response)).getBody();
		try {
			body.writeTo(new java.io.OutputStream() {
				@Override public void write(int value) throws java.io.IOException { throw failure; }
			});
			throw new AssertionError("expected IOException");
		} catch (java.io.IOException expected) {
			assertEquals(failure, expected);
		}
	}

	@Test
	void acceptsNewerMinorAndUnparseableInputVersionsButRejectsUnsupportedMajor() throws Exception {
		Logger logger = (Logger) LoggerFactory.getLogger("io.github.samzhu.agui.mvc.AguiSseController");
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			String newerMinor = readBody("{\"threadId\":\"newer-minor\",\"runId\":\"r\",\"protocolVersion\":\"1.10\",\"messages\":[]}");
			assertTrue(newerMinor.contains("\"protocolVersion\":\"1.0\""));
			String unparseable = readBody("{\"threadId\":\"unparseable-version\",\"runId\":\"r\",\"protocolVersion\":\"future-version\",\"messages\":[]}");
			assertTrue(unparseable.contains("\"protocolVersion\":\"1.0\""));
			HttpRequest unsupportedRequest = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
					.header("Content-Type", "application/json").header("Accept", "text/event-stream")
					.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"unsupported-major\",\"runId\":\"r\",\"protocolVersion\":\"2.0\",\"messages\":[]}"))
					.build();
			HttpResponse<String> unsupported = HttpClient.newHttpClient().send(unsupportedRequest,
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			assertEquals(400, unsupported.statusCode());
			assertTrue(appender.list.stream().map(ILoggingEvent::getFormattedMessage).anyMatch(message -> message.contains("較新的")));
			assertTrue(appender.list.stream().map(ILoggingEvent::getFormattedMessage).anyMatch(message -> message.contains("無法解析")));
			assertTrue(appender.list.stream().map(ILoggingEvent::getFormattedMessage).anyMatch(message -> message.contains("不支援的 AG-UI major version")));
			assertTrue(appender.list.stream().filter(event -> event.getFormattedMessage().contains("major version"))
					.noneMatch(event -> event.getFormattedMessage().matches(".*[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}.*")));
		}
		finally {
			logger.detachAppender(appender);
			appender.stop();
		}
	}

	@Test
	void recordsOneObservationPerHttpRunWithBoundedOutcomes() throws Exception {
		observations.clear();
		meterRegistry.clear();
		readBody("{\"threadId\":\"obs-success\",\"runId\":\"obs-success\",\"messages\":[]}");
		readBody("{\"threadId\":\"chat\",\"runId\":\"obs-model\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":\"fail\"}]}");
		readBody("{\"threadId\":\"timeout\",\"runId\":\"obs-timeout\",\"messages\":[]}");
		readBody("{\"threadId\":\"timeout-event\",\"runId\":\"obs-upstream-timeout\",\"messages\":[]}");
		readBody("{\"threadId\":\"invalid-content\",\"runId\":\"obs-protocol\",\"messages\":[]}");
		HttpResponse<String> startup = HttpClient.newHttpClient().send(request("startup", "obs-startup", "[]"),
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(500, startup.statusCode());
		assertEquals(List.of("success", "model_error", "timeout", "timeout", "protocol_error", "startup_error"), observations.outcomes());
		assertEquals(1, meterRegistry.get("agui.run").tag("outcome", "success").timer().count());
		assertEquals(1, meterRegistry.get("agui.run").tag("outcome", "model_error").timer().count());
		assertEquals(2, meterRegistry.get("agui.run").tag("outcome", "timeout").timer().count());
		assertEquals(1, meterRegistry.get("agui.run").tag("outcome", "protocol_error").timer().count());
		assertEquals(1, meterRegistry.get("agui.run").tag("outcome", "startup_error").timer().count());
	}

	@Test
	void countsLocallyWrittenRunErrorsAndProcessesRunErrorAfterCancelledFinish() throws Exception {
		observations.clear();
		String body = readBody("{\"threadId\":\"cancelled-finish\",\"runId\":\"cancelled-finish\",\"messages\":[]}");
		assertTrue(body.contains("\"type\":\"RUN_FINISHED\""));
		assertTrue(body.contains("\"type\":\"RUN_ERROR\""));
		assertEquals(List.of("model_error"), observations.outcomes());
		observations.clear();
		readBody("{\"threadId\":\"cancelled-only\",\"runId\":\"cancelled-only\",\"messages\":[]}");
		assertEquals(List.of("cancelled"), observations.outcomes());
	}

	@Test
	void capturedLogsExcludeRunInputPromptAndExceptionContent() throws Exception {
		Logger controllerLogger = (Logger) LoggerFactory.getLogger("io.github.samzhu.agui.mvc.AguiSseController");
		Logger modelLogger = (Logger) LoggerFactory.getLogger(ChatClientRunProducer.class);
		Level controllerLevel = controllerLogger.getLevel();
		Level modelLevel = modelLogger.getLevel();
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		controllerLogger.setLevel(Level.TRACE);
		modelLogger.setLevel(Level.TRACE);
		controllerLogger.addAppender(appender);
		modelLogger.addAppender(appender);
		try {
			readBody("{\"threadId\":\"thread-secret\",\"runId\":\"run-secret\",\"messages\":[{\"id\":\"message-secret\",\"role\":\"user\",\"content\":\"prompt-secret\"}]}");
			readBody("{\"threadId\":\"failure\",\"runId\":\"run-secret-exception\",\"messages\":[]}");
			readBody("{\"threadId\":\"chat\",\"runId\":\"model-secret-exception\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":\"fail\"}]}");
			readBody("{\"threadId\":\"external-code\",\"runId\":\"external-code-secret\",\"messages\":[]}");
			readBody("{\"threadId\":\"timeout-event\",\"runId\":\"timeout-secret\",\"messages\":[]}");
			readBody("{\"threadId\":\"timeout\",\"runId\":\"timeout-trace\",\"messages\":[]}");
			String messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
			assertTrue(messages.contains("sequence=1 type=RUN_STARTED"));
			assertTrue(messages.contains("request=1"));
			assertTrue(messages.contains("event 已收到"));
			assertTrue(appender.list.stream().anyMatch(event -> event.getLevel() == Level.WARN
					&& event.getFormattedMessage().contains("phase=upstream_timeout outcome=timeout")));
			String timeoutEnd = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
				.filter(message -> message.startsWith("AG-UI run 結束 id=") && message.contains("outcome=timeout sent_events=1 ")).findFirst().orElseThrow();
			String runId = timeoutEnd.substring("AG-UI run 結束 id=".length(), timeoutEnd.indexOf(" outcome="));
			String finalTrace = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
				.filter(message -> message.startsWith("AG-UI event 已送出 id=" + runId + " ")).reduce((first, last) -> last).orElseThrow();
			assertTrue(finalTrace.endsWith("type=RUN_ERROR"));
			assertEquals(timeoutEnd.substring(timeoutEnd.indexOf("sent_events=") + 12).split(" ")[0],
					finalTrace.substring(finalTrace.indexOf("sequence=") + 9).split(" ")[0]);
			for (String secret : List.of("thread-secret", "run-secret", "message-secret", "prompt-secret", "private-http-secret", "chat-secret", "external-code-secret", "external-code-value")) {
				assertTrue(!messages.contains(secret), "captured log leaked a sensitive value");
			}
		}
		finally {
			controllerLogger.detachAppender(appender);
			modelLogger.detachAppender(appender);
			controllerLogger.setLevel(controllerLevel);
			modelLogger.setLevel(modelLevel);
			appender.stop();
		}
	}

	@Test
	void writesALongSynchronousStreamFrameByFrameWithoutRecursion() throws Exception {
		String body = readBody("{\"threadId\":\"long\",\"runId\":\"many\",\"messages\":[]}");
		assertEquals(1003, body.split("\\n\\n", -1).length - 1);
		assertTrue(body.endsWith("data: {\"type\":\"RUN_FINISHED\",\"threadId\":\"long\",\"runId\":\"many\"}\n\n"));
	}

	@Test
	void waitsForAnAsynchronousOnSubscribeBeforeRequestingEvents() throws Exception {
		String body = readBody("{\"threadId\":\"delayed-subscribe\",\"runId\":\"delayed\",\"messages\":[]}");
		assertTrue(body.contains("RUN_STARTED"));
		assertTrue(body.contains("RUN_FINISHED"));
	}

	@Test
	void endsAStreamWhenTheProducerDoesNotCompleteBeforeItsTimeout() throws Exception {
		String body = readBody("{\"threadId\":\"timeout\",\"runId\":\"timeout-run\",\"messages\":[]}");
		assertTrue(body.contains("RUN_ERROR"));
		assertTrue(body.contains("PRODUCER_TIMEOUT"));
	}

	@Test
	void streamsChatClientFailureWithoutProviderDetails() throws Exception {
		String body = readBody("{\"threadId\":\"chat\",\"runId\":\"model-fail\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":\"fail\"}]}");
		assertTrue(body.contains("data: {\"type\":\"RUN_ERROR\",\"message\":\"模型回應失敗\",\"code\":\"MODEL_ERROR\"}\n\n"));
		assertTrue(!body.contains("chat-secret"));
	}

	@Test
	void startupFailureReturnsAnHttpErrorWithoutExceptionDetails() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json").header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"startup\",\"runId\":\"startup\",\"messages\":[]}"))
				.build();
		HttpResponse<String> response = HttpClient.newHttpClient().send(request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(500, response.statusCode());
		assertTrue(!response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream"));
		assertTrue(!response.body().contains("private-startup-secret"));
	}

	@Test
	void cancellingHttpStreamCancelsTheChatClientSubscription() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json").header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"chat\",\"runId\":\"model-cancel\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":\"cancel\"}]}"))
				.build();
		HttpResponse<java.io.InputStream> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
		BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8));
		String line = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
			try {
				String next;
				while ((next = reader.readLine()) != null && !next.contains("TEXT_MESSAGE_CONTENT")) { }
				return next;
			} catch (java.io.IOException exception) { throw new java.util.concurrent.CompletionException(exception); }
		}).get(3, TimeUnit.SECONDS);
		assertTrue(line != null && line.contains("TEXT_MESSAGE_CONTENT"));
		response.body().close();
		assertTrue(control.chatCancelled.await(3, TimeUnit.SECONDS));
	}

	@Test
	void rejectsInvalidJsonInputBeforeOpeningTheEventStream() throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"t\","))
				.build();
		HttpResponse<String> response = HttpClient.newHttpClient().send(request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(400, response.statusCode());
		assertTrue(!response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream"));
		HttpResponse<String> empty = HttpClient.newHttpClient().send(
				request("empty", "empty", ""), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(400, empty.statusCode());
	}

	@Test
	void acceptsLegalContentPartArraysAtTheHttpBoundary() throws Exception {
		String input = "{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":["
				+ "{\"type\":\"text\",\"text\":\"hello\"},{\"type\":\"image\",\"source\":{\"type\":\"url\",\"value\":\"https://example.invalid/image\"}}]}]}";
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json").header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString(input)).build();
		HttpResponse<java.io.InputStream> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofInputStream());
		assertEquals(200, response.statusCode());
		String firstLine = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8)).readLine();
		assertTrue(firstLine.contains("RUN_STARTED"));
		response.body().close();
	}

	@Test
	void decodesUtf8RequestBodies() throws Exception {
		HttpRequest request = request("繁體中文🙂", "utf8-run", "[{\"id\":\"m\",\"role\":\"user\",\"content\":\"繁體中文🙂\"}]");
		HttpResponse<String> response = HttpClient.newHttpClient().send(request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(200, response.statusCode());
		assertTrue(response.body().contains("\"threadId\":\"繁體中文🙂\""));
	}

	@Test
	void rejectsWrongKnownInputTypesBeforeOpeningTheEventStream() throws Exception {
		for (String body : new String[] {
				"{\"threadId\":4,\"runId\":\"r\",\"messages\":[]}",
				"{\"threadId\":\"t\",\"messages\":[]}",
				"{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":9}]}]}"
		}) {
			HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
					.header("Content-Type", "application/json").header("Accept", "text/event-stream")
					.POST(HttpRequest.BodyPublishers.ofString(body)).build();
			HttpResponse<String> response = HttpClient.newHttpClient().send(request,
					HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
			assertEquals(400, response.statusCode());
			assertTrue(!response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream"));
		}
	}

	@TestConfiguration
	static class Configuration {
		@Bean HttpControl httpControl() { return new HttpControl(); }
		@Bean ObservationRecorder observationRecorder() { return new ObservationRecorder(); }
		@Bean SimpleMeterRegistry aguiMeterRegistry() { return new SimpleMeterRegistry(); }
		@Bean ObservationRegistry observationRegistry(ObservationRecorder recorder, SimpleMeterRegistry meters) {
			ObservationRegistry registry = ObservationRegistry.create();
			registry.observationConfig().observationHandler(recorder);
			registry.observationConfig().observationHandler(DefaultMeterObservationHandler.builder(meters).build());
			return registry;
		}
		@Bean ChatClient chatClient(HttpControl control) {
			ChatClient client = mock(ChatClient.class);
			ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class);
			ChatClient.StreamResponseSpec stream = mock(ChatClient.StreamResponseSpec.class);
			AtomicReference<String> mode = new AtomicReference<>("");
			when(client.prompt()).thenReturn(request);
			doAnswer(invocation -> {
				List<Message> messages = invocation.getArgument(0);
				mode.set(messages.isEmpty() ? "" : messages.getLast().getText());
				return request;
			}).when(request).messages(ArgumentMatchers.anyList());
			when(request.stream()).thenReturn(stream);
			when(stream.content()).thenAnswer(invocation -> switch (mode.get()) {
				case "fail" -> Flux.concat(Flux.just("partial"), Flux.error(new IllegalStateException("chat-secret")));
				case "cancel" -> Flux.concat(Flux.just("partial"), Flux.<String>never().doOnCancel(control.chatCancelled::countDown));
				default -> Flux.just("chat response");
			});
			return client;
		}
		@Bean RunProducer runProducer(HttpControl control, ChatClient client) {
			TextRunProducer text = new TextRunProducer(input -> {
				if (input.threadId().equals("failure")) throw new IllegalStateException("private-http-secret");
				if (input.threadId().equals("slow")) {
					control.generatorEntered.countDown();
					try { new CountDownLatch(1).await(); }
					catch (InterruptedException exception) {
						control.generatorInterrupted.countDown();
						throw exception;
					}
				}
				return input.threadId().equals("text") ? "繁體中文🙂" : "done";
			});
			ChatClientRunProducer chat = new ChatClientRunProducer(client);
			return input -> input.threadId().equals("startup") ? startupFailure()
					: input.threadId().equals("cause-deep") ? causeDeepFailure()
					: input.threadId().equals("cause-cycle") ? causeFailure(false)
					: input.threadId().equals("cause-throws") ? causeFailure(true)
					: input.threadId().equals("subscribe-throw") ? subscriber -> { throw new IllegalStateException("private-subscribe-secret"); }
					: input.threadId().equals("request-throw") ? subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
						@Override public void request(long count) { throw new IllegalStateException("private-request-secret"); }
						@Override public void cancel() { control.requestThrowCancelled.countDown(); }
					})
					: input.threadId().equals("sync-complete") ? subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
						private boolean sent;
						@Override public void request(long count) {
							control.syncCompletionRequests.incrementAndGet();
							if (!sent) { sent = true; subscriber.onNext(new RunStarted(input.threadId(), input.runId(), "1.0")); subscriber.onComplete(); }
						}
						@Override public void cancel() { }
					})
					: input.threadId().equals("delayed-subscribe") ? delayedSubscribe(input)
					: input.threadId().equals("timeout") ? subscriber -> { }
					: input.threadId().equals("invalid-content") ? eventPublisher(new TextMessageContent("m", "orphan"))
					: input.threadId().equals("invalid-end") ? eventPublisher(new TextMessageEnd("m"))
					: input.threadId().equals("missing-version") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), null))
					: input.threadId().equals("unsupported-version") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.10"))
					: input.threadId().equals("wrong-identity") ? eventPublisher(new RunStarted("other", input.runId(), "1.0"))
					: input.threadId().equals("open-message") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.0"),
							new TextMessageStart("m", "assistant"), new RunFinished(input.threadId(), input.runId()))
					: input.threadId().equals("mismatched-finish") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.0"),
							new RunFinished(input.threadId(), "other"))
					: input.threadId().equals("duplicate-start") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.0"),
							new TextMessageStart("m", "assistant"), new TextMessageStart("m", "assistant"))
					: input.threadId().equals("initial-error") ? eventPublisher(new RunError("before start", "MODEL_ERROR"))
					: input.threadId().equals("cancelled-finish") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.0"),
							new RunFinished(input.threadId(), input.runId(), new CancelledOutcome()), new RunError("safe", "MODEL_ERROR"))
					: input.threadId().equals("cancelled-only") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.0"),
							new RunFinished(input.threadId(), input.runId(), new CancelledOutcome()))
					: input.threadId().equals("external-code") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.0"),
							new RunError("safe", "external-code-value"))
					: input.threadId().equals("timeout-event") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.0"),
							new RunError("timeout", "PRODUCER_TIMEOUT"))
					: input.threadId().equals("unterminated") ? eventPublisher(new RunStarted(input.threadId(), input.runId(), "1.0"))
					: input.threadId().equals("publisher-error") ? publisherError(input)
					: input.threadId().equals("publisher-error-after-finish") ? publisherErrorAfterFinish(input)
					: input.threadId().equals("long") ? manyEvents(input.threadId(), input.runId())
					: input.threadId().equals("chat") ? chat.run(input) : text.run(input);
		}

		private static Flow.Publisher<AguiEvent> startupFailure() {
			throw new IllegalStateException("private-startup-secret");
		}

		private static Flow.Publisher<AguiEvent> causeFailure(boolean throwsFromCause) {
			Throwable failure = throwsFromCause ? new RuntimeException("cause-secret") {
				@Override public synchronized Throwable getCause() {
					throw new IllegalStateException("cause-secret");
				}
			} : new RuntimeException("cause-secret") {
				@Override public synchronized Throwable getCause() { return this; }
			};
			return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
				private boolean sent;
				@Override public void request(long count) {
					if (!sent) { sent = true; subscriber.onError(failure); }
				}
				@Override public void cancel() { }
			});
		}

		private static Flow.Publisher<AguiEvent> causeDeepFailure() {
			Throwable failure = new IllegalStateException("cause-secret", new RuntimeException("cause-secret",
					new IllegalArgumentException("cause-secret")));
			return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
				private boolean sent;
				@Override public void request(long count) {
					if (!sent) { sent = true; subscriber.onError(failure); }
				}
				@Override public void cancel() { }
			});
		}

		private static Flow.Publisher<AguiEvent> eventPublisher(AguiEvent... events) {
			return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
				private int index;
				private boolean cancelled;
				@Override public void request(long count) {
					while (!cancelled && count-- > 0 && index < events.length) {
						subscriber.onNext(events[index++]);
					}
					if (!cancelled && index == events.length) {
						cancelled = true;
						subscriber.onComplete();
					}
				}
				@Override public void cancel() { cancelled = true; }
			});
		}

		private static Flow.Publisher<AguiEvent> publisherError(io.github.samzhu.agui.core.RunAgentInput input) {
			return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
				private int index;
				private boolean cancelled;
				@Override public void request(long count) {
					if (cancelled) return;
					if (index++ == 0) subscriber.onNext(new RunStarted(input.threadId(), input.runId(), "1.0"));
					else if (index == 2) subscriber.onNext(new TextMessageStart("open", "assistant"));
					else { cancelled = true; subscriber.onError(new IllegalStateException("private publisher detail")); }
				}
				@Override public void cancel() { cancelled = true; }
			});
		}

		private static Flow.Publisher<AguiEvent> publisherErrorAfterFinish(io.github.samzhu.agui.core.RunAgentInput input) {
			return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
				private int index;
				private boolean cancelled;
				@Override public void request(long count) {
					if (cancelled) return;
					if (index++ == 0) subscriber.onNext(new RunStarted(input.threadId(), input.runId(), "1.0"));
					else if (index == 2) subscriber.onNext(new RunFinished(input.threadId(), input.runId()));
					else { cancelled = true; subscriber.onError(new IllegalStateException("private publisher detail")); }
				}
				@Override public void cancel() { cancelled = true; }
			});
		}

		private static Flow.Publisher<AguiEvent> delayedSubscribe(io.github.samzhu.agui.core.RunAgentInput input) {
			return subscriber -> Thread.ofVirtual().start(() -> {
				try { Thread.sleep(250); }
				catch (InterruptedException exception) { Thread.currentThread().interrupt(); return; }
				new TextRunProducer(value -> "delayed response").run(input).subscribe(subscriber);
			});
		}

		private static Flow.Publisher<AguiEvent> manyEvents(String threadId, String runId) {
			return subscriber -> subscriber.onSubscribe(new Flow.Subscription() {
				private int index;
				private boolean cancelled;
				private final AtomicInteger emitting = new AtomicInteger();
				@Override public void request(long n) {
					if (n <= 0 || cancelled || emitting.getAndIncrement() != 0) return;
					int missed = 1;
					do {
						while (!cancelled && n-- > 0 && index < 1003) {
							AguiEvent event = switch (index++) {
								case 0 -> new RunStarted(threadId, runId, "1.0");
								case 1 -> new TextMessageStart(runId + "-message", "assistant");
								case 1001 -> new TextMessageEnd(runId + "-message");
								case 1002 -> new RunFinished(threadId, runId);
								default -> new TextMessageContent(runId + "-message", "x");
							};
							subscriber.onNext(event);
							if (event instanceof RunFinished) { cancelled = true; subscriber.onComplete(); }
						}
						missed = emitting.addAndGet(-missed);
					} while (missed != 0 && !cancelled);
				}
				@Override public void cancel() { cancelled = true; }
			});
		}
	}

	static class ObservationRecorder implements ObservationHandler<Observation.Context> {
		private final List<String> recorded = new CopyOnWriteArrayList<>();
		@Override public void onStop(Observation.Context context) {
			if ("agui.run".equals(context.getName())) recorded.add(context.getLowCardinalityKeyValue("outcome").getValue());
		}
		@Override public boolean supportsContext(Observation.Context context) { return true; }
		List<String> outcomes() { return List.copyOf(recorded); }
		void clear() { recorded.clear(); }
		boolean awaitOutcome(String outcome, long timeout, TimeUnit unit) throws InterruptedException {
			long deadline = System.nanoTime() + unit.toNanos(timeout);
			while (System.nanoTime() < deadline) {
				if (recorded.contains(outcome)) return true;
				Thread.sleep(10);
			}
			return recorded.contains(outcome);
		}
	}

	private String readBody(String body) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json").header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString(body)).build();
		HttpResponse<String> response = HttpClient.newHttpClient().send(request,
				HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
		assertEquals(200, response.statusCode());
		return response.body();
	}

	private HttpRequest request(String threadId, String runId, String messages) {
		return HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/agent"))
				.header("Content-Type", "application/json")
				.header("Accept", "text/event-stream")
				.POST(HttpRequest.BodyPublishers.ofString("{\"threadId\":\"" + threadId + "\",\"runId\":\"" + runId + "\",\"messages\":" + messages + "}"))
				.build();
	}

	static class HttpControl {
		final CountDownLatch generatorEntered = new CountDownLatch(1);
		final CountDownLatch generatorInterrupted = new CountDownLatch(1);
		final CountDownLatch chatCancelled = new CountDownLatch(1);
		final AtomicInteger syncCompletionRequests = new AtomicInteger();
		final CountDownLatch requestThrowCancelled = new CountDownLatch(1);
	}
}
