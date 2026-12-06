package com.alvestx;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class AlvestXApplication {
    public static void main(String[] args) {
        SpringApplication.run(AlvestXApplication.class, args);
    }
}
