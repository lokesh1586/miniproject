package com.cargoshare;

import java.util.UUID;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/listings")
class AdminListingController {
    private final ProviderListingController listings;

    AdminListingController(ProviderListingController listings) { this.listings = listings; }

    @GetMapping("/{id}/provider")
    AuthService.ProviderApplication provider(@PathVariable UUID id) { return listings.providerDetails(id); }

    @PutMapping("/{id}/checklist/{item}")
    ProviderListingController.Listing check(@PathVariable UUID id, @PathVariable ProviderListingController.SharingItem item,
                                             @RequestBody ProviderListingController.SharingCheck input) {
        return listings.checkSharing(id, item, input);
    }

    @PostMapping("/{id}/{action:verify|reject|correct|clear|deny}")
    ProviderListingController.Listing decide(@PathVariable UUID id, @PathVariable String action,
                                              @RequestBody ProviderListingController.Decision input) {
        return listings.decide(id, action, input);
    }
}
