package com.tomatolive.common.controller;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class RootController {

    @GetMapping("/")
    public Map<String, String> serviceStatus() {
        return Map.of(
                "service", "Tomato Live",
                "status", "UP",
                "docs", "/docs",
                "openapi", "/v3/api-docs"
        );
    }
}
