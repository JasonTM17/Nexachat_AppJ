package com.nexachat.admin;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Minimal anonymous deployment metadata used by peer/tier checks in the Admin
 * Ops/Release dashboard. Exposes only the sanitized release identity
 * ({@code releaseSha}, {@code version}, {@code builtAt}) — never hostnames,
 * filesystem paths, environment values or credentials.
 */
@RestController
@RequestMapping("/api/v1/meta")
public class RuntimeMetaController {

    private final OpsReleaseMetadata releaseMetadata;

    public RuntimeMetaController(OpsReleaseMetadata releaseMetadata) {
        this.releaseMetadata = releaseMetadata;
    }

    @GetMapping("/runtime")
    public ResponseEntity<OpsReleaseMetadata.ReleaseMetadata> runtime() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(releaseMetadata.metadata());
    }
}
