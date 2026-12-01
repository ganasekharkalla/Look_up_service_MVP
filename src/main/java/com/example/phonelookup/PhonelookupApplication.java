package com.example.phonelookup;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class PhonelookupApplication {

    private static final Logger log = LoggerFactory.getLogger(PhonelookupApplication.class);

    public static void main(String[] args) {
        SpringApplication.run(PhonelookupApplication.class, args);
        log.info("phonelookup version {} (see README.md)", AppVersion.CURRENT);
    }
}
