package io.github.samzhu.agui.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class TextRunProducerTests {

	private final RunAgentInput input = new RunAgentInput("thread-1", "run-1", List.of(), null);

	@Test
	void sendsStartBeforeCallingGeneratorAndThenFinishesInOrder() {
		List<AguiEvent> events = new ArrayList<>();
		new TextRunProducer(ignored -> "hello").run(input).subscribe(new Flow.Subscriber<>() {
			private Flow.Subscription subscription;
			@Override public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
			@Override public void onNext(AguiEvent event) { events.add(event); subscription.request(1); }
			@Override public void onError(Throwable error) { throw new AssertionError(error); }
			@Override public void onComplete() { }
		});
		assertEquals(List.of("RUN_STARTED", "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "RUN_FINISHED"),
			events.stream().map(AguiEvent::type).toList());
	}

	@Test
	void completesAfterTheTerminalEventWithoutExtraDemand() {
		List<AguiEvent> events = new ArrayList<>();
		boolean[] completed = { false };
		Flow.Subscription[] subscription = new Flow.Subscription[1];
		new TextRunProducer(ignored -> "hello").run(input).subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription value) { subscription[0] = value; }
			@Override public void onNext(AguiEvent event) { events.add(event); }
			@Override public void onError(Throwable error) { throw new AssertionError(error); }
			@Override public void onComplete() { completed[0] = true; }
		});
		for (int i = 0; i < 5; i++) {
			subscription[0].request(1);
			assertEquals(i + 1, events.size());
		}
		assertTrue(completed[0]);
		assertEquals("RUN_FINISHED", events.getLast().type());
	}

	@Test
	void generatorRunsOnlyWhenDemandReachesMessageStart() {
		java.util.concurrent.atomic.AtomicBoolean generated = new java.util.concurrent.atomic.AtomicBoolean();
		List<AguiEvent> events = new ArrayList<>();
		Flow.Subscription[] subscription = new Flow.Subscription[1];
		new TextRunProducer(ignored -> { generated.set(true); return "hello"; }).run(input).subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription value) { subscription[0] = value; value.request(1); }
			@Override public void onNext(AguiEvent event) { events.add(event); }
			@Override public void onError(Throwable error) { throw new AssertionError(error); }
			@Override public void onComplete() { }
		});
		assertEquals(List.of("RUN_STARTED"), events.stream().map(AguiEvent::type).toList());
		assertEquals(false, generated.get());
		subscription[0].request(1);
		assertEquals("TEXT_MESSAGE_START", events.getLast().type());
		assertTrue(generated.get());
	}

	@Test
	void serializesReentrantRequestsWithoutLosingDemand() {
		List<AguiEvent> events = new ArrayList<>();
		boolean[] completed = { false };
		new TextRunProducer(ignored -> "hello").run(input).subscribe(new Flow.Subscriber<>() {
			private Flow.Subscription subscription;
			@Override public void onSubscribe(Flow.Subscription value) { subscription = value; subscription.request(1); }
			@Override public void onNext(AguiEvent event) { events.add(event); if (events.size() < 5) subscription.request(1); }
			@Override public void onError(Throwable error) { throw new AssertionError(error); }
			@Override public void onComplete() { completed[0] = true; }
		});
		assertEquals(5, events.size());
		assertTrue(completed[0]);
	}

	@Test
	void emptyTextIsValidAndMessageIdDoesNotReuseHistoryId() {
		RunAgentInput inputWithCollision = new RunAgentInput("thread-1", "run-1",
				List.of(new RunAgentInput.Message("run-1-message", "assistant", "prior"),
						new RunAgentInput.Message("run-1-message-2", "user", "prior")), null);
		List<AguiEvent> events = collect(new TextRunProducer(ignored -> "").run(inputWithCollision));
		assertEquals("run-1-message-3", ((TextMessageStart) events.get(1)).messageId());
		assertEquals("", ((TextMessageContent) events.get(2)).delta());
	}

	@Test
	void nullTextProducesSanitizedRunError() {
		List<AguiEvent> events = collect(new TextRunProducer(ignored -> null).run(input));
		assertEquals("RUN_ERROR", events.getLast().type());
		assertEquals("執行失敗", ((RunError) events.getLast()).message());
	}

	@Test
	void cancellationFromOnNextStopsFurtherEvents() {
		List<AguiEvent> events = new ArrayList<>();
		new TextRunProducer(ignored -> "hello").run(input).subscribe(new Flow.Subscriber<>() {
			private Flow.Subscription subscription;
			@Override public void onSubscribe(Flow.Subscription value) { subscription = value; value.request(1); }
			@Override public void onNext(AguiEvent event) { events.add(event); subscription.cancel(); }
			@Override public void onError(Throwable error) { throw new AssertionError(error); }
			@Override public void onComplete() { }
		});
		assertEquals(List.of("RUN_STARTED"), events.stream().map(AguiEvent::type).toList());
	}

	@Test
	void rejectsNonPositiveDemandOnce() {
		List<Throwable> failures = new ArrayList<>();
		Flow.Subscription[] subscription = new Flow.Subscription[1];
		new TextRunProducer(ignored -> "unused").run(input).subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription value) { subscription[0] = value; }
			@Override public void onNext(AguiEvent event) { throw new AssertionError(event); }
			@Override public void onError(Throwable error) { failures.add(error); }
			@Override public void onComplete() { }
		});
		subscription[0].request(0);
		subscription[0].request(1);
		assertEquals(1, failures.size());
		assertInstanceOf(IllegalArgumentException.class, failures.getFirst());
	}

	@Test
	void cancellationInterruptsTheGenerator() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch interrupted = new CountDownLatch(1);
		Flow.Subscription[] subscription = new Flow.Subscription[1];
		new TextRunProducer(ignored -> {
			entered.countDown();
			try { new CountDownLatch(1).await(); }
			catch (InterruptedException exception) { interrupted.countDown(); throw exception; }
			return "unreachable";
		}).run(input).subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription value) { subscription[0] = value; value.request(1); }
			@Override public void onNext(AguiEvent event) { }
			@Override public void onError(Throwable error) { }
			@Override public void onComplete() { }
		});
		Thread worker = new Thread(() -> subscription[0].request(1));
		worker.start();
		assertTrue(entered.await(1, TimeUnit.SECONDS));
		subscription[0].cancel();
		assertTrue(interrupted.await(1, TimeUnit.SECONDS));
		worker.join(1000);
	}

	@Test
	void hidesGeneratorFailureDetailsInTheProtocolError() {
		List<AguiEvent> events = new ArrayList<>();
		new TextRunProducer(ignored -> { throw new IllegalStateException("private provider detail"); }).run(input)
			.subscribe(new Flow.Subscriber<>() {
				@Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
				@Override public void onNext(AguiEvent event) { events.add(event); }
				@Override public void onError(Throwable error) { throw new AssertionError(error); }
				@Override public void onComplete() { }
			});
		assertEquals("RUN_ERROR", events.getLast().type());
		assertEquals("執行失敗", ((RunError) events.getLast()).message());
	}

	@Test
	void rejectsInvalidInputAtTheBoundary() {
		assertThrows(IllegalArgumentException.class, () -> new RunAgentInput(" ", "r", List.of(), null));
		assertThrows(IllegalArgumentException.class, () -> new RunAgentInput.Message("m", "alien", "x"));
		assertThrows(IllegalArgumentException.class, () -> new TextMessageStart("m", "tool"));
	}

	@Test
	void inputCopiesNestedCollectionsAndAllowsJsonNullValues() {
		List<Object> content = new ArrayList<>(List.of("text"));
		java.util.Map<String, Object> fields = new java.util.LinkedHashMap<>();
		fields.put("nullable", null);
		fields.put("content", content);
		RunAgentInput.Message message = new RunAgentInput.Message("m", "assistant", content, fields);
		content.add("later");
		assertEquals(List.of("text"), message.content());
		assertEquals(List.of("text"), message.fields().get("content"));
		assertThrows(UnsupportedOperationException.class, () -> ((List<?>) message.content()).clear());
		assertEquals(null, message.fields().get("nullable"));
	}

	@Test
	void codecEscapesTextWithoutAJsonLibrary() {
		assertEquals("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"m\",\"delta\":\"a\\n\\\"b\"}",
			new AguiJsonCodec().encode(new TextMessageContent("m", "a\n\"b")));
		assertEquals("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r\"}",
				new AguiJsonCodec().encode(new RunStarted("t", "r", null)));
	}

	private List<AguiEvent> collect(Flow.Publisher<AguiEvent> publisher) {
		List<AguiEvent> events = new ArrayList<>();
		publisher.subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
			@Override public void onNext(AguiEvent event) { events.add(event); }
			@Override public void onError(Throwable error) { throw new AssertionError(error); }
			@Override public void onComplete() { }
		});
		return events;
	}
}
