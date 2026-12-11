package com.cargoshare;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Currency;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import com.cargoshare.Verification.*;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonUnwrapped;
import com.mongodb.MongoException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.Version;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import com.cargoshare.AuthService.Identity;

@RestController
@RequestMapping("/api/provider/listings")
class ProviderListingController {
    private static final Duration QUOTE_VALIDITY = Duration.ofMinutes(15);
    private final ListingRepository listings;
    private final QuoteRepository quotes;
    private final BookingRepository bookings;
    private final MongoWrites writes;
    private final Clock clock;
    private final Verification verification;
    private final EvidenceController evidence;
    private final FinderSearchRules finderRules;

    ProviderListingController(ListingRepository listings, QuoteRepository quotes, BookingRepository bookings,
                              MongoWrites writes, Clock clock, Verification verification,
                              EvidenceController evidence, FinderSearchRules finderRules) {
        this.finderRules = finderRules;
        this.verification = verification;
        this.evidence = evidence;
        this.listings = listings;
        this.quotes = quotes;
        this.bookings = bookings;
        this.writes = writes;
        this.clock = clock;
    }

    enum Status { DRAFT, PENDING_VERIFICATION, VERIFIED, ACTIVE, CLOSED, AVAILABLE, UNAVAILABLE }
    private static final List<Status> PUBLIC = List.of(Status.VERIFIED, Status.ACTIVE);

    enum SharingItem { IDENTITY, CARRIER_AUTHORIZATION, VESSEL, CONTAINER, SLOT, CAPACITY }

    @Document("listings")
    @CompoundIndex(name = "departure_order", def = "{'departureDate': 1, '_id': 1}")
    @CompoundIndex(name = "search_sailings", def = "{'status': 1, 'departureDate': 1, '_id': 1}")
    @CompoundIndex(name = "open_container_voyage", def = "{'containerId':1,'voyageNumber':1}", unique = true,
            partialFilter = "{'containerId': {$type:'string'}, 'voyageNumber': {$type:'string'}, 'status': {$in:['DRAFT','PENDING_VERIFICATION','VERIFIED','ACTIVE','AVAILABLE','UNAVAILABLE']}}")
    record Listing(
            @Id @JsonProperty(access = JsonProperty.Access.READ_ONLY) UUID id,
            String originPort, String destinationPort, LocalDate departureDate,
            BigDecimal availableCbm, BigDecimal availableWeightKg, String currency,
            BigDecimal freightRatePerWm, Status status, String providerName,
            @JsonProperty(access = JsonProperty.Access.READ_ONLY) boolean demo,
            BigDecimal minimumFreightCharge, BigDecimal handlingFee, BigDecimal surcharge, BigDecimal taxPercent,
            @Version @JsonProperty(access = JsonProperty.Access.READ_ONLY) Long version, @Indexed @JsonIgnore UUID providerId,
            String shipName, String imoNumber, String voyageNumber, String containerId, UUID proofRef,
            String declaration, String hsCode, Review review, String decisionReason, UUID authorizationRef, Set<SharingItem> sharingChecks) {

        Allocation allocation() { return new Allocation(shipName, imoNumber, voyageNumber, containerId); }

        Listing decision(Status next, Review result, String reason) {
            return decision(next, result, reason, sharingChecks);
        }

        Listing decision(Status next, Review result, String reason, Set<SharingItem> checks) {
            return new Listing(id, originPort, destinationPort, departureDate, availableCbm, availableWeightKg,
                    currency, freightRatePerWm, next, providerName, demo, minimumFreightCharge, handlingFee,
                    surcharge, taxPercent, version, providerId, shipName, imoNumber, voyageNumber, containerId,
                    proofRef, declaration, hsCode, result, reason, authorizationRef, checks);
        }

        Listing changeCapacity(BigDecimal cbm, BigDecimal weightKg) {
            return new Listing(id, originPort, destinationPort, departureDate, availableCbm.add(cbm),
                    availableWeightKg.add(weightKg), currency, freightRatePerWm, status, providerName, demo,
                    minimumFreightCharge, handlingFee, surcharge, taxPercent, version, providerId,
                    shipName, imoNumber, voyageNumber, containerId, proofRef, declaration, hsCode, review, decisionReason, authorizationRef, sharingChecks);
        }

        Listing validatedWithId(UUID id, boolean demo, Listing existing, UUID owner) {
            String vessel = Verification.required(shipName, 100, "ship name");
            String voyage = Verification.code(voyageNumber, 60, "voyage number");
            String container = Verification.code(containerId, 11, "container ID");
            require(Verification.validContainer(container), "Invalid ISO 6346 container number or check digit.");
            require(Verification.validImo(imoNumber), "Invalid IMO number or check digit.");
            String description = Verification.required(declaration, 500, "cargo description");
            require(hsCode != null && hsCode.matches("[0-9]{6}([0-9]{2}){0,2}"), "Enter a 6, 8 or 10 digit HS code.");
            String origin = validPort(originPort, "Origin port");
            String destination = validPort(destinationPort, "Destination port");
            require(!origin.equalsIgnoreCase(destination), "Origin and destination ports must differ.");
            require(departureDate != null, "Departure date is required.");
            require(positive(availableCbm) || unchangedCapacity(availableCbm, existing == null ? null : existing.availableCbm()),
                    "Available CBM must be greater than zero.");
            require(positive(availableWeightKg) || unchangedCapacity(availableWeightKg, existing == null ? null : existing.availableWeightKg()),
                    "Available weight must be greater than zero.");
            require(positive(freightRatePerWm), "Freight rate per W/M must be greater than zero.");
            require(status != null, "Listing status is required.");

            String code = currency == null ? "" : currency.strip().toUpperCase(Locale.ROOT);
            try {
                require(Currency.getInstance(code).getDefaultFractionDigits() >= 0,
                        "Choose a currency with a defined minor unit.");
            } catch (IllegalArgumentException exception) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter an ISO 4217 currency code.");
            }
            String provider = providerName == null ? "" : providerName.strip();
            require(provider.length() <= 100, "Provider name must contain at most 100 characters.");
            BigDecimal tax = nonNegativeOrZero(taxPercent, "Tax percentage");
            require(tax.compareTo(BigDecimal.valueOf(100)) <= 0, "Tax percentage must be at most 100.");
            return new Listing(id, origin, destination, departureDate, availableCbm,
                    availableWeightKg, code, freightRatePerWm, status,
                    provider.isBlank() ? "CargoShare provider" : provider, demo,
                    nonNegativeOrZero(minimumFreightCharge, "Minimum freight charge"),
                    nonNegativeOrZero(handlingFee, "Handling fee"),
                    nonNegativeOrZero(surcharge, "Surcharge"), tax, existing == null ? null : existing.version(), owner,
                    vessel, imoNumber, voyage, container, proofRef, description, hsCode, null, null, authorizationRef, Set.of());
        }

        boolean visibleToCustomers() {
            return PUBLIC.contains(status) && sharingAuthorized();
        }

        boolean sharingAuthorized() {
            return !demo && providerId != null && proofRef != null && authorizationRef != null
                    && (review == Review.CLEAR || review == Review.CLEARED) && sharingComplete();
        }

        boolean sharingComplete() {
            return sharingChecks != null && sharingChecks.containsAll(List.of(SharingItem.values()));
        }

        private static boolean unchangedCapacity(BigDecimal value, BigDecimal current) {
            return value != null && current != null && value.compareTo(current) == 0;
        }

        private static BigDecimal nonNegativeOrZero(BigDecimal value, String label) {
            require(value == null || value.signum() >= 0, label + " cannot be negative.");
            return value == null ? BigDecimal.ZERO : value;
        }

        private static String validPort(String value, String label) {
            String port = value == null ? "" : value.strip();
            require(!port.isBlank() && port.length() <= 100, label + " must contain 1 to 100 characters.");
            return port;
        }

        private static boolean positive(BigDecimal value) {
            return value != null && value.signum() > 0;
        }

        private static void require(boolean valid, String message) {
            if (!valid) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
            }
        }
    }

    @GetMapping
    List<Listing> list() {
        var actor = Identity.current();
        if (actor.role() == Role.PROVIDER) return listings.findByProviderIdOrderByDepartureDateAscIdAsc(actor.id());
        var all = listings.findAllByOrderByDepartureDateAscIdAsc();
        return actor.role() == Role.ADMIN ? all : all.stream().filter(Listing::visibleToCustomers).toList();
    }

    record CargoSearch(String originPort, String destinationPort, LocalDate departureDate,
                       BigDecimal lengthCm, BigDecimal widthCm, BigDecimal heightCm,
                       BigDecimal quantity, BigDecimal grossWeightKg, String cargoCategory) {}

    record SearchResult(BigDecimal cargoCbm, List<Listing> matches) {}

    enum BookingStatus { DOCUMENTATION_PENDING, REQUESTED, CORRECTION_REQUIRED, CARGO_APPROVED, CONFIRMED, LOADING_AUTHORIZED, LOADED, REJECTED, CANCELLED }
    static final List<BookingStatus> ALLOCATED = List.of(BookingStatus.CONFIRMED, BookingStatus.LOADING_AUTHORIZED, BookingStatus.LOADED);
    static final List<BookingStatus> OPEN = List.of(BookingStatus.DOCUMENTATION_PENDING, BookingStatus.REQUESTED,
            BookingStatus.CORRECTION_REQUIRED, BookingStatus.CARGO_APPROVED);

    record BookingRequest(UUID quoteId, CargoReview.Documents documents) {
        BookingRequest(UUID quoteId) { this(quoteId, null); }
    }

    record EstimatedQuote(UUID quoteId, Instant expiresAt, @JsonUnwrapped LclPricing.Quote pricing) {}

    @Document("quotes")
    record IssuedQuote(@Id UUID id, UUID listingId, String providerName, CargoSearch cargo, EstimatedQuote estimate, @JsonIgnore UUID customerId, @JsonIgnore UUID providerId, Allocation allocation) {}

    @Document("bookings")
    @CompoundIndex(name = "listing_status", def = "{'listingId': 1, 'status': 1}")
    @CompoundIndex(name = "booking_history", def = "{'createdAt': -1, '_id': -1}")
    record Booking(@Id UUID id, UUID listingId, @Indexed(unique = true) UUID quoteId,
                   String customerName, String providerName,
                   CargoSearch cargo, BigDecimal totalCbm,
                   LclPricing.Quote estimatedQuote, BookingStatus status, @JsonIgnore Instant createdAt,
                   @Indexed @JsonIgnore UUID customerId, @Indexed @JsonIgnore UUID providerId,
                   Allocation allocation, List<Handover> handovers, Boolean adminReview, CargoReview cargoReview) {
        Booking withStatus(BookingStatus next) { return reviewed(next, cargoReview); }

        Booking reviewed(BookingStatus next, CargoReview cargoReview) {
            return new Booking(id, listingId, quoteId, customerName, providerName, cargo, totalCbm, estimatedQuote, next, createdAt, customerId, providerId,
                    allocation, handovers, adminReview, cargoReview);
        }
    }

    @GetMapping("/bookings")
    List<Booking> bookingHistory() {
        var actor = Identity.current();
        return switch (actor.role()) {
            case ADMIN -> bookings.findAllByOrderByCreatedAtDescIdDesc();
            case CUSTOMER -> bookings.findByCustomerIdOrderByCreatedAtDescIdDesc(actor.id());
            case PROVIDER -> bookings.findByProviderIdOrderByCreatedAtDescIdDesc(actor.id());
        };
    }

    @PostMapping("/{id}/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    Booking requestBooking(@PathVariable UUID id, @RequestBody BookingRequest request) {
        return writes.transaction(() -> createBooking(id, request));
    }

    private Booking createBooking(UUID id, BookingRequest request) {
        var customer = Identity.current();
        Listing listing = customerListing(id);
        Listing.require(request.quoteId() != null, "An estimated quote ID is required.");
        IssuedQuote quote = quotes.findById(request.quoteId()).orElse(null);
        if (quote == null || !customer.id().equals(quote.customerId()) || !quote.listingId().equals(id)
                || !Objects.equals(quote.providerId(), listing.providerId()) || bookings.existsByQuoteId(request.quoteId())) {
            throw conflict("Calculate a new quote for this listing before requesting a booking.");
        }
        finderRules.validateDeparture(listing.departureDate(), clock);
        Instant now = clock.instant();
        if (!now.isBefore(quote.estimate().expiresAt())) {
            throw conflict("This quote has expired. Calculate a new quote before requesting a booking.");
        }
        if (!listing.allocation().equals(quote.allocation()) || !quote.providerName().equals(listing.providerName()) || !validateCargo(quote.cargo()).fits(listing)) {
            throw conflict("The listing no longer matches this quote or has insufficient capacity.");
        }
        LclPricing.Quote pricing = quote.estimate().pricing();
        // Advance the listing version so a concurrent edit or deletion cannot race this request.
        listings.save(listing);
        var review = new CargoReview();
        review.finderEmail = customer.email();
        if (request.documents() != null) review.submit(request.documents(), customer.id(), evidence, verification,
                finderRules.requiresAdminReview(quote.cargo().cargoCategory()));
        Booking saved = bookings.insert(new Booking(UUID.randomUUID(), id, request.quoteId(), customer.name(),
                quote.providerName(), quote.cargo(), pricing.cargoCbm(), pricing, review.documents == null ? BookingStatus.DOCUMENTATION_PENDING : BookingStatus.REQUESTED, now, customer.id(), listing.providerId(),
                listing.allocation(), List.of(), false, review));
        verification.audit("CONTAINER_ASSIGNED", saved.id(), null, saved.allocation());
        if (review.documents != null)
            verification.audit("CARGO_SUBMITTED", saved.id(), null, Map.of("reason", "Finder declared cargo and submitted documents", "status", saved.status()));
        return saved;
    }

    @PostMapping("/bookings/{id}/confirm")
    Booking confirm(@PathVariable UUID id) {
        return writes.transaction(() -> confirmBooking(id));
    }

    private Booking confirmBooking(UUID id) {
        Booking booking = authorizedBooking(id, false);
        if (booking.status() != BookingStatus.CARGO_APPROVED || booking.cargoReview() == null)
            throw conflict("Provider cargo approval is required before confirmation.");
        booking.cargoReview().requireReady();
        if (finderRules.requiresAdminReview(booking.cargo().cargoCategory()) && Identity.current().role() != Role.ADMIN)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "An Admin must confirm this cargo category.");
        Listing listing = findListing(booking.listingId());
        finderRules.validateDeparture(listing.departureDate(), clock);
        verification.lockApprovedOwner(listing.providerId());
        if (!Objects.equals(listing.providerId(), booking.providerId()) || !listing.visibleToCustomers() || !listing.allocation().equals(booking.allocation()) || !booking.providerName().equals(listing.providerName()) || !validateCargo(booking.cargo()).fits(listing)) {
            throw conflict("The listing no longer matches this booking or has insufficient capacity.");
        }
        listings.save(listing.changeCapacity(booking.totalCbm().negate(),
                booking.cargo().grossWeightKg().negate()));
        verification.audit("ALLOCATED", id, null, Map.of("allocation", booking.allocation(),
                "reason", "Approved cargo fits the verified sailing and meets the advance booking cutoff"));
        return saveStatus(booking, BookingStatus.CONFIRMED);
    }

    record Revision(Long revision, String reason, Boolean additionalRequired) {}
    record Submission(Long revision, CargoReview.Documents documents) {}
    record CargoCheck(Long revision, CargoReview.Item item, Boolean complete) {}
    record Clearance(Long revision, String inspector, String authority, String clearanceReference, Instant inspectedAt) {}

    private CargoReview currentReview(Booking booking, Long revision) {
        var review = booking.cargoReview() == null ? new CargoReview() : booking.cargoReview();
        if (!Objects.equals(revision, review.revision)) throw conflict("The cargo review changed. Refresh and review the current documents.");
        return review;
    }

    private Booking recordReview(Booking booking, CargoReview review, BookingStatus next, String action, String reason) {
        review.revision++;
        verification.audit("CARGO_" + action, booking.id(), booking.status(),
                Map.of("status", next, "reason", reason, "revision", review.revision));
        return bookings.save(booking.reviewed(next, review));
    }

    @PostMapping("/bookings/{id}/documents")
    Booking documents(@PathVariable UUID id, @RequestBody Submission input) {
        return writes.transaction(() -> {
            Booking booking = authorizedBooking(id, true);
            if (!OPEN.contains(booking.status())) throw conflict("Documentation is locked after allocation or closure.");
            var review = currentReview(booking, input.revision());
            Listing.require(input.documents() != null, "Supply the cargo documentation.");
            review.submit(input.documents(), booking.customerId(), evidence, verification,
                    finderRules.requiresAdminReview(booking.cargo().cargoCategory()));
            review.finderEmail = Identity.current().email();
            return recordReview(booking, review, BookingStatus.REQUESTED, "SUBMITTED", "Finder submitted revised evidence");
        });
    }

    @PostMapping("/bookings/{id}/check")
    Booking cargoCheck(@PathVariable UUID id, @RequestBody CargoCheck input) {
        return writes.transaction(() -> {
            Booking booking = authorizedBooking(id, false);
            var review = currentReview(booking, input.revision());
            if (booking.status() != BookingStatus.REQUESTED || review.documents == null) throw conflict("Cargo must be under review.");
            Listing.require(input.item() != null && input.complete() != null, "Select a verification item.");
            if (input.item() == CargoReview.Item.INSPECTION && input.complete() && review.inspection == null)
                throw conflict("Record the authorized inspection and clearance first.");
            if (input.complete()) review.checks.add(input.item()); else review.checks.remove(input.item());
            return recordReview(booking, review, booking.status(), input.item().name(),
                    input.complete() ? "Provider verified item" : "Provider reopened item");
        });
    }

    @PostMapping("/bookings/{id}/inspection")
    Booking inspection(@PathVariable UUID id, @RequestBody Clearance input) {
        return writes.transaction(() -> {
            Booking booking = authorizedBooking(id, false);
            var review = currentReview(booking, input.revision());
            if (booking.status() != BookingStatus.REQUESTED && booking.status() != BookingStatus.CONFIRMED)
                throw conflict("Inspection requires a booking under review or awaiting loading clearance.");
            var now = clock.instant();
            Listing.require(input.inspectedAt() != null && !input.inspectedAt().isAfter(now), "Record the completed inspection time.");
            review.inspection = new CargoReview.Inspection(Verification.required(input.inspector(), 120, "inspector name"),
                    Verification.required(input.authority(), 160, "authorizing organization"),
                    Verification.required(input.clearanceReference(), 160, "clearance reference"), input.inspectedAt(), Identity.current().id(), now);
            review.checks.add(CargoReview.Item.INSPECTION);
            return recordReview(booking, review, booking.status(), "INSPECTION", review.inspection.clearanceReference());
        });
    }

    @PostMapping("/bookings/{id}/{action:approve|correct|reject|clear|deny|flag|authorize}")
    Booking cargoDecision(@PathVariable UUID id, @PathVariable String action, @RequestBody(required = false) Revision input) {
        return writes.transaction(() -> {
            Booking booking = authorizedBooking(id, false);
            if (input == null) throw conflict("Refresh the booking before recording a decision.");
            var review = currentReview(booking, input.revision());
            BookingStatus next = booking.status();
            String reason;
            if (action.equals("authorize")) {
                if (next != BookingStatus.CONFIRMED || booking.allocation() == null || review.inspection == null
                        || !review.checks.contains(CargoReview.Item.INSPECTION) || Boolean.TRUE.equals(booking.adminReview())
                        || (review.safety != Review.CLEARED && review.safety != Review.CLEAR))
                    throw conflict("A confirmed allocation and authorized physical clearance are required.");
                lockSharingForLoading(booking);
                reason = review.inspection.clearanceReference();
                next = BookingStatus.LOADING_AUTHORIZED;
            } else {
                if (!OPEN.contains(next) || next == BookingStatus.DOCUMENTATION_PENDING)
                    throw conflict("Submit documentation before review or reopen a pending request.");
                switch (action) {
                    case "approve" -> {
                        if (next != BookingStatus.REQUESTED) throw conflict("Cargo must be under provider review.");
                        review.requireReady();
                        reason = "Provider verified cargo and inspection clearance";
                        next = BookingStatus.CARGO_APPROVED;
                    }
                    case "clear", "deny" -> {
                        if (review.safety != Review.REQUIRED) throw conflict("There is no open cargo restriction.");
                        reason = Verification.required(input.reason(), 500, "Admin safety decision reason");
                        review.safety = action.equals("clear") ? Review.CLEARED : Review.DENIED;
                        if (review.safety == Review.DENIED) next = BookingStatus.REJECTED;
                    }
                    case "flag" -> {
                        reason = Verification.required(input.reason(), 500, "safety review reason");
                        review.safety = Review.REQUIRED;
                        review.checks.remove(CargoReview.Item.COMPATIBILITY);
                        if (next == BookingStatus.CARGO_APPROVED) next = BookingStatus.REQUESTED;
                    }
                    case "correct", "reject" -> {
                        reason = Verification.required(input.reason(), 500, "decision reason");
                        if (Boolean.TRUE.equals(input.additionalRequired())) review.additionalRequired = true;
                        next = action.equals("reject") ? BookingStatus.REJECTED : BookingStatus.CORRECTION_REQUIRED;
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
            review.reason = reason;
            return recordReview(booking, review, next, action.toUpperCase(Locale.ROOT), reason);
        });
    }

    @PostMapping("/bookings/{id}/cancel")
    Booking cancel(@PathVariable UUID id) {
        return writes.transaction(() -> cancelBooking(id));
    }

    private Booking cancelBooking(UUID id) {
        Booking booking = authorizedBooking(id, true);
        if (booking.status() == BookingStatus.CANCELLED) {
            return booking;
        }
        if (booking.status() == BookingStatus.REJECTED) {
            throw conflict("A rejected booking cannot be cancelled.");
        }
        if (ALLOCATED.contains(booking.status())) {
            if (booking.status() == BookingStatus.LOADED || booking.handovers() != null && !booking.handovers().isEmpty())
                throw conflict("Loading has been recorded. This capacity cannot be released by cancellation.");
            Listing listing = findListing(booking.listingId());
            verification.audit("ALLOCATION_RELEASED", id, booking.allocation(), null);
            listings.save(listing.changeCapacity(booking.totalCbm(), booking.cargo().grossWeightKg()));
        }
        return saveStatus(booking, BookingStatus.CANCELLED);
    }

    private Booking authorizedBooking(UUID id, boolean allowFinder) {
        var actor = Identity.current();
        return bookings.findById(id).filter(booking -> switch (actor.role()) {
            case ADMIN -> true;
            case PROVIDER -> actor.id().equals(booking.providerId());
            case CUSTOMER -> allowFinder && actor.id().equals(booking.customerId());
        }).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found."));
    }

    private Booking saveStatus(Booking booking, BookingStatus status) {
        return bookings.save(booking.withStatus(status));
    }

    @PostMapping("/search")
    SearchResult search(@RequestBody CargoSearch cargo) {
        finderRules.validateSearch(cargo, clock);
        CargoMatch cargoMatch = validateCargo(cargo);
        List<Listing> sailings = listings.findByStatusInAndDepartureDateOrderByIdAsc(PUBLIC, cargoMatch.departureDate());
        return new SearchResult(cargoMatch.cbm(), sailings.stream().filter(Listing::visibleToCustomers).filter(cargoMatch::fits).toList());
    }

    @PostMapping("/{id}/quote")
    EstimatedQuote quote(@PathVariable UUID id, @RequestBody CargoSearch cargo) {
        Listing listing = customerListing(id);
        UUID customerId = Identity.current().id();
        finderRules.validateCategory(cargo.cargoCategory());
        finderRules.validateDeparture(listing.departureDate(), clock);
        LclPricing.Quote pricing = quoteMatch(validateCargo(cargo), listing);
        Instant expiresAt = clock.instant().plus(QUOTE_VALIDITY).truncatedTo(ChronoUnit.MILLIS);
        EstimatedQuote estimate = new EstimatedQuote(UUID.randomUUID(), expiresAt, pricing);
        quotes.insert(new IssuedQuote(estimate.quoteId(), id, listing.providerName(), cargo, estimate, customerId, listing.providerId(), listing.allocation()));
        return estimate;
    }

    private static LclPricing.Quote quoteMatch(CargoMatch cargoMatch, Listing listing) {
        if (!cargoMatch.fits(listing)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This listing no longer matches your cargo search.");
        }
        return LclPricing.calculate(cargoMatch.cbm(), cargoMatch.grossWeightKg(), listing);
    }

    private record CargoMatch(String origin, String destination, LocalDate departureDate,
                              BigDecimal cbm, BigDecimal grossWeightKg) {
        boolean fits(Listing listing) {
            return listing.visibleToCustomers()
                    && listing.originPort().equalsIgnoreCase(origin)
                    && listing.destinationPort().equalsIgnoreCase(destination)
                    && listing.departureDate().equals(departureDate)
                    && listing.availableCbm().compareTo(cbm) >= 0
                    && listing.availableWeightKg().compareTo(grossWeightKg) >= 0;
        }
    }

    private static CargoMatch validateCargo(CargoSearch cargo) {
        String origin = Listing.validPort(cargo.originPort(), "Origin port");
        String destination = Listing.validPort(cargo.destinationPort(), "Destination port");
        Listing.require(!origin.equalsIgnoreCase(destination), "Origin and destination must differ.");
        Listing.require(cargo.departureDate() != null, "Preferred departure date is required.");
        Listing.require(Listing.positive(cargo.lengthCm()) && Listing.positive(cargo.widthCm())
                && Listing.positive(cargo.heightCm()), "Cargo dimensions must be greater than zero.");
        Listing.require(Listing.positive(cargo.quantity()) && cargo.quantity().stripTrailingZeros().scale() <= 0,
                "Number of packages must be a positive whole number.");
        Listing.require(Listing.positive(cargo.grossWeightKg()), "Total gross weight must be greater than zero.");

        BigDecimal cbm = cargo.lengthCm().multiply(cargo.widthCm()).multiply(cargo.heightCm())
                .multiply(cargo.quantity()).movePointLeft(6);
        return new CargoMatch(origin, destination, cargo.departureDate(), cbm, cargo.grossWeightKg());
    }

    @PostMapping
    ResponseEntity<Listing> create(@RequestBody Listing input, @RequestParam(required = false) UUID providerId) {
        UUID id = UUID.randomUUID();
        var actor = Identity.current();
        if (actor.role() == Role.PROVIDER && providerId != null && !actor.id().equals(providerId))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Choose your own provider account.");
        UUID owner = actor.role() == Role.ADMIN ? providerId : actor.id();
        Listing.require(owner != null, "Choose an approved provider for this listing.");
        Listing listing = input.validatedWithId(id, false, null, owner);
        Listing saved = writes.transaction(() -> {
            verification.lockApprovedOwner(owner);
            return listings.insert(prepare(listing, null));
        });
        return ResponseEntity.created(URI.create("/api/provider/listings/" + id)).body(saved);
    }

    @GetMapping("/{id}")
    Listing get(@PathVariable UUID id) {
        var actor = Identity.current();
        return switch (actor.role()) {
            case ADMIN -> findListing(id);
            case CUSTOMER -> customerListing(id);
            case PROVIDER -> managedListing(id);
        };
    }

    private Listing findListing(UUID id) {
        return listings.findById(id).orElseThrow(this::missing);
    }

    private Listing customerListing(UUID id) {
        return listings.findById(id).filter(Listing::visibleToCustomers).orElseThrow(this::missing);
    }

    private Listing managedListing(UUID id) {
        var actor = Identity.current();
        return listings.findById(id).filter(listing -> actor.role() == Role.ADMIN
                || (actor.role() == Role.PROVIDER && actor.id().equals(listing.providerId())))
                .orElseThrow(this::missing);
    }

    @PutMapping("/{id}")
    Listing update(@PathVariable UUID id, @RequestBody Listing input) {
        return writes.transaction(() -> updateListing(id, input));
    }

    private Listing updateListing(UUID id, Listing input) {
        Listing existing = managedListing(id);
        Listing updated = input.validatedWithId(id, existing.demo(), existing, existing.providerId());
        if (bookings.existsByListingIdAndStatusIn(id, ALLOCATED)
                && (!sameRouteAndCapacity(existing, updated) || !sameProof(existing, updated))) {
            throw conflict("Route, departure date, and available capacity are locked while bookings are confirmed.");
        }
        Listing prepared = prepare(updated, existing);
        if (prepared.status() == Status.CLOSED && bookings.existsByListingIdAndStatusIn(id, OPEN))
            throw conflict("Resolve pending booking requests before closing this container.");
        if (existing.visibleToCustomers() && !prepared.visibleToCustomers()) verification.removeContainer(existing);
        return listings.save(prepared);
    }

    private static boolean sameProof(Listing a, Listing b) {
        return a.allocation().equals(b.allocation()) && Objects.equals(a.proofRef(), b.proofRef())
                && Objects.equals(a.declaration(), b.declaration()) && Objects.equals(a.hsCode(), b.hsCode())
                && a.departureDate().equals(b.departureDate()) && a.originPort().equalsIgnoreCase(b.originPort())
                && a.destinationPort().equalsIgnoreCase(b.destinationPort());
    }

    private Listing prepare(Listing input, Listing old) {
        if (old == null || !Objects.equals(old.proofRef(), input.proofRef()))
            evidence.requireReference(input.proofRef(), EvidenceController.Kind.PROOF, input.providerId());
        if (input.authorizationRef() != null && (old == null || !Objects.equals(old.authorizationRef(), input.authorizationRef())))
            evidence.requireReference(input.authorizationRef(), EvidenceController.Kind.PROOF, input.providerId());
        boolean unchanged = old != null && sameProof(old, input) && Objects.equals(old.authorizationRef(), input.authorizationRef());
        boolean restricted = verification.restricted(input.declaration(), input.hsCode());
        Review review = restricted ? Review.REQUIRED : Review.CLEAR;
        if (restricted && unchanged && (old.review() == Review.CLEARED || old.review() == Review.DENIED))
            review = old.review();
        Status from = old == null ? Status.DRAFT : old.status();
        Status next = input.status();
        if (from == Status.CLOSED) throw conflict("Closed listings are read-only.");
        boolean writable = next == Status.DRAFT || next == Status.PENDING_VERIFICATION;
        boolean published = PUBLIC.contains(from);
        if (!writable && !(published && (next == from || next == Status.ACTIVE || (from == Status.ACTIVE && next == Status.CLOSED))))
            throw conflict("This listing transition requires Admin verification.");
        if (published && (!unchanged || review == Review.REQUIRED || !sameRouteAndCapacity(old, input)) && !writable)
            next = Status.PENDING_VERIFICATION;
        if (from != next)
            verification.audit("LISTING_STATUS", input.id(), from, next);
        boolean retain = unchanged && sameRouteAndCapacity(old, input) && (old.status() == next || published && (PUBLIC.contains(next) || next == Status.CLOSED));
        return input.decision(next, review, retain ? old.decisionReason() : null, retain ? old.sharingChecks() : Set.of());
    }

    record SharingCheck(Long version, Boolean complete) {}

    AuthService.ProviderApplication providerDetails(UUID id) { return verification.providerDetails(findListing(id).providerId()); }

    Listing checkSharing(UUID id, SharingItem item, SharingCheck input) {
        return writes.transaction(() -> {
            Listing old = findListing(id);
            if (!Objects.equals(old.version(), input.version()) || old.status() != Status.PENDING_VERIFICATION)
                throw conflict("Refresh the pending listing before reviewing it.");
            Listing.require(input.complete() != null, "Choose a verification status.");
            if (item == SharingItem.CARRIER_AUTHORIZATION && input.complete() && old.authorizationRef() == null)
                throw conflict("Request the carrier's sharing authorization from the provider.");
            var checks = new HashSet<>(old.sharingChecks() == null ? Set.of() : old.sharingChecks());
            if (input.complete()) checks.add(item); else checks.remove(item);
            verification.audit("SHARING_" + item, id, old.sharingChecks(), Map.of("reason",
                    input.complete() ? "Evidence verified" : "Check reopened", "checks", checks));
            return listings.save(old.decision(old.status(), old.review(), old.decisionReason(), checks));
        });
    }

    record Decision(Long version, String reason) {}

    Listing decide(UUID id, String action, Decision decision) {
        return writes.transaction(() -> {
            Listing old = findListing(id);
            if (!Objects.equals(decision.version(), old.version())) throw conflict("Listing changed. Refresh the review.");
            Status next = old.status();
            Review review = old.review();
            String reason = null;
            switch (action) {
                case "verify", "reject", "correct" -> {
                    if (next != Status.PENDING_VERIFICATION) throw conflict("Only pending listings can be reviewed.");
                    if (action.equals("verify")) {
                        if (!old.sharingComplete() || old.authorizationRef() == null) throw conflict("Verify carrier authorization and all sharing checks first.");
                        if (review != Review.CLEAR && review != Review.CLEARED) throw conflict("Clear the cargo review first.");
                        if (old.providerId() == null) throw conflict("A provider must own the listing.");
                        verification.lockApprovedOwner(old.providerId());
                        if (bookings.existsByAllocationContainerIdAndAllocationVoyageNumberAndListingIdNotAndStatusIn(
                                old.containerId(), old.voyageNumber(), id, ALLOCATED))
                            throw conflict("This container still has confirmed cargo on an earlier listing for this voyage.");
                        verification.addContainer(old);
                        reason = "All sharing checks verified against carrier evidence.";
                        next = Status.VERIFIED;
                    } else {
                        reason = Verification.required(decision.reason(), 500, "decision reason");
                        next = Status.DRAFT;
                    }
                }
                case "clear", "deny" -> {
                    if (review != Review.REQUIRED) throw conflict("There is no open cargo review.");
                    reason = Verification.required(decision.reason(), 500, "cargo decision reason");
                    review = action.equals("clear") ? Review.CLEARED : Review.DENIED;
                    if (review == Review.DENIED) next = Status.DRAFT;
                }
                default -> throw new ResponseStatusException(HttpStatus.NOT_FOUND);
            }
            Listing saved = listings.save(old.decision(next, review, reason, next == Status.DRAFT ? Set.of() : old.sharingChecks()));
            verification.audit("LISTING_" + action.toUpperCase(Locale.ROOT), id,
                    decisionSnapshot(old), decisionSnapshot(saved));
            return saved;
        });
    }

    private Map<String, String> decisionSnapshot(Listing listing) {
        return Map.of("status", listing.status().name(), "review", listing.review().name(),
                "reason", Objects.toString(listing.decisionReason(), ""));
    }

    @GetMapping("/voyages")
    List<Voyage> voyages() {
        return verification.voyages();
    }

    private void lockSharingForLoading(Booking booking) {
        var listing = findListing(booking.listingId());
        if (!Objects.equals(booking.providerId(), listing.providerId()) || !listing.allocation().equals(booking.allocation())
                || !listing.sharingAuthorized() || !(PUBLIC.contains(listing.status()) || listing.status() == Status.CLOSED))
            throw conflict("Review the carrier sharing authorization and container assignment first.");
        verification.lockApprovedOwner(listing.providerId());
        listings.save(listing);
    }

    record SealInput(String sealNumber, Seal status, List<UUID> photoRefs) {}

    @PostMapping("/bookings/{id}/handovers")
    Booking handover(@PathVariable UUID id, @RequestBody SealInput input) {
        return writes.transaction(() -> {
            Booking old = authorizedBooking(id, false);
            if ((old.status() != BookingStatus.LOADING_AUTHORIZED && old.status() != BookingStatus.LOADED
                    && !(old.status() == BookingStatus.CONFIRMED && old.handovers() != null && !old.handovers().isEmpty())) || old.allocation() == null ||
                    old.allocation().shipName() == null || old.allocation().containerId() == null)
                throw conflict("Record authorized inspection and loading clearance first.");
            var seal = Verification.required(input.sealNumber(), 80, "seal number");
            var photos = input.photoRefs();
            var history = new ArrayList<Handover>(old.handovers() == null ? List.of() : old.handovers());
            Listing.require(input.status() != null && photos != null && photos.size() <= 10 &&
                    (!history.isEmpty() || !photos.isEmpty()), "Record seal status and at least one loading photo at loading.");
            for (UUID photo : photos) evidence.requireReference(photo, EvidenceController.Kind.PHOTO, old.providerId());
            if (history.isEmpty()) {
                if (old.cargoReview() == null || old.cargoReview().inspection == null || Boolean.TRUE.equals(old.adminReview()))
                    throw conflict("Physical inspection clearance is required for loading.");
                lockSharingForLoading(old);
            }
            Handover previous = history.isEmpty() ? null : history.getLast();
            Seal status = input.status();
            if (previous != null && !previous.sealNumber().equals(seal) && status == Seal.SEALED) status = Seal.MISMATCH;
            var entry = new Handover(seal, status, List.copyOf(photos), clock.instant());
            history.add(entry);
            verification.audit("SEAL_HANDOVER", id, previous, entry);
            return bookings.save(new Booking(old.id(), old.listingId(), old.quoteId(), old.customerName(), old.providerName(),
                    old.cargo(), old.totalCbm(), old.estimatedQuote(), BookingStatus.LOADED, old.createdAt(), old.customerId(),
                    old.providerId(), old.allocation(), history, Boolean.TRUE.equals(old.adminReview()) || status != Seal.SEALED, old.cargoReview()));
        });
    }

    private static boolean sameRouteAndCapacity(Listing current, Listing updated) {
        return current.originPort().equalsIgnoreCase(updated.originPort())
                && current.destinationPort().equalsIgnoreCase(updated.destinationPort())
                && current.departureDate().equals(updated.departureDate())
                && current.availableCbm().compareTo(updated.availableCbm()) == 0
                && current.availableWeightKg().compareTo(updated.availableWeightKg()) == 0;
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        writes.transaction(() -> {
            Listing listing = managedListing(id);
            if (bookings.existsByListingIdAndStatusIn(id, OPEN) || bookings.existsByListingIdAndStatusIn(id, ALLOCATED)) {
                throw conflict("Resolve requested bookings and cancel confirmed bookings before deleting this listing.");
            }
            verification.removeContainer(listing);
            listings.delete(listing);
            return null;
        });
    }

    @ExceptionHandler(DuplicateKeyException.class)
    ProblemDetail duplicateBooking() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "This container and voyage or booking quote is already in use.");
    }

    @ExceptionHandler({DataAccessException.class, MongoException.class, TransactionException.class})
    ProblemDetail storageUnavailable() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Storage is temporarily unavailable. Refresh and retry.");
    }

    private static ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }

    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "Listing not found.");
    }
}
