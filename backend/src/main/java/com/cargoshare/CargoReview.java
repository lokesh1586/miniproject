package com.cargoshare;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import com.cargoshare.EvidenceController.Kind;
import com.cargoshare.Verification.Review;

/** Embedded in the booking. Only Documents is accepted from a Finder. */
class CargoReview {
    enum Item { DESCRIPTION, HS_STOCK, INVOICE, PACKING_LIST, PHOTOS, VIDEO, DIMENSIONS, COMPATIBILITY, INSPECTION }
    record Documents(String description, String hsCode, String stockCode, UUID invoice, UUID packingList,
                     List<UUID> photos, UUID video, List<UUID> additional, boolean declared) {}
    record Inspection(String inspector, String authority, String clearanceReference, Instant inspectedAt,
                      UUID recordedBy, Instant recordedAt) {}

    public Documents documents;
    public Set<Item> checks = new HashSet<>();
    public Review safety = Review.CLEAR;
    public Inspection inspection;
    public String reason;
    public String finderEmail;
    public boolean additionalRequired;
    public long revision;

    void submit(Documents next, UUID finder, EvidenceController files, Verification verification, boolean categoryFlag) {
        if (!next.declared()) throw invalid("Confirm the cargo declaration.");
        String description = Verification.required(next.description(), 2000, "detailed cargo description");
        if (next.hsCode() == null || !next.hsCode().matches("[0-9]{6}([0-9]{2}){0,2}"))
            throw invalid("Enter a 6, 8 or 10 digit HS code.");
        String stock = next.stockCode() == null ? "" : next.stockCode().strip();
        if (stock.length() > 100) throw invalid("Stock code is too long.");
        if (next.photos() == null || next.photos().isEmpty() || next.photos().size() > 10)
            throw invalid("Upload one to ten cargo photographs.");
        List<UUID> extra = next.additional() == null ? List.of() : next.additional();
        if (extra.size() > 10 || additionalRequired && extra.isEmpty())
            throw invalid("Supply the required shipment-specific documents (maximum ten).");
        files.requireReference(next.invoice(), Kind.INVOICE, finder);
        files.requireReference(next.packingList(), Kind.PACKING_LIST, finder);
        files.requireReference(next.video(), Kind.VIDEO, finder);
        for (var photo : next.photos()) files.requireReference(photo, Kind.CARGO_PHOTO, finder);
        for (var doc : extra) files.requireReference(doc, Kind.ADDITIONAL, finder);
        Documents accepted = new Documents(description, next.hsCode(), stock, next.invoice(), next.packingList(),
                List.copyOf(next.photos()), next.video(), List.copyOf(extra), true);
        if (documents != null) {
            if (documents.equals(accepted)) throw invalid("Change the declaration or replace a document before resubmitting.");
            if (!documents.description().equals(description)) checks.remove(Item.DESCRIPTION);
            if (!documents.hsCode().equals(next.hsCode()) || !Objects.equals(documents.stockCode(), stock)) checks.remove(Item.HS_STOCK);
            if (!documents.invoice().equals(next.invoice())) checks.remove(Item.INVOICE);
            if (!documents.packingList().equals(next.packingList())) checks.remove(Item.PACKING_LIST);
            if (!documents.photos().equals(next.photos())) checks.remove(Item.PHOTOS);
            if (!documents.video().equals(next.video())) checks.remove(Item.VIDEO);
        }
        checks.remove(Item.COMPATIBILITY);
        checks.remove(Item.INSPECTION);
        inspection = null;
        boolean needsReview = categoryFlag || verification.restricted(description, next.hsCode())
                || safety == Review.REQUIRED || safety == Review.CLEARED || safety == Review.DENIED;
        safety = needsReview ? Review.REQUIRED : Review.CLEAR;
        documents = accepted;
        reason = null;
    }

    void requireReady() {
        if (safety != Review.CLEAR && safety != Review.CLEARED)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Admin safety clearance is required.");
        if (documents == null || inspection == null || additionalRequired && documents.additional().isEmpty()
                || !checks.containsAll(List.of(Item.values())))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Complete every verification check and record inspection clearance.");
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
