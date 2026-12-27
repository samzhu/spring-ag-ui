package io.github.samzhu.agui.wire;

import io.github.samzhu.agui.core.RunAgentInput;
import java.io.InputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 使用隨 MVC starter 發佈的 AG-UI 1.0 schema 解析 wire JSON。 */
public final class AguiWireCodec {

	private static final Logger LOGGER = LoggerFactory.getLogger(AguiWireCodec.class);

	private static final ObjectMapper MAPPER = JsonMapper.builder()
			.enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
			.enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
			.build();
	private final JsonNode schema;

	/** 載入 MVC starter 內的 AG-UI 1.0 schema。 */
	public AguiWireCodec() {
		try (InputStream source = AguiWireCodec.class.getResourceAsStream("/ag-ui/schema-1.0.json")) {
			if (source == null) throw new IllegalStateException("找不到 AG-UI 1.0 schema");
			schema = MAPPER.readTree(source);
		}
		catch (IOException | RuntimeException exception) { throw new IllegalStateException("無法讀取 AG-UI 1.0 schema", exception); }
	}

	/**
	 * 驗證並解碼 AG-UI run request。
	 *
	 * @param json RunAgentInput JSON
	 * @return 保留已知欄位的不可變輸入模型
	 * @throws IllegalArgumentException JSON 格式錯誤或不符合 schema 時
	 */
	public RunAgentInput decodeRunAgentInput(String json) {
		try {
			JsonNode value = MAPPER.readTree(json);
			JsonNode clean = project("RunAgentInput", value, "RunAgentInput", true);
			String threadId = clean.path("threadId").stringValue();
			String runId = clean.path("runId").stringValue();
			String version = clean.has("protocolVersion") ? clean.get("protocolVersion").stringValue() : null;
			List<RunAgentInput.Message> messages = new ArrayList<>();
			for (JsonNode message : clean.path("messages")) {
				Map<String, Object> fields = objectMap(message);
				messages.add(new RunAgentInput.Message(message.path("id").stringValue(),
						message.path("role").stringValue(), toValue(message.get("content")), fields));
			}
			return new RunAgentInput(threadId, runId, messages, version, objectMap(clean));
		}
		catch (RuntimeException exception) {
			throw new IllegalArgumentException("RunAgentInput 不符合 AG-UI 1.0 schema", exception);
		}
	}

	/**
	 * 驗證已知 event、移除未知欄位，並以 null 表示未知 event。
	 *
	 * @param json AG-UI event JSON
	 * @return 清理後的 event；未知 event 時為 null
	 * @throws IllegalArgumentException JSON 格式錯誤或已知 event 不符合 schema 時
	 */
	public JsonNode consumeEvent(String json) {
		return consumeEvent(json, LOGGER::warn);
	}

	/**
	 * 驗證 event 並以固定描述回報移除的未知資料，不包含 wire 值。
	 *
	 * @param json AG-UI event JSON
	 * @param warning 接收移除未知資料的固定描述
	 * @return 清理後的 event；未知 event 時為 null
	 * @throws IllegalArgumentException JSON 格式錯誤或已知 event 不符合 schema 時
	 */
	public JsonNode consumeEvent(String json, Consumer<String> warning) {
		java.util.Objects.requireNonNull(warning, "warning 不可為 null");
		try {
			JsonNode event = MAPPER.readTree(json);
			if (event == null || !event.isObject() || !event.has("type") || !event.get("type").isString()) {
				throw new IllegalArgumentException("event envelope 不合法");
			}
			String type = event.get("type").stringValue();
			if (!knownEvent(type)) {
				warning.accept("忽略未知 event type；形狀：event type；原因：consumer 不支援該 event。");
				return null;
			}
			return project("Event", event, "event", true, warning);
		}
		catch (RuntimeException exception) { throw new IllegalArgumentException("event JSON 不符合 AG-UI 1.0 schema", exception); }
	}

	/**
	 * 將 JSON event tree 編碼為 JSON 字串。
	 *
	 * @param event event tree
	 * @return JSON 字串
	 */
	public String encode(JsonNode event) { return MAPPER.writeValueAsString(event); }

	/**
	 * 應用程式送出 run request 前移除 activity messages，並宣告 protocolVersion 1.0。
	 *
	 * @param json RunAgentInput JSON
	 * @return 清理後的 RunAgentInput JSON
	 */
	public String sanitizeInputForConsumer(String json) {
		return sanitizeInputForConsumer(json, false);
	}

	/**
	 * 清理輸入並聲明 consumer 版本 1.0；已知舊 peer 時省略版本欄位。
	 *
	 * @param json RunAgentInput JSON
	 * @param peerPredatesProtocolVersion 是否省略 protocolVersion
	 * @return 清理後的 RunAgentInput JSON
	 */
	public String sanitizeInputForConsumer(String json, boolean peerPredatesProtocolVersion) {
		JsonNode input;
		try { input = MAPPER.readTree(json); }
		catch (RuntimeException exception) { throw new IllegalArgumentException("RunAgentInput JSON 無法解析", exception); }
		if (input == null || !input.isObject() || !input.path("messages").isArray()) throw invalid("RunAgentInput.messages");
		var clean = (tools.jackson.databind.node.ObjectNode) project("RunAgentInput", input, "RunAgentInput", true);
		var messages = MAPPER.createArrayNode();
		for (JsonNode message : clean.path("messages")) if (!message.path("role").asString().equals("activity")) messages.add(message);
		clean.set("messages", messages);
		if (peerPredatesProtocolVersion) clean.remove("protocolVersion");
		else clean.put("protocolVersion", "1.0");
		return MAPPER.writeValueAsString(clean);
	}

	boolean isKnownEvent(JsonNode event) {
		return event != null && event.isObject() && event.path("type").isString() && knownEvent(event.path("type").stringValue());
	}

	boolean isKnownEventProperty(JsonNode event, String property) {
		if (!isKnownEvent(event)) return false;
		JsonNode variant = eventVariant(event.path("type").stringValue());
		Map<String, JsonNode> properties = new LinkedHashMap<>();
		collectProperties(variant, properties);
		return properties.containsKey(property);
	}

	boolean isRemovalOnlyProjection(JsonNode source, JsonNode candidate) {
		if (source == null || candidate == null) return source == candidate;
		if (source.isObject() && candidate.isObject()) {
			for (var property : candidate.properties()) {
				if (!source.has(property.getKey()) || !isRemovalOnlyProjection(source.get(property.getKey()), property.getValue())) return false;
			}
			return true;
		}
		if (source.isArray() && candidate.isArray()) {
			if (source.size() != candidate.size()) return false;
			for (int index = 0; index < source.size(); index++) {
				if (!isRemovalOnlyProjection(source.get(index), candidate.get(index))) return false;
			}
			return true;
		}
		return source.equals(candidate);
	}

	private boolean knownEvent(String type) {
		return eventVariant(type) != null;
	}

	private JsonNode eventVariant(String type) {
		JsonNode definitions = schema.path("$defs");
		for (JsonNode variant : definitions.path("Event").path("oneOf")) {
			String ref = variant.path("$ref").stringValue();
			String name = ref.substring(ref.lastIndexOf('/') + 1);
			if (definitions.path(name).path("properties").path("type").path("const").asString().equals(type)) return definitions.path(name);
		}
		return null;
	}

	private JsonNode project(String name, JsonNode value, String path, boolean dropUnknownUnion) {
		return projectSchema(schema.path("$defs").path(name), value, path, dropUnknownUnion);
	}

	private JsonNode project(String name, JsonNode value, String path, boolean dropUnknownUnion, Consumer<String> warning) {
		return projectSchema(schema.path("$defs").path(name), value, path, dropUnknownUnion, warning);
	}

	private JsonNode projectSchema(JsonNode spec, JsonNode value, String path, boolean dropUnknownUnion) {
		return projectSchema(spec, value, path, dropUnknownUnion, LOGGER::warn);
	}

	private JsonNode projectSchema(JsonNode spec, JsonNode value, String path, boolean dropUnknownUnion, Consumer<String> warning) {
		if (spec.has("not") && matchesSchema(spec.path("not"), value)) throw invalid(path);
		if (spec.has("$ref")) {
			String ref = spec.path("$ref").stringValue();
			String definition = ref.substring(ref.lastIndexOf('/') + 1);
			return projectSchema(schema.path("$defs").path(definition), value, path, dropUnknownUnion, warning);
		}
		if (spec.has("oneOf")) {
			JsonNode selected = selectUnionMember(spec.path("oneOf"), value, path, dropUnknownUnion, warning);
			return selected == null ? null : projectSchema(selected, value, path, dropUnknownUnion, warning);
		}
		if (spec.has("anyOf")) {
			List<JsonNode> matches = new ArrayList<>();
			for (JsonNode variant : spec.path("anyOf")) if (matchesSchema(variant, value)) matches.add(variant);
			if (matches.isEmpty()) throw invalid(path);
			return projectSchema(matches.getFirst(), value, path, dropUnknownUnion, warning);
		}
		if (spec.has("allOf")) {
			for (JsonNode variant : spec.path("allOf")) projectSchema(variant, value, path, dropUnknownUnion, ignored -> { });
		}
		if (spec.has("type") && !matchesType(spec.path("type").stringValue(), value)) throw invalid(path);
		if (spec.has("const") && !spec.path("const").equals(value)) throw invalid(path);
		if (value.isNumber()) {
			if (spec.has("minimum") && value.doubleValue() < spec.path("minimum").doubleValue()) throw invalid(path);
			if (spec.has("maximum") && value.doubleValue() > spec.path("maximum").doubleValue()) throw invalid(path);
		}
		if (value.isString() && spec.has("pattern") && !value.stringValue().matches(spec.path("pattern").stringValue())) throw invalid(path);
		if (spec.has("enum")) {
			boolean found = false;
			for (JsonNode entry : spec.path("enum")) found |= entry.equals(value);
			if (!found) {
				if (dropUnknownUnion && value.isString()
						&& spec.path("enum").values().stream().allMatch(JsonNode::isString)) {
					warning.accept("移除未知 enum 值；形狀：" + path + "；原因：字串值不屬於 consumer 支援的 1.0 closed set。");
					return null;
				}
				throw invalid(path);
			}
		}
		if (value.isArray() && spec.has("items")) return projectArray(spec, value, path, dropUnknownUnion, warning);
		if (value.isObject()) return projectObject(spec, value, path, dropUnknownUnion, warning);
		return value.deepCopy();
	}

	private JsonNode projectArray(JsonNode spec, JsonNode value, String path, boolean dropUnknownUnion,
			Consumer<String> warning) {
		if (spec.has("minItems") && value.size() < spec.path("minItems").intValue()) throw invalid(path);
		var result = MAPPER.createArrayNode();
		int index = 0;
		for (JsonNode item : value) {
			String itemPath = path + "[" + index++ + "]";
			JsonNode projected = projectSchema(spec.path("items"), item, itemPath, dropUnknownUnion, warning);
			if (projected != null) result.add(projected);
		}
		return result;
	}

	private JsonNode projectObject(JsonNode spec, JsonNode value, String path, boolean dropUnknownUnion,
			Consumer<String> warning) {
		if (!spec.has("type") && !spec.has("properties") && !spec.has("allOf") && !spec.has("additionalProperties")) {
			return value.deepCopy();
		}
		Map<String, JsonNode> properties = new LinkedHashMap<>();
		collectProperties(spec, properties);
		Set<String> requiredNames = new HashSet<>();
		for (JsonNode required : collectRequired(spec)) {
			String name = required.stringValue();
			if (!value.has(name)) throw invalid(path + "." + name);
			requiredNames.add(name);
		}
		var result = MAPPER.createObjectNode();
		value.properties().forEach(entry -> {
			String name = entry.getKey();
			JsonNode propertySpec = properties.get(name);
			if (propertySpec != null) {
				JsonNode projected = projectSchema(propertySpec, entry.getValue(), path + "." + name, dropUnknownUnion, warning);
				if (projected != null) result.set(name, projected);
				return;
			}
			if (allowsAdditional(spec)) result.set(name, entry.getValue().deepCopy());
			else warning.accept("移除未知 property；形狀：" + path + ".<unknown-property>；原因：此物件在 1.0 schema 中封閉。");
		});
		for (String required : requiredNames) if (!result.has(required)) return null;
		return result;
	}

	private void collectProperties(JsonNode spec, Map<String, JsonNode> into) {
		if (spec.has("$ref")) {
			String ref = spec.path("$ref").stringValue();
			collectProperties(schema.path("$defs").path(ref.substring(ref.lastIndexOf('/') + 1)), into);
		}
		for (JsonNode child : spec.path("allOf")) collectProperties(child, into);
		if (spec.has("properties")) spec.path("properties").properties().forEach(e -> into.put(e.getKey(), e.getValue()));
	}

	private List<JsonNode> collectRequired(JsonNode spec) {
		List<JsonNode> required = new ArrayList<>();
		if (spec.has("$ref")) {
			String ref = spec.path("$ref").stringValue();
			required.addAll(collectRequired(schema.path("$defs").path(ref.substring(ref.lastIndexOf('/') + 1))));
		}
		if (spec.has("required")) spec.path("required").forEach(required::add);
		for (JsonNode child : spec.path("allOf")) required.addAll(collectRequired(child));
		return required;
	}

	private JsonNode selectUnionMember(JsonNode variants, JsonNode value, String path, boolean dropUnknownUnion, Consumer<String> warning) {
		Map<String, Map<JsonNode, JsonNode>> constraints = new LinkedHashMap<>();
		for (JsonNode variant : variants) collectDiscriminators(variant, variant, constraints, new HashSet<>());
		for (var constraint : constraints.entrySet()) {
			String property = constraint.getKey();
			if (!value.isObject() || !value.has(property)) continue;
			JsonNode actual = value.get(property);
			JsonNode matching = constraint.getValue().get(actual);
			if (matching != null) return matching;
			boolean stringDiscriminator = constraint.getValue().keySet().stream().anyMatch(JsonNode::isString);
			if (stringDiscriminator && !actual.isString()) throw invalid(path + "." + property);
			if (dropUnknownUnion && stringDiscriminator) {
				warning.accept("忽略未知 union member；形狀：" + path + "；原因：member 不屬於 consumer 支援的 1.0 union。");
				return null;
			}
		}
		List<JsonNode> sameType = new ArrayList<>();
		for (JsonNode variant : variants) {
			JsonNode type = resolved(variant).path("type");
			if (type.isString() && matchesType(type.stringValue(), value)) sameType.add(variant);
		}
		if (sameType.size() == 1) return sameType.getFirst();
		throw invalid(path);
	}

	private void collectDiscriminators(JsonNode spec, JsonNode variant, Map<String, Map<JsonNode, JsonNode>> into, Set<String> seen) {
		if (spec.has("$ref")) {
			JsonNode target = resolved(spec);
			String ref = spec.path("$ref").stringValue();
			if (!seen.add(ref)) return;
			collectDiscriminators(target, variant, into, seen);
		}
		for (var property : spec.path("properties").properties()) {
			JsonNode constraint = property.getValue();
			if (constraint.has("const")) into.computeIfAbsent(property.getKey(), ignored -> new LinkedHashMap<>()).put(constraint.path("const"), variant);
		}
		for (JsonNode child : spec.path("allOf")) collectDiscriminators(child, variant, into, seen);
	}

	private JsonNode resolved(JsonNode spec) {
		if (!spec.has("$ref")) return spec;
		String ref = spec.path("$ref").stringValue();
		return schema.path("$defs").path(ref.substring(ref.lastIndexOf('/') + 1));
	}

	private boolean matchesSchema(JsonNode spec, JsonNode value) {
		if (spec.has("$ref")) return matchesSchema(resolved(spec), value);
		if (spec.has("type") && !matchesType(spec.path("type").stringValue(), value)) return false;
		if (spec.has("const") && !spec.path("const").equals(value)) return false;
		if (spec.has("enum") && spec.path("enum").valueStream().noneMatch(value::equals)) return false;
		if (spec.has("not") && matchesSchema(spec.path("not"), value)) return false;
		if (spec.has("allOf")) for (JsonNode child : spec.path("allOf")) if (!matchesSchema(child, value)) return false;
		if (spec.has("anyOf") && spec.path("anyOf").valueStream().noneMatch(child -> matchesSchema(child, value))) return false;
		if (spec.has("oneOf") && spec.path("oneOf").valueStream().filter(child -> matchesSchema(child, value)).count() != 1) return false;
		if (spec.has("required") && value.isObject()) for (JsonNode name : spec.path("required")) if (!value.has(name.stringValue())) return false;
		if (value.isArray() && spec.has("minItems") && value.size() < spec.path("minItems").intValue()) return false;
		if (value.isObject() && spec.has("properties")) for (var property : spec.path("properties").properties()) {
			if (value.has(property.getKey()) && !matchesSchema(property.getValue(), value.get(property.getKey()))) return false;
		}
		return true;
	}

	private boolean allowsAdditional(JsonNode spec) {
		if (spec.has("additionalProperties")) return spec.path("additionalProperties").asBoolean();
		return !spec.has("unevaluatedProperties") || spec.path("unevaluatedProperties").asBoolean();
	}

	private boolean matchesType(String type, JsonNode value) {
		return switch (type) {
			case "object" -> value.isObject(); case "array" -> value.isArray(); case "string" -> value.isString();
			case "integer" -> value.isIntegralNumber(); case "number" -> value.isNumber();
			case "boolean" -> value.isBoolean(); case "null" -> value.isNull(); default -> true;
		};
	}

	private IllegalArgumentException invalid(String path) { return new IllegalArgumentException("schema violation at " + path); }

	private Map<String, Object> objectMap(JsonNode object) {
		Map<String, Object> result = new LinkedHashMap<>();
		object.properties().forEach(entry -> result.put(entry.getKey(), toValue(entry.getValue())));
		return java.util.Collections.unmodifiableMap(result);
	}

	private Object toValue(JsonNode node) {
		if (node == null || node.isNull()) return null;
		if (node.isString()) return node.stringValue();
		if (node.isBoolean()) return node.booleanValue();
		if (node.isNumber()) return node.numberValue();
		if (node.isArray()) {
			List<Object> values = new ArrayList<>();
			node.forEach(item -> values.add(toValue(item)));
			return java.util.Collections.unmodifiableList(values);
		}
		return objectMap(node);
	}
}
