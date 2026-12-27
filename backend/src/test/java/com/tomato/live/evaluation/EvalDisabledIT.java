package com.tomato.live.evaluation;

import com.tomato.live.SharedContainers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"tomato.eval.enabled=false"})
@AutoConfigureMockMvc
class EvalDisabledIT {

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        SharedContainers.registerProperties(registry);
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanActors() {
        SharedContainers.resetDatabase(jdbcTemplate);
    }

    @Test
    void returns404JsonEnvelopeAndInsertsNothingWhenDisabled() throws Exception {
        String payload = """
                {
                  "riders": 2,
                  "restaurants": 1,
                  "customers": 1,
                  "near": {"lat": 16.5062, "lng": 80.6480},
                  "rider_capacity": 2
                }
                """;

        mockMvc.perform(post("/api/eval/actors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.error.message").isNotEmpty())
                .andExpect(jsonPath("$.error.request_id").isNotEmpty());

        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM actors", Integer.class);
        assertThat(count).isZero();
    }
}
