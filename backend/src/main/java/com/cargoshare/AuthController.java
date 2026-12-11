package com.cargoshare;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Arrays;
import com.cargoshare.Verification.Check;
import com.cargoshare.Verification.Item;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.crypto.spec.SecretKeySpec;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.repository.MongoRepository;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.InvalidBearerTokenException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Service;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

enum Role { CUSTOMER, PROVIDER, ADMIN }
enum ProviderStatus { PENDING, APPROVED, REJECTED }

@Document("user_accounts")
record UserAccount(@Id UUID id, @Indexed(unique = true) String email, String name,
                   @JsonIgnore String passwordHash, Role role, boolean approved,
                   String companyName, String registrationNumber, Instant registeredAt,
                   ProviderStatus providerStatus, Map<Item, Check> checklist) {
    boolean checklistComplete() {
        return checklist != null && Arrays.stream(Item.values()).allMatch(item ->
                checklist.containsKey(item) && checklist.get(item).complete());
    }
    ProviderStatus effectiveProviderStatus() {
        if (role == Role.PROVIDER && approved && !checklistComplete()) return ProviderStatus.PENDING;
        if (providerStatus != null) return providerStatus;
        return approved ? ProviderStatus.APPROVED : ProviderStatus.PENDING;
    }

    boolean canSignIn() {
        return approved && (role != Role.PROVIDER || effectiveProviderStatus() == ProviderStatus.APPROVED);
    }
}

@Document("auth_sessions")
record AuthSession(@Id String id, UUID userId, @Indexed(expireAfter = "0s") Instant expiresAt) {}

interface Accounts extends MongoRepository<UserAccount, UUID> {
    java.util.Optional<UserAccount> findByEmail(String email);
    boolean existsByRole(Role role);
}

interface AuthSessions extends MongoRepository<AuthSession, String> {}

@Configuration(proxyBeanMethods = false)
class AuthConfiguration {
    static final String ISSUER = "cargoshare";

    @Bean
    BCryptPasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }

    @Bean
    SecretKeySpec jwtKey(@Value("${CARGOSHARE_JWT_SECRET:}") String encoded) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(encoded);
        } catch (IllegalArgumentException error) {
            throw new IllegalStateException("CARGOSHARE_JWT_SECRET must contain a Base64-encoded secret.", error);
        }
        if (bytes.length < 32) {
            throw new IllegalStateException("Set CARGOSHARE_JWT_SECRET to at least 32 random bytes encoded in Base64.");
        }
        return new SecretKeySpec(bytes, "HmacSHA256");
    }

    @Bean
    JwtEncoder jwtEncoder(SecretKeySpec key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKeySpec key) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
        return decoder;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    static class Web {
        @Bean
        org.springframework.security.web.SecurityFilterChain security(HttpSecurity http, AuthService auth,
                                                                     ObjectMapper json) throws Exception {
            String listings = "/api/provider/listings";
            var entryPoint = (org.springframework.security.web.AuthenticationEntryPoint) (request, response, error) -> {
                response.setHeader("WWW-Authenticate", "Bearer");
                response.setStatus(401);
                response.setContentType("application/problem+json");
                json.writeValue(response.getOutputStream(),
                        ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, "Sign in with a valid session."));
            };
            return http.csrf(AbstractHttpConfigurer::disable)
                    .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .requestCache(AbstractHttpConfigurer::disable)
                    .logout(AbstractHttpConfigurer::disable)
                    .authorizeHttpRequests(rules -> rules
                            .requestMatchers(HttpMethod.POST, "/api/auth/register", "/api/auth/login").permitAll()
                            .requestMatchers(HttpMethod.GET, "/api/auth/me").authenticated()
                            .requestMatchers(HttpMethod.POST, "/api/auth/logout").authenticated()
                            .requestMatchers("/api/admin/**").hasRole("ADMIN")
                            .requestMatchers(HttpMethod.GET, listings + "/bookings", listings, listings + "/*")
                            .hasAnyRole("CUSTOMER", "PROVIDER", "ADMIN")
                            .requestMatchers(HttpMethod.POST, listings + "/search", listings + "/*/quote", listings + "/*/bookings")
                            .hasRole("CUSTOMER")
                            .requestMatchers(HttpMethod.POST, listings + "/bookings/*/cancel")
                            .hasAnyRole("CUSTOMER", "PROVIDER", "ADMIN")
                            .requestMatchers(HttpMethod.GET, listings + "/evidence/*").hasAnyRole("ADMIN", "PROVIDER", "CUSTOMER")
                            .requestMatchers(HttpMethod.POST, listings + "/evidence").hasAnyRole("ADMIN", "PROVIDER", "CUSTOMER")
                            .requestMatchers(HttpMethod.POST, listings + "/bookings/*/documents").hasRole("CUSTOMER")
                            .requestMatchers(HttpMethod.POST, listings + "/bookings/*/check", listings + "/bookings/*/inspection", listings + "/bookings/*/approve").hasRole("PROVIDER")
                            .requestMatchers(HttpMethod.POST, listings + "/bookings/*/clear", listings + "/bookings/*/deny").hasRole("ADMIN")
                            .requestMatchers(HttpMethod.POST, listings, listings + "/bookings/*/*").hasAnyRole("PROVIDER", "ADMIN")
                            .requestMatchers(HttpMethod.PUT, listings + "/*").hasAnyRole("PROVIDER", "ADMIN")
                            .requestMatchers(HttpMethod.DELETE, listings + "/*").hasAnyRole("PROVIDER", "ADMIN")
                            .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll()
                            .anyRequest().denyAll())
                    .exceptionHandling(errors -> errors.authenticationEntryPoint(entryPoint)
                            .accessDeniedHandler((request, response, error) -> {
                                response.setStatus(403);
                                response.setContentType("application/problem+json");
                                json.writeValue(response.getOutputStream(),
                                        ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, "Your role cannot perform this action."));
                            }))
                    .oauth2ResourceServer(oauth -> oauth.authenticationEntryPoint(entryPoint)
                            .jwt(jwt -> jwt.jwtAuthenticationConverter(auth::authenticate)))
                    .build();
        }
    }
}

@Service
class AuthService {
    private static final Pattern EMAIL = Pattern.compile("[^\\s@]+@[^\\s@]+\\.[^\\s@]+");
    private static final Duration SESSION_LENGTH = Duration.ofMinutes(30);
    private static final UUID LOCAL_ADMIN_ID = UUID.nameUUIDFromBytes("cargoshare-local-admin".getBytes(StandardCharsets.UTF_8));

    private final Accounts accounts;
    private final MongoTemplate mongo;
    private final AuthSessions sessions;
    private final BCryptPasswordEncoder passwords;
    private final JwtEncoder encoder;
    private final Clock clock;
    private final String missingAccountHash;
    private final Verification verification;
    private final MongoWrites writes;

    AuthService(Accounts accounts, AuthSessions sessions, BCryptPasswordEncoder passwords, JwtEncoder encoder,
                Clock clock, MongoTemplate mongo, Verification verification, MongoWrites writes) {
        this.verification = verification;
        this.writes = writes;
        this.accounts = accounts;
        this.mongo = mongo;
        this.sessions = sessions;
        this.passwords = passwords;
        this.encoder = encoder;
        this.clock = clock;
        missingAccountHash = passwords.encode(UUID.randomUUID().toString());
    }

    record Identity(UUID id, String email, String name, Role role) {
        static Identity current() {
            var authentication = SecurityContextHolder.getContext().getAuthentication();
            if (authentication instanceof JwtAuthenticationToken jwt) return from(jwt.getToken());
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Sign in to continue.");
        }

        private static Identity from(Jwt jwt) {
            return new Identity(UUID.fromString(jwt.getSubject()), jwt.getClaimAsString("email"),
                    jwt.getClaimAsString("name"), Role.valueOf(jwt.getClaimAsString("role")));
        }
    }

    record Profile(UUID id, String email, String name, Role role, boolean approved) {
        static Profile of(UserAccount account) {
            return new Profile(account.id(), account.email(), account.name(), account.role(), account.canSignIn());
        }
    }

    record ProviderApplication(UUID id, String email, String name, String companyName,
                               String registrationNumber, Instant registeredAt, ProviderStatus status, Map<Item, Check> checklist, boolean complete) {
        @com.fasterxml.jackson.annotation.JsonProperty("approved")
        boolean approved() { return status == ProviderStatus.APPROVED; }

        static ProviderApplication of(UserAccount account) {
            return new ProviderApplication(account.id(), account.email(), account.name(), account.companyName(),
                    account.registrationNumber(), account.registeredAt(), account.effectiveProviderStatus(),
                    account.checklist() == null ? Map.of() : account.checklist(), account.checklistComplete());
        }
    }

    record Token(String token, Instant expiresAt, Profile user) {
        @Override public String toString() { return "Authenticated session"; }
    }

    Profile register(String email, String name, String password, String role, String companyName,
                     String registrationNumber) {
        if (!"CUSTOMER".equals(role) && !"PROVIDER".equals(role)) {
            throw invalid("Choose Customer or Provider.");
        }
        Role accountRole = Role.valueOf(role);
        if (accountRole == Role.PROVIDER) {
            companyName = companyName == null ? "" : companyName.strip();
            registrationNumber = registrationNumber == null ? "" : registrationNumber.strip();
            if (companyName.isEmpty() || companyName.length() > 120) {
                throw invalid("Enter a company name of 1 to 120 characters.");
            }
            if (registrationNumber.length() > 80) throw invalid("Use at most 80 characters for the registration number.");
        } else {
            companyName = null;
            registrationNumber = null;
        }
        return Profile.of(create(UUID.randomUUID(), email, name, password, accountRole, companyName, registrationNumber));
    }

    private UserAccount create(UUID id, String email, String name, String password, Role role,
                               String companyName, String registrationNumber) {
        email = normalizeEmail(email);
        name = name == null ? "" : name.strip();
        if (name.isEmpty() || name.length() > 100) throw invalid("Enter a name of 1 to 100 characters.");
        validateNewPassword(password);
        try {
            return accounts.insert(new UserAccount(id, email, name, passwords.encode(password),
                    role, role != Role.PROVIDER, companyName, registrationNumber, clock.instant(),
                    role == Role.PROVIDER ? ProviderStatus.PENDING : null, Map.of()));
        } catch (DuplicateKeyException error) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "An account already uses that email.");
        }
    }

    Token login(String email, String password) {
        email = normalizeEmail(email);
        if (!validPassword(password)) throw invalid("Enter your email and password.");
        var account = accounts.findByEmail(email).orElse(null);
        boolean matches = passwords.matches(password, account == null ? missingAccountHash : account.passwordHash());
        if (account == null || !matches) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Email or password is incorrect.");
        }
        if (!account.canSignIn()) {
            String message = account.role() == Role.PROVIDER && account.effectiveProviderStatus() == ProviderStatus.REJECTED
                    ? "Your provider application was rejected." : "Your account is awaiting approval.";
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, message);
        }
        Instant now = clock.instant();
        var session = new AuthSession(UUID.randomUUID().toString(), account.id(), now.plus(SESSION_LENGTH));
        var claims = JwtClaimsSet.builder().issuer(AuthConfiguration.ISSUER).subject(account.id().toString())
                .id(session.id()).issuedAt(now).expiresAt(session.expiresAt()).claim("email", account.email())
                .claim("name", account.name()).claim("role", account.role().name()).build();
        var jwt = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims));
        sessions.insert(session);
        return new Token(jwt.getTokenValue(), jwt.getExpiresAt(), Profile.of(account));
    }

    JwtAuthenticationToken authenticate(Jwt jwt) {
        try {
            var identity = Identity.from(jwt);
            var session = sessions.findById(jwt.getId()).orElseThrow();
            var account = accounts.findById(identity.id()).orElseThrow();
            if (session.userId().equals(identity.id()) && clock.instant().isBefore(session.expiresAt())
                    && account.canSignIn() && account.role() == identity.role()) {
                return new JwtAuthenticationToken(jwt, List.of(new SimpleGrantedAuthority("ROLE_" + account.role())));
            }
        } catch (IllegalArgumentException | java.util.NoSuchElementException | NullPointerException error) {
            throw new InvalidBearerTokenException("Invalid session.");
        }
        throw new InvalidBearerTokenException("Invalid session.");
    }

    void logout() {
        var authentication = (JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication();
        sessions.deleteById(authentication.getToken().getId());
    }

    Profile profile() {
        return Profile.of(accounts.findById(Identity.current().id()).orElseThrow());
    }

    List<ProviderApplication> providers(boolean includeApproved) {
        var query = Query.query(Criteria.where("role").is(Role.PROVIDER).and("providerStatus").ne(ProviderStatus.REJECTED))
                .with(org.springframework.data.domain.Sort.by("registeredAt", "email"));
        return mongo.find(query, UserAccount.class).stream().map(ProviderApplication::of)
                .filter(p -> includeApproved || p.status() == ProviderStatus.PENDING).toList();
    }

    private UserAccount provider(UUID id) {
        return accounts.findById(id).filter(user -> user.role() == Role.PROVIDER).orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider account not found."));
    }

    ProviderApplication check(UUID id, Item item, boolean complete) {
        return writes.transaction(() -> {
            UserAccount account = provider(id);
            if (account.effectiveProviderStatus() == ProviderStatus.REJECTED)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Application was rejected.");
            var old = account.checklist() == null ? null : account.checklist().get(item);
            if (old != null && old.complete() == complete) return ProviderApplication.of(account);
            var check = new Check(complete, Identity.current().id(), clock.instant());
            var update = new Update().set("checklist." + item.name(), check);
            if (account.approved() && (!complete || !account.checklistComplete())) {
                update.set("approved", false).set("providerStatus", ProviderStatus.PENDING);
                var live = Query.query(Criteria.where("providerId").is(id).and("status").in("VERIFIED", "ACTIVE"));
                var affected = mongo.find(live, ProviderListingController.Listing.class);
                for (var listing : affected) {
                    verification.removeContainer(listing);
                    verification.audit("PROVIDER_RECHECK", listing.id(), listing.status(), "PENDING_VERIFICATION");
                }
                mongo.updateMulti(live, new Update().set("status", "PENDING_VERIFICATION").unset("sharingChecks").inc("version", 1),
                        ProviderListingController.Listing.class);
                verification.audit("PROVIDER_RECHECK", id, "APPROVED", "PENDING");
            }
            mongo.updateFirst(Query.query(Criteria.where("id").is(id)), update, UserAccount.class);
            verification.audit("CHECKLIST_" + item.name(), id, old, check);
            return ProviderApplication.of(provider(id));
        });
    }

    ProviderApplication decideProvider(UUID id, ProviderStatus decision) {
        return writes.transaction(() -> {
            UserAccount account = provider(id);
            var old = account.effectiveProviderStatus();
            if (old == decision) return ProviderApplication.of(account);
            if (old != ProviderStatus.PENDING)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "This provider application has already been decided.");
            if (decision == ProviderStatus.APPROVED && !account.checklistComplete())
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Complete all five verification checks before approval.");
            var update = new Update().set("providerStatus", decision).set("approved", decision == ProviderStatus.APPROVED);
            mongo.updateFirst(Query.query(Criteria.where("id").is(id)), update, UserAccount.class);
            verification.audit("PROVIDER_DECISION", id, old, decision);
            return ProviderApplication.of(provider(id));
        });
    }

    @EventListener(ApplicationReadyEvent.class)
    void bootstrapAdmin(ApplicationReadyEvent event) {
        var environment = event.getApplicationContext().getEnvironment();
        bootstrapAdmin(environment.getProperty("CARGOSHARE_ADMIN_EMAIL"), environment.getProperty("CARGOSHARE_ADMIN_PASSWORD"));
    }

    void bootstrapAdmin(String email, String password) {
        if (email == null && password == null) return;
        if (email == null || email.isBlank() || password == null || password.isBlank()) {
            throw new IllegalStateException("Set both CARGOSHARE_ADMIN_EMAIL and CARGOSHARE_ADMIN_PASSWORD for local admin setup.");
        }
        var existing = accounts.findByEmail(normalizeEmail(email));
        if (existing.isPresent()) {
            if (existing.get().role() != Role.ADMIN) throw new IllegalStateException("Admin email is already registered.");
            return;
        }
        if (accounts.existsByRole(Role.ADMIN)) {
            throw new IllegalStateException("An administrator already exists. Remove the local admin setup variables.");
        }
        create(LOCAL_ADMIN_ID, email, "CargoShare administrator", password, Role.ADMIN, null, null);
    }

    static void validateNewPassword(String password) {
        if (!validPassword(password) || password.codePointCount(0, password.length()) < 12 || password.isBlank()) {
            throw invalid("Use at least 12 characters and at most 72 UTF-8 bytes for your password.");
        }
    }

    static String normalizeEmail(String email) {
        String normalized = email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
        if (normalized.length() > 254 || !EMAIL.matcher(normalized).matches()) throw invalid("Enter a valid email address.");
        return normalized;
    }

    private static boolean validPassword(String password) {
        return password != null && !password.isEmpty() && password.length() <= 72
                && password.getBytes(StandardCharsets.UTF_8).length <= 72 && password.indexOf('\0') < 0;
    }

    private static ResponseStatusException invalid(String detail) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, detail);
    }
}

@RestController
@RequestMapping("/api/auth")
class AuthController {
    private final AuthService auth;

    AuthController(AuthService auth) { this.auth = auth; }

    record Registration(String email, String name, String password, String role, String companyName, String registrationNumber) {
        @Override public String toString() { return "Registration request"; }
    }

    record Login(String email, String password) {
        @Override public String toString() { return "Login request"; }
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    AuthService.Profile register(@RequestBody Registration input) {
        return auth.register(input.email(), input.name(), input.password(), input.role(), input.companyName(),
                input.registrationNumber());
    }

    @PostMapping("/login")
    ResponseEntity<AuthService.Token> login(@RequestBody Login input) {
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(auth.login(input.email(), input.password()));
    }

    @GetMapping("/me")
    AuthService.Profile profile() { return auth.profile(); }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout() { auth.logout(); }
}

@RestController
@RequestMapping("/api/admin/providers")
class AdminProvidersController {
    private final AuthService auth;

    AdminProvidersController(AuthService auth) { this.auth = auth; }

    @GetMapping("/pending")
    List<AuthService.ProviderApplication> pending(@RequestParam(defaultValue = "false") boolean includeApproved) {
        return auth.providers(includeApproved);
    }

    record Tick(Boolean complete) {}

    @PutMapping("/{id}/checklist/{item}")
    AuthService.ProviderApplication check(@PathVariable UUID id, @PathVariable Item item, @RequestBody Tick tick) {
        if (tick.complete() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a checklist state.");
        return auth.check(id, item, tick.complete());
    }

    @PostMapping("/{id}/approve")
    AuthService.ProviderApplication approve(@PathVariable UUID id) { return auth.decideProvider(id, ProviderStatus.APPROVED); }

    @PostMapping("/{id}/reject")
    AuthService.ProviderApplication reject(@PathVariable UUID id) { return auth.decideProvider(id, ProviderStatus.REJECTED); }
}
