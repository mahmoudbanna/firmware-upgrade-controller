package com.example.fwc.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

/** Spring Data repository for {@link CampaignEntity}; only the inherited CRUD methods are used. */
public interface CampaignRepository extends JpaRepository<CampaignEntity, String> {}
