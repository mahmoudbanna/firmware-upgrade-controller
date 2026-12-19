package com.example.fwc.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

/** Spring Data repository for {@link DeviceUpgradeEntity}; only the inherited CRUD methods are used. */
public interface DeviceUpgradeRepository extends JpaRepository<DeviceUpgradeEntity, DeviceUpgradeEntity.Key> {}
