package com.cargoshare;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class BookingTests extends MongoTestDatabase {
    private static final String LISTINGS = "/api/provider/listings";
    private static final String BOOKINGS = LISTINGS + "/bookings";

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired ListingRepository listings;
    @Autowired QuoteRepository quotes;
    @Autowired BookingRepository bookings;
    @Autowired MongoWrites writes;
    @Autowired Verification verification;
    @Autowired ProviderListingController controller;

    @Test
    void snapshotsQuoteAndRestoresBothCapacitiesExactlyOnce() throws Exception {
        String listing = createListing(2, 100);
        String id = requestBooking(listing, cargo());
        capacity(listing, 2, 100);

        prepareCargo(id);
        action(id, "confirm").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONFIRMED"))
                .andExpect(jsonPath("$.allocation.containerId").value("BICU1234565"));
        capacity(listing, 1, 0);
        action(id, "approve").andExpect(status().isConflict());
        action(id, "reject").andExpect(status().isConflict());
        capacity(listing, 1, 0);
        mvc.perform(put(listing).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON).content(listingData(2, 100).toString()))
                .andExpect(status().isConflict());
        mvc.perform(delete(listing).with(as(Role.ADMIN))).andExpect(status().isConflict());

        action(id, "cancel").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        action(id, "cancel").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
        action(id, "approve").andExpect(status().isConflict());
        capacity(listing, 2, 100);
        mvc.perform(delete(listing).with(as(Role.ADMIN))).andExpect(status().isNoContent());
        mvc.perform(get(BOOKINGS).with(as(Role.CUSTOMER))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + id + "')].status", hasItem("CANCELLED")));
    }

    @Test
    void rejectsInvalidAndMismatchingRequestsAndLeavesUnapprovedCapacityUntouched() throws Exception {
        String listing = createListing(2, 100);
        issueQuote(listing, cargo().put("quantity", 1.5)).andExpect(status().isBadRequest());
        issueQuote(listing, cargo().put("originPort", "Tokyo")).andExpect(status().isConflict());
        issueQuote(listing, cargo().put("grossWeightKg", 101)).andExpect(status().isConflict());
        submit(listing, cargo()).andExpect(status().isBadRequest());
        submit(listing, bookingData(UUID.randomUUID().toString())).andExpect(status().isConflict());
        submit(LISTINGS + "/00000000-0000-0000-0000-000000000000", cargo()).andExpect(status().isNotFound());
        String rejected = requestBooking(listing, cargo());
        String cancelled = requestBooking(listing, cargo());

        prepareCargo(rejected);
        action(rejected, "reject").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        action(rejected, "approve").andExpect(status().isConflict());
        action(cancelled, "cancel").andExpect(status().isOk());
        capacity(listing, 2, 100);
        mvc.perform(delete(listing).with(as(Role.ADMIN))).andExpect(status().isNoContent());
    }

    @Test
    void requiresQuoteForTheSameListingAndPreservesThePriceAfterTariffChanges() throws Exception {
        String listing = createListing(2, 100);
        String otherListing = createListing(2, 100);
        String quoteId = quoteId(listing, cargo());
        submit(otherListing, bookingData(quoteId)).andExpect(status().isConflict());
        mvc.perform(put(listing).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content(((ObjectNode) json.readTree(mvc.perform(get(listing).with(as(Role.ADMIN)))
                                .andReturn().getResponse().getContentAsString())).put("freightRatePerWm", 90).toString()))
                .andExpect(status().isOk());
        submit(listing, bookingData(quoteId).put("grossWeightKg", 1).put("status", "CONFIRMED"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.quoteId").value(quoteId))
                .andExpect(jsonPath("$.status").value("DOCUMENTATION_PENDING"))
                .andExpect(jsonPath("$.cargo.grossWeightKg").value(100))
                .andExpect(jsonPath("$.estimatedQuote.total").value("45.00"));
        submit(listing, bookingData(quoteId)).andExpect(status().isConflict());
        capacity(listing, 2, 100);
    }

    @Test
    void rejectsQuoteAtExpiryWithoutCreatingBookingOrChangingCapacity() throws Exception {
        Clock clock = org.mockito.Mockito.mock(Clock.class);
        var now = LocalDate.of(2030, 9, 1).atStartOfDay().toInstant(ZoneOffset.UTC);
        org.mockito.Mockito.when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        org.mockito.Mockito.when(clock.instant()).thenReturn(now);
        var url = createListing(2, 100);
        var controller = new ProviderListingController(listings, quotes, bookings, writes, clock, verification, evidence,
                new FinderSearchRules(json));
        actAs(Role.CUSTOMER);
        var listing = controller.get(UUID.fromString(url.substring(url.lastIndexOf('/') + 1)));
        var cargo = new ProviderListingController.CargoSearch(listing.originPort(), listing.destinationPort(),
                listing.departureDate(), BigDecimal.valueOf(100), BigDecimal.valueOf(100),
                BigDecimal.valueOf(100), BigDecimal.ONE, BigDecimal.valueOf(100), "Furniture");
        var quote = controller.quote(listing.id(), cargo);
        org.mockito.Mockito.when(clock.instant()).thenReturn(quote.expiresAt());

        assertThatThrownBy(() -> controller.requestBooking(listing.id(),
                new ProviderListingController.BookingRequest(quote.quoteId())))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("expired");
        assertThat(bookings.existsByQuoteId(quote.quoteId())).isFalse();
        assertThat(controller.get(listing.id())).isEqualTo(listing);
    }

    @Test
    void rechecksTheKolkataCutoffOnCreateAndConfirmationEvenWithAnUnexpiredQuote() throws Exception {
        var listingUrl = createListing(2, 200);
        var id = UUID.fromString(listingUrl.substring(listingUrl.lastIndexOf('/') + 1));
        var listing = listings.findById(id).orElseThrow();
        var midnight = listing.departureDate().minusDays(1).atStartOfDay(java.time.ZoneId.of("Asia/Kolkata")).toInstant();
        var time = org.mockito.Mockito.mock(Clock.class);
        org.mockito.Mockito.when(time.instant()).thenReturn(midnight.minusSeconds(1));
        var service = new ProviderListingController(listings, quotes, bookings, writes, time, verification, evidence, new FinderSearchRules(json));
        actAs(Role.CUSTOMER);
        var details = json.treeToValue(cargo(), ProviderListingController.CargoSearch.class);
        var first = service.quote(id, details);
        var second = service.quote(id, details);
        var booking = service.requestBooking(id, new ProviderListingController.BookingRequest(first.quoteId(), fixtureDocuments(evidence)));
        approveCargo(service, booking);
        org.mockito.Mockito.when(time.instant()).thenReturn(midnight);
        assertThatThrownBy(() -> service.confirm(booking.id())).hasMessageContaining("two days in advance");
        actAs(Role.CUSTOMER);
        assertThatThrownBy(() -> service.requestBooking(id, new ProviderListingController.BookingRequest(second.quoteId())))
                .hasMessageContaining("two days in advance");
        assertThat(bookings.existsByQuoteId(second.quoteId())).isFalse();
        assertThat(bookings.findById(booking.id()).orElseThrow().status()).isEqualTo(ProviderListingController.BookingStatus.CARGO_APPROVED);
        capacity(listingUrl, 2, 200);
    }

    @Test
    void concurrentApprovalsCannotOversellEitherCapacity() throws Exception {
        raceForCapacity(1, 200);
        raceForCapacity(2, 100);
    }

    @Test
    void concurrentRequestsForOneQuoteCreateOneBooking() throws Exception {
        String listing = createListing(2, 200);
        String quoteId = quoteId(listing, cargo());
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Callable<Integer> request = () -> {
                start.await();
                return submit(listing, bookingData(quoteId)).andReturn().getResponse().getStatus();
            };
            var first = executor.submit(request);
            var second = executor.submit(request);
            start.countDown();
            assertThat(new int[]{first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)})
                    .containsExactlyInAnyOrder(201, 409);
        }
        mvc.perform(get(BOOKINGS).with(as(Role.CUSTOMER))).andExpect(jsonPath("$[?(@.quoteId == '" + quoteId + "')]", hasSize(1)));
        capacity(listing, 2, 200);
    }

    @Test
    void concurrentDuplicateApprovalsDeductCapacityOnceEvenWhenBothWouldFit() throws Exception {
        String listing = createListing(2, 200);
        String id = requestBooking(listing, cargo());
        raceApprovals(id, id);
        capacity(listing, 1, 100);
        action(id, "cancel").andExpect(status().isOk());
        capacity(listing, 2, 200);
        mvc.perform(delete(listing).with(as(Role.ADMIN))).andExpect(status().isNoContent());
    }

    private void raceForCapacity(int cbm, int weight) throws Exception {
        String listing = createListing(cbm, weight);
        // Both requests fit and stay pending until their approvals race.
        String first = requestBooking(listing, cargo());
        String second = requestBooking(listing, cargo());
        int firstStatus = raceApprovals(first, second);
        capacity(listing, cbm - 1, weight - 100);
        action(firstStatus == 200 ? first : second, "cancel").andExpect(status().isOk());
        action(firstStatus == 200 ? second : first, "reject").andExpect(status().isOk());
        capacity(listing, cbm, weight);
        mvc.perform(delete(listing).with(as(Role.ADMIN))).andExpect(status().isNoContent());
    }

    private int raceApprovals(String first, String second) throws Exception {
        prepareCargo(first);
        if (!first.equals(second)) prepareCargo(second);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var firstResult = executor.submit(() -> approvalStatus(first, start));
            var secondResult = executor.submit(() -> approvalStatus(second, start));
            start.countDown();
            int firstStatus = firstResult.get(10, TimeUnit.SECONDS);
            assertThat(new int[]{firstStatus, secondResult.get(10, TimeUnit.SECONDS)})
                    .containsExactlyInAnyOrder(200, 409);
            return firstStatus;
        }
    }

    private int approvalStatus(String id, CountDownLatch start) throws Exception {
        start.await();
        return action(id, "confirm").andReturn().getResponse().getStatus();
    }

    private ObjectNode cargo() {
        return json.createObjectNode().put("originPort", "Kochi").put("destinationPort", "Dubai")
                .put("departureDate", "2030-09-10").put("lengthCm", 100).put("widthCm", 100)
                .put("heightCm", 50).put("quantity", 2).put("grossWeightKg", 100).put("cargoCategory", "Furniture");
    }

    private ObjectNode listingData(int cbm, int weight) {
        ObjectNode listing = json.createObjectNode();
        addProof(listing);
        return listing.put("originPort", "Kochi").put("destinationPort", "Dubai")
                .put("departureDate", "2030-09-10").put("availableCbm", cbm).put("availableWeightKg", weight)
                .put("currency", "USD").put("freightRatePerWm", 45).put("status", "PENDING_VERIFICATION");
    }

    private String createListing(int cbm, int weight) throws Exception {
        String location = mvc.perform(post(LISTINGS).param("providerId", PROVIDER.toString()).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON)
                        .content(listingData(cbm, weight).toString()))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        verify(mvc, location);
        return location;
    }

    private ResultActions submit(String listing, ObjectNode cargo) throws Exception {
        return mvc.perform(post(listing + "/bookings").with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content(cargo.toString()));
    }

    private ResultActions issueQuote(String listing, ObjectNode cargo) throws Exception {
        return mvc.perform(post(listing + "/quote").with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content(cargo.toString()));
    }

    private String quoteId(String listing, ObjectNode cargo) throws Exception {
        var response = issueQuote(listing, cargo).andExpect(status().isOk())
                .andExpect(jsonPath("$.expiresAt").isString()).andReturn().getResponse();
        return json.readTree(response.getContentAsString()).get("quoteId").asText();
    }

    private ObjectNode bookingData(String quoteId) {
        return json.createObjectNode().put("quoteId", quoteId);
    }

    private String requestBooking(String listing, ObjectNode cargo) throws Exception {
        String quoteId = quoteId(listing, cargo);
        var response = submit(listing, bookingData(quoteId)).andExpect(status().isCreated())
                .andExpect(jsonPath("$.listingId").value(listing.substring(LISTINGS.length() + 1)))
                .andExpect(jsonPath("$.status").value("DOCUMENTATION_PENDING"))
                .andExpect(jsonPath("$.quoteId").value(quoteId))
                .andExpect(jsonPath("$.customerName").value("Test CUSTOMER"))
                .andExpect(jsonPath("$.providerName").value("CargoShare provider"))
                .andExpect(jsonPath("$.totalCbm").value(1))
                .andExpect(jsonPath("$.cargo.lengthCm").value(100))
                .andExpect(jsonPath("$.cargo.quantity").value(2))
                .andExpect(jsonPath("$.cargo.grossWeightKg").value(100))
                .andExpect(jsonPath("$.estimatedQuote.total").value("45.00"))
                .andReturn().getResponse();
        return json.readTree(response.getContentAsString()).get("id").asText();
    }

    private void prepareCargo(String id) {
        actAs(Role.CUSTOMER);
        var booking = controller.documents(UUID.fromString(id), new ProviderListingController.Submission(0L, fixtureDocuments(evidence)));
        approveCargo(controller, booking);
        clearActor();
    }

    private ResultActions action(String id, String action) throws Exception {
        var role = action.equals("approve") ? Role.PROVIDER : Role.ADMIN;
        var call = post(BOOKINGS + "/" + id + "/" + action).with(as(role));
        if (action.equals("reject") || action.equals("approve")) {
            var review = bookings.findById(UUID.fromString(id)).orElseThrow().cargoReview();
            call.contentType(MediaType.APPLICATION_JSON).content(json.createObjectNode().put("revision", review.revision)
                    .put("reason", "Cargo no longer eligible").toString());
        }
        return mvc.perform(call);
    }

    private void capacity(String listing, int cbm, int weight) throws Exception {
        mvc.perform(get(listing).with(as(Role.CUSTOMER))).andExpect(status().isOk())
                .andExpect(jsonPath("$.availableCbm").value(cbm))
                .andExpect(jsonPath("$.availableWeightKg").value(weight));
    }
}
