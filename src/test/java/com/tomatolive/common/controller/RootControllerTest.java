package com.tomatolive.common.controller;

import com.tomatolive.auth.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(RootController.class)
@Import(SecurityConfig.class)
@TestPropertySource(properties = "app.jwt.secret=test-secret-key-at-least-32-bytes-long-1234")
class RootControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void rootIsPublicAndReturnsServiceStatus() throws Exception {
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.service").value("Tomato Live"))
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.docs").value("/docs"))
                .andExpect(jsonPath("$.openapi").value("/v3/api-docs"));
    }
}
