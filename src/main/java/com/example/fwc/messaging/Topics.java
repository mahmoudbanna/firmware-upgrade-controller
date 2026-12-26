package com.example.fwc.messaging;

import com.example.fwc.core.Event;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/** Creates the topics at startup if they are missing. */
@Configuration
class Topics {
    @Bean
    KafkaAdmin.NewTopics fwcTopics(@Value("${fwc.kafka.partitions}") int partitions,
                                @Value("${fwc.kafka.replication-factor}") short replicas) {
        return new KafkaAdmin.NewTopics(topic(Event.CAMPAIGNS_TOPIC, partitions, replicas),
                topic(Event.DEVICE_EVENTS_TOPIC, partitions, replicas),
                topic(Event.DEVICE_VERSIONS_TOPIC, partitions, replicas));
    }

    private static NewTopic topic(String name, int partitions, short replicas) {
        return TopicBuilder.name(name).partitions(partitions).replicas(replicas).build();
    }
}
