#!/usr/bin/env bash
set -euo pipefail

repo_root=$(cd "$(dirname "$0")/.." && pwd -P)
probe_dir=$(mktemp -d "${TMPDIR:-/tmp}/stream-source-probe.XXXXXX")
cleanup() {
	rm -rf -- "$probe_dir"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

mkdir -p "$probe_dir/src/main/java"
cat > "$probe_dir/settings.gradle" <<'GRADLE'
rootProject.name = 'stream-source-probe'
GRADLE

cat > "$probe_dir/build.gradle" <<'GRADLE'
plugins {
	id 'application'
}

repositories {
	mavenCentral()
}

dependencies {
	implementation platform('org.springframework.boot:spring-boot-dependencies:4.2.1')
	implementation platform('org.springframework.ai:spring-ai-bom:2.1.1')
	implementation 'io.spring.streamsource:stream-source:0.8.0'
	implementation 'org.springframework.ai:spring-ai-client-chat'
	implementation 'org.mockito:mockito-core'
}

sourceSets.main.java {
	srcDir 'src/main/java'
	srcDir providers.gradleProperty('probeRepoRoot').get() + '/src/main/java'
	srcDir providers.gradleProperty('probeRepoRoot').get() + '/src/mvcStarter/java'
	include 'io/github/samzhu/agui/core/**'
	include 'io/github/samzhu/agui/springai/ChatClientRunProducer.java'
	include 'StreamSourceProbe.java'
}

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(25)
	}
}

application {
	mainClass = 'StreamSourceProbe'
}
GRADLE

cat > "$probe_dir/src/main/java/StreamSourceProbe.java" <<'JAVA'
import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.RunAgentInput;
import io.github.samzhu.agui.springai.ChatClientRunProducer;
import io.spring.streamsource.Source;
import io.spring.streamsource.flow.FlowSourceAdapter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.mockito.Mockito;
import org.mockito.Answers;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.adapter.JdkFlowAdapter;
import reactor.core.publisher.Flux;

public class StreamSourceProbe {
	private static final long TIMEOUT_SECONDS = 2;
	private static final RunAgentInput INPUT = new RunAgentInput("thread", "run", List.of(
			new RunAgentInput.Message("m", "user", "hi")), "1.0");

	public static void main(String[] args) throws Exception {
		System.out.println("java=" + Runtime.version());
		System.out.println("stream-source=0.8.0");
		normalAndFailure();
		finiteDemandAndCancellation();
		for (int run = 1; run <= 3; run++) closeBlockedSource(run);
		chatClientComparisons();
		initialDemandAndSynchronousGenerator();
		System.out.println("PASS stream-source probe");
	}

	private static void normalAndFailure() throws Exception {
		AtomicInteger requested = new AtomicInteger();
		Flux<Integer> finite = Flux.range(1, 2).doOnRequest(n -> requested.addAndGet((int) n));
		List<Integer> values = new ArrayList<>();
		try (Source<Integer> source = FlowSourceAdapter.toSource(
				JdkFlowAdapter.publisherToFlowPublisher(finite), 1)) {
			while (source.receiveNext()) values.add(source.next());
		}
		check(values.equals(List.of(1, 2)), "normal completion values");
		check(requested.get() == 2, "capacity one plus replenishment, observed " + requested.get());

		try (Source<Integer> source = FlowSourceAdapter.toSource(
				JdkFlowAdapter.publisherToFlowPublisher(Flux.concat(Flux.just(7), Flux.error(new IllegalStateException("probe failure")))), 1)) {
			check(source.receiveNext() && source.next() == 7, "item before failure");
			try {
				source.receiveNext();
				throw new AssertionError("publisher failure was not propagated");
			}
			catch (RuntimeException expected) {
				check(expected.getMessage().contains("probe failure"), "failure detail preserved");
			}
		}
		System.out.println("adapter normal=[1, 2] demand=" + requested.get() + " failure=propagated");
	}

	private static void finiteDemandAndCancellation() throws Exception {
		AtomicInteger cancelled = new AtomicInteger();
		try (Source<Integer> source = FlowSourceAdapter.toSource(
				JdkFlowAdapter.publisherToFlowPublisher(Flux.range(1, 20).doOnCancel(cancelled::incrementAndGet)), 2)) {
			check(source.receiveNext() && source.next() == 1, "first item received");
		}
		check(cancelled.get() == 1, "source close cancels publisher subscription");
		System.out.println("finite-source-close=upstream cancel callback count " + cancelled.get());
	}

	private static void closeBlockedSource(int run) throws Exception {
		CountDownLatch upstreamSubscribed = new CountDownLatch(1);
		CountDownLatch readerDone = new CountDownLatch(1);
		AtomicInteger cancelled = new AtomicInteger();
		AtomicInteger received = new AtomicInteger(-1);
		Source<Integer> source = FlowSourceAdapter.toSource(
				JdkFlowAdapter.publisherToFlowPublisher(Flux.<Integer>never()
					.doOnSubscribe(ignored -> upstreamSubscribed.countDown())
					.doOnCancel(cancelled::incrementAndGet)), 1);
		Thread reader = Thread.ofVirtual().name("stream-source-reader-" + run).start(() -> {
			try {
				received.set(source.receiveNext() ? 1 : 0);
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				received.set(-2);
			}
			catch (Throwable error) {
				received.set(-3);
			}
			finally {
				readerDone.countDown();
			}
		});
		check(upstreamSubscribed.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "never publisher subscribed");
		source.close();
		boolean wokeFromClose = readerDone.await(300, TimeUnit.MILLISECONDS);
		if (!wokeFromClose) reader.interrupt();
		boolean joined = readerDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		reader.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
		check(joined && !reader.isAlive(), "close reader exits, with interrupt fallback");
		check(cancelled.get() == 1, "close cancels never publisher");
		System.out.println("blocked-close-run=" + run + " woke-within-300ms=" + wokeFromClose
				+ " interrupt-fallback=" + !wokeFromClose + " reader-result=" + received.get()
				+ " upstream-cancel=" + cancelled.get());
	}

	private static void chatClientComparisons() throws Exception {
		List<String> direct = collectDirect(clientWith(Flux.just("a", "b")));
		List<String> bridged = collectSource(clientWith(Flux.just("a", "b")), 1);
		check(direct.equals(bridged), "normal ChatClient event sequence matches through Source");
		check(direct.getFirst().equals("RUN_STARTED") && direct.getLast().equals("RUN_FINISHED"), "normal lifecycle " + direct);

		List<String> directError = collectDirect(clientWith(Flux.concat(Flux.just("a"), Flux.error(new IllegalStateException("probe")))));
		List<String> bridgedError = collectSource(clientWith(Flux.concat(Flux.just("a"), Flux.error(new IllegalStateException("probe")))), 1);
		check(directError.equals(bridgedError), "error ChatClient event sequence matches through Source");
		check(directError.getLast().equals("RUN_ERROR"), "error lifecycle");

		AtomicInteger directCancel = new AtomicInteger();
		AtomicInteger sourceCancel = new AtomicInteger();
		cancelAtContent(new ChatClientRunProducer(clientWith(
				Flux.concat(Flux.just("a"), Flux.<String>never()).doOnCancel(directCancel::incrementAndGet))).run(INPUT), null, directCancel);
		cancelAtContent(new ChatClientRunProducer(clientWith(
				Flux.concat(Flux.just("a"), Flux.<String>never()).doOnCancel(sourceCancel::incrementAndGet))).run(INPUT), sourceCancel, sourceCancel);
		check(directCancel.get() == 1 && sourceCancel.get() == 1, "both cancellation paths reach ChatClient Flux");
		System.out.println("chat-client normal=" + direct + " direct-vs-source=equal");
		System.out.println("chat-client error=" + directError + " direct-vs-source=equal");
		System.out.println("chat-client cancel direct=" + directCancel.get() + " through-source=" + sourceCancel.get());
	}

	private static void initialDemandAndSynchronousGenerator() throws Exception {
		CountDownLatch generatorEntered = new CountDownLatch(1);
		CountDownLatch allowGenerator = new CountDownLatch(1);
		ChatClient client = clientWith(Flux.<String>generate(sink -> {
			generatorEntered.countDown();
			try {
				if (!allowGenerator.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)) throw new IllegalStateException("generator timeout");
			}
			catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				sink.error(interrupted);
				return;
			}
			sink.next("a");
			sink.complete();
		}));
		Flow.Publisher<AguiEvent> publisher = new ChatClientRunProducer(client).run(INPUT);
		Source<AguiEvent> source = FlowSourceAdapter.toSource(publisher, 4);
		List<String> events = new ArrayList<>();
		CountDownLatch readerDone = new CountDownLatch(1);
		Thread reader = Thread.ofVirtual().start(() -> {
			try (source) {
				while (source.receiveNext()) events.add(source.next().type());
			}
			catch (Exception error) {
				throw new AssertionError(error);
			}
			finally {
				readerDone.countDown();
			}
		});
		boolean entered = generatorEntered.await(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		check(entered && reader.isAlive(), "initial demand blocks receive in synchronous model generator");
		allowGenerator.countDown();
		check(readerDone.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "synchronous generator reader exits");
		reader.join(TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS));
		check(!reader.isAlive(), "synchronous generator reader joined");
		System.out.println("capacity=4 generator-entered-before-first-receive-return=true events=" + events);

		CountDownLatch boundedGeneratorEntered = new CountDownLatch(1);
		ChatClient boundedClient = clientWith(Flux.<String>generate(sink -> {
			boundedGeneratorEntered.countDown();
			sink.next("a");
			sink.complete();
		}));
		try (Source<AguiEvent> bounded = FlowSourceAdapter.toSource(
				new ChatClientRunProducer(boundedClient).run(INPUT), 1)) {
			check(bounded.receiveNext(), "bounded capacity first event");
			boundedGeneratorEntered.await(100, TimeUnit.MILLISECONDS);
		}
		System.out.println("capacity=1 model-generator-entered-before-content-demand=" + (boundedGeneratorEntered.getCount() == 0));

		CountDownLatch directGeneratorEntered = new CountDownLatch(1);
		Flow.Publisher<AguiEvent> direct = new ChatClientRunProducer(clientWith(Flux.<String>generate(sink -> {
			directGeneratorEntered.countDown();
			sink.next("a");
			sink.complete();
		}))).run(INPUT);
		direct.subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(1); }
			@Override public void onNext(AguiEvent event) { }
			@Override public void onError(Throwable error) { }
			@Override public void onComplete() { }
		});
		directGeneratorEntered.await(100, TimeUnit.MILLISECONDS);
		System.out.println("direct-flow initial-request=1 model-generator-entered=" + (directGeneratorEntered.getCount() == 0));
	}

	private static List<String> collectDirect(ChatClient client) throws Exception {
		return collect(new ChatClientRunProducer(client).run(INPUT));
	}

	private static List<String> collectSource(ChatClient client, int capacity) throws Exception {
		List<String> events = new ArrayList<>();
		try (Source<AguiEvent> source = FlowSourceAdapter.toSource(
				new ChatClientRunProducer(client).run(INPUT), capacity)) {
			while (source.receiveNext()) events.add(source.next().type());
		}
		return events;
	}

	private static List<String> collect(Flow.Publisher<AguiEvent> publisher) throws Exception {
		List<String> events = new ArrayList<>();
		CountDownLatch done = new CountDownLatch(1);
		publisher.subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
			@Override public void onNext(AguiEvent event) { events.add(event.type()); }
			@Override public void onError(Throwable error) { done.countDown(); }
			@Override public void onComplete() { done.countDown(); }
		});
		check(done.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "direct Flow collection completes");
		return events;
	}

	private static void cancelAtContent(Flow.Publisher<AguiEvent> publisher, AtomicInteger cancellation, AtomicInteger cancelCount) throws Exception {
		Source<AguiEvent> source = cancellation == null ? null : FlowSourceAdapter.toSource(publisher, 1);
		CountDownLatch contentSeen = new CountDownLatch(1);
		Flow.Publisher<AguiEvent> direct = source == null ? publisher : FlowSourceAdapter.toPublisher(source);
		Flow.Subscription[] subscription = new Flow.Subscription[1];
		direct.subscribe(new Flow.Subscriber<>() {
			@Override public void onSubscribe(Flow.Subscription value) { subscription[0] = value; value.request(Long.MAX_VALUE); }
			@Override public void onNext(AguiEvent event) {
				if (event.type().equals("TEXT_MESSAGE_CONTENT")) {
					subscription[0].cancel();
					contentSeen.countDown();
				}
			}
			@Override public void onError(Throwable error) { contentSeen.countDown(); }
			@Override public void onComplete() { contentSeen.countDown(); }
		});
		check(contentSeen.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "content was delivered before cancel");
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS);
		while (cancelCount.get() == 0 && System.nanoTime() < deadline) Thread.sleep(10);
		check(cancelCount.get() == 1, "cancel path observed, count=" + cancelCount.get());
		if (source != null) check(cancelCount.get() == 1, "bridge cancellation reached ChatClient Flux");
	}

	private static ChatClient clientWith(Flux<String> content) {
		ChatModel model = Mockito.mock(ChatModel.class, Answers.CALLS_REAL_METHODS);
		Mockito.doReturn(content.map(text -> new ChatResponse(List.of(new Generation(new AssistantMessage(text))))))
				.when(model).stream(Mockito.any(Prompt.class));
		return ChatClient.create(model);
	}

	private static void check(boolean condition, String message) {
		if (!condition) throw new AssertionError(message);
	}
}
JAVA

cd "$repo_root"
./gradlew --no-daemon -PprobeRepoRoot="$repo_root" -p "$probe_dir" dependencyInsight --dependency stream-source --configuration runtimeClasspath
./gradlew --no-daemon -PprobeRepoRoot="$repo_root" -p "$probe_dir" run
