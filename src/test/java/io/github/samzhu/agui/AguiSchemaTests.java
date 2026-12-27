package io.github.samzhu.agui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import io.github.samzhu.agui.core.AguiEvent;
import io.github.samzhu.agui.core.AguiJsonCodec;
import io.github.samzhu.agui.core.RunAgentInput;
import io.github.samzhu.agui.core.RunStarted;
import io.github.samzhu.agui.core.RunError;
import io.github.samzhu.agui.core.RunFinished;
import io.github.samzhu.agui.core.CancelledOutcome;
import io.github.samzhu.agui.core.TextRunProducer;
import io.github.samzhu.agui.wire.AguiWireCodec;
import java.io.InputStream;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;

class AguiSchemaTests {
	private final ObjectMapper mapper = new ObjectMapper();

	@Test
	void everyEventUnionFixtureValidatesAndIsAcceptedByTheConsumer() throws Exception {
		Schema schema;
		try (InputStream source = getClass().getResourceAsStream("/ag-ui/schema-1.0.json")) {
			schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(source);
		}
		JsonNode root;
		try (InputStream source = getClass().getResourceAsStream("/ag-ui/schema-1.0.json")) { root = mapper.readTree(source); }
		AguiWireCodec consumer = new AguiWireCodec();
		List<JsonNode> fixtures = new ArrayList<>();
		for (JsonNode member : root.path("$defs").path("Event").path("oneOf")) {
			String name = member.path("$ref").asText().substring("#/$defs/".length());
			ObjectNode fixture = (ObjectNode) sample(root, root.path("$defs").path(name), new java.util.HashSet<>());
			fixture.put("timestamp", 42);
			fixture.set("metadata", mapper.readTree("{\"nullable\":null,\"nested\":[true,{\"n\":1}]}"));
			fixtures.add(fixture);
			assertTrue(schema.validate(fixture).isEmpty(), name + " fixture should follow the checked-in official schema");
			tools.jackson.databind.JsonNode consumedWire = consumer.consumeEvent(mapper.writeValueAsString(fixture));
			assertNotNull(consumedWire, name + " should survive consumer enforcement");
			JsonNode consumed = mapper.readTree(consumer.encode(consumedWire));
			assertTrue(schema.validate(consumed).isEmpty(), name + " consumer output should remain valid under the checked-in official schema");
			assertTrue(fixture.equals(consumed), name + " consumer should retain every known fixture field");
			ObjectNode wrongDiscriminator = fixture.deepCopy();
			wrongDiscriminator.put("type", 9);
			assertFalse(schema.validate(wrongDiscriminator).isEmpty(), name + " mutated known discriminator should fail the oracle");
			org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
					() -> consumer.consumeEvent(mapper.writeValueAsString(wrongDiscriminator)), name + " mutated known discriminator should fail enforcement");
		}
		assertTrue(fixtures.size() == 31);
		List<AguiEvent> producerEvents = new ArrayList<>();
		new TextRunProducer(input -> "hello").run(new RunAgentInput("thread-1", "run-1", List.of(), null))
				.subscribe(new Flow.Subscriber<>() {
					@Override public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
					@Override public void onNext(AguiEvent event) { producerEvents.add(event); }
					@Override public void onError(Throwable error) { throw new AssertionError(error); }
					@Override public void onComplete() { }
				});
		producerEvents.add(new RunStarted("thread-1", "run-error", "1.0"));
		producerEvents.add(new RunError("執行失敗", "PRODUCER_ERROR"));
		producerEvents.add(new RunFinished("thread-1", "run-cancelled", new CancelledOutcome()));
		AguiJsonCodec encoder = new AguiJsonCodec();
		for (AguiEvent event : producerEvents) assertFalse(schema.validate(mapper.readTree(encoder.encode(event))).size() > 0, event.type());
	}

	@Test
	void schemaKeywordsUsedByTheFrozenSchemaHaveExplicitConsumerSupport() throws Exception {
		JsonNode root;
		try (InputStream source = getClass().getResourceAsStream("/ag-ui/schema-1.0.json")) { root = mapper.readTree(source); }
		java.util.Set<String> used = new java.util.HashSet<>();
		collectSchemaKeywords(root, used);
		assertTrue(used.containsAll(java.util.Set.of("$ref", "type", "properties", "required", "const", "enum", "oneOf", "allOf", "not", "items", "minItems", "minimum", "maximum", "pattern", "additionalProperties", "unevaluatedProperties")));
		assertFalse(used.contains("anyOf"), "the frozen schema currently has no anyOf keyword");
		assertTrue(java.util.Set.of("$ref", "type", "properties", "required", "const", "enum", "oneOf", "allOf", "not", "items", "minItems", "minimum", "maximum", "pattern", "additionalProperties", "unevaluatedProperties").containsAll(used),
				"every validation keyword used by the frozen schema must have consumer semantics: " + used);
	}

	@Test
	void multimodalRunInputFixtureValidatesAgainstTheOfficialInputDefinition() throws Exception {
		JsonNode root;
		try (InputStream source = getClass().getResourceAsStream("/ag-ui/schema-1.0.json")) { root = mapper.readTree(source); }
		ObjectNode inputSchema = mapper.createObjectNode();
		inputSchema.set("$schema", root.path("$schema").deepCopy());
		inputSchema.set("$id", root.path("$id").deepCopy());
		inputSchema.put("$ref", "#/$defs/RunAgentInput");
		inputSchema.set("$defs", root.path("$defs").deepCopy());
		Schema schema = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
				.getSchema(new ByteArrayInputStream(mapper.writeValueAsBytes(inputSchema)));
		JsonNode input = mapper.readTree("""
			{"threadId":"t","runId":"r","protocolVersion":"1.0","parentRunId":"parent",
			 "messages":[{"id":"system","role":"system","content":"rules"},
			 {"id":"developer","role":"developer","content":"instructions"},
			 {"id":"assistant","role":"assistant","toolCalls":[]},
			 {"id":"user","role":"user","content":[{"type":"text","text":"hello"},
			  {"type":"image","source":{"type":"data","value":"aGVsbG8=","mimeType":"image/png"}},
			  {"type":"audio","source":{"type":"url","value":"audio"}},
			  {"type":"video","source":{"type":"file","value":"opaque","provider":"openai"}},
			  {"type":"document","source":{"type":"data","value":"ZmlsZQ==","mimeType":"application/pdf"}}]},
			 {"id":"tool","role":"tool","content":[{"type":"text","text":"result"}],"toolCallId":"call"},
			 {"id":"activity","role":"activity","activityType":"progress","content":{"step":1}},
			 {"id":"reasoning","role":"reasoning","content":"reason"}],
			 "tools":[{"name":"search","description":"lookup","parameters":{"type":"object"}}],
			 "context":[{"description":"ambient","value":"context"}],
			 "resume":[{"interruptId":"i","status":"resolved","payload":{"answer":null}}],
			 "state":{"null-is-data":null},"forwardedProps":[null,{"application":"data"}]}
			""");
		assertTrue(schema.validate(input).isEmpty());
		AguiWireCodec consumer = new AguiWireCodec();
		ObjectNode newerInput = input.deepCopy();
		newerInput.put("futureInputField", "must-be-stripped");
		ArrayNode userParts = (ArrayNode) newerInput.path("messages").get(3).path("content");
		userParts.add(mapper.readTree("{\"type\":\"future_part\",\"secret\":\"must-not-reach-app\"}"));
		((ArrayNode) newerInput.path("messages")).add(mapper.readTree("{\"id\":\"activity\",\"role\":\"activity\",\"activityType\":\"progress\",\"content\":{\"step\":1}}"));
		JsonNode sanitized = mapper.readTree(consumer.sanitizeInputForConsumer(mapper.writeValueAsString(newerInput)));
		assertTrue(schema.validate(sanitized).isEmpty(), "sanitized input should follow the checked-in official schema");
		assertFalse(sanitized.has("futureInputField"));
		assertTrue(sanitized.path("messages").size() == input.path("messages").size() - 1);
		assertTrue(sanitized.path("messages").get(3).path("content").size() == 5);
	}

	private JsonNode sample(JsonNode root, JsonNode spec, java.util.Set<String> resolving) {
		if (spec.has("$ref")) {
			String ref = spec.path("$ref").asText();
			if (ref.startsWith("#/$defs/")) {
				String name = ref.substring("#/$defs/".length());
				if (!resolving.add(name)) return mapper.nullNode();
				JsonNode result = sample(root, root.path("$defs").path(name), resolving);
				resolving.remove(name);
				return result;
			}
		}
		if (spec.has("const")) return spec.path("const").deepCopy();
		if (spec.has("enum")) return spec.path("enum").get(0).deepCopy();
		if (spec.has("oneOf")) return sample(root, spec.path("oneOf").get(0), resolving);
		if (spec.has("anyOf")) return sample(root, spec.path("anyOf").get(0), resolving);
		ObjectNode result = mapper.createObjectNode();
		for (JsonNode part : spec.path("allOf")) merge(result, sample(root, part, resolving));
		JsonNode properties = spec.path("properties");
		properties.properties().forEach(entry -> {
			if (entry.getValue().has("const")) result.set(entry.getKey(), entry.getValue().path("const").deepCopy());
		});
		for (JsonNode required : spec.path("required")) {
			String key = required.asText();
			if (!result.has(key)) result.set(key, sample(root, properties.path(key), resolving));
		}
		if (spec.path("type").asText().equals("object") || properties.size() > 0 || spec.has("allOf")) return result;
		return switch (spec.path("type").asText()) {
			case "array" -> mapper.createArrayNode(); case "string" -> mapper.getNodeFactory().textNode("x");
			case "integer", "number" -> mapper.getNodeFactory().numberNode(1); case "boolean" -> mapper.getNodeFactory().booleanNode(true);
			case "null" -> mapper.nullNode(); default -> mapper.getNodeFactory().textNode("x");
		};
	}

	private void merge(ObjectNode target, JsonNode value) { if (value.isObject()) value.properties().forEach(e -> target.set(e.getKey(), e.getValue())); }

	private void collectSchemaKeywords(JsonNode node, java.util.Set<String> into) {
		if (node.isArray()) { node.forEach(child -> collectSchemaKeywords(child, into)); return; }
		if (!node.isObject()) return;
		for (var field : node.properties()) {
			String name = field.getKey();
			if (java.util.Set.of("$schema", "$id", "$anchor", "$comment", "title", "description", "default", "examples", "deprecated", "readOnly", "writeOnly", "contentEncoding", "contentMediaType", "contentSchema").contains(name)) continue;
			if (name.equals("$defs")) { field.getValue().properties().forEach(child -> collectSchemaKeywords(child.getValue(), into)); continue; }
			into.add(name);
			if (name.equals("properties")) field.getValue().properties().forEach(child -> collectSchemaKeywords(child.getValue(), into));
			else if (java.util.Set.of("items", "oneOf", "anyOf", "allOf", "not", "additionalProperties", "unevaluatedProperties").contains(name)) collectSchemaKeywords(field.getValue(), into);
		}
	}
}
