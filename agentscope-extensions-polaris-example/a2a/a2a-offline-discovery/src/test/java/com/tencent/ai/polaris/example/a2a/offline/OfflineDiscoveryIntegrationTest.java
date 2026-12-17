/*
 * Tencent is pleased to support the open source community by making agentscope-extensions-polaris available.
 *
 * Copyright (C) 2026 Tencent. All rights reserved.
 *
 * Licensed under the BSD 3-Clause License (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://opensource.org/licenses/BSD-3-Clause
 *
 * Unless required by applicable law or agreed to in writing, software distributed
 * under the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR
 * CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */

package com.tencent.ai.polaris.example.a2a.offline;

import com.tencent.polaris.api.pojo.ServiceKey;
import com.tencent.polaris.client.pojo.Node;
import com.tencent.polaris.specification.api.v1.service.manage.ResponseProto.DiscoverResponse;
import com.tencent.polaris.specification.api.v1.service.manage.ServiceProto;
import com.tencent.polaris.test.mock.discovery.NamingServer;
import com.tencent.polaris.test.mock.discovery.NamingService;
import io.agentscope.core.util.JsonUtils;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import shade.polaris.com.google.protobuf.StringValue;
import shade.polaris.io.grpc.ForwardingServerCall.SimpleForwardingServerCall;
import shade.polaris.io.grpc.Metadata;
import shade.polaris.io.grpc.ServerCall;
import shade.polaris.io.grpc.ServerCallHandler;
import shade.polaris.io.grpc.ServerInterceptor;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class OfflineDiscoveryIntegrationTest {

    private static final String ALPHA = "echo-alpha";
    private static final String BETA = "echo-beta";
    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void listsAndCallsLiveEchoAgentsAndUpdatesWithoutRestartingSupervisor() throws Exception {
        Method addService = serviceMethod("addService", ServiceProto.Service.class);
        Method removeService = serviceMethod("removeService", ServiceKey.class);
        assumeTrue(addService != null && removeService != null, "Build with the typed-discovery Polaris SDK");

        NamingServer naming = startNamingServer();
        String namespace = "offline-demo-" + UUID.randomUUID();
        try (var supervisor = start("supervisor", "offline-supervisor", 0, naming, namespace)) {
            int supervisorPort = ((WebServerApplicationContext) supervisor).getWebServer().getPort();
            markAgentService(addService, naming, namespace, ALPHA);
            assertEquals(List.of(), listedNames(supervisorPort, "/Agent-list"));
            assertStatus(404, request(supervisorPort, "/Agent/" + ALPHA, null));
            assertStatus(400, request(supervisorPort, "/Agent", Map.of("message", "missing name")));

            try (var alpha = start("echo", ALPHA, freePort(), naming, namespace)) {
                assertNull(alpha.getEnvironment().getProperty("server.address"));
                markAgentService(addService, naming, namespace, ALPHA);
                awaitNames(supervisorPort, List.of(ALPHA));
                assertEquals(List.of(ALPHA), listedNames(supervisorPort, "/Agent"));
                assertReply(supervisorPort, "/Agent/" + ALPHA, null, namespace, ALPHA, "hello");
                assertReply(supervisorPort, "/Agent/" + ALPHA, Map.of("message", "北极星离线联调"),
                        namespace, ALPHA, "北极星离线联调");

                try (var beta = start("echo", BETA, freePort(), naming, namespace)) {
                    markAgentService(addService, naming, namespace, BETA);
                    awaitNames(supervisorPort, List.of(ALPHA, BETA));
                    assertReply(supervisorPort, "/Agent", Map.of("name", BETA, "namespace", namespace,
                            "message", "Error: echoed text"), namespace, BETA, "Error: echoed text");
                    assertStatus(404, request(supervisorPort, "/Agent/" + BETA, Map.of("namespace", "not-visible")));
                    removeService.invoke(naming.getNamingService(), new ServiceKey(namespace, BETA));
                    awaitNames(supervisorPort, List.of(ALPHA));
                    assertStatus(404, request(supervisorPort, "/Agent/" + BETA, null));
                }
            }
            markAgentService(addService, naming, namespace, ALPHA);
            awaitNames(supervisorPort, List.of());
            assertStatus(404, request(supervisorPort, "/Agent/" + ALPHA, null));
        } finally {
            naming.terminate();
        }
    }

    private static NamingServer startNamingServer() throws IOException {
        int port = NamingServer.selectRandomPort();
        NamingServer naming = new NamingServer(port, new ServerInterceptor[]{new EmptyInstanceRevision()});
        naming.start();
        Node node = new Node("127.0.0.1", port);
        NamingService.InstanceParameter instance = new NamingService.InstanceParameter();
        instance.setHealthy(true);
        instance.setProtocol("grpc");
        instance.setWeight(100);
        for (String name : List.of("polaris.discover", "polaris.healthcheck")) {
            naming.getNamingService().addInstance(new ServiceKey("Polaris", name), node, instance);
        }
        return naming;
    }

    private static final class EmptyInstanceRevision implements ServerInterceptor {
        @Override
        public <Request, Response> ServerCall.Listener<Request> interceptCall(ServerCall<Request, Response> call,
                Metadata headers, ServerCallHandler<Request, Response> next) {
            return next.startCall(new SimpleForwardingServerCall<>(call) {
                @Override
                @SuppressWarnings("unchecked")
                public void sendMessage(Response message) {
                    if (message instanceof DiscoverResponse discover
                            && discover.getType() == DiscoverResponse.DiscoverResponseType.INSTANCE
                            && discover.getInstancesCount() == 0) {
                        message = (Response) discover.toBuilder().setService(discover.getService().toBuilder()
                                .setRevision(StringValue.of("empty-instances"))).build();
                    }
                    super.sendMessage(message);
                }
            }, headers);
        }
    }

    private static ConfigurableApplicationContext start(String profile, String name, int port,
                                                        NamingServer naming, String namespace) {
        return new SpringApplicationBuilder(OfflineDiscoveryApplication.class).profiles(profile).run(
                "--server.port=" + port, "--agentscope.agent.name=" + name,
                "--agentscope.polaris.address=127.0.0.1:" + naming.getPort(),
                "--agentscope.polaris.namespace=" + namespace, "--agentscope.polaris.a2a.registry.port=" + port,
                "--spring.main.banner-mode=off", "--logging.level.root=WARN");
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private static Method serviceMethod(String name, Class<?> parameter) {
        try {
            return NamingService.class.getMethod(name, parameter);
        } catch (NoSuchMethodException releasedSdk) {
            return null;
        }
    }

    private static void markAgentService(Method addService, NamingServer naming, String namespace, String name)
            throws ReflectiveOperationException {
        addService.invoke(naming.getNamingService(), ServiceProto.Service.newBuilder()
                .setNamespace(StringValue.of(namespace)).setName(StringValue.of(name))
                .setServiceType(ServiceProto.ServiceType.SERVICE_TYPE_AI_AGENT).build());
    }

    private void awaitNames(int port, List<String> expected) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        List<String> names = listedNames(port, "/Agent-list");
        while (!names.equals(expected) && System.nanoTime() < deadline) {
            Thread.sleep(250);
            names = listedNames(port, "/Agent-list");
        }
        assertEquals(expected, names);
    }

    private List<String> listedNames(int port, String path) throws Exception {
        var response = request(port, path, null);
        assertStatus(200, response);
        return List.of(JsonUtils.getJsonCodec().fromJson(response.body(), AgentEntry[].class)).stream()
                .map(AgentEntry::name).toList();
    }

    private void assertReply(int port, String path, Map<String, String> requestBody,
                             String namespace, String name, String reply) throws Exception {
        var response = request(port, path, requestBody);
        assertStatus(200, response);
        assertEquals(new OfflineSupervisorController.AgentReply(namespace, name, reply),
                JsonUtils.getJsonCodec().fromJson(response.body(), OfflineSupervisorController.AgentReply.class));
    }

    private HttpResponse<String> request(int port, String path, Map<String, String> body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10));
        if (body != null) {
            request.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.getJsonCodec().toJson(body)));
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertStatus(int status, HttpResponse<String> response) {
        assertEquals(status, response.statusCode(), response.body());
    }

    record AgentEntry(String namespace, String name, String toolName) {
    }
}
