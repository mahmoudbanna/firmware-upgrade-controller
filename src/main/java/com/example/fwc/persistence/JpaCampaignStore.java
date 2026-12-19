package com.example.fwc.persistence;

import com.example.fwc.core.CampaignStore;
import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.DeviceUpgrade;
import java.util.List;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Hibernate-backed store. Each save is its own transaction; create is atomic. */
@Component
public class JpaCampaignStore implements CampaignStore {
    private final CampaignRepository campaigns;
    private final DeviceUpgradeRepository devices;

    public JpaCampaignStore(CampaignRepository campaigns, DeviceUpgradeRepository devices) {
        this.campaigns = campaigns;
        this.devices = devices;
    }

    @Override
    @Transactional
    public void create(Campaign campaign, List<DeviceUpgrade> targets) {
        campaigns.save(CampaignEntity.from(campaign, true));
        devices.saveAll(targets.stream().map(d -> DeviceUpgradeEntity.from(campaign.id(), d, true)).toList());
    }

    @Override
    public void save(Campaign campaign) {
        campaigns.save(CampaignEntity.from(campaign, false));
    }

    @Override
    public void save(String campaignId, DeviceUpgrade device) {
        devices.save(DeviceUpgradeEntity.from(campaignId, device, false));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Campaign> campaigns() {
        return campaigns.findAll().stream().map(CampaignEntity::toModel).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<StoredDevice> devices() {
        return devices.findAll().stream().map(DeviceUpgradeEntity::toModel).toList();
    }
}
