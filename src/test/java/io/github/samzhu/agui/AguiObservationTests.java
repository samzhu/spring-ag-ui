package io.github.samzhu.agui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.AguiJsonCodec;
import io.github.samzhu.agui.core.RunFinished;
import io.github.samzhu.agui.core.RunStarted;
import io.github.samzhu.agui.mvc.AguiSseController;
import io.github.samzhu.agui.wire.AguiWireCodec;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.context.request.ServletWebRequest;
import org.springframework.web.context.request.async.StandardServletAsyncWebRequest;
import org.springframework.web.context.request.async.WebAsyncUtils;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

class AguiObservationTests {

	@Test
	void keepsParentAssociationAndClosesEveryWorkerScope() throws Exception {
		ObservationRegistry registry = ObservationRegistry.create();
		ObservationCapture capture = new ObservationCapture();
		List<String> workerScopes = new CopyOnWriteArrayList<>();
		registry.observationConfig().observationHandler(capture);
		AguiSseController controller = new AguiSseController(input -> subscriber -> {
			workerScopes.add(registry.getCurrentObservation().getContextView().getName());
			subscriber.onSubscribe(new Flow.Subscription() {
				private int index;
				private boolean terminated;
				@Override public void request(long count) {
					if (terminated) return;
					workerScopes.add(registry.getCurrentObservation().getContextView().getName());
					AguiEvent event = index++ == 0
							? new RunStarted(input.threadId(), input.runId(), "1.0")
							: new RunFinished(input.threadId(), input.runId());
					subscriber.onNext(event);
					if (index == 2) {
						terminated = true;
						subscriber.onComplete();
					}
				}
				@Override public void cancel() { }
			});
		}, new AguiJsonCodec(), new AguiWireCodec(), Duration.ofMillis(100), Duration.ofSeconds(2), registry);
		Observation parent = Observation.start("test.parent", registry);
		MockHttpServletRequest servletRequest = new MockHttpServletRequest();
		MockHttpServletResponse servletResponse = new MockHttpServletResponse();
		WebAsyncUtils.getAsyncManager(servletRequest).setAsyncWebRequest(
				new StandardServletAsyncWebRequest(servletRequest, servletResponse));
		StreamingResponseBody body;
		try (Observation.Scope ignored = parent.openScope()) {
			body = controller.run("{\"threadId\":\"private-thread\",\"runId\":\"private-run\",\"messages\":[]}",
					new ServletWebRequest(servletRequest, servletResponse)).getBody();
		}
		parent.stop();
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		body.writeTo(output);

		assertEquals("test.parent", capture.parentName);
		assertEquals(List.of("agui.run", "agui.run", "agui.run"), workerScopes);
		assertTrue(output.toString(StandardCharsets.UTF_8).contains("RUN_FINISHED"));
		assertNull(registry.getCurrentObservation());
	}

	static final class ObservationCapture implements ObservationHandler<Observation.Context> {
		private String parentName;
		@Override public void onStart(Observation.Context context) {
			if ("agui.run".equals(context.getName()) && context.getParentObservation() != null) {
				parentName = context.getParentObservation().getContextView().getName();
			}
		}
		@Override public boolean supportsContext(Observation.Context context) { return true; }
	}
}
