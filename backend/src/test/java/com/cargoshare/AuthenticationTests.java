package com.cargoshare;

import java.util.UUID;
import java.time.Instant;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc(print = org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint.NONE)
class AuthenticationTests extends MongoTestDatabase {
    private static final String LISTINGS = "/api/provider/listings";
    private static final String BOOKINGS = LISTINGS + "/bookings";
    private static final String PENDING = "/api/admin/providers/pending";
    private static final String PASSWORD = "Integration test passphrase!";
    private static final String ADMIN_EMAIL = email();

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired Accounts accounts;
    @Autowired BCryptPasswordEncoder passwords;
    @Autowired AuthService auth;
    @Autowired AuthSessions sessions;
    @Autowired JwtEncoder encoder;

    @Test
    void hashesPasswordsAndRejectsPrivilegeEscalationDuplicateEmailsAndRevokedSessions() throws Exception {
        String email = email();
        mvc.perform(register(email, "ADMIN", PASSWORD)).andExpect(status().isBadRequest());
        mvc.perform(register(email, "CUSTOMER", "too short")).andExpect(status().isBadRequest());
        mvc.perform(register(email, "CUSTOMER", "é".repeat(37))).andExpect(status().isBadRequest());
        mvc.perform(register(email, "CUSTOMER", PASSWORD)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.role").value("CUSTOMER")).andExpect(jsonPath("$.passwordHash").doesNotExist());
        assertThat(accounts.findByEmail(email).orElseThrow().passwordHash())
                .startsWith("$2a$").isNotEqualTo(PASSWORD);
        mvc.perform(register(email.toUpperCase(java.util.Locale.ROOT), "CUSTOMER", PASSWORD)).andExpect(status().isConflict());
        mvc.perform(login(email, "incorrect password")).andExpect(status().isUnauthorized());
        String token = token(email);
        mvc.perform(get("/api/auth/me").header("Authorization", bearer(token)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.email").value(email));
        mvc.perform(get("/api/auth/me").header("Authorization", bearer(token + "x"))).andExpect(status().isUnauthorized());
        mvc.perform(get(PENDING).header("Authorization", bearer(token))).andExpect(status().isForbidden());
        mvc.perform(post("/api/auth/logout").header("Authorization", bearer(token))).andExpect(status().isNoContent());
        mvc.perform(get("/api/auth/me").header("Authorization", bearer(token))).andExpect(status().isUnauthorized());
        mvc.perform(get(BOOKINGS)).andExpect(status().isUnauthorized());
    }

    @Test
    void scopesListingsQuotesAndBookingsToAuthenticatedOwners() throws Exception {
        String admin = adminToken();
        String provider = approvedProvider(admin);
        String otherProvider = approvedProvider(admin);
        String customer = customer();
        String otherCustomer = customer();

        String listing = """
                {"originPort":"Kochi","destinationPort":"Dubai","departureDate":"2030-09-10",
                 "availableCbm":2,"availableWeightKg":100,"currency":"USD","freightRatePerWm":45,"status":"PENDING_VERIFICATION","shipName":"Test Vessel","imoNumber":"9074729",
                 "voyageNumber":"AUTH-1","containerId":"BICU1234565","declaration":"desks","hsCode":"940330","proofRef":"%s"}
                """.formatted(json.readTree(mvc.perform(multipart(LISTINGS + "/evidence")
                        .file("file", "%PDF-test".getBytes()).param("kind", "PROOF").header("Authorization", bearer(provider)))
                        .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asText());
        var listingJson = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(listing);
        listing = listingJson.put("authorizationRef", listingJson.get("proofRef").asText()).toString();
        String cargo = """
                {"originPort":"Kochi","destinationPort":"Dubai","departureDate":"2030-09-10",
                 "lengthCm":100,"widthCm":100,"heightCm":100,"quantity":1,"grossWeightKg":50,"cargoCategory":"Furniture"}
                """;
        mvc.perform(body(post(LISTINGS), listing).header("Authorization", bearer(customer))).andExpect(status().isForbidden());
        String url = mvc.perform(body(post(LISTINGS), listing).header("Authorization", bearer(provider)))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        mvc.perform(get(LISTINGS).header("Authorization", bearer(otherProvider)))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        mvc.perform(body(put(url), listing).header("Authorization", bearer(otherProvider))).andExpect(status().isNotFound());
        mvc.perform(delete(url).header("Authorization", bearer(otherProvider))).andExpect(status().isNotFound());

        var listingId = url.substring(url.lastIndexOf('/') + 1);
        verify(mvc, url);
        String quote = response(body(post(url + "/quote"), cargo).header("Authorization", bearer(customer)), 200)
                .get("quoteId").asText();
        String request = "{\"quoteId\":\"" + quote + "\"}";
        mvc.perform(body(post(url + "/bookings"), request).header("Authorization", bearer(otherCustomer)))
                .andExpect(status().isConflict());
        String booking = response(body(post(url + "/bookings"), request).header("Authorization", bearer(customer)), 201)
                .get("id").asText();
        for (String actor : new String[]{otherCustomer, otherProvider}) {
            mvc.perform(get(BOOKINGS).header("Authorization", bearer(actor)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
            mvc.perform(post(BOOKINGS + "/" + booking + "/cancel").header("Authorization", bearer(actor)))
                    .andExpect(status().isNotFound());
        }
        mvc.perform(post(BOOKINGS + "/" + booking + "/confirm").header("Authorization", bearer(otherProvider)))
                .andExpect(status().isNotFound());
        mvc.perform(post(BOOKINGS + "/" + booking + "/confirm").header("Authorization", bearer(customer)))
                .andExpect(status().isForbidden());
        mvc.perform(post(BOOKINGS + "/" + booking + "/confirm").header("Authorization", bearer(provider)))
                .andExpect(status().isConflict());
        mvc.perform(get(BOOKINGS).header("Authorization", bearer(customer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(booking));
        mvc.perform(post(BOOKINGS + "/" + booking + "/cancel").header("Authorization", bearer(customer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void showsApplicationDetailsAndRejectsOnlyThroughAdminApi() throws Exception {
        String email = email();
        mvc.perform(body(post("/api/auth/register"), json.createObjectNode().put("email", email)
                        .put("name", "Provider contact").put("role", "PROVIDER").put("password", PASSWORD).toString()))
                .andExpect(status().isBadRequest());
        String id = response(register(email, "PROVIDER", PASSWORD), 201).get("id").asText();
        String reject = "/api/admin/providers/" + id + "/reject";
        String approve = "/api/admin/providers/" + id + "/approve";
        String customer = customer();
        String provider = approvedProvider(adminToken());
        String admin = adminToken();
        var account = accounts.findById(UUID.fromString(id)).orElseThrow();
        String pendingToken = signedSession(account);

        mvc.perform(get(PENDING)).andExpect(status().isUnauthorized());
        mvc.perform(post(reject)).andExpect(status().isUnauthorized());
        mvc.perform(get(PENDING).header("Authorization", bearer(provider))).andExpect(status().isForbidden());
        mvc.perform(post(approve).header("Authorization", bearer(customer))).andExpect(status().isForbidden());
        mvc.perform(post(reject).header("Authorization", bearer(provider))).andExpect(status().isForbidden());
        mvc.perform(login(email, PASSWORD)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Your account is awaiting approval."));
        mvc.perform(post(LISTINGS).header("Authorization", bearer(pendingToken))).andExpect(status().isUnauthorized());
        mvc.perform(get(PENDING).header("Authorization", bearer(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + id + "')].companyName", hasItem("Test Shipping Co")))
                .andExpect(jsonPath("$[?(@.id == '" + id + "')].registrationNumber", hasItem("REG-123")))
                .andExpect(jsonPath("$[?(@.id == '" + id + "')].registeredAt").isNotEmpty());

        mvc.perform(post(reject).header("Authorization", bearer(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"));
        mvc.perform(post(reject).header("Authorization", bearer(admin))).andExpect(status().isOk());
        mvc.perform(post(approve).header("Authorization", bearer(admin))).andExpect(status().isConflict());
        mvc.perform(get(PENDING).header("Authorization", bearer(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + id + "')]").isEmpty());
        mvc.perform(login(email, PASSWORD)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Your provider application was rejected."));
        mvc.perform(get(BOOKINGS).header("Authorization", bearer(pendingToken))).andExpect(status().isUnauthorized());
        assertThat(accounts.findById(account.id()).orElseThrow().passwordHash()).isEqualTo(account.passwordHash());
    }

    @Test
    void bootstrapIsOneTimeAndRequiresLegacyProviderRecheck() throws Exception {
        String email = email();
        var legacy = accounts.insert(new UserAccount(UUID.randomUUID(), email, "Legacy provider",
                passwords.encode(PASSWORD), Role.PROVIDER, true, null, null, null, null, null));
        assertThatThrownBy(() -> auth.bootstrapAdmin(legacy.email(), PASSWORD)).isInstanceOf(IllegalStateException.class);
        adminToken();
        assertThatThrownBy(() -> auth.bootstrapAdmin(email(), PASSWORD)).isInstanceOf(IllegalStateException.class);
        auth.bootstrapAdmin(ADMIN_EMAIL, "Different passphrase for repeat setup");
        mvc.perform(login(email, PASSWORD)).andExpect(status().isForbidden());
        mvc.perform(login(ADMIN_EMAIL, "Different passphrase for repeat setup")).andExpect(status().isUnauthorized());
        adminToken();
    }

    private String adminToken() throws Exception {
        auth.bootstrapAdmin(ADMIN_EMAIL, PASSWORD);
        return token(ADMIN_EMAIL);
    }

    private String signedSession(UserAccount account) {
        Instant now = Instant.now();
        var session = sessions.insert(new AuthSession(UUID.randomUUID().toString(), account.id(), now.plusSeconds(300)));
        var claims = JwtClaimsSet.builder().issuer(AuthConfiguration.ISSUER).subject(account.id().toString())
                .id(session.id()).issuedAt(now).expiresAt(session.expiresAt()).claim("role", account.role().name())
                .claim("name", account.name()).claim("email", account.email()).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
    }

    private String approvedProvider(String admin) throws Exception {
        String email = email();
        String id = response(register(email, "PROVIDER", PASSWORD), 201).get("id").asText();
        mvc.perform(login(email, PASSWORD)).andExpect(status().isForbidden());
        mvc.perform(get(PENDING).header("Authorization", bearer(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + id + "')]").isNotEmpty());
        var path = "/api/admin/providers/" + id;
        mvc.perform(post(path + "/approve").header("Authorization", bearer(admin))).andExpect(status().isConflict());
        for (var item : Verification.Item.values()) {
            mvc.perform(body(put(path + "/checklist/" + item), "{\"complete\":true}").header("Authorization", bearer(admin)))
                    .andExpect(status().isOk());
        }
        mvc.perform(post("/api/admin/providers/" + id + "/approve").header("Authorization", bearer(admin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.approved").value(true))
                .andExpect(jsonPath("$.status").value("APPROVED"));
        mvc.perform(post("/api/admin/providers/" + id + "/reject").header("Authorization", bearer(admin)))
                .andExpect(status().isConflict());
        return token(email);
    }

    private String customer() throws Exception {
        String email = email();
        mvc.perform(register(email, "CUSTOMER", PASSWORD)).andExpect(status().isCreated());
        return token(email);
    }

    private String token(String email) throws Exception {
        return response(login(email, PASSWORD), 200).get("token").asText();
    }

    private JsonNode response(MockHttpServletRequestBuilder request, int expected) throws Exception {
        return json.readTree(mvc.perform(request).andExpect(status().is(expected)).andReturn().getResponse().getContentAsString());
    }

    private MockHttpServletRequestBuilder register(String email, String role, String password) {
        return body(post("/api/auth/register"), json.createObjectNode().put("email", email)
                .put("name", "Test " + role).put("role", role).put("password", password)
                .put("companyName", "Test Shipping Co").put("registrationNumber", "REG-123").toString());
    }

    private MockHttpServletRequestBuilder login(String email, String password) {
        return body(post("/api/auth/login"), json.createObjectNode().put("email", email).put("password", password).toString());
    }

    private static MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, String json) {
        return request.contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private static String bearer(String token) { return "Bearer " + token; }

    private static String email() { return UUID.randomUUID() + "@example.test"; }
}
