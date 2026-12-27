package com.tomato.tomato_live_backend;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class TomatoLiveBackendApplication {
	public static void main(String[] args) {
		SpringApplication.run(TomatoLiveBackendApplication.class, args);
	}
}