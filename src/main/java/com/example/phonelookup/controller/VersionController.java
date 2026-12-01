package com.example.phonelookup.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.phonelookup.AppVersion;

@RestController
@RequestMapping("/api/v1")
public class VersionController {

    @GetMapping("/version")
    public Map<String, String> version() {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("version", AppVersion.CURRENT);
        body.put("documentation", "README.md");
        return body;
    }
}
