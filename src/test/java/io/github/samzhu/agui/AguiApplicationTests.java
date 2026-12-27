package io.github.samzhu.agui;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.demo.DemoRunProducer;
import io.github.samzhu.agui.core.TextRunProducer;
import io.github.samzhu.agui.mvc.AguiSseController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;

@SpringBootTest
@ContextConfiguration(classes = AguiApplication.class)
class AguiApplicationTests {

	@Autowired
	private RunProducer runProducer;

	@Autowired
	private TextRunProducer defaultProducer;

	@Autowired
	private AguiSseController controller;

	@Test
	void contextLoads() {
		assertInstanceOf(DemoRunProducer.class, runProducer);
		assertInstanceOf(TextRunProducer.class, defaultProducer);
		assertSame(defaultProducer, ((DemoRunProducer) runProducer).defaultProducer());
		assertNotNull(controller);
	}
}
