package io.github.samzhu.agui.wire;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** 提供保留原始 wire 資料或輸出 AG-UI 1.0 轉譯結果的 helper。 */
public final class RunForwarder {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private final AguiWireCodec codec;

	/**
	 * 建立依 AG-UI 1.0 schema 驗證轉送資料的 helper。
	 *
	 * @param codec AG-UI wire codec
	 */
	public RunForwarder(AguiWireCodec codec) { this.codec = Objects.requireNonNull(codec, "codec 不可為 null"); }

	/**
	 * 深複製未翻譯事件，保留原 producer 的版本聲明與未知資料。
	 *
	 * @param events producer 的有序事件樹
	 * @return 防止呼叫端修改內部狀態的事件集合
	 */
	public ForwardedRun forwardUnchanged(List<JsonNode> events) {
		return new ForwardedRun(events);
	}

	/**
	 * 依序將 event 投影至 AG-UI 1.0 schema。Callback 只能刪除欄位或丟棄非 lifecycle event，不可新增或改寫值、陣列順序或 event type。
	 * 未知輸入 event 會被丟棄。malformed known input 在轉譯前失敗，不能由 translator 修補。
	 * Warning 只會列出固定的 event type、schema path 與原因，不含 wire 值或未知名稱。
	 * 呼叫端必須提供完整且已排序的 run。此 helper 不驗證跨事件 lifecycle 完整性，也不是 HTTP proxy。
	 *
	 * @param events producer 輸出的完整 event trees
	 * @param outputVersion 輸出 producer 版本；目前僅接受 1.0
	 * @param translator 對每筆輸入建立輸出；回傳 null 表示丟棄該 event
	 * @param warning 接收 loss warning
	 * @return 深複製且不可透過 accessor 污染的轉譯結果
	 */
	public ForwardedRun translate(List<JsonNode> events, String outputVersion,
			UnaryOperator<JsonNode> translator, Consumer<String> warning) {
		if (!"1.0".equals(outputVersion)) throw new IllegalArgumentException("目前只支援輸出 protocolVersion 1.0");
		Objects.requireNonNull(events, "events 不可為 null");
		Objects.requireNonNull(translator, "translator 不可為 null");
		Objects.requireNonNull(warning, "warning 不可為 null");
		List<JsonNode> output = new ArrayList<>();
		for (JsonNode source : events) {
			Objects.requireNonNull(source, "event 不可為 null");
			JsonNode sourceProjection = codec.consumeEvent(codec.encode(source), ignored -> { });
			if (source.path("type").isString() && source.path("type").stringValue().equals("RUN_FINISHED")
					&& source.has("outcome") && (sourceProjection == null || !sourceProjection.has("outcome"))) {
				throw new IllegalArgumentException("RUN_FINISHED outcome 無法安全降級");
			}
			if (sourceProjection == null) {
				warning.accept(lossShape(source) + "；原因：event 不屬於 consumer 支援的 AG-UI 1.0 schema，已丟棄。");
				continue;
			}
			JsonNode translated = translator.apply(source.deepCopy());
			String sourceType = source.path("type").asString();
			if (isLifecycleEvent(sourceType)) {
				if (translated == null) throw new IllegalArgumentException("translator 不可刪除 lifecycle event");
			}
			if (translated == null) {
				warning.accept(lossShape(source) + "；原因：translator 丟棄 event 及其內容。");
				continue;
			}
			translated = translated.deepCopy();
			if (!codec.isRemovalOnlyProjection(source, translated)) {
				throw new IllegalArgumentException("translator 只能移除 event 欄位，不可新增、改寫或重排資料");
			}
			if (translated.path("type").isString() && translated.path("type").stringValue().equals("RUN_STARTED")) {
				if (!translated.isObject()) throw new IllegalArgumentException("RUN_STARTED event 必須是 object");
				((tools.jackson.databind.node.ObjectNode) translated).put("protocolVersion", outputVersion);
			}
			JsonNode enforced = codec.consumeEvent(codec.encode(translated), ignored -> { });
			if (enforced == null) {
				warning.accept("event type（未知）及其內容；原因：輸出不是 consumer 支援的 AG-UI 1.0 event，已丟棄。");
				continue;
			}
			if (!codec.isRemovalOnlyProjection(withoutProtocolVersion(sourceProjection), withoutProtocolVersion(enforced))) {
				throw new IllegalArgumentException("1.0 schema enforcement 改寫 event 資料，無法安全降級");
			}
			if (sourceType.equals("RUN_FINISHED") && sourceProjection.has("outcome") && !enforced.has("outcome")) {
				throw new IllegalArgumentException("RUN_FINISHED outcome 無法安全降級");
			}
			for (String path : changedShapes(source, translated, enforced)) {
				warning.accept("event " + enforced.path("type").stringValue() + " " + path + "；原因：轉譯或 1.0 schema enforcement 移除或改變了資料。");
			}
			output.add(enforced);
		}
		return new ForwardedRun(output);
	}

	private boolean isLifecycleEvent(String type) {
		return type.equals("RUN_STARTED") || type.equals("RUN_FINISHED") || type.equals("RUN_ERROR");
	}

	private JsonNode withoutProtocolVersion(JsonNode event) {
		JsonNode copy = event.deepCopy();
		if (copy.isObject()) ((tools.jackson.databind.node.ObjectNode) copy).remove("protocolVersion");
		return copy;
	}

	private List<String> changedShapes(JsonNode source, JsonNode translated, JsonNode enforced) {
		TreeSet<String> paths = new TreeSet<>();
		collectTopLevelChanges(source, translated, paths);
		collectTopLevelChanges(translated, enforced, paths);
		return List.copyOf(paths);
	}

	private void collectTopLevelChanges(JsonNode before, JsonNode after, TreeSet<String> paths) {
		if (!before.isObject() || !after.isObject()) {
			if (!before.equals(after)) paths.add("event payload");
			return;
		}
		TreeSet<String> names = new TreeSet<>();
		before.propertyNames().forEach(names::add);
		after.propertyNames().forEach(names::add);
		for (String name : names) {
			if (name.equals("protocolVersion")) continue;
			JsonNode left = before.get(name);
			JsonNode right = after.get(name);
			if (Objects.equals(left, right)) continue;
			boolean schemaName = codec.isKnownEventProperty(before, name) || codec.isKnownEventProperty(after, name);
			paths.add(schemaName ? "$." + name + (left != null && right != null && !left.equals(right) ? ".<nested-content>" : "") : "$.<unknown-property>");
		}
	}

	private String lossShape(JsonNode source) {
		if (codec.isKnownEvent(source)) return "event " + source.path("type").stringValue() + " and its content";
		return "event type（未知）及其內容";
	}

	/** 轉送結果會在建立和讀取時複製 event tree。
	 *
	 * @param events 已排序的轉送 event tree
	 */
	public record ForwardedRun(List<JsonNode> events) {
		/** 深複製傳入事件，避免保留外部可變狀態。 */
		public ForwardedRun { events = copy(events); }
		/** 回傳 event tree 的深複本。
		 *
		 * @return 不會暴露內部狀態的事件清單
		 */
		@Override public List<JsonNode> events() { return copy(events); }
		private static List<JsonNode> copy(List<JsonNode> events) {
			Objects.requireNonNull(events, "events 不可為 null");
			return events.stream().map(event -> Objects.requireNonNull(event, "event 不可為 null").deepCopy()).toList();
		}
	}
}
