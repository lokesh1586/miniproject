package com.cargoshare;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;

import static com.cargoshare.ProviderListingController.BookingStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class MongoPersistenceTests extends MongoTestDatabase {
    @Test
    void preservesListingsQuotesBookingsAndCapacityAcrossApplicationRestarts() {
        String database = MongoTestDatabase.newDatabase();
        UUID listingId;
        UUID bookingId;
        UUID unusedQuoteId;
        UUID deletedDraftId;
        try {
            try (var first = start(database)) {
                var controller = first.getBean(ProviderListingController.class);
                actAs(Role.ADMIN);
                UUID owner = fixtureProvider(first.getBean(Accounts.class));
                LocalDate departure = LocalDate.now().plusDays(10);
                var input = new ProviderListingController.Listing(null, "Kochi", "Dubai",
                        departure, new BigDecimal("3.125"), new BigDecimal("330.25"), "USD", new BigDecimal("45"),
                        ProviderListingController.Status.PENDING_VERIFICATION, "Persistence test provider",
                        false, null, null, null, null, null, null, "Fixture Vessel", "9074729", "T1", "BICU1234565",
                        uploadProof(first.getBean(EvidenceController.class)), "wood", "440710", null, null, uploadProof(first.getBean(EvidenceController.class)), null);
                deletedDraftId = controller.create(input, owner).getBody().id();
                controller.delete(deletedDraftId);
                var listing = controller.create(input, owner).getBody();
                for (var item : ProviderListingController.SharingItem.values())
                    listing = controller.checkSharing(listing.id(), item, new ProviderListingController.SharingCheck(listing.version(), true));
                controller.decide(listing.id(), "verify", new ProviderListingController.Decision(listing.version(), null));
                listingId = listing.id();
                var cargo = new ProviderListingController.CargoSearch("Kochi", "Dubai", departure,
                        new BigDecimal("125"), new BigDecimal("100"), new BigDecimal("100"),
                        BigDecimal.ONE, new BigDecimal("110.25"), "Furniture");
                actAs(Role.CUSTOMER);
                var quote = controller.quote(listingId, cargo);
                unusedQuoteId = controller.quote(listingId, cargo).quoteId();
                var booking = controller.requestBooking(listingId, new ProviderListingController.BookingRequest(quote.quoteId(), fixtureDocuments(first.getBean(EvidenceController.class))));
                approveCargo(controller, booking);
                bookingId = booking.id();
                actAs(Role.ADMIN);
                assertThat(controller.confirm(bookingId).status()).isEqualTo(CONFIRMED);
            }
            try (var second = start(database)) {
                var controller = second.getBean(ProviderListingController.class);
                assertThat(controller.list()).extracting(ProviderListingController.Listing::id).doesNotContain(deletedDraftId);
                assertThat(controller.get(listingId).availableCbm()).isEqualByComparingTo("1.875");
                assertThat(controller.get(listingId).availableWeightKg()).isEqualByComparingTo("220");
                var saved = second.getBean(BookingRepository.class).findById(bookingId).orElseThrow();
                assertThat(saved.status()).isEqualTo(CONFIRMED);
                assertThat(saved.estimatedQuote().total()).isEqualByComparingTo("56.25");
                assertThat(second.getBean(QuoteRepository.class).findById(saved.quoteId())).isPresent();
                actAs(Role.CUSTOMER);
                assertThat(controller.requestBooking(listingId,
                        new ProviderListingController.BookingRequest(unusedQuoteId)).status()).isEqualTo(DOCUMENTATION_PENDING);
                assertThat(controller.cancel(bookingId).status()).isEqualTo(CANCELLED);
                assertThat(controller.cancel(bookingId).status()).isEqualTo(CANCELLED);
            }
            try (var third = start(database)) {
                var controller = third.getBean(ProviderListingController.class);
                assertThat(controller.get(listingId).availableCbm()).isEqualByComparingTo("3.125");
                assertThat(controller.get(listingId).availableWeightKg()).isEqualByComparingTo("330.25");
                assertThat(third.getBean(BookingRepository.class).findById(bookingId).orElseThrow().status())
                        .isEqualTo(CANCELLED);
                assertThat(third.getBean(MongoTemplate.class).indexOps("bookings").getIndexInfo())
                        .anyMatch(index -> index.isUnique() && index.getIndexFields().stream()
                                .anyMatch(field -> field.getKey().equals("quoteId")));
            }
        } finally {
            try (var client = com.mongodb.client.MongoClients.create(MongoTestDatabase.testUri())) {
                client.getDatabase(database).drop();
            }
        }
    }

    private ConfigurableApplicationContext start(String database) {
        return new SpringApplicationBuilder(CargoShareApplication.class)
                .web(WebApplicationType.NONE)
                .initializers(context -> org.springframework.test.context.support.TestPropertySourceUtils
                        .addInlinedPropertiesToEnvironment(context,
                                "CARGOSHARE_JWT_SECRET=" + JWT_SECRET,
                                "spring.data.mongodb.uri=" + MongoTestDatabase.testUri(),
                                "spring.data.mongodb.database=" + database))
                .run();
    }
}
