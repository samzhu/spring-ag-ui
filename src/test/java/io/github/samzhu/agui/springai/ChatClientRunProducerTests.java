package io.github.samzhu.agui.springai;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.RunAgentInput;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.mockito.Answers;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

class ChatClientRunProducerTests {

	@Test
	void emitsOneEventPerDownstreamRequest() {
		ChatClient client = clientWith(Flux.just("a", "b"));
		List<AguiEvent> events = new ArrayList<>();
		Flow.Subscription[] subscription = new Flow.Subscription[1];
		new ChatClientRunProducer(client).run(input()).subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription value) { subscription[0] = value; value.request(1); }
			@Override public void onNext(AguiEvent value) { events.add(value); }
			@Override public void onError(Throwable error) { throw new AssertionError(error); }
			@Override public void onComplete() { }
		});
		assertEquals(List.of("RUN_STARTED"), events.stream().map(AguiEvent::type).toList());
		subscription[0].request(1);
		assertEquals(List.of("RUN_STARTED", "TEXT_MESSAGE_START"), events.stream().map(AguiEvent::type).toList());
		subscription[0].request(1);
		assertEquals(3, events.size());
	}

	@Test
	void mapsDeveloperToSystemAndKeepsTextWhileSkippingUnsupportedContentParts() {
		ChatClient client = mock(ChatClient.class);
		ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class);
		ChatClient.StreamResponseSpec stream = mock(ChatClient.StreamResponseSpec.class);
		when(client.prompt()).thenReturn(request);
		when(request.messages(org.mockito.ArgumentMatchers.anyList())).thenReturn(request);
		when(request.stream()).thenReturn(stream);
		when(stream.content()).thenReturn(Flux.empty());
		List<RunAgentInput.Message> inputMessages = List.of(
				new RunAgentInput.Message("d", "developer", "instructions"),
				new RunAgentInput.Message("u", "user", List.of(
						java.util.Map.of("type", "text", "text", "hello"),
						java.util.Map.of("type", "image", "source", java.util.Map.of("type", "url", "value", "hidden")))),
				new RunAgentInput.Message("tool", "tool", "result"));
		collect(new ChatClientRunProducer(client).run(new RunAgentInput("thread", "run", inputMessages, "1.0")));
		org.mockito.ArgumentCaptor<List<org.springframework.ai.chat.messages.Message>> captured =
				org.mockito.ArgumentCaptor.<List<org.springframework.ai.chat.messages.Message>>captor();
		verify(request).messages(captured.capture());
		List<org.springframework.ai.chat.messages.Message> mapped = captured.getValue();
		assertInstanceOf(org.springframework.ai.chat.messages.SystemMessage.class, mapped.get(0));
		assertEquals("instructions", mapped.get(0).getText());
		assertEquals("hello", mapped.get(1).getText());
	}

	@Test
	void mapsMidStreamFailureToRunErrorWithoutFinishingSuccessfully() {
		List<AguiEvent> events = new ArrayList<>();
		new ChatClientRunProducer(clientWith(Flux.concat(Flux.just("part"), Flux.error(new IllegalStateException("secret")))))
			.run(input()).subscribe(new Flow.Subscriber<>() {
				@Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
				@Override public void onNext(AguiEvent value) { events.add(value); }
				@Override public void onError(Throwable error) { throw new AssertionError(error); }
				@Override public void onComplete() { }
			});
		assertEquals("RUN_ERROR", events.getLast().type());
		assertEquals(false, events.stream().anyMatch(event -> event.type().equals("RUN_FINISHED")));
	}

	@Test
	void cancellationReachesTheChatClientStream() throws Exception {
		CountDownLatch cancelled = new CountDownLatch(1);
		CountDownLatch firstContent = new CountDownLatch(1);
		ChatClient client = modelClient(Flux.concat(response("chunk"), Flux.<ChatResponse>never()).doOnCancel(cancelled::countDown));
		Flow.Subscription[] subscription = new Flow.Subscription[1];
		new ChatClientRunProducer(client).run(input()).subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription value) { subscription[0] = value; }
			@Override public void onNext(AguiEvent value) { if (value.type().equals("TEXT_MESSAGE_CONTENT")) firstContent.countDown(); }
			@Override public void onError(Throwable error) { throw new AssertionError(error); }
			@Override public void onComplete() { }
		});
		subscription[0].request(Long.MAX_VALUE);
		org.junit.jupiter.api.Assertions.assertTrue(firstContent.await(1, TimeUnit.SECONDS));
		subscription[0].cancel();
		org.junit.jupiter.api.Assertions.assertTrue(cancelled.await(2, TimeUnit.SECONDS));
	}

	@Test
	void publisherCanBeRetriedAfterAnEarlierSubscriptionFails() {
		java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();
		ChatClient client = modelClient(Flux.defer(() -> calls.getAndIncrement() == 0
				? Flux.error(new IllegalStateException("private detail")) : response("ok")));
		var publisher = new ChatClientRunProducer(client).run(input());
		List<AguiEvent> failedEvents = collect(publisher);
		assertEquals("RUN_ERROR", failedEvents.getLast().type());
		assertEquals(false, failedEvents.stream().anyMatch(event -> event.type().equals("RUN_FINISHED")));
		List<AguiEvent> retriedEvents = collect(publisher);
		assertEquals(2, calls.get());
		assertEquals(List.of("RUN_STARTED", "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "TEXT_MESSAGE_END", "RUN_FINISHED"),
				retriedEvents.stream().map(AguiEvent::type).toList());
		assertTrue(retriedEvents.stream().noneMatch(event -> event.type().equals("RUN_ERROR")));
		assertEquals("thread", ((io.github.samzhu.agui.core.RunStarted) retriedEvents.getFirst()).threadId());
		assertEquals("run", ((io.github.samzhu.agui.core.RunStarted) retriedEvents.getFirst()).runId());
	}

	@Test
	void assistantMessageIdDoesNotReuseAnIdFromInputHistory() {
		RunAgentInput input = new RunAgentInput("thread", "run", List.of(
				new RunAgentInput.Message("run-message", "assistant", "old"),
				new RunAgentInput.Message("run-message-2", "user", "new")), null);
		List<AguiEvent> events = collect(new ChatClientRunProducer(clientWith(Flux.empty())).run(input));
		assertEquals("run-message-3", ((io.github.samzhu.agui.core.TextMessageStart) events.get(1)).messageId());
	}

	private List<AguiEvent> collect(Flow.Publisher<AguiEvent> publisher) {
		List<AguiEvent> events = new ArrayList<>();
		CountDownLatch completed = new CountDownLatch(1);
		publisher.subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
			@Override public void onNext(AguiEvent event) { events.add(event); }
			@Override public void onError(Throwable error) { completed.countDown(); }
			@Override public void onComplete() { completed.countDown(); }
		});
		try {
			org.junit.jupiter.api.Assertions.assertTrue(completed.await(3, TimeUnit.SECONDS));
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new AssertionError(exception);
		}
		return events;
	}

	private ChatClient clientWith(Flux<String> content) {
		ChatClient client = mock(ChatClient.class);
		ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class);
		ChatClient.StreamResponseSpec stream = mock(ChatClient.StreamResponseSpec.class);
		when(client.prompt()).thenReturn(request);
		when(request.messages(org.mockito.ArgumentMatchers.anyList())).thenReturn(request);
		when(request.stream()).thenReturn(stream);
		when(stream.content()).thenReturn(content);
		return client;
	}

	private ChatClient modelClient(Flux<ChatResponse> responses) {
		ChatModel model = mock(ChatModel.class, Answers.CALLS_REAL_METHODS);
		doReturn(responses).when(model).stream(org.mockito.ArgumentMatchers.any(Prompt.class));
		return ChatClient.create(model);
	}

	private Flux<ChatResponse> response(String text) {
		return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage(text)))));
	}

	private RunAgentInput input() {
		return new RunAgentInput("thread", "run", List.of(new RunAgentInput.Message("m", "user", "hi")), null);
	}
}
