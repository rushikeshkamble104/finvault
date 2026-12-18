package com.finvault.holdings;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/holdings")
public class HoldingController {

    private static final Set<String> VALID_TYPES = Set.of("BANK", "FD", "RD", "STOCK", "MF");
    private final HoldingRepository repository;

    public HoldingController(HoldingRepository repository) {
        this.repository = repository;
    }

    @GetMapping
    public List<HoldingEntity> list(@RequestParam(required = false) String assetType) {
        if (assetType != null && !assetType.isBlank()) {
            return repository.findByAssetTypeOrderByCurrentValueDesc(assetType.toUpperCase());
        }
        return repository.findAllByOrderByAssetTypeAscCurrentValueDesc();
    }

    @PostMapping
    public ResponseEntity<?> create(@Valid @RequestBody HoldingRequest req) {
        String type = req.assetType().toUpperCase();
        if (!VALID_TYPES.contains(type)) {
            return ResponseEntity.badRequest().body("assetType must be one of " + VALID_TYPES);
        }
        HoldingEntity entity = new HoldingEntity();
        applyFields(entity, type, req);
        entity.setSource(req.source() == null || req.source().isBlank() ? "MANUAL" : req.source().toUpperCase());
        return ResponseEntity.status(HttpStatus.CREATED).body(repository.save(entity));
    }

    @PutMapping("/{id}")
    public ResponseEntity<?> update(@PathVariable Long id, @Valid @RequestBody HoldingRequest req) {
        String type = req.assetType().toUpperCase();
        if (!VALID_TYPES.contains(type)) {
            return ResponseEntity.badRequest().body("assetType must be one of " + VALID_TYPES);
        }
        return repository.findById(id)
                .map(entity -> {
                    applyFields(entity, type, req);
                    return ResponseEntity.ok(repository.save(entity));
                })
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        if (!repository.existsById(id)) {
            return ResponseEntity.notFound().build();
        }
        repository.deleteById(id);
        return ResponseEntity.noContent().build();
    }

    private void applyFields(HoldingEntity entity, String type, HoldingRequest req) {
        entity.setAssetType(type);
        entity.setInstitution(req.institution().trim());
        entity.setName(req.name().trim());
        entity.setAccountRef(req.accountRef());
        entity.setCurrentValue(req.currentValue());
        entity.setInvestedValue(req.investedValue() != null ? req.investedValue() : req.currentValue());
        entity.setInterestRate(req.interestRate());
        entity.setMaturityDate(req.maturityDate());
    }

    public record HoldingRequest(
            @NotBlank String assetType,
            @NotBlank String institution,
            @NotBlank String name,
            String accountRef,
            @NotNull BigDecimal currentValue,
            BigDecimal investedValue,
            BigDecimal interestRate,
            LocalDate maturityDate,
            String source
    ) {
    }
}
