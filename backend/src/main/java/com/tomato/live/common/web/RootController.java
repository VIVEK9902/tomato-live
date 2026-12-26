package com.tomato.live.common.web;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Service", description = "Service discovery metadata")
public class RootController {

    public record ServiceInfoResponse(
            String service,
            String status,
            String docs_url,
            String openapi_url,
            String health_url
    ) {
    }

    @GetMapping("/")
    @Operation(summary = "Service info", description = "Returns the service name and links to public API docs and health endpoints.")
    public ServiceInfoResponse serviceInfo() {
        return new ServiceInfoResponse(
                "tomato-live",
                "ok",
                "/docs",
                "/v3/api-docs",
                "/actuator/health"
        );
    }
}
