package com.tomato.tomato_backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class TomatoBackendApplication {

	public static void main(String[] args) {
		SpringApplication.run(TomatoBackendApplication.class, args);
	}

}
