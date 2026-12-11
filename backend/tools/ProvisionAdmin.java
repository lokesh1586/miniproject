package com.cargoshare;

import java.net.URI;
import java.net.http.*;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.client.MongoClients;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.support.MongoRepositoryFactory;

public class ProvisionAdmin {
    private static final String API = "http://127.0.0.1:8080/api";
    public static void main(String[] args) {
        try {
            provision(AuthService.normalizeEmail(args[0]));
        } catch (Exception e) {
            System.err.println("Setup or verification incomplete (" + e.getClass().getSimpleName() + ", " + e.getStackTrace()[0] + ").");
            System.exit(1);
        }
    }

    private static void provision(String email) throws Exception {
        try (var client = MongoClients.create("mongodb://127.0.0.1:27017/cargoshare?directConnection=true&replicaSet=rs0&uuidRepresentation=standard")) {
            var mongo = new MongoTemplate(client, "cargoshare");
            var accounts = new MongoRepositoryFactory(mongo).getRepository(Accounts.class);
            var existing = accounts.findByEmail(email);
            if (existing.isPresent() && existing.get().role() != Role.ADMIN ||
                    existing.isEmpty() && accounts.existsByRole(Role.ADMIN)) {
                throw new IllegalStateException("Account conflict");
            }
            var terminal = System.console();
            if (terminal == null) throw new IllegalStateException("Interactive console required");
            terminal.printf("Local CargoShare admin: %s%n", email);
            char[] input = terminal.readPassword(existing.isPresent() ? "Existing admin password: " :
                    "New strong password (12+ characters, at most 72 UTF-8 bytes): ");
            try {
                String password = new String(input);
                if (existing.isEmpty()) {
                    char[] confirm = terminal.readPassword("Confirm new password: ");
                    try {
                        if (!Arrays.equals(input, confirm)) throw new IllegalArgumentException();
                    } finally { Arrays.fill(confirm, '\0'); }
                    var auth = new AuthService(accounts, null, new AuthConfiguration().passwordEncoder(),
                            null, Clock.systemUTC(), mongo);
                    auth.bootstrapAdmin(email, password);
                }
                var account = accounts.findByEmail(email).orElseThrow();
                if (account.role() != Role.ADMIN) throw new IllegalStateException();
                System.out.println("Provisioning PASS: ADMIN role confirmed in MongoDB.");
                verify(email, password, account.id().toString());
            } finally { Arrays.fill(input, '\0'); }
        }
    }

    private static void verify(String email, String password, String id) throws Exception {
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        var json = new ObjectMapper();
        var request = HttpRequest.newBuilder(URI.create(API + "/auth/login"))
                .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(
                        json.writeValueAsString(Map.of("email", email, "password", password)))).build();
        var login = http.send(request, HttpResponse.BodyHandlers.ofString());
        if (login.statusCode() != 200) throw new IllegalStateException();
        var result = json.readTree(login.body());
        String bearer = "Bearer " + result.required("token").asText();
        try {
            var user = result.required("user");
            if (!id.equals(user.path("id").asText()) || !"ADMIN".equals(user.path("role").asText()))
                throw new IllegalStateException();
            var pending = HttpRequest.newBuilder(URI.create(API + "/admin/providers/pending"))
                    .header("Authorization", bearer).build();
            if (http.send(pending, HttpResponse.BodyHandlers.discarding()).statusCode() != 200)
                throw new IllegalStateException();
            System.out.println("Admin login and protected dashboard API PASS.");
        } finally {
            http.send(HttpRequest.newBuilder(URI.create(API + "/auth/logout")).header("Authorization", bearer)
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.discarding());
        }
    }
}

