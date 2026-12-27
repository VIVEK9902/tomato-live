package com.tomato.live.support.controller;

import com.tomato.live.common.error.ApiErrorResponse;
import com.tomato.live.support.dto.AdminDelaysResponse;
import com.tomato.live.support.service.AdminDelayService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/admin")
@SecurityRequirement(name = "bearerAuth")
@Tag(name = "Admin Operations", description = "Deterministic operational analytics (zero AI calls)")
public class AdminDelayController {

    private final AdminDelayService adminDelayService;

    public AdminDelayController(AdminDelayService adminDelayService) {
        this.adminDelayService = adminDelayService;
    }

    @GetMapping(value = "/delays", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(
            summary = "Summarize operational order delays",
            description = "ADMIN-only endpoint. Classifies active orders deterministically using 1 bounded SQL query and 1 pipelined Redis presence lookup (zero AI calls). `summary` and `by_reason` cover the full bounded scan window (`summary_truncated=true` if exceeded), never just a single page."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "Delay summary and paginated orders",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = AdminDelaysResponse.class))),
            @ApiResponse(responseCode = "400", description = "Invalid filter or pagination parameter",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "Authentication required",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "ADMIN role required",
                    content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiErrorResponse.class)))
    })
    public AdminDelaysResponse getDelays(
            @RequestParam(value = "reason", required = false) String reason,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "is_delayed", required = false) Boolean isDelayed,
            @RequestParam(value = "page", defaultValue = "0") int page,
            @RequestParam(value = "size", defaultValue = "20") int size
    ) {
        return adminDelayService.getDelaySummary(reason, status, isDelayed, page, size);
    }
}
