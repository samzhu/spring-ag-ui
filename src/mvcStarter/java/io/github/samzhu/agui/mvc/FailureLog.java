package io.github.samzhu.agui.mvc;

import java.io.IOException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.event.Level;

/** 將失敗縮減成固定欄位；絕不輸出 Throwable、訊息或任意類別名稱。 */
final class FailureLog {

	private FailureLog() { }

	static void write(Logger logger, String id, String phase, String outcome, Throwable failure,
			String secondaryPhase, long sentEvents, long durationMillis) {
		String suffix = secondaryPhase == null ? "" : " secondary_phase=" + secondaryPhase;
		Level level = outcome.equals("cancelled") || outcome.equals("client_disconnect") ? Level.DEBUG
				: outcome.equals("timeout") ? Level.WARN : Level.ERROR;
		logger.atLevel(level).log("AG-UI 串流失敗 id={} phase={} outcome={} exception={} cause={} source={} sent_events={} duration_ms={}{}",
				id, phase, outcome, safeType(failure), safeCause(failure), safeSource(failure),
					sentEvents, durationMillis, suffix);
	}

	private static String safeCause(Throwable failure) {
		if (failure == null) return "none";
		Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		Throwable current = failure;
		Throwable deepestCause = null;
		for (int depth = 0; depth < 8; depth++) {
			if (current == null) return deepestCause == null ? "none" : safeType(deepestCause);
			if (!visited.add(current)) return "unknown";
			try {
				current = current.getCause();
			} catch (RuntimeException ignored) {
				return "unknown";
			}
			if (depth == 0) deepestCause = current;
			else if (current != null) deepestCause = current;
		}
		return current == null ? (deepestCause == null ? "none" : safeType(deepestCause)) : "unknown";
	}

	private static String safeType(Throwable failure) {
		if (failure == null) return "none";
		Class<?> type = failure.getClass();
		if (type == IllegalStateException.class) return "IllegalStateException";
		if (type == IllegalArgumentException.class) return "IllegalArgumentException";
		if (type == NullPointerException.class) return "NullPointerException";
		if (type == IOException.class) return "IOException";
		if (type == TimeoutException.class) return "TimeoutException";
		if (type == RuntimeException.class) return "RuntimeException";
		if (type == Error.class) return "Error";
		return "unknown";
	}

	private static String safeSource(Throwable failure) {
		if (failure == null || safeType(failure).equals("unknown")) return "unknown";
		StackTraceElement[] frames;
		try {
			frames = failure.getStackTrace();
		} catch (RuntimeException ignored) {
			return "unknown";
		}
		if (frames == null) return "unknown";
		for (StackTraceElement frame : frames) {
			String name = frame.getClassName();
			String owner = name.equals(AguiSseController.class.getName()) ? "mvc"
					: name.equals("io.github.samzhu.agui.springai.ChatClientRunProducer") ? "springai" : null;
			String expectedFile = owner == null ? "" : owner.equals("mvc") ? "AguiSseController.java" : "ChatClientRunProducer.java";
			if (owner != null && expectedFile.equals(frame.getFileName()) && frame.getLineNumber() > 0
					&& frame.getLineNumber() < 2000 && trustedMethod(owner, frame.getMethodName())) {
				return owner + ":" + expectedFile + ":" + frame.getLineNumber();
			}
		}
		return "unknown";
	}

	private static boolean trustedMethod(String owner, String method) {
		return owner.equals("mvc")
				? Set.of("run", "stream", "streamObserved", "writeEvent", "write", "accept").contains(method)
				: Set.of("run", "subscribeWithDiagnostics").contains(method);
	}
}
