package io.github.samzhu.agui.core;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import org.junit.jupiter.api.Test;

class TextRunSequenceTests {
	private final RunAgentInput input = new RunAgentInput("thread", "run", List.of(), "1.0");

	@Test
	void acceptsRunErrorBeforeStartAndWithAnOpenMessage() {
		TextRunSequence beforeStart = new TextRunSequence(input);
		assertDoesNotThrow(() -> beforeStart.accept(new RunError("unavailable", "UPSTREAM")));
		TextRunSequence afterMessageStart = started();
		afterMessageStart.accept(new TextMessageStart("message", "assistant"));
		assertDoesNotThrow(() -> afterMessageStart.accept(new RunError("failed", "PRODUCER_ERROR")));
	}

	@Test
	void rejectsSuccessfulAndCancelledFinishWhileMessageRemainsOpen() {
		TextRunSequence successful = started();
		successful.accept(new TextMessageStart("message", "assistant"));
		assertThrows(IllegalArgumentException.class,
				() -> successful.accept(new RunFinished("thread", "run")));
		TextRunSequence cancelled = started();
		cancelled.accept(new TextMessageStart("message", "assistant"));
		assertThrows(IllegalArgumentException.class,
				() -> cancelled.accept(new RunFinished("thread", "run", new CancelledOutcome())));
	}

	@Test
	void permitsReopeningClosedMessageWithSameRole() {
		TextRunSequence sequence = started();
		sequence.accept(new TextMessageStart("message", "assistant"));
		sequence.accept(new TextMessageEnd("message"));
		assertDoesNotThrow(() -> sequence.accept(new TextMessageStart("message", "assistant")));
		sequence.accept(new TextMessageEnd("message"));
		assertDoesNotThrow(() -> sequence.accept(new RunFinished("thread", "run")));
	}

	@Test
	void permitsRunErrorAfterRunFinished() {
		TextRunSequence sequence = started();
		sequence.accept(new RunFinished("thread", "run"));
		assertDoesNotThrow(() -> sequence.accept(new RunError("flush failed", "TRANSPORT_ERROR")));
		assertThrows(IllegalArgumentException.class, () -> sequence.accept(new RunError("second failure", "ERROR")));
	}

	@Test
	void permitsCancelledOutcomeAfterClosingOpenedMessage() {
		TextRunSequence sequence = started();
		sequence.accept(new TextMessageStart("message", "assistant"));
		sequence.accept(new TextMessageEnd("message"));
		assertDoesNotThrow(() -> sequence.accept(new RunFinished("thread", "run", new CancelledOutcome())));
	}

	@Test
	void cancelledOutcomeSerializesAndKeepsSuccessOutcomeOptional() {
		AguiJsonCodec codec = new AguiJsonCodec();
		assertEquals("{\"type\":\"RUN_FINISHED\",\"threadId\":\"thread\",\"runId\":\"run\",\"outcome\":{\"type\":\"cancelled\"}}",
				codec.encode(new RunFinished("thread", "run", new CancelledOutcome())));
		assertEquals("{\"type\":\"RUN_FINISHED\",\"threadId\":\"thread\",\"runId\":\"run\"}",
				codec.encode(new RunFinished("thread", "run")));
	}

	private TextRunSequence started() {
		TextRunSequence sequence = new TextRunSequence(input);
		sequence.accept(new RunStarted("thread", "run", "1.0"));
		return sequence;
	}
}
