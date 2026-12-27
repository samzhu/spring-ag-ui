package io.github.samzhu.agui.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class RunForwarderTests {
	private final ObjectMapper mapper = new ObjectMapper();
	private final AguiWireCodec codec = new AguiWireCodec();
	private final RunForwarder forwarder = new RunForwarder(codec);

	@Test
	void unchangedForwardingPreservesUnknownDataAndDeepCopiesEveryBoundary() {
		JsonNode start = mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r\",\"protocolVersion\":\"0.9\",\"future\":{\"x\":1}}");
		var forwarded = forwarder.forwardUnchanged(List.of(start));
		assertEquals("0.9", forwarded.events().getFirst().path("protocolVersion").asString());
		assertTrue(forwarded.events().getFirst().has("future"));
		((tools.jackson.databind.node.ObjectNode) forwarded.events().getFirst()).put("future", false);
		assertEquals(1, start.path("future").path("x").asInt());
		JsonNode accessed = forwarded.events().getFirst();
		((tools.jackson.databind.node.ObjectNode) accessed).put("runId", "polluted");
		assertEquals("r", forwarded.events().getFirst().path("runId").asString());
	}

	@Test
	void translatedForwardingDeclaresVersionOnEachRunStartAndWarnsWithSafeNestedShape() {
		List<JsonNode> input = List.of(
			mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r1\",\"protocolVersion\":\"0.9\"}"),
			mapper.readTree("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"m\",\"delta\":\"sensitive text\",\"futureSecret\":\"password-value\"}"),
			mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r2\",\"protocolVersion\":\"0.8\"}"));
		List<String> warnings = new ArrayList<>();
		var forwarded = forwarder.translate(input, "1.0", event -> event, warnings::add);
		assertEquals(List.of("1.0", "1.0"), forwarded.events().stream().filter(e -> e.path("type").asString().equals("RUN_STARTED"))
				.map(e -> e.path("protocolVersion").asString()).toList());
		assertEquals(1, warnings.size(), warnings.toString());
		assertTrue(warnings.getFirst().contains("TEXT_MESSAGE_CONTENT"));
		assertTrue(warnings.getFirst().contains("$.<unknown-property>"));
		assertTrue(warnings.getFirst().contains("原因"));
		assertFalse(warnings.getFirst().contains("futureSecret"));
		assertFalse(warnings.getFirst().contains("password-value"));
	}

	@Test
	void unknownInputIsDroppedBeforeTranslatorRuns() {
		JsonNode start = mapper.readTree("{\"type\":\"FUTURE_INPUT_EVENT\",\"secret\":\"input-secret\"}");
		List<String> warnings = new ArrayList<>();
		var forwarded = forwarder.translate(List.of(start), "1.0", event -> {
			throw new AssertionError("unknown event reached translator");
		}, warnings::add);
		assertTrue(forwarded.events().isEmpty());
		assertEquals(1, warnings.size());
		assertFalse(warnings.getFirst().contains("input-secret"));
	}

	@Test
	void translatorCannotRepairMalformedKnownInputAndOutputMustBeValid() {
		JsonNode malformed = mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":4,\"runId\":\"r\"}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(malformed), "1.0", event ->
				mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r\"}"), ignored -> { }));
		JsonNode valid = mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r\"}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(valid), "1.0", event ->
				mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":4,\"runId\":\"r\"}"), ignored -> { }));
	}

	@Test
	void unsupportedOutputVersionsAreRejected() {
		JsonNode start = mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r\"}");
		for (String version : List.of("1.1", "2.0", "1.x", "999999999999999999999999.1")) {
			assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(start), version, event -> event, ignored -> { }));
		}
	}

	@Test
	void unknownInputIsDroppedAndCannotBeRecastAsKnownEvent() {
		JsonNode future = mapper.readTree("{\"type\":\"FUTURE_EVENT\",\"private\":\"secret\"}");
		List<String> warnings = new ArrayList<>();
		var forwarded = forwarder.translate(List.of(future), "1.0", event ->
				mapper.readTree("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"m\",\"delta\":\"translated\"}"), warnings::add);
		assertTrue(forwarded.events().isEmpty());
		assertEquals(1, warnings.size());
	}

	@Test
	void downgradeCannotRewriteOrDropRunLifecycleIdentityOrOutcome() {
		JsonNode start = mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r\",\"protocolVersion\":\"0.9\"}");
		JsonNode finish = mapper.readTree("{\"type\":\"RUN_FINISHED\",\"threadId\":\"t\",\"runId\":\"r\"}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(start), "1.0", event -> {
			((tools.jackson.databind.node.ObjectNode) event).put("runId", "other"); return event;
		}, ignored -> { }));
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(finish), "1.0", event -> {
			((tools.jackson.databind.node.ObjectNode) event).put("runId", "other"); return event;
		}, ignored -> { }));
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(start), "1.0", event -> null, ignored -> { }));
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(finish), "1.0", event -> null, ignored -> { }));
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(finish), "1.0", event ->
				mapper.readTree("{\"type\":\"RUN_ERROR\",\"message\":\"oops\"}"), ignored -> { }));
		JsonNode finishWithOutcome = mapper.readTree("{\"type\":\"RUN_FINISHED\",\"threadId\":\"t\",\"runId\":\"r\",\"outcome\":{\"type\":\"cancelled\",\"reason\":\"original\"}}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(finishWithOutcome), "1.0", event -> {
			((tools.jackson.databind.node.ObjectNode) event.path("outcome")).put("reason", "rewritten"); return event;
		}, ignored -> { }));
		JsonNode content = mapper.readTree("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"m\",\"delta\":\"x\"}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(content), "1.0", event ->
				mapper.readTree("{\"type\":\"RUN_FINISHED\",\"threadId\":\"t\",\"runId\":\"r\"}"), ignored -> { }));
	}

	@Test
	void downgradeRejectsUnknownOutcomeAndMalformedEventEnvelope() {
		JsonNode unknownOutcome = mapper.readTree("{\"type\":\"RUN_FINISHED\",\"threadId\":\"t\",\"runId\":\"r\",\"outcome\":{\"type\":\"future-outcome\"}}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(unknownOutcome), "1.0", event -> event, ignored -> { }));
		for (JsonNode malformed : List.of(
				mapper.readTree("{\"threadId\":\"t\",\"runId\":\"r\"}"),
				mapper.readTree("{\"type\":7,\"threadId\":\"t\",\"runId\":\"r\"}"),
				mapper.readTree("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":7,\"delta\":\"x\"}"))) {
			assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(malformed), "1.0", event -> {
				((tools.jackson.databind.node.ObjectNode) event).put("type", "TEXT_MESSAGE_CONTENT");
				((tools.jackson.databind.node.ObjectNode) event).put("messageId", "repaired");
				return event;
			}, ignored -> { }));
		}
	}

	@Test
	void downgradeRejectsChangedNestedIdentifiersAddedContentAndReorderedArrays() {
		JsonNode content = mapper.readTree("{\"type\":\"TOOL_CALL_START\",\"toolCallId\":\"call-1\",\"toolCallName\":\"lookup\",\"parentMessageId\":\"message-1\"}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(content), "1.0", event -> {
			((tools.jackson.databind.node.ObjectNode) event).put("toolCallId", "forged"); return event;
		}, ignored -> { }));
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(content), "1.0", event -> {
			((tools.jackson.databind.node.ObjectNode) event).put("invented", "value"); return event;
		}, ignored -> { }));
		JsonNode messages = mapper.readTree("{\"type\":\"MESSAGES_SNAPSHOT\",\"messages\":[{\"id\":\"a\",\"role\":\"user\"},{\"id\":\"b\",\"role\":\"assistant\"}]}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(messages), "1.0", event -> {
			var values = (tools.jackson.databind.node.ArrayNode) event.path("messages");
			JsonNode first = values.get(0).deepCopy();
			values.set(0, values.get(1).deepCopy());
			values.set(1, first);
			return event;
		}, ignored -> { }));
		JsonNode text = mapper.readTree("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"message-1\",\"delta\":\"original\"}");
		assertThrows(IllegalArgumentException.class, () -> forwarder.translate(List.of(text), "1.0", event -> {
			((tools.jackson.databind.node.ObjectNode) event).put("delta", "forged"); return event;
		}, ignored -> { }));
	}

	@Test
	void downgradePreservesLifecycleIdentityAndAllowsKnownLosslessChanges() {
		List<JsonNode> input = List.of(
			mapper.readTree("{\"type\":\"RUN_STARTED\",\"threadId\":\"t\",\"runId\":\"r\",\"protocolVersion\":\"0.9\",\"extra\":true}"),
			mapper.readTree("{\"type\":\"TEXT_MESSAGE_START\",\"messageId\":\"m\",\"role\":\"assistant\",\"name\":\"agent\"}"),
			mapper.readTree("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"m\",\"delta\":\"x\",\"extra\":true}"),
			mapper.readTree("{\"type\":\"RUN_FINISHED\",\"threadId\":\"t\",\"runId\":\"r\"}"));
		var output = forwarder.translate(input, "1.0", event -> {
			if (event.path("type").asString().equals("TEXT_MESSAGE_START")) {
				((tools.jackson.databind.node.ObjectNode) event).remove("name");
			}
			return event;
		}, ignored -> { }).events();
		assertEquals(List.of("RUN_STARTED", "TEXT_MESSAGE_START", "TEXT_MESSAGE_CONTENT", "RUN_FINISHED"),
				output.stream().map(event -> event.path("type").asString()).toList());
		assertEquals("r", output.getFirst().path("runId").asString());
		assertEquals("r", output.getLast().path("runId").asString());
		assertEquals("1.0", output.getFirst().path("protocolVersion").asString());
		assertFalse(output.get(1).has("name"));
		assertFalse(output.get(2).has("extra"));
	}
}
