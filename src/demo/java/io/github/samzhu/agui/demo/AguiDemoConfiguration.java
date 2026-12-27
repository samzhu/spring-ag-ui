package io.github.samzhu.agui.demo;

import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.core.TextRunProducer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

@Configuration(proxyBeanMethods = false)
public class AguiDemoConfiguration {

	@Bean
	TextRunProducer demoTextRunProducer() {
		return new TextRunProducer(input -> "AG-UI run " + input.runId() + " 已完成。");
	}

	@Bean
	@Primary
	RunProducer demoRunProducer(TextRunProducer demoTextRunProducer) {
		return new DemoRunProducer(demoTextRunProducer);
	}
}
