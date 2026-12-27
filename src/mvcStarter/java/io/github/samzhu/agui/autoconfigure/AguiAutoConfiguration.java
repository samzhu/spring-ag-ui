package io.github.samzhu.agui.autoconfigure;

import io.github.samzhu.agui.core.AguiJsonCodec;
import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.mvc.AguiSseController;
import io.github.samzhu.agui.wire.AguiWireCodec;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

/** 註冊 servlet MVC SSE endpoint 與可選的 Spring AI producer。 */
@AutoConfiguration
@ConditionalOnClass(name = "org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(AguiSseProperties.class)
public class AguiAutoConfiguration {
	/** 建立 Boot auto-configuration。 */
	public AguiAutoConfiguration() { }

	@Configuration(proxyBeanMethods = false)
	@ConditionalOnClass(name = "org.springframework.ai.chat.client.ChatClient")
	static class SpringAiConfiguration {
		@Bean
		@ConditionalOnBean(type = "org.springframework.ai.chat.client.ChatClient")
		@ConditionalOnMissingBean(RunProducer.class)
		RunProducer chatClientRunProducer(org.springframework.ai.chat.client.ChatClient chatClient) {
			return new io.github.samzhu.agui.springai.ChatClientRunProducer(chatClient);
		}
	}

	@Bean
	@ConditionalOnMissingBean
	AguiJsonCodec aguiJsonCodec() {
		return new AguiJsonCodec();
	}

	@Bean
	@ConditionalOnMissingBean
	AguiWireCodec aguiWireCodec() { return new AguiWireCodec(); }

	@Bean
	@ConditionalOnBean(RunProducer.class)
	@ConditionalOnMissingBean(AguiSseController.class)
	AguiSseController aguiSseController(RunProducer producer, AguiJsonCodec codec, AguiWireCodec wireCodec,
			AguiSseProperties properties, ObjectProvider<io.micrometer.observation.ObservationRegistry> observationRegistry) {
		return new AguiSseController(producer, codec, wireCodec, properties.getHeartbeatInterval(), properties.getTimeout(),
				java.util.Optional.ofNullable(observationRegistry.getIfUnique())
						.orElse(io.micrometer.observation.ObservationRegistry.NOOP));
	}
}
