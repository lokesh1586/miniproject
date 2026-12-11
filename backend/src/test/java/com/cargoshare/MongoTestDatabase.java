package com.cargoshare;

import java.util.UUID;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.context.annotation.Import;

@Import(MongoTestDatabase.Cleanup.class)
abstract class MongoTestDatabase {
    private static final String DATABASE = newDatabase();

    static final String JWT_SECRET = java.util.Base64.getEncoder().encodeToString(
            new java.security.SecureRandom().generateSeed(32));

    static org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken actor(Role role) {
        UUID id = role == Role.PROVIDER ? PROVIDER : UUID.nameUUIDFromBytes(role.name().getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var jwt = org.springframework.security.oauth2.jwt.Jwt.withTokenValue("test")
                .header("alg", "HS256").subject(id.toString()).claim("role", role.name())
                .claim("email", role.name().toLowerCase(java.util.Locale.ROOT) + "@example.test")
                .claim("name", "Test " + role).build();
        return new org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken(jwt,
                java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)));
    }

    static org.springframework.test.web.servlet.request.RequestPostProcessor as(Role role) {
        return org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication(actor(role));
    }

    static void actAs(Role role) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(actor(role));
    }

    @org.junit.jupiter.api.AfterEach
    void clearActor() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @org.springframework.beans.factory.annotation.Autowired EvidenceController evidence;

    @org.springframework.beans.factory.annotation.Autowired Accounts fixtureAccounts;
    static final UUID PROVIDER = UUID.nameUUIDFromBytes("Fixture provider".getBytes());

    static UUID fixtureProvider(Accounts accounts) {
        if (!accounts.existsById(PROVIDER)) {
            var checklist = new java.util.EnumMap<Verification.Item, Verification.Check>(Verification.Item.class);
            for (var item : Verification.Item.values())
                checklist.put(item, new Verification.Check(true, PROVIDER, java.time.Instant.now()));
            accounts.insert(new UserAccount(PROVIDER, "fixtures@example.test", "Fixture provider", "disabled",
                    Role.PROVIDER, true, "Fixtures", null, java.time.Instant.now(), ProviderStatus.APPROVED, checklist));
        }
        return PROVIDER;
    }

    UUID proof() {
        return uploadProof(evidence);
    }

    static UUID uploadProof(EvidenceController files) {
        try {
            return files.upload(EvidenceController.Kind.PROOF, new org.springframework.mock.web.MockMultipartFile(
                    "file", "fixture.pdf", "application/pdf", "%PDF-test".getBytes())).id();
        } catch (java.io.IOException error) {
            throw new AssertionError(error);
        }
    }

    void addProof(com.fasterxml.jackson.databind.node.ObjectNode listing) {
        fixtureProvider(fixtureAccounts);
        actAs(Role.ADMIN);
        listing.put("shipName", "Fixture Vessel").put("imoNumber", "9074729")
                .put("containerId", "BICU1234565").put("voyageNumber", UUID.randomUUID().toString())
                .put("authorizationRef", proof().toString()).put("proofRef", proof().toString()).put("declaration", "Wooden desks").put("hsCode", "940330");
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    static void verify(org.springframework.test.web.servlet.MockMvc mvc, String location) throws Exception {
        var id = location.substring(location.lastIndexOf('/') + 1);
        long version = new com.fasterxml.jackson.databind.ObjectMapper().readTree(mvc.perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(location).with(as(Role.ADMIN)))
                .andReturn().getResponse().getContentAsString()).get("version").asLong();
        for (var item : ProviderListingController.SharingItem.values()) {
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put("/api/admin/listings/" + id + "/checklist/" + item)
                    .with(as(Role.ADMIN)).contentType("application/json")
                    .content("{\"version\":" + version++ + ",\"complete\":true}"))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
        }
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/admin/listings/" + id + "/verify")
                .with(as(Role.ADMIN)).contentType("application/json").content("{\"version\":" + version + "}"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    }

    static CargoReview.Documents fixtureDocuments(EvidenceController files) {
        java.util.function.Function<EvidenceController.Kind, UUID> upload = kind -> {
            byte[] bytes = switch (kind) {
                case CARGO_PHOTO -> new byte[]{(byte)255, (byte)216, (byte)255};
                case VIDEO -> new byte[]{0,0,0,16,102,116,121,112,105,115,111,109,0,0,0,0};
                default -> "%PDF-test".getBytes();
            };
            try {
                return files.upload(kind, new org.springframework.mock.web.MockMultipartFile("file", bytes)).id();
            } catch (java.io.IOException error) { throw new AssertionError(error); }
        };
        return new CargoReview.Documents("Wooden desks", "940330", "ST-1", upload.apply(EvidenceController.Kind.INVOICE),
                upload.apply(EvidenceController.Kind.PACKING_LIST), java.util.List.of(upload.apply(EvidenceController.Kind.CARGO_PHOTO)),
                upload.apply(EvidenceController.Kind.VIDEO), java.util.List.of(), true);
    }

    static ProviderListingController.Booking approveCargo(ProviderListingController controller, ProviderListingController.Booking booking) {
        actAs(Role.PROVIDER);
        long revision = booking.cargoReview().revision;
        controller.inspection(booking.id(), new ProviderListingController.Clearance(revision++, "Inspector", "Carrier",
                "Clearance-1", java.time.Instant.EPOCH));
        for (var item : CargoReview.Item.values()) {
            if (item != CargoReview.Item.INSPECTION)
                controller.cargoCheck(booking.id(), new ProviderListingController.CargoCheck(revision++, item, true));
        }
        return controller.cargoDecision(booking.id(), "approve", new ProviderListingController.Revision(revision, null, null));
    }

    static String newDatabase() {
        return "cargoshare_test_" + UUID.randomUUID().toString().replace("-", "");
    }

    static String testUri() {
        String uri = System.getenv("CARGOSHARE_TEST_MONGODB_URI");
        if (uri == null || uri.isBlank()) {
            throw new IllegalStateException("Set CARGOSHARE_TEST_MONGODB_URI to a local MongoDB replica set.");
        }
        return uri;
    }

    @DynamicPropertySource
    static void mongoProperties(DynamicPropertyRegistry registry) {
        registry.add("CARGOSHARE_JWT_SECRET", () -> JWT_SECRET);
        registry.add("spring.data.mongodb.uri", MongoTestDatabase::testUri);
        registry.add("spring.data.mongodb.database", () -> DATABASE);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Cleanup {
        @Bean
        DisposableBean dropTemporaryDatabase(MongoTemplate mongo) {
            return () -> mongo.getDb().drop();
        }
    }
}
