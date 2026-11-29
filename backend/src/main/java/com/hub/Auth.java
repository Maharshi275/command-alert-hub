package com.hub;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Stateless JWT auth with three roles: ADMIN (everything), OPERATOR (run commands), VIEWER (read-only). */
@Configuration
class SecurityConfig {
    @Value("${hub.jwt-secret}") private String secret;

    @Bean SecretKey jwtKey() { return new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"); }
    @Bean JwtDecoder jwtDecoder(SecretKey k) { return NimbusJwtDecoder.withSecretKey(k).build(); }
    @Bean JwtEncoder jwtEncoder(SecretKey k) { return new NimbusJwtEncoder(new ImmutableSecret<>(k)); }
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean SecurityFilterChain chain(HttpSecurity http, Repos.Users users) throws Exception {
        var resolver = new DefaultBearerTokenResolver();
        resolver.setAllowUriQueryParameter(true);              // EventSource cannot send headers
        // var authorities = new JwtGrantedAuthoritiesConverter();
        // authorities.setAuthoritiesClaimName("role");
        // authorities.setAuthorityPrefix("ROLE_");
        // var converter = new JwtAuthenticationConverter();
        // converter.setJwtGrantedAuthoritiesConverter(authorities);
        Converter<Jwt, AbstractAuthenticationToken> converter = jwt -> {
            var u = users.findByUsername(jwt.getSubject())
                    .orElseThrow(() -> new InvalidBearerTokenException("You were signed out because your account was removed."));
            if (!Objects.equals(u.sessionId, jwt.getClaimAsString("sid")))
                throw new InvalidBearerTokenException("You were signed out because your account was signed in on another device.");
            return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_" + u.role)), u.username);
        };

        http.csrf(c -> c.disable()).cors(Customizer.withDefaults())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a
                .requestMatchers("/agent", "/api/auth/login", "/api/ingest", "/error").permitAll()  // agent + ingest use device tokens
                .requestMatchers(HttpMethod.POST, "/api/devices/*/commands").hasAnyRole("ADMIN", "OPERATOR")
                .requestMatchers(HttpMethod.POST, "/api/devices").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/api/devices/*").hasRole("ADMIN")
                .requestMatchers(HttpMethod.DELETE, "/api/history").hasRole("ADMIN")
                .requestMatchers(HttpMethod.GET, "/api/catalog").authenticated()
                .requestMatchers("/api/catalog/**", "/api/devices/*/setup", "/api/devices/*/wake", "/api/devices/*/mac").hasRole("ADMIN")
                .requestMatchers("/api/users/**").hasRole("ADMIN")
                .anyRequest().authenticated())
            .oauth2ResourceServer(o -> o.bearerTokenResolver(resolver).jwt(j -> j.jwtAuthenticationConverter(converter)));
        return http.build();
    }
}

@RestController
@RequestMapping("/api")
public class Auth {
    public record Login(String username, String password) { }
    public record NewUser(String username, String password, String role) { }
    private static final Set<String> ROLES = Set.of("ADMIN", "OPERATOR", "VIEWER");

    private final Repos.Users users;
    private final PasswordEncoder encoder;
    private final JwtEncoder jwt;
    private final Hub hub;

    public Auth(Repos.Users users, PasswordEncoder encoder, JwtEncoder jwt, Hub hub) { this.users = users; this.encoder = encoder; this.jwt = jwt; this.hub = hub; }

    @PostMapping("/auth/login")
    public Map<String, String> login(@RequestBody Login b) {
        var u = users.findByUsername(b.username())
                .filter(x -> encoder.matches(b.password(), x.passwordHash))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Wrong username or password"));
        String sid = UUID.randomUUID().toString();
        u.sessionId = sid;                                    // this login replaces any older one
        users.save(u);
        hub.announceLogout(u.username, sid, "You were signed out because your account was signed in on another device.");
        var now = Instant.now();
        var claims = JwtClaimsSet.builder().subject(u.username).claim("role", u.role).claim("sid", sid)
                .issuedAt(now).expiresAt(now.plus(12, ChronoUnit.HOURS)).build();
        String token = jwt.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        return Map.of("token", token, "role", u.role, "username", u.username, "sid", sid);
    }

    @GetMapping("/users") public List<Domain.User> list() { return users.findAll(); }

    @PostMapping("/users")
    public Domain.User create(@RequestBody NewUser b) {
        if (b.username() == null || b.username().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Username is required");
        if (b.password() == null || b.password().length() < 8) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Password must be at least 8 characters");
        if (!ROLES.contains(b.role())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Role must be ADMIN, OPERATOR or VIEWER");
        if (users.findByUsername(b.username()).isPresent()) throw new ResponseStatusException(HttpStatus.CONFLICT, "Username already exists");
        var u = new Domain.User();
        u.username = b.username().trim(); u.passwordHash = encoder.encode(b.password()); u.role = b.role();
        return users.save(u);
    }

    @DeleteMapping("/users/{id}")
    public void delete(@PathVariable Long id, Authentication me) {
        users.findById(id).ifPresent(u -> {
            if (u.username.equals(me.getName())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "You cannot delete your own account");
            users.delete(u);
            hub.announceLogout(u.username, "", "You were signed out because your account was removed.");
        });
    }
}

/** First start: create the admin account from HUB_ADMIN_PASSWORD. */
@Component
class Bootstrap implements CommandLineRunner {
    private final Repos.Users users;
    private final PasswordEncoder encoder;
    @Value("${hub.admin-password}") private String adminPassword;

    Bootstrap(Repos.Users users, PasswordEncoder encoder) { this.users = users; this.encoder = encoder; }

    @Override public void run(String... args) {
        if (users.count() > 0) return;
        var u = new Domain.User();
        u.username = "admin"; u.passwordHash = encoder.encode(adminPassword); u.role = "ADMIN";
        users.save(u);
    }
}
