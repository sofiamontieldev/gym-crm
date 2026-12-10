
package com.epam.gymcrm.integration.workload;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import org.apache.activemq.ActiveMQConnectionFactory;
import org.springframework.jms.core.JmsTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Path;

final class ClassicBroker {

    static final String PASSWORD = "local-test-fixture";

    private ClassicBroker() {
    }

    static GenericContainer<?> container() {
        // Docker reassigns dynamic host bindings on restart. The CRM connection must keep its original endpoint.
        int port = availablePort();
        return new GenericContainer<>("apache/activemq-classic:6.2.0")
                .withCopyFileToContainer(MountableFile.forHostPath(Path.of("docker/activemq/activemq.xml").toAbsolutePath()),
                        "/opt/apache-activemq/conf/activemq.xml")
                .withEnv("ACTIVEMQ_CRM_PASSWORD", PASSWORD)
                .withEnv("ACTIVEMQ_WORKLOAD_PASSWORD", PASSWORD)
                .withEnv("ACTIVEMQ_REPORTS_PASSWORD", PASSWORD)
                .withEnv("ACTIVEMQ_OPERATOR_PASSWORD", PASSWORD)
                .withExposedPorts(61616)
                .withCreateContainerCmdModifier(command -> command.getHostConfig().withPortBindings(
                        new PortBinding(Ports.Binding.bindPort(port), ExposedPort.tcp(61616))));
    }

    private static int availablePort() {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }

    static String url(GenericContainer<?> broker) {
        return "tcp://%s:%d?connectionTimeout=1000&jms.connectResponseTimeout=1000&jms.sendTimeout=1000"
                .formatted(broker.getHost(), broker.getMappedPort(61616))
                + "&jms.redeliveryPolicy.maximumRedeliveries=3&jms.redeliveryPolicy.initialRedeliveryDelay=300"
                + "&jms.redeliveryPolicy.redeliveryDelay=300&jms.prefetchPolicy.queuePrefetch=1";
    }

    static JmsTemplate operator(GenericContainer<?> broker) {
        var template = new JmsTemplate(new ActiveMQConnectionFactory("operator", PASSWORD, url(broker)));
        template.setReceiveTimeout(5000);
        return template;
    }
}
