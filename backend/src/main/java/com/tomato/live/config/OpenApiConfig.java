package com.tomato.live.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    @Bean
    public OpenAPI tomatoLiveOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("Tomato Live API")
                        .version("0.2.0")
                        .description("Food delivery dispatch and live tracking backend. Phase 03: HS256 JWT authentication, role authorization, and flag-gated POST /api/eval/actors. Use POST /api/eval/actors to mint disposable tokens, click Authorize, and test GET /api/auth/me."))
                .components(new Components()
                        .addSecuritySchemes("bearerAuth", new SecurityScheme()
                                .type(SecurityScheme.Type.HTTP)
                                .scheme("bearer")
                                .bearerFormat("JWT")
                                .description("HS256 bearer JWT issued via POST /api/eval/actors (CUSTOMER, RESTAURANT, RIDER) or operator CLI (ADMIN).")));
    }
}
