/**
 * The upgrade engine: device state machine, campaign rules and scheduling. No Spring, no network
 * I/O. Persistence, locking and event delivery come in through {@link com.example.fwc.core.CampaignStore}.
 */
package com.example.fwc.core;
