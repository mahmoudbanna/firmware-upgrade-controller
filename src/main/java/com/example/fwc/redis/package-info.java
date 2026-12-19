/**
 * Redis implementations of the live state and the engine lock, shared by every controller
 * instance. Redis holds no data that MySQL lacks: it can be emptied and is rebuilt on the next operation.
 */
package com.example.fwc.redis;
