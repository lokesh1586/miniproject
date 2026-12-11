package com.cargoshare;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class FinderSearchRules {
    private record Category(String label, boolean requiresAdminReview) {}
    private record Config(ZoneId timeZone, int leadDays, List<String> countries, List<Category> cargoCategories) {}
    private final Config config;

    FinderSearchRules(ObjectMapper json) throws IOException {
        try (var input = new ClassPathResource("finder-search.json").getInputStream()) {
            config = json.readValue(input, Config.class);
        }
    }

    void validateSearch(ProviderListingController.CargoSearch cargo, Clock clock) {
        validateCountry(cargo.originPort(), "Origin");
        validateCountry(cargo.destinationPort(), "Destination");
        validateCategory(cargo.cargoCategory());
        validateDeparture(cargo.departureDate(), clock);
    }

    void validateDeparture(LocalDate departure, Clock clock) {
        LocalDate earliest = LocalDate.ofInstant(clock.instant(), config.timeZone()).plusDays(config.leadDays());
        if (departure == null || departure.isBefore(earliest)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Bookings must be made at least two days in advance.");
        }
    }

    private void validateCountry(String value, String field) {
        if (!config.countries().contains(value)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    field + " country must be one of: " + String.join(", ", config.countries()) + ".");
        }
    }

    void validateCategory(String value) {
        if (config.cargoCategories().stream().noneMatch(option -> option.label().equals(value))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a cargo category from the Finder options.");
        }
    }

    boolean requiresAdminReview(String value) {
        return config.cargoCategories().stream().anyMatch(option -> option.requiresAdminReview() && option.label().equals(value));
    }
}
