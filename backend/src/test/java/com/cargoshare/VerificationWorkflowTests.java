package com.cargoshare;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@org.springframework.context.annotation.Import(MongoTestDatabase.Cleanup.class)
class VerificationWorkflowTests {
    private static final String DATABASE = MongoTestDatabase.newDatabase();
    private static final String LISTINGS = "/api/provider/listings";
    private static final String ADMIN = "/api/admin/listings/";
    private final HttpClient http = HttpClient.newHttpClient();
    private final String password = UUID.randomUUID().toString();
    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired AuthService auth;
    @Autowired MongoTemplate mongo;

    @DynamicPropertySource
    static void separateDatabase(DynamicPropertyRegistry registry) {
        registry.add("spring.data.mongodb.uri", MongoTestDatabase::testUri);
        registry.add("CARGOSHARE_JWT_SECRET", () -> MongoTestDatabase.JWT_SECRET);
        registry.add("spring.data.mongodb.database", () -> DATABASE);
    }

    @Test
    void validatesPublishedIdentifierExamples() {
        assertThat(Verification.validContainer("BICU1234565")).isTrue();
        assertThat(Verification.validContainer("CSQU3054383")).isTrue();
        assertThat(Verification.validContainer("BICU1234566")).isFalse();
        assertThat(Verification.validContainer("ABCX1234567")).isFalse();
        assertThat(Verification.validImo("9074729")).isTrue();
        assertThat(Verification.validImo("9074728")).isFalse();
    }

    @Test
    void verifiesAndAllocatesTwoContainersOnOneVoyageOverHttp() throws Exception {
        var adminEmail = email();
        auth.bootstrapAdmin(adminEmail, password);
        String admin = login(adminEmail);
        String providerEmail = email();
        var providerId = register(providerEmail, "PROVIDER").get("id").asText();
        String providerPath = "/api/admin/providers/" + providerId;
        call("POST", providerPath + "/approve", admin, null, 409);
        for (var item : Verification.Item.values())
            call("PUT", providerPath + "/checklist/" + item, admin, Map.of("complete", true), 200);
        call("POST", providerPath + "/approve", admin, null, 200);
        String provider = login(providerEmail);
        String finderEmail = email();
        register(finderEmail, "CUSTOMER");
        String finder = login(finderEmail);

        String proof = upload(provider, "PROOF", "%PDF-fixture".getBytes());
        String departure = LocalDate.now(ZoneId.of("Asia/Calcutta")).plusDays(10).toString();
        ObjectNode listing = json.createObjectNode().put("shipName", "Fixture Vessel").put("imoNumber", "9074729")
                .put("voyageNumber", "DEMO-01").put("containerId", "BICU1234565").put("proofRef", proof).put("authorizationRef", proof)
                .put("originPort", "India").put("destinationPort", "Singapore").put("departureDate", departure)
                .put("availableCbm", 2).put("availableWeightKg", 200).put("currency", "USD").put("freightRatePerWm", 20)
                .put("declaration", "Packaged liquids").put("hsCode", "940330").put("status", "DRAFT");
        call("POST", LISTINGS, admin, listing, 400);
        call("POST", LISTINGS, provider, listing.deepCopy().put("containerId", "BICU1234566"), 400);
        call("POST", LISTINGS, provider, listing.deepCopy().put("status", "VERIFIED"), 409);
        var first = call("POST", LISTINGS, provider, listing, 201);
        String id = first.get("id").asText();
        String path = LISTINGS + "/" + id;
        assertThat(first.path("review").asText()).isEqualTo("REQUIRED");
        call("POST", LISTINGS, provider, listing.deepCopy().put("containerId", "bicu1234565").put("voyageNumber", "demo-01"), 409);
        call("GET", path, finder, null, 404);
        var pending = call("PUT", path, provider, listing.put("status", "PENDING_VERIFICATION"), 200);
        decide(admin, pending, "verify", "", 409);
        decide(provider, pending, "clear", "Reviewed", 403);
        decide(admin, pending, "reject", " ", 400);
        var cleared = decide(admin, pending, "clear", "Examined carrier documentation", 200);
        decide(admin, pending, "verify", "", 409);
        decide(admin, cleared, "verify", "", 409);
        cleared = sharingChecks(admin, cleared);
        var verified = decide(admin, cleared, "verify", "", 200);
        assertThat(verified.path("status").asText()).isEqualTo("VERIFIED");

        var secondInput = listing.deepCopy().put("containerId", "CSQU3054383")
                .put("declaration", "Packaged cargo").put("hsCode", "930000");
        var second = call("POST", LISTINGS, provider, secondInput, 201);
        assertThat(second.path("review").asText()).isEqualTo("REQUIRED");
        var denied = decide(admin, second, "deny", "Declaration must be corrected", 200);
        assertThat(denied.path("status").asText()).isEqualTo("DRAFT");
        String secondPath = LISTINGS + "/" + second.get("id").asText();
        second = call("PUT", secondPath, provider, secondInput.put("hsCode", "940330"), 200);
        var rejected = decide(admin, second, "reject", "Carrier reference needs review", 200);
        assertThat(rejected.path("decisionReason").asText()).contains("Carrier");
        second = call("PUT", secondPath, provider, secondInput, 200);
        decide(admin, sharingChecks(admin, second), "verify", "", 200);
        var groups = call("GET", LISTINGS + "/voyages", finder, null, 200);
        assertThat(groups.get(0).get("containers")).hasSize(2);

        var cargo = Map.of("originPort", "India", "destinationPort", "Singapore", "departureDate", departure, "cargoCategory", "Furniture",
                "lengthCm", 100, "widthCm", 100, "heightCm", 100, "quantity", 1, "grossWeightKg", 100);
        assertThat(call("POST", LISTINGS + "/search", finder, cargo, 200).path("matches")).hasSize(2);
        String outsiderEmail = email();
        register(outsiderEmail, "CUSTOMER");
        String outsider = login(outsiderEmail);
        String otherProviderEmail = email();
        String otherProviderPath = "/api/admin/providers/" + register(otherProviderEmail, "PROVIDER").get("id").asText();
        for (var item : Verification.Item.values()) call("PUT", otherProviderPath + "/checklist/" + item, admin, Map.of("complete", true), 200);
        call("POST", otherProviderPath + "/approve", admin, null, 200);
        String otherProvider = login(otherProviderEmail);
        uploadExpect(finder, "VIDEO", "%PDF-not-a-video".getBytes(), 400);
        uploadExpect(finder, "CARGO_PHOTO", "%PDF-not-a-photo".getBytes(), 400);
        uploadExpect(provider, "INVOICE", "%PDF-not-finder".getBytes(), 403);
        uploadExpect(finder, "PROOF", "%PDF-not-carrier".getBytes(), 403);
        uploadExpect(finder, "INVOICE", new byte[5 * 1024 * 1024 + 1], 413);
        String bookingPath = null;
        for (var container : new String[]{path, secondPath}) {
            var category = container.equals(path) ? "Furniture" : "Other general cargo (requires Admin review)";
            ObjectNode declaredCargo = json.valueToTree(cargo);
            declaredCargo.put("cargoCategory", category);
            var quote = call("POST", container + "/quote", finder, declaredCargo, 200);
            var booking = call("POST", container + "/bookings", finder, Map.of("quoteId", quote.get("quoteId")), 201);
            bookingPath = LISTINGS + "/bookings/" + booking.get("id").asText();
            assertThat(booking.path("cargo").path("cargoCategory").asText()).isEqualTo(category);
            var docs = json.createObjectNode().put("description", "Wooden desks").put("hsCode", "940330").put("declared", true)
                    .put("invoice", upload(finder, "INVOICE", "%PDF-invoice".getBytes()))
                    .put("packingList", upload(finder, "PACKING_LIST", "%PDF-list".getBytes()))
                    .put("video", upload(finder, "VIDEO", new byte[]{0,0,0,16,102,116,121,112,105,115,111,109,0,0,0,0}));
            docs.putArray("photos").add(upload(finder, "CARGO_PHOTO", new byte[]{(byte)255,(byte)216,(byte)255}));
            String invoicePath = LISTINGS + "/evidence/" + docs.get("invoice").asText();
            call("GET", invoicePath, provider, null, 404);
            var submission = Map.of("revision", 0, "documents", docs);
            call("POST", bookingPath + "/documents", outsider, submission, 404);
            var borrowed = docs.deepCopy().put("invoice", upload(outsider, "INVOICE", "%PDF-private".getBytes()));
            call("POST", bookingPath + "/documents", finder, Map.of("revision", 0, "documents", borrowed), 400);
            call("POST", bookingPath + "/documents", finder, submission, 200);
            assertThat(fileStatus(invoicePath, provider)).isEqualTo(200);
            assertThat(fileStatus(invoicePath, finder)).isEqualTo(200);
            assertThat(fileStatus(invoicePath, admin)).isEqualTo(200);
            call("GET", invoicePath, otherProvider, null, 404);
            call("GET", invoicePath, outsider, null, 404);
            call("POST", bookingPath + "/confirm", admin, null, 409);
            int rev = 1;
            call("POST", bookingPath + "/approve", provider, Map.of("revision", rev), 409);
            call("POST", bookingPath + "/check", provider, Map.of("revision", rev, "item", "INSPECTION", "complete", true), 409);
            call("POST", bookingPath + "/correct", provider, Map.of("revision", rev, "reason", ""), 400);
            call("POST", bookingPath + "/correct", provider, Map.of("revision", rev++, "reason", "Supply shipping certificate", "additionalRequired", true), 200);
            call("POST", bookingPath + "/documents", finder, Map.of("revision", rev, "documents", docs), 400);
            docs.putArray("additional").add(upload(finder, "ADDITIONAL", "%PDF-shipment".getBytes()));
            call("POST", bookingPath + "/documents", finder, Map.of("revision", rev++, "documents", docs), 200);
            var clearance = json.createObjectNode().put("inspector", "Fixture inspector").put("authority", "Carrier")
                    .put("clearanceReference", "Fixture clearance").put("inspectedAt", java.time.Instant.now().minusSeconds(120).toString());
            for (var item : CargoReview.Item.values()) {
                if (item == CargoReview.Item.INSPECTION) call("POST", bookingPath + "/inspection", provider, clearance.put("revision", rev++), 200);
                else call("POST", bookingPath + "/check", provider, Map.of("revision", rev++, "item", item, "complete", true), 200);
            }
            if (!container.equals(path)) {
                call("POST", bookingPath + "/approve", provider, Map.of("revision", rev), 409);
                call("POST", bookingPath + "/clear", provider, Map.of("revision", rev, "reason", "Examined"), 403);
                call("POST", bookingPath + "/clear", admin, Map.of("revision", rev++, "reason", "Reviewed Finder declaration"), 200);
            }
            call("POST", bookingPath + "/approve", provider, Map.of("revision", rev++), 200);
            if (container.equals(path)) {
                docs.put("invoice", upload(finder, "INVOICE", "%PDF-replacement".getBytes())).put("hsCode", "930000");
                var changed = call("POST", bookingPath + "/documents", finder, Map.of("revision", rev++, "documents", docs), 200);
                assertThat(changed.path("status").asText()).isEqualTo("REQUESTED");
                assertThat(changed.path("cargoReview").path("checks").toString()).doesNotContain("INVOICE", "INSPECTION", "COMPATIBILITY").contains("VIDEO");
                call("GET", invoicePath, provider, null, 404);
                call("POST", bookingPath + "/approve", provider, Map.of("revision", rev - 1), 409);
                call("POST", bookingPath + "/confirm", provider, null, 409);
                for (var item : new String[]{"INVOICE", "COMPATIBILITY", "HS_STOCK"})
                    call("POST", bookingPath + "/check", provider, Map.of("revision", rev++, "item", item, "complete", true), 200);
                call("POST", bookingPath + "/inspection", provider, clearance.put("revision", rev++), 200);
                call("POST", bookingPath + "/approve", provider, Map.of("revision", rev), 409);
                call("POST", bookingPath + "/clear", admin, Map.of("revision", rev++, "reason", "Reviewed restricted HS code"), 200);
                call("POST", bookingPath + "/approve", provider, Map.of("revision", rev++), 200);
            } else call("POST", bookingPath + "/confirm", provider, null, 403);
            var confirmed = call("POST", bookingPath + "/confirm", container.equals(path) ? provider : admin, null, 200);
            call("POST", bookingPath + "/handovers", provider, Map.of("sealNumber", "S1", "status", "SEALED", "photoRefs", new String[]{}), 409);
            call("POST", bookingPath + "/authorize", provider, Map.of("revision", rev), 200);
            assertThat(confirmed.path("allocation").path("containerId").asText())
                    .isEqualTo(container.equals(path) ? "BICU1234565" : "CSQU3054383");
            assertThat(call("GET", container, finder, null, 200).path("availableWeightKg").asDouble()).isEqualTo(100);
        }
        var photo = upload(provider, "PHOTO", new byte[]{(byte)255, (byte)216, (byte)255, 0});
        var loading = Map.of("sealNumber", "S1", "status", "SEALED", "photoRefs", new String[]{photo});
        secondInput.put("availableCbm", 1).put("availableWeightKg", 100);
        var reopened = call("PUT", secondPath, provider, secondInput.put("status", "PENDING_VERIFICATION"), 200);
        call("POST", bookingPath + "/handovers", provider, loading, 409);
        decide(admin, sharingChecks(admin, reopened), "verify", "", 200);
        call("POST", bookingPath + "/handovers", provider, loading, 200);
        var flagged = call("POST", bookingPath + "/handovers", provider,
                Map.of("sealNumber", "S2", "status", "SEALED", "photoRefs", new String[]{}), 200);
        assertThat(flagged.path("adminReview").asBoolean()).isTrue();
        assertThat(flagged.path("handovers").get(1).path("status").asText()).isEqualTo("MISMATCH");
        assertThat(flagged.path("handovers").get(0).path("timestamp").asText()).isNotBlank();

        assertThat(flagged.path("status").asText()).isEqualTo("LOADED");
        call("POST", bookingPath + "/cancel", finder, null, 409);
        secondInput.put("availableCbm", 1).put("availableWeightKg", 100);
        call("PUT", secondPath, provider, secondInput.put("status", "ACTIVE"), 200);
        call("PUT", secondPath, provider, secondInput.put("status", "CLOSED"), 200);
        var replacement = call("POST", LISTINGS, provider, secondInput.put("status", "PENDING_VERIFICATION"), 201);
        decide(admin, sharingChecks(admin, replacement), "verify", "", 409);
        call("PUT", providerPath + "/checklist/COMPANY", admin, Map.of("complete", false), 200);
        call("GET", LISTINGS, provider, null, 401);
        assertThat(call("POST", LISTINGS + "/search", finder, cargo, 200).path("matches")).isEmpty();
        assertThat(call("GET", LISTINGS + "/voyages", finder, null, 200)).isEmpty();
        var photoRequest = HttpRequest.newBuilder(uri(LISTINGS + "/evidence/" + photo)).header("Authorization", "Bearer " + finder);
        var downloaded = http.send(photoRequest.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(downloaded.statusCode()).isEqualTo(200);
        assertThat(downloaded.body()).containsExactly((byte)255, (byte)216, (byte)255, (byte)0);
        call("GET", LISTINGS + "/evidence/" + proof, finder, null, 404);
        var changes = mongo.find(Query.query(Criteria.where("action").is("CHECKLIST_COMPANY").and("targetId").is(UUID.fromString(providerId))), Verification.Event.class);
        assertThat(changes).hasSize(2).allMatch(e -> e.actorId() != null && e.timestamp() != null);
        assertThat(changes).anyMatch(e -> e.oldValue() != null && e.newValue() != null);
    }

    private int fileStatus(String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(uri(path)).header("Authorization", "Bearer " + token).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private JsonNode sharingChecks(String token, JsonNode listing) throws Exception {
        for (var item : ProviderListingController.SharingItem.values())
            listing = call("PUT", ADMIN + listing.get("id").asText() + "/checklist/" + item, token,
                    Map.of("version", listing.get("version"), "complete", true), 200);
        return listing;
    }

    private String upload(String token, String kind, byte[] file) throws Exception {
        return uploadExpect(token, kind, file, 201);
    }

    private String uploadExpect(String token, String kind, byte[] file, int status) throws Exception {
        var boundary = UUID.randomUUID().toString();
        var body = HttpRequest.BodyPublishers.concat(
                HttpRequest.BodyPublishers.ofString("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"fixture\"\r\nContent-Type: application/octet-stream\r\n\r\n"),
                HttpRequest.BodyPublishers.ofByteArray(file), HttpRequest.BodyPublishers.ofString("\r\n--" + boundary + "--\r\n"));
        var request = HttpRequest.newBuilder(uri(LISTINGS + "/evidence?kind=" + kind))
                .header("Authorization", "Bearer " + token).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(body).build();
        var result = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(result.statusCode()).isEqualTo(status);
        return status == 201 ? json.readTree(result.body()).get("id").asText() : null;
    }

    private JsonNode decide(String token, JsonNode item, String action, String reason, int status) throws Exception {
        return call("POST", ADMIN + item.get("id").asText() + "/" + action, token,
                Map.of("version", item.get("version"), "reason", reason), status);
    }

    private String email() { return UUID.randomUUID() + "@example.test"; }

    private String login(String email) throws Exception {
        return call("POST", "/api/auth/login", null, Map.of("email", email, "password", password), 200).get("token").asText();
    }

    private JsonNode register(String email, String role) throws Exception {
        return call("POST", "/api/auth/register", null, Map.of("email", email, "password", password, "role", role,
                "name", "Fixture contact", "companyName", "Fixture Shipping"), 201);
    }

    private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }

    private JsonNode call(String method, String path, String token, Object body, int status) throws Exception {
        var builder = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        var request = builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s", method, path).isEqualTo(status);
        return json.readTree(response.body());
    }
}
