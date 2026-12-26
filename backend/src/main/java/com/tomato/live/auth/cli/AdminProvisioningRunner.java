package com.tomato.live.auth.cli;

import com.tomato.live.actor.service.ActorProvisioningService;
import com.tomato.live.actor.service.ActorProvisioningService.ProvisionedActor;
import com.tomato.live.auth.service.JwtTokenService;
import com.tomato.live.auth.service.JwtTokenService.IssuedToken;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Operator-only CLI runner activated exclusively with profile 'admin-provision'.
 * Never runs during normal web server startup and never exposes an HTTP endpoint.
 *
 * Example:
 *   java -Dspring.main.web-application-type=none -jar app.jar \
 *     --spring.profiles.active=admin-provision \
 *     --admin.display-name=Operator-Admin \
 *     --admin.token-ttl-seconds=3600
 */
@Component
@Profile("admin-provision")
public class AdminProvisioningRunner implements CommandLineRunner {

    private final ActorProvisioningService actorProvisioningService;
    private final JwtTokenService jwtTokenService;
    private final String displayName;
    private final long ttlSeconds;

    public AdminProvisioningRunner(
            ActorProvisioningService actorProvisioningService,
            JwtTokenService jwtTokenService,
            @Value("${admin.display-name:Operator-Admin}") String displayName,
            @Value("${admin.token-ttl-seconds:3600}") long ttlSeconds
    ) {
        this.actorProvisioningService = actorProvisioningService;
        this.jwtTokenService = jwtTokenService;
        this.displayName = displayName;
        this.ttlSeconds = ttlSeconds;
    }

    @Override
    public void run(String... args) {
        if (ttlSeconds <= 0 || ttlSeconds > 86400L) {
            throw new IllegalArgumentException("admin.token-ttl-seconds must be between 1 and 86400");
        }
        ProvisionedActor admin = actorProvisioningService.createAdmin(displayName);
        IssuedToken issued = jwtTokenService.issueToken(admin.id(), admin.role(), ttlSeconds);
        System.out.println("admin_id=" + admin.id());
        System.out.println("role=" + admin.role().name());
        System.out.println("expires_at=" + issued.expiresAt());
        System.out.println("token=" + issued.token());
    }
}
