package com.flashseat.auditor.api;

import com.flashseat.auditor.check.AuditReport;
import com.flashseat.auditor.check.ConsistencyAuditor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Internal only (not routed by NGINX): lets operators and the failure-test scripts read or trigger an audit. */
@RestController
@RequestMapping("/audit")
public class AuditController {

    private final ConsistencyAuditor auditor;

    public AuditController(ConsistencyAuditor auditor) {
        this.auditor = auditor;
    }

    @GetMapping
    public ResponseEntity<AuditReport> latest() {
        return ResponseEntity.of(auditor.latest());
    }

    @PostMapping("/runs")
    public AuditReport runNow() {
        return auditor.run();
    }
}
