package com.cargoshare;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/provider/listings/evidence")
class EvidenceController {
    enum Kind {
        PROOF, PHOTO, INVOICE, PACKING_LIST, CARGO_PHOTO, VIDEO, ADDITIONAL;
        boolean cargo() { return this != PROOF && this != PHOTO; }
    }
    @Document("verification_files")
    record Evidence(@Id UUID id, UUID ownerId, Kind kind, String contentType, Instant timestamp, String filename, Long size, byte[] bytes) {}
    record Reference(UUID id, Instant timestamp) {}
    private final MongoTemplate mongo;
    private final Clock clock;

    EvidenceController(MongoTemplate mongo, Clock clock) {
        this.mongo = mongo;
        this.clock = clock;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Reference upload(@RequestParam Kind kind, @RequestParam MultipartFile file) throws IOException {
        var actor = AuthService.Identity.current();
        if (kind.cargo() != (actor.role() == Role.CUSTOMER))
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Upload a file for your workflow.");
        if (file.isEmpty() || file.getSize() > 5L * 1024 * 1024)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a file between 1 byte and 5 MB.");
        byte[] bytes = file.getBytes();
        String type = detect(bytes);
        boolean allowed = switch (kind) {
            case CARGO_PHOTO, PHOTO -> type.startsWith("image/");
            case VIDEO -> type.equals("video/mp4");
            default -> type.startsWith("image/") || type.equals("application/pdf");
        };
        if (!allowed) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unsupported file format for " + kind + ".");
        String filename = file.getOriginalFilename();
        if (filename == null || filename.length() > 255) filename = kind.name();
        var fileRecord = mongo.insert(new Evidence(UUID.randomUUID(), actor.id(), kind, type, clock.instant(),
                filename, file.getSize(), bytes));
        return new Reference(fileRecord.id(), fileRecord.timestamp());
    }

    private static String detect(byte[] bytes) {
        if (starts(bytes, 0xff, 0xd8, 0xff)) return "image/jpeg";
        if (starts(bytes, 137, 80, 78, 71, 13, 10, 26, 10)) return "image/png";
        if (starts(bytes, 37, 80, 68, 70, 45)) return "application/pdf";
        if (bytes.length >= 16 && java.nio.ByteBuffer.wrap(bytes).getInt() >= 16
                && java.nio.ByteBuffer.wrap(bytes).getInt() <= bytes.length
                && new String(bytes, 4, 4, java.nio.charset.StandardCharsets.US_ASCII).equals("ftyp")
                && java.util.Set.of("isom", "iso2", "mp41", "mp42", "avc1", "M4V ").contains(
                    new String(bytes, 8, 4, java.nio.charset.StandardCharsets.US_ASCII))) return "video/mp4";
        return "";
    }

    private static boolean starts(byte[] bytes, int... signature) {
        if (bytes.length < signature.length) return false;
        for (int i = 0; i < signature.length; i++) if ((bytes[i] & 255) != signature[i]) return false;
        return true;
    }

    void requireReference(UUID id, Kind kind, UUID owner) {
        if (id == null || !mongo.exists(Query.query(Criteria.where("_id").is(id).and("kind").is(kind)
                .and("ownerId").in(owner, AuthService.Identity.current().id())), Evidence.class))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Upload evidence for this record.");
    }

    private boolean canDownload(Evidence item, AuthService.Identity actor) {
        if (actor.role() == Role.ADMIN || actor.id().equals(item.ownerId())) return true;
        if (item.kind() == Kind.PROOF) {
            return actor.role() == Role.PROVIDER && mongo.exists(Query.query(Criteria.where("providerId").is(actor.id()).orOperator(
                    Criteria.where("proofRef").is(item.id()), Criteria.where("authorizationRef").is(item.id()))), ProviderListingController.Listing.class);
        }
        if (item.kind().cargo()) {
            String field = switch (item.kind()) {
                case INVOICE -> "invoice";
                case PACKING_LIST -> "packingList";
                case VIDEO -> "video";
                case CARGO_PHOTO -> "photos";
                case ADDITIONAL -> "additional";
                default -> throw new IllegalStateException();
            };
            return actor.role() == Role.PROVIDER && mongo.exists(Query.query(Criteria.where("providerId").is(actor.id())
                    .and("cargoReview.documents." + field).is(item.id())), ProviderListingController.Booking.class);
        }
        String participant = actor.role() == Role.CUSTOMER ? "customerId" : "providerId";
        return mongo.exists(Query.query(Criteria.where("handovers.photoRefs").is(item.id())
                .and(participant).is(actor.id())), ProviderListingController.Booking.class);
    }

    @GetMapping("/{id}")
    ResponseEntity<byte[]> download(@PathVariable UUID id) {
        var actor = AuthService.Identity.current();
        Evidence item = mongo.findById(id, Evidence.class);
        if (item == null || !canDownload(item, actor))
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Evidence not found.");
        String extension = switch (item.contentType()) {
            case "video/mp4" -> ".mp4";
            case "image/png" -> ".png";
            case "image/jpeg" -> ".jpg";
            default -> ".pdf";
        };
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"evidence-" + id + extension + "\"")
                .contentType(MediaType.parseMediaType(item.contentType())).body(item.bytes());
    }
}
