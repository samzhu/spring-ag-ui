package io.github.samzhu.agui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.samzhu.agui.autoconfigure.AguiAutoConfiguration;
import io.github.samzhu.agui.core.RunProducer;
import io.github.samzhu.agui.springai.ChatClientRunProducer;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import io.micrometer.observation.ObservationRegistry;

class AguiAutoConfigurationTests {

	private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(AguiAutoConfiguration.class));
	private final ApplicationContextRunner nonWebRunner = new ApplicationContextRunner()
			.withConfiguration(AutoConfigurations.of(AguiAutoConfiguration.class));

	@Test
	void doesNotLoadOutsideAServletWebApplication() {
		nonWebRunner.withUserConfiguration(CustomProducerConfiguration.class).run(context -> {
			assertThat(context).doesNotHaveBean(io.github.samzhu.agui.mvc.AguiSseController.class);
		});
	}

	@Test
	void doesNotCreateAnEndpointWithoutAnApplicationProducer() {
		runner.run(context -> {
			assertThat(context).doesNotHaveBean(RunProducer.class);
			assertThat(context).doesNotHaveBean(io.github.samzhu.agui.mvc.AguiSseController.class);
		});
	}

	@Test
	void createsAnEndpointForAnApplicationProducer() {
		runner.withUserConfiguration(CustomProducerConfiguration.class).run(context -> {
			assertThat(context).hasSingleBean(io.github.samzhu.agui.mvc.AguiSseController.class);
		});
	}

	@Test
	void applicationProducerOverridesTheDefault() {
		runner.withUserConfiguration(CustomProducerConfiguration.class).run(context -> {
			assertThat(context).hasSingleBean(RunProducer.class);
			assertThat(context.getBean(RunProducer.class)).isSameAs(CustomProducerConfiguration.producer);
		});
	}

	@Test
	void remainsUsableWhenSpringAiIsAbsent() {
		runner.withClassLoader(new FilteredClassLoader("org.springframework.ai"))
			.withUserConfiguration(CustomProducerConfiguration.class)
			.run(context -> assertThat(context).hasSingleBean(io.github.samzhu.agui.mvc.AguiSseController.class));
	}

	@Test
	void doesNotLoadWithoutTheMvcStreamingReturnType() {
		runner.withClassLoader(new FilteredClassLoader("org.springframework.web.servlet.mvc.method.annotation"))
			.withUserConfiguration(CustomProducerConfiguration.class)
			.run(context -> assertThat(context).doesNotHaveBean(io.github.samzhu.agui.mvc.AguiSseController.class));
	}

	@Test
	void applicationProducerOverridesChatClientIntegration() {
		runner.withUserConfiguration(CustomProducerAndChatClientConfiguration.class).run(context -> {
			assertThat(context).hasSingleBean(RunProducer.class);
			assertThat(context.getBean(RunProducer.class)).isSameAs(CustomProducerConfiguration.producer);
		});
	}

	@Test
	void usesChatClientWhenTheApplicationProvidesOne() {
		runner.withUserConfiguration(ChatClientConfiguration.class).run(context -> {
			assertThat(context.getBean(RunProducer.class)).isInstanceOf(ChatClientRunProducer.class);
		});
	}

	@Test
	void toleratesMultipleObservationRegistriesWithoutAPrimary() {
		runner.withUserConfiguration(CustomProducerConfiguration.class, MultipleObservationRegistries.class).run(context -> {
			assertThat(context).hasSingleBean(io.github.samzhu.agui.mvc.AguiSseController.class);
		});
	}

	@Test
	void rejectsNonPositiveHeartbeatConfiguration() {
		runner.withPropertyValues("agui.sse.heartbeat-interval=0s")
			.withUserConfiguration(CustomProducerConfiguration.class)
			.run(context -> assertThat(context).hasFailed());
	}

	@Configuration(proxyBeanMethods = false)
	static class CustomProducerConfiguration {
		static final RunProducer producer = mock(RunProducer.class);
		@Bean RunProducer runProducer() { return producer; }
	}

	@Configuration(proxyBeanMethods = false)
	static class CustomProducerAndChatClientConfiguration {
		@Bean RunProducer runProducer() { return CustomProducerConfiguration.producer; }
		@Bean ChatClient chatClient() { return mock(ChatClient.class); }
	}

	@Configuration(proxyBeanMethods = false)
	static class ChatClientConfiguration {
		@Bean ChatClient chatClient() { return mock(ChatClient.class); }
	}

	@Configuration(proxyBeanMethods = false)
	static class MultipleObservationRegistries {
		@Bean ObservationRegistry firstObservationRegistry() { return ObservationRegistry.create(); }
		@Bean ObservationRegistry secondObservationRegistry() { return ObservationRegistry.create(); }
	}
}
