package org.campusreader.plugin;

/**
 * Platform-side sink for validated envelopes (BCPP Events v1). Hosts enqueue, route,
 * retry, and dead-letter; publishers never touch subscriber dispatch directly.
 */
public interface EventPublisher {
    void publish(EventEnvelope envelope);
}
