/**
 * The upgrade engine: device state machine, campaign rules and scheduling. No Spring, no network
 * I/O. Persistence, shared state and locking come in through {@link com.example.fwc.core.CampaignStore},
 * {@link com.example.fwc.core.LiveState} and {@link com.example.fwc.core.EngineLock}.
 */
package com.example.fwc.core;
