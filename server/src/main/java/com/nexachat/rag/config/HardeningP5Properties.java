package com.nexachat.rag.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
/**
 * Properties for Phase 5 RAG correctness and watermarking hardening toggles.
 */
@Component
@ConfigurationProperties(prefix = "nexachat.hardening.p5")
public class HardeningP5Properties {

    private boolean coverageGate = true;
    private boolean receiptWatermark = true;
    private double coverageThreshold = 0.6;

    public boolean isCoverageGate() {
        return coverageGate;
    }

    public void setCoverageGate(boolean coverageGate) {
        this.coverageGate = coverageGate;
    }

    public boolean isReceiptWatermark() {
        return receiptWatermark;
    }

    public void setReceiptWatermark(boolean receiptWatermark) {
        this.receiptWatermark = receiptWatermark;
    }

    public double getCoverageThreshold() {
        return coverageThreshold;
    }

    public void setCoverageThreshold(double coverageThreshold) {
        if (Double.isNaN(coverageThreshold) || Double.isInfinite(coverageThreshold)) {
            this.coverageThreshold = 0.6;
            return;
        }
        this.coverageThreshold = Math.max(0.1, Math.min(1.0, coverageThreshold));
    }
}
