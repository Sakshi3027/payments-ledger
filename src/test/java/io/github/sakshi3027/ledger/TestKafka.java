package io.github.sakshi3027.ledger;

import java.io.IOException;
import java.net.ServerSocket;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;

/**
 * a single node kafka (kraft, no zookeeper) for tests. configured by hand
 * instead of testcontainers' kafka module: that one works out the advertised
 * address after the container starts and gets 0.0.0.0 on newer docker
 * versions. here the host port is picked first, so the broker can advertise
 * exactly the address clients will use.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestKafka {

    @Bean(initMethod = "start", destroyMethod = "stop")
    GenericContainer<?> kafka() throws IOException {
        int port;
        try (var s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        return new GenericContainer<>("apache/kafka:3.9.0")
                .withEnv("KAFKA_NODE_ID", "1")
                .withEnv("KAFKA_PROCESS_ROLES", "broker,controller")
                .withEnv("KAFKA_LISTENERS", "PLAINTEXT://:9092,CONTROLLER://:9093")
                .withEnv("KAFKA_ADVERTISED_LISTENERS", "PLAINTEXT://localhost:" + port)
                .withEnv("KAFKA_CONTROLLER_LISTENER_NAMES", "CONTROLLER")
                .withEnv("KAFKA_LISTENER_SECURITY_PROTOCOL_MAP", "CONTROLLER:PLAINTEXT,PLAINTEXT:PLAINTEXT")
                .withEnv("KAFKA_CONTROLLER_QUORUM_VOTERS", "1@localhost:9093")
                .withEnv("KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR", "1")
                .withEnv("KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR", "1")
                .withEnv("KAFKA_TRANSACTION_STATE_LOG_MIN_ISR", "1")
                .withEnv("KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS", "0")
                .withEnv("KAFKA_NUM_PARTITIONS", "3")
                .withCreateContainerCmdModifier(cmd -> cmd.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindPort(port), new ExposedPort(9092))))
                .waitingFor(Wait.forLogMessage(".*Kafka Server started.*", 1));
    }

    @Bean
    DynamicPropertyRegistrar kafkaProperties(GenericContainer<?> kafka) {
        return registry -> registry.add("spring.kafka.bootstrap-servers",
                () -> kafka.getEnvMap().get("KAFKA_ADVERTISED_LISTENERS").replace("PLAINTEXT://", ""));
    }
}
