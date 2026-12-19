package com.example.fwc.persistence;

import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.CampaignRequest;
import com.example.fwc.core.Model.CampaignStatus;
import com.example.fwc.core.Model.DeviceFilter;
import jakarta.persistence.*;
import org.springframework.data.domain.Persistable;

/**
 * Row of the {@code campaigns} table. The request is flattened into columns. Converted to and from
 * {@link Campaign}; the engine never sees this class.
 */
@Entity
@Table(name = "campaigns")
public class CampaignEntity implements Persistable<String> {
    @Id
    private String id;
    @Column(nullable = false)
    private String targetVersion;
    @Column(nullable = false)
    private String imageUrl;
    @Column(nullable = false)
    private String filterCurrentVersion;
    private int maxConcurrent;
    private double failureThresholdPercent;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private CampaignStatus status;
    private int baseSucceeded;
    private int baseFailed;
    private long createdAt;

    /** Lets Spring Data persist new rows without a SELECT, and merge existing ones. */
    @Transient
    private boolean fresh;

    protected CampaignEntity() {}

    /** @param fresh true for a new row (INSERT), false for an existing one (UPDATE) */
    static CampaignEntity from(Campaign c, boolean fresh) {
        var e = new CampaignEntity();
        e.id = c.id();
        e.targetVersion = c.request().targetVersion();
        e.imageUrl = c.request().imageUrl();
        e.filterCurrentVersion = c.request().deviceFilter().currentVersion();
        e.maxConcurrent = c.request().maxConcurrent();
        e.failureThresholdPercent = c.request().failureThresholdPercent();
        e.status = c.status();
        e.baseSucceeded = c.baseSucceeded();
        e.baseFailed = c.baseFailed();
        e.createdAt = c.createdAt();
        e.fresh = fresh;
        return e;
    }

    /** Converts back to the engine's record. */
    Campaign toModel() {
        var request = new CampaignRequest(targetVersion, imageUrl, new DeviceFilter(filterCurrentVersion),
                maxConcurrent, failureThresholdPercent);
        return new Campaign(id, request, status, baseSucceeded, baseFailed, createdAt);
    }

    @Override
    public String getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return fresh;
    }
}
