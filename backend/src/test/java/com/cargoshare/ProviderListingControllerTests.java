package com.cargoshare;

import java.util.ArrayList;
import java.util.List;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.doReturn;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class ProviderListingControllerTests extends MongoTestDatabase {
    private static final String LISTINGS = "/api/provider/listings";

    @Autowired org.springframework.data.mongodb.core.MongoTemplate mongo;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @MockitoSpyBean Clock clock;

    @Test
    void hidesLegacyUnverifiedDemoFromFinder() throws Exception {
        var legacy = new org.bson.Document("_id", java.util.UUID.randomUUID()).append("demo", true)
                .append("status", "AVAILABLE").append("departureDate", java.time.LocalDate.of(2030, 6, 20));
        mongo.insert(legacy, "listings");
        try {
            mvc.perform(get(LISTINGS + "/" + legacy.get("_id")).with(as(Role.ADMIN)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.demo").value(true));
            mvc.perform(get(LISTINGS + "/" + legacy.get("_id")).with(as(Role.CUSTOMER))).andExpect(status().isNotFound());
        } finally {
            mongo.remove(org.springframework.data.mongodb.core.query.Query.query(
                    org.springframework.data.mongodb.core.query.Criteria.where("_id").is(legacy.get("_id"))), "listings");
        }
    }

    @Test
    void createsListsReadsUpdatesAndDeletesListing() throws Exception {
        ObjectNode listing = validListing().put("demo", true);
        String location = mvc.perform(post(LISTINGS).param("providerId", PROVIDER.toString()).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON).content(listing.toString()))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.originPort").value("Chennai"))
                .andExpect(jsonPath("$.currency").value("USD"))
                .andExpect(jsonPath("$.status").value("PENDING_VERIFICATION"))
                .andExpect(jsonPath("$.demo").value(false))
                .andReturn().getResponse().getHeader("Location");

        try {
            mvc.perform(get(LISTINGS).with(as(Role.ADMIN)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$[?(@.demo == false)].destinationPort", hasItems("Singapore")));
            mvc.perform(get(location).with(as(Role.ADMIN)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.freightRatePerWm").value(47.25));

            listing.put("availableCbm", 4.5).put("status", "DRAFT");
            mvc.perform(put(location).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON).content(listing.toString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.availableCbm").value(4.5))
                    .andExpect(jsonPath("$.status").value("DRAFT"));

            listing.put("availableCbm", 0);
            mvc.perform(put(location).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON).content(listing.toString()))
                    .andExpect(status().isBadRequest());
            mvc.perform(get(location).with(as(Role.ADMIN))).andExpect(jsonPath("$.availableCbm").value(4.5));
        } finally {
            mvc.perform(delete(location).with(as(Role.ADMIN))).andExpect(status().isNoContent());
        }

        mvc.perform(get(location).with(as(Role.ADMIN))).andExpect(status().isNotFound());
        mvc.perform(put(location).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON).content(validListing().toString()))
                .andExpect(status().isNotFound());
        mvc.perform(delete(location).with(as(Role.ADMIN))).andExpect(status().isNotFound());
    }

    @Test
    void rejectsMissingAndInvalidFields() throws Exception {
        for (String field : new String[]{"originPort", "destinationPort", "departureDate", "availableCbm",
                "availableWeightKg", "currency", "freightRatePerWm", "status"}) {
            ObjectNode listing = validListing();
            listing.remove(field);
            reject(listing);
        }
        reject(validListing().put("destinationPort", " chennai "));
        reject(validListing().put("departureDate", "2030-02-30"));
        reject(validListing().put("availableWeightKg", -1));
        reject(validListing().put("freightRatePerWm", 0));
        reject(validListing().put("currency", "ZZZ"));
        reject(validListing().put("status", "UNKNOWN"));
        reject(validListing().put("status", 0));
        reject(validListing().put("minimumFreightCharge", -1));
        reject(validListing().put("handlingFee", -1));
        reject(validListing().put("surcharge", -1));
        reject(validListing().put("taxPercent", -1));
        reject(validListing().put("taxPercent", 101));
    }

    @Test
    void quotesMatchingCargoUsingStoredTariffAndRejectsStaleMatches() throws Exception {
        String eligible = LocalDate.now(ZoneId.of("Asia/Kolkata")).plusDays(2).toString();
        ObjectNode listing = validListing().put("departureDate", eligible).put("minimumFreightCharge", 100).put("handlingFee", 5)
                .put("surcharge", 2).put("taxPercent", 10);
        String location = mvc.perform(post(LISTINGS).param("providerId", PROVIDER.toString()).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON).content(listing.toString()))
                .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location");
        verify(mvc, location);
        String quoteUrl = location + "/quote";
        try {
            ObjectNode cargo = validCargo().put("departureDate", eligible).put("minimumFreightCharge", 1).put("freightRatePerWm", 1);
            ObjectNode missingCategory = cargo.deepCopy();
            missingCategory.remove("cargoCategory");
            mvc.perform(post(quoteUrl).with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content(missingCategory.toString()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail", containsString("cargo category")));
            mvc.perform(post(quoteUrl).with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content(cargo.toString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.cargoCbm").value(1.5))
                    .andExpect(jsonPath("$.metricTons").value(1.8))
                    .andExpect(jsonPath("$.chargeableWm").value(1.8))
                    .andExpect(jsonPath("$.currency").value("USD"))
                    .andExpect(jsonPath("$.freight").value("100.00"))
                    .andExpect(jsonPath("$.handlingFee").value("5.00"))
                    .andExpect(jsonPath("$.surcharge").value("2.00"))
                    .andExpect(jsonPath("$.tax").value("10.70"))
                    .andExpect(jsonPath("$.total").value("117.70"));
            mvc.perform(post(quoteUrl).with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON)
                            .content(validCargo().put("quantity", 0).toString()))
                    .andExpect(status().isBadRequest());
            mvc.perform(put(location).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON)
                            .content(listing.put("status", "DRAFT").toString()))
                    .andExpect(status().isOk());
            mvc.perform(post(quoteUrl).with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content(cargo.toString()))
                    .andExpect(status().isNotFound());
        } finally {
            mvc.perform(delete(location).with(as(Role.ADMIN))).andExpect(status().isNoContent());
        }
    }

    @Test
    void calculatesCbmAndMatchesOnlyAvailableListingsWithEnoughVolumeAndWeight() throws Exception {
        LocalDate departure = LocalDate.now(ZoneId.of("Asia/Calcutta")).plusDays(10);
        ObjectNode fitting = validListing().put("availableCbm", 1.5).put("availableWeightKg", 1800)
                .put("providerName", "Test Shipping").put("originPort", " india ").put("departureDate", departure.toString());
        List<String> locations = new ArrayList<>();
        try {
            for (ObjectNode listing : List.of(fitting,
                    fitting.deepCopy().put("availableCbm", 1.49),
                    fitting.deepCopy().put("availableWeightKg", 1799),
                    fitting.deepCopy().put("status", "DRAFT"),
                    fitting.deepCopy().put("departureDate", departure.plusDays(1).toString()),
                    fitting.deepCopy().put("originPort", "Mumbai"),
                    fitting.deepCopy().put("destinationPort", "Tokyo"))) {
                listing.put("voyageNumber", java.util.UUID.randomUUID().toString());
                locations.add(mvc.perform(post(LISTINGS).param("providerId", PROVIDER.toString()).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON).content(listing.toString()))
                        .andExpect(status().isCreated()).andReturn().getResponse().getHeader("Location"));
                if (listing.path("status").asText().equals("PENDING_VERIFICATION")) verify(mvc, locations.getLast());
            }
            ObjectNode cargo = validSearch().put("departureDate", departure.toString());
            mvc.perform(post(LISTINGS + "/search").with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content(cargo.toString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.cargoCbm").value(1.5))
                    .andExpect(jsonPath("$.matches.length()").value(1))
                    .andExpect(jsonPath("$.matches[0].providerName").value("Test Shipping"))
                    .andExpect(jsonPath("$.matches[0].freightRatePerWm").value(47.25));

            cargo.put("grossWeightKg", 1801);
            mvc.perform(post(LISTINGS + "/search").with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content(cargo.toString()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.matches").isEmpty());
        } finally {
            for (String location : locations) {
                mvc.perform(delete(location).with(as(Role.ADMIN))).andExpect(status().isNoContent());
            }
        }
    }

    @Test
    void rejectsInvalidCargoSearches() throws Exception {
        ObjectNode missingDate = validSearch();
        missingDate.remove("departureDate");
        for (ObjectNode cargo : List.of(missingDate, validSearch().put("quantity", 1.5),
                validSearch().put("lengthCm", 0), validSearch().put("grossWeightKg", -1),
                validSearch().put("destinationPort", "India"))) {
            mvc.perform(post(LISTINGS + "/search").with(as(Role.CUSTOMER)).contentType(MediaType.APPLICATION_JSON).content(cargo.toString()))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void enforcesTwoCalendarDaysAtCalcuttaMidnight() throws Exception {
        doReturn(Instant.parse("2029-12-31T18:29:59Z")).when(clock).instant();
        search(validSearch().put("departureDate", "2030-01-02")).andExpect(status().isOk());

        doReturn(Instant.parse("2029-12-31T18:30:00Z")).when(clock).instant();
        for (String day : List.of("2029-12-31", "2030-01-01", "2030-01-02")) {
            search(validSearch().put("departureDate", day)).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail", containsString("two days in advance")));
        }
        search(validSearch().put("departureDate", "2030-01-03")).andExpect(status().isOk());
    }

    @Test
    void requiresListedCountriesAndCargoCategory() throws Exception {
        for (String field : List.of("originPort", "destinationPort", "cargoCategory")) {
            String detail = field.equals("cargoCategory") ? "cargo category" : "country";
            for (String value : List.of("", "unlisted", "liquids")) {
                search(validSearch().put(field, value)).andExpect(status().isBadRequest())
                        .andExpect(jsonPath("$.detail", containsString(detail)));
            }
            ObjectNode missing = validSearch();
            missing.remove(field);
            search(missing).andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail", containsString(detail)));
        }
        search(validSearch().put("destinationPort", "India")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail", containsString("must differ")));

        var options = json.readTree(new org.springframework.core.io.ClassPathResource("finder-search.json").getURL());
        for (var country : options.get("countries")) {
            String destination = country.asText().equals("Singapore") ? "India" : "Singapore";
            search(validSearch().put("originPort", country.asText()).put("destinationPort", destination))
                    .andExpect(status().isOk());
        }
        for (var category : options.get("cargoCategories")) {
            search(validSearch().put("cargoCategory", category.get("label").asText())).andExpect(status().isOk());
        }
    }

    private org.springframework.test.web.servlet.ResultActions search(ObjectNode cargo) throws Exception {
        return mvc.perform(post(LISTINGS + "/search").with(as(Role.CUSTOMER))
                .contentType(MediaType.APPLICATION_JSON).content(cargo.toString()));
    }

    private ObjectNode validSearch() {
        return validCargo().put("originPort", "India").put("destinationPort", "Singapore")
                .put("departureDate", LocalDate.now(ZoneId.of("Asia/Calcutta")).plusDays(10).toString());
    }

    private ObjectNode validCargo() {
        return json.createObjectNode()
                .put("originPort", " chennai ").put("destinationPort", "SINGAPORE")
                .put("cargoCategory", "Furniture")
                .put("departureDate", "2030-06-20")
                .put("lengthCm", "100").put("widthCm", "50").put("heightCm", "50")
                .put("quantity", "6").put("grossWeightKg", "1800");
    }

    private ObjectNode validListing() {
        ObjectNode listing = json.createObjectNode();
        addProof(listing);
        return listing
                .put("originPort", " Chennai ")
                .put("destinationPort", "Singapore")
                .put("departureDate", "2030-06-20")
                .put("availableCbm", 8.5)
                .put("availableWeightKg", 1800)
                .put("currency", "usd")
                .put("freightRatePerWm", 47.25)
                .put("status", "PENDING_VERIFICATION");
    }

    private void reject(ObjectNode listing) throws Exception {
        mvc.perform(post(LISTINGS).param("providerId", PROVIDER.toString()).with(as(Role.ADMIN)).contentType(MediaType.APPLICATION_JSON).content(listing.toString()))
                .andExpect(status().isBadRequest());
    }
}
