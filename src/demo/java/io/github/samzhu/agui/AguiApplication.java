package io.github.samzhu.agui;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "io.github.samzhu.agui.demo")
public class AguiApplication {

	public static void main(String[] args) {
		SpringApplication.run(AguiApplication.class, args);
	}

}
