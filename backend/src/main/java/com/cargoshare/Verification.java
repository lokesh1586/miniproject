package com.cargoshare;

import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Update;
import com.cargoshare.ProviderListingController.Listing;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
class Verification {
    enum Item { COMPANY, TAX_ID, EMAIL_DOMAIN, IDENTITY_CALL, STARTING_LIMITS }
    record Check(boolean complete, UUID adminId, Instant timestamp) {}
    enum Review { CLEAR, REQUIRED, CLEARED, DENIED }
    enum Seal { SEALED, BROKEN, MISMATCH }
    record Allocation(String shipName, String imoNumber, String voyageNumber, String containerId) {}
    record Handover(String sealNumber, Seal status, List<UUID> photoRefs, Instant timestamp) {}
    @Document("audit_events")
    @CompoundIndex(name = "target_history", def = "{'targetId':1,'timestamp':-1}")
    record Event(@Id UUID id, UUID actorId, String action, UUID targetId, Object oldValue, Object newValue, Instant timestamp) {}
    @Document("voyages")
    record Voyage(@Id String id, String shipName, String imoNumber, String voyageNumber, List<String> containers) {}

    private final MongoTemplate mongo;
    private final Clock clock;
    private final List<Pattern> words;
    private final List<String> prefixes;

    Verification(MongoTemplate mongo, Clock clock, @Value("${cargoshare.restricted.words}") String words,
                 @Value("${cargoshare.restricted.hs-prefixes}") String prefixes) {
        this.mongo = mongo;
        this.clock = clock;
        this.words = terms(words).stream().map(term -> Pattern.compile("\\b" + Pattern.quote(term) + "\\b",
                Pattern.CASE_INSENSITIVE)).toList();
        this.prefixes = terms(prefixes);
    }

    private static List<String> terms(String value) {
        return Arrays.stream(value.split(",")).map(String::strip).filter(s -> !s.isBlank()).toList();
    }

    boolean restricted(String description, String hsCode) {
        return words.stream().anyMatch(word -> word.matcher(description).find())
                || prefixes.stream().anyMatch(hsCode::startsWith);
    }

    void addContainer(Listing listing) {
        var key = listing.imoNumber() + "/" + listing.voyageNumber();
        var query = Query.query(Criteria.where("_id").is(key));
        mongo.upsert(query, new Update().setOnInsert("shipName", listing.shipName())
                .setOnInsert("imoNumber", listing.imoNumber()).setOnInsert("voyageNumber", listing.voyageNumber())
                .addToSet("containers", listing.containerId()), Voyage.class);
        var voyage = mongo.findById(key, Voyage.class);
        if (!voyage.shipName().equalsIgnoreCase(listing.shipName()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vessel name differs from the verified voyage.");
    }

    void removeContainer(Listing item) {
        if ((item.status() != ProviderListingController.Status.ACTIVE && item.status() != ProviderListingController.Status.VERIFIED)
                || item.imoNumber() == null || item.voyageNumber() == null) return;
        var key = item.imoNumber() + "/" + item.voyageNumber();
        mongo.updateFirst(Query.query(Criteria.where("_id").is(key)),
                new Update().pull("containers", item.containerId()), Voyage.class);
        mongo.remove(Query.query(Criteria.where("_id").is(key).and("containers").size(0)), Voyage.class);
    }

    List<Voyage> voyages() {
        var actor = AuthService.Identity.current();
        var voyages = mongo.findAll(Voyage.class);
        if (actor.role() == Role.ADMIN) return voyages;
        var criteria = Criteria.where("status").in("VERIFIED", "ACTIVE");
        if (actor.role() == Role.PROVIDER) criteria = criteria.and("providerId").is(actor.id());
        var eligible = mongo.find(Query.query(criteria), Listing.class).stream().filter(Listing::visibleToCustomers).toList();
        return voyages.stream().map(v -> new Voyage(v.id(), v.shipName(), v.imoNumber(), v.voyageNumber(),
                eligible.stream().filter(l -> v.imoNumber().equals(l.imoNumber()) && v.voyageNumber().equals(l.voyageNumber()))
                        .map(Listing::containerId).toList())).filter(v -> !v.containers().isEmpty()).toList();
    }

    AuthService.ProviderApplication providerDetails(UUID owner) {
        var account = mongo.findById(owner, UserAccount.class);
        if (account == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Provider not found.");
        return AuthService.ProviderApplication.of(account);
    }

    void lockApprovedOwner(UUID id) {
        var owner = mongo.findById(id, UserAccount.class);
        if (owner == null || owner.role() != Role.PROVIDER || !owner.canSignIn())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Provider must complete approval first.");
        // Serialize verification with an Admin revoking a provider check.
        mongo.updateFirst(Query.query(Criteria.where("_id").is(id)), new Update().inc("verificationRevision", 1), UserAccount.class);
    }

    void audit(String action, UUID target, Object before, Object after) {
        mongo.insert(new Event(UUID.randomUUID(), AuthService.Identity.current().id(), action, target,
                before, after, clock.instant()));
    }

    static String required(String value, int limit, String label) {
        if (value == null || value.isBlank() || value.strip().length() > limit)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Enter a valid " + label + ".");
        return value.strip();
    }

    static String code(String value, int limit, String label) {
        return required(value, limit, label).toUpperCase(Locale.ROOT);
    }

    static boolean validImo(String value) {
        if (value == null || !value.matches("[1-9][0-9]{6}")) return false;
        int sum = 0;
        for (int i = 0; i < 6; i++) sum += (value.charAt(i) - '0') * (7 - i);
        return sum % 10 == value.charAt(6) - '0';
    }

    static boolean validContainer(String value) {
        if (value == null || !value.matches("[A-Z]{3}[UJZ][0-9]{7}")) return false;
        int sum = 0;
        for (int i = 0; i < 10; i++) {
            char c = value.charAt(i);
            int digit = c - '0';
            if (i < 4) {
                int offset = c - 'A' + 10;
                digit = offset + (offset - 1) / 10; // ISO 6346 skips multiples of eleven.
            }
            sum += digit << i;
        }
        return sum % 11 % 10 == value.charAt(10) - '0';
    }
}
