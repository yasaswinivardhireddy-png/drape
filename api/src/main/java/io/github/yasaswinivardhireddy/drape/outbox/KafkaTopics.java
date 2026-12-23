package io.github.yasaswinivardhireddy.drape.outbox;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopics {

    @Bean
    NewTopic catalogChanges(@Value("${drape.catalog.topic}") String topic,
                            @Value("${drape.catalog.partitions:6}") int partitions) {
        return TopicBuilder.name(topic).partitions(partitions).replicas(1).build();
    }

    @Bean
    NewTopic catalogChangesDeadLetter(@Value("${drape.catalog.topic}") String topic) {
        return TopicBuilder.name(topic + ".dlq").partitions(1).replicas(1).build();
    }
}
