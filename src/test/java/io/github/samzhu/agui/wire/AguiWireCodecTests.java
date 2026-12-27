package io.github.samzhu.agui.wire;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class AguiWireCodecTests {
	private final AguiWireCodec codec = new AguiWireCodec();
	private final ObjectMapper mapper = new ObjectMapper();

	@Test
	void mapsMultimodalInputAndKeepsEveryKnownInputShape() {
		String input = """
			{"threadId":"t","runId":"r","protocolVersion":"1.0","parentRunId":"p",
			 "state":{"nullable":null},"forwardedProps":{"n":null},"tools":[],"context":[],"resume":[],
			 "messages":[{"id":"m","role":"user","content":[{"type":"text","text":"hello"},
			 {"type":"image","source":{"type":"url","value":"https://example.invalid/i"}},
			 {"type":"future_part","payload":{"safe":true}}],"metadata":{"keep":null,"nested":[1,{"flag":false}]},"futureMessageField":true}],"futureInputField":true}
			""";
		var decoded = codec.decodeRunAgentInput(input);
		assertEquals("1.0", decoded.protocolVersion());
		assertEquals("p", decoded.fields().get("parentRunId"));
		assertEquals(null, ((java.util.Map<?, ?>) decoded.fields().get("forwardedProps")).get("n"));
		assertEquals(null, ((java.util.Map<?, ?>) decoded.fields().get("state")).get("nullable"));
		assertEquals(2, ((java.util.List<?>) decoded.messages().getFirst().content()).size());
		assertTrue(decoded.messages().getFirst().fields().containsKey("metadata"));
		var metadata = (java.util.Map<?, ?>) decoded.messages().getFirst().fields().get("metadata");
		assertEquals(null, metadata.get("keep"));
		var nested = (java.util.List<?>) metadata.get("nested");
		assertEquals(false, ((java.util.Map<?, ?>) nested.get(1)).get("flag"));
		assertFalse(decoded.messages().getFirst().fields().containsKey("futureMessageField"));
	}

	@Test
	void unknownRequiredUnionMemberDropsItsContainingContentPart() {
		String input = "{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":["
				+ "{\"type\":\"text\",\"text\":\"keep\"},{\"type\":\"image\",\"source\":{\"type\":\"future-source\",\"value\":\"secret\"}}]},"
				+ "{\"id\":\"future-message\",\"role\":\"future-role\",\"content\":\"secret\"}]}";
		var decoded = codec.decodeRunAgentInput(input);
		assertEquals(1, decoded.messages().size());
		var parts = (java.util.List<?>) decoded.messages().getFirst().content();
		assertEquals(1, parts.size());
		assertEquals("keep", ((java.util.Map<?, ?>) parts.getFirst()).get("text"));
	}

	@Test
	void unknownStringEnumValuesAreRemovedAtOptionalAndRequiredPositions() {
		java.util.List<String> warnings = new java.util.ArrayList<>();
		JsonNode optionalRole = codec.consumeEvent(
				"{\"type\":\"TEXT_MESSAGE_START\",\"messageId\":\"m\",\"role\":\"future-role\"}", warnings::add);
		assertTrue(optionalRole != null && !optionalRole.has("role"));
		assertTrue(warnings.stream().anyMatch(warning -> warning.contains("event.role")));

		var decoded = codec.decodeRunAgentInput("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":["
				+ "{\"id\":\"future\",\"role\":\"future-role\",\"content\":\"drop\"},"
				+ "{\"id\":\"known\",\"role\":\"user\",\"content\":\"keep\"}]}");
		assertEquals(1, decoded.messages().size());
		assertEquals("known", decoded.messages().getFirst().id());

		assertThrows(IllegalArgumentException.class, () -> codec.consumeEvent(
				"{\"type\":\"TEXT_MESSAGE_START\",\"messageId\":\"m\",\"role\":7}"));
		assertThrows(IllegalArgumentException.class, () -> codec.decodeRunAgentInput(
				"{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[{\"id\":\"m\",\"content\":\"x\"}]}"));
	}

	@Test
	void acceptsAllSchemaMessageRolesAndMediaSourceKinds() {
		String input = """
			{"threadId":"t","runId":"r","protocolVersion":"1.0","messages":[
			 {"id":"s","role":"system","content":"system"},
			 {"id":"d","role":"developer","content":"developer"},
			 {"id":"a","role":"assistant","content":"answer","toolCalls":[]},
			 {"id":"u","role":"user","content":[{"type":"text","text":"keep"},
			  {"type":"image","source":{"type":"data","value":"aGVsbG8=","mimeType":"image/png"}},
			  {"type":"audio","source":{"type":"url","value":"audio-ref"}},
			  {"type":"video","source":{"type":"file","value":"opaque-handle","provider":"openai"}},
			  {"type":"document","source":{"type":"data","value":"ZmlsZQ==","mimeType":"application/pdf"}}]},
			 {"id":"tool","role":"tool","content":"result","toolCallId":"call"},
			 {"id":"activity","role":"activity","activityType":"progress","content":{"step":1}},
			 {"id":"reasoning","role":"reasoning","content":"private"}],
			 "tools":[{"name":"search","description":"lookup","parameters":{"type":"object"},"metadata":{"vendor":{"on":true}}}],
			 "context":[{"description":"ambient","value":"context"}],
			 "resume":[{"interruptId":"i","status":"resolved","payload":{"answer":null}}],
			 "state":{"null-is-data":null},"forwardedProps":[1,null,{"key":"value"}]}
			""";
		var decoded = codec.decodeRunAgentInput(input);
		assertEquals(7, decoded.messages().size());
		assertEquals(5, ((java.util.List<?>) decoded.messages().get(3).content()).size());
		assertEquals("file", ((java.util.Map<?, ?>) ((java.util.Map<?, ?>) ((java.util.List<?>) decoded.messages().get(3).content()).get(3)).get("source")).get("type"));
		assertEquals(1, ((java.util.List<?>) decoded.fields().get("tools")).size());
		assertEquals(1, ((java.util.List<?>) decoded.fields().get("context")).size());
		assertEquals(1, ((java.util.List<?>) decoded.fields().get("resume")).size());
	}

	@Test
	void knownInvalidFieldsFailWithoutCoercionOrRepair() {
		for (String input : new String[] {
				"{\"threadId\":3,\"runId\":\"r\",\"messages\":[]}",
				"{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":null}",
				"{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[],\"state\":null}",
				"{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[],\"forwardedProps\":null}",
				"{\"threadId\":\"t\",\"runId\":\"r\"}",
				"{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":3}]}]}"
		}) assertThrows(IllegalArgumentException.class, () -> codec.decodeRunAgentInput(input));
		assertThrows(IllegalArgumentException.class, () -> codec.consumeEvent("{\"type\":\"RUN_FINISHED\",\"threadId\":\"t\",\"runId\":\"r\",\"outcome\":{\"type\":\"interrupt\",\"interrupts\":[]}}"));
		assertTrue(codec.decodeRunAgentInput("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[],\"resume\":[{\"interruptId\":\"i\",\"status\":\"pending\"}]}").fields().get("resume") instanceof java.util.List<?> resume && resume.isEmpty());
		assertThrows(IllegalArgumentException.class, () -> codec.decodeRunAgentInput("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[{\"id\":\"m\",\"role\":\"assistant\",\"toolCalls\":[{\"id\":\"c\",\"type\":\"future\",\"function\":{\"name\":\"f\",\"arguments\":\"{}\"}}]}]}"));
		assertThrows(IllegalArgumentException.class, () -> codec.consumeEvent("{\"type\":\"STATE_DELTA\",\"delta\":[{\"op\":\"remove\",\"path\":\"bad-pointer\"}]}"));
		assertThrows(IllegalArgumentException.class, () -> codec.consumeEvent("{\"type\":\"RUN_ERROR\",\"message\":\"failed\",\"timestamp\":9007199254740992}"));
	}

	@Test
	void rejectsDuplicatePropertiesAndTrailingJsonValues() {
		assertThrows(IllegalArgumentException.class, () -> codec.decodeRunAgentInput("{\"threadId\":\"t\",\"threadId\":\"other\",\"runId\":\"r\",\"messages\":[]}"));
		assertThrows(IllegalArgumentException.class, () -> codec.consumeEvent("{\"type\":\"RUN_ERROR\",\"message\":\"failed\"} {}"));
		assertThrows(IllegalArgumentException.class, () -> codec.decodeRunAgentInput("null"));
	}

	@Test
	void ignoresUnknownEventsPropertiesAndUnionMembersWithoutLoggingPayload() {
		assertNull(codec.consumeEvent("{\"type\":\"FUTURE_EVENT\",\"secret\":\"do-not-log\"}"));
		JsonNode clean = codec.consumeEvent("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"m\",\"delta\":\"x\",\"future\":true}");
		assertFalse(clean.has("future"));
		assertThrows(IllegalArgumentException.class, () -> codec.consumeEvent("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":9,\"delta\":\"x\"}"));
		assertThrows(IllegalArgumentException.class, () -> codec.consumeEvent("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"m\",\"delta\":null}"));
		assertThrows(IllegalArgumentException.class, () -> codec.decodeRunAgentInput("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[{\"id\":\"m\",\"role\":7,\"content\":\"x\"}]}"));
		assertThrows(IllegalArgumentException.class, () -> codec.decodeRunAgentInput("{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":[{\"type\":7,\"text\":\"x\"}]}]}"));
	}

	@Test
	void consumerSanitizationDropsActivityMessagesAndKeepsConversationOrder() {
		String input = "{\"threadId\":\"t\",\"runId\":\"r\",\"messages\":["
				+ "{\"id\":\"a\",\"role\":\"user\",\"content\":\"hello\"},"
				+ "{\"id\":\"x\",\"role\":\"activity\",\"activityType\":\"progress\",\"content\":{\"step\":1}},"
				+ "{\"id\":\"b\",\"role\":\"assistant\"}]}";
		JsonNode clean = mapper.readTree(codec.sanitizeInputForConsumer(input));
		assertEquals(2, clean.path("messages").size());
		assertEquals("a", clean.path("messages").get(0).path("id").asString());
		assertEquals("b", clean.path("messages").get(1).path("id").asString());
		assertEquals("1.0", clean.path("protocolVersion").asString());
		JsonNode legacy = mapper.readTree(codec.sanitizeInputForConsumer(input, true));
		assertFalse(legacy.has("protocolVersion"));
	}

	@Test
	void consumerSanitizationReplacesCallerVersionAndRejectsMalformedKnownVersion() {
		String input = "{\"threadId\":\"t\",\"runId\":\"r\",\"protocolVersion\":\"9.9\",\"messages\":[]}";
		assertEquals("1.0", mapper.readTree(codec.sanitizeInputForConsumer(input)).path("protocolVersion").asString());
		assertThrows(IllegalArgumentException.class, () -> codec.sanitizeInputForConsumer(
				"{\"threadId\":\"t\",\"runId\":\"r\",\"protocolVersion\":4,\"messages\":[]}"));
	}

	@Test
	void nestedUnknownFieldsAreStrippedWithReproducibleSafeSchemaPaths() {
		java.util.List<String> warnings = new java.util.ArrayList<>();
		String event = "{\"type\":\"MESSAGES_SNAPSHOT\",\"messages\":[{\"id\":\"m\",\"role\":\"user\",\"content\":\"ok\",\"vendorSecret\":\"credential\"}]}";
		JsonNode clean = codec.consumeEvent(event, warnings::add);
		assertFalse(clean.path("messages").get(0).has("vendorSecret"));
		assertEquals(java.util.List.of("移除未知 property；形狀：event.messages[0].<unknown-property>；原因：此物件在 1.0 schema 中封閉。"), warnings);
		java.util.List<String> repeated = new java.util.ArrayList<>();
		codec.consumeEvent(event, repeated::add);
		assertEquals(warnings, repeated);
		assertFalse(warnings.getFirst().contains("vendorSecret"));
		assertFalse(warnings.getFirst().contains("credential"));
	}

	@Test
	void unknownJsonPatchMembersSurviveBecausePatchOperationsAreOpen() {
		JsonNode event = codec.consumeEvent("{\"type\":\"STATE_DELTA\",\"delta\":[{\"op\":\"remove\",\"path\":\"/x\",\"value\":{\"extension\":true}}]}",
				message -> { throw new AssertionError(message); });
		assertEquals(true, event.path("delta").get(0).path("value").path("extension").booleanValue());
	}

	@Test
	void warningDoesNotIncludeUnknownContent() {
		Logger logger = (Logger) LoggerFactory.getLogger(AguiWireCodec.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);
		try {
			codec.consumeEvent("{\"type\":\"FUTURE_EVENT\",\"secret\":\"never-log-this\"}");
			codec.consumeEvent("{\"type\":\"TEXT_MESSAGE_CONTENT\",\"messageId\":\"m\",\"delta\":\"x\",\"password\":\"never-log-key\"}");
		}
		finally {
			logger.detachAppender(appender);
			appender.stop();
		}
		String messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).reduce("", (a, b) -> a + "\n" + b);
		assertTrue(messages.contains("未知"));
		assertFalse(messages.contains("never-log-this"));
		assertFalse(messages.contains("FUTURE_EVENT"));
		assertFalse(messages.contains("never-log-key"));
		assertFalse(messages.contains("password"));
	}
}
