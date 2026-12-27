package io.github.samzhu.agui.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ProtocolVersionTests {
	@Test
	void comparesComponentsNumericallyWithoutIntegerOverflow() {
		ProtocolVersion newerMinor = ProtocolVersion.parse("1.10").orElseThrow();
		ProtocolVersion oldMinor = ProtocolVersion.parse("1.9").orElseThrow();
		ProtocolVersion huge = ProtocolVersion.parse("1.999999999999999999999999999999999999999999999999999999999999").orElseThrow();
		assertTrue(newerMinor.compareTo(oldMinor) > 0);
		assertTrue(huge.compareTo(newerMinor) > 0);
		assertEquals("999999999999999999999999999999999999999999999999999999999999",
				ProtocolVersion.parse(huge.major() + "." + huge.minor()).orElseThrow().minor().toString());
	}

	@Test
	void malformedVersionsRemainUninterpreted() {
		assertTrue(ProtocolVersion.parse("future-version").isEmpty());
		assertTrue(ProtocolVersion.parse(null).isEmpty());
	}
}
