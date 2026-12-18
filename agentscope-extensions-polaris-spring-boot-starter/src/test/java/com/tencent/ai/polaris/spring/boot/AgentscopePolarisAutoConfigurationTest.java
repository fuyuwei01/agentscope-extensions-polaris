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
 * Unless required by applicable law or agreed to in writing, software distributed under the License is distributed
 * on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied. See the License for the
 * specific language governing permissions and limitations under the License.
 */

package com.tencent.ai.polaris.spring.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;

import com.tencent.ai.polaris.core.PolarisContextManager;
import com.tencent.ai.polaris.spring.boot.a2a.AgentscopeA2aPolarisAutoConfiguration;
import com.tencent.ai.polaris.spring.boot.config.AgentScopePolarisProperties;
import com.tencent.ai.polaris.spring.boot.config.a2a.AgentScopeA2aPolarisProperties;
import io.agentscope.core.a2a.agent.card.AgentCardResolver;
import io.agentscope.core.a2a.server.registry.AgentRegistry;
import io.agentscope.core.a2a.server.transport.TransportProperties;
import io.a2a.spec.AgentCapabilities;
import io.a2a.spec.AgentCard;
import com.tencent.polaris.api.core.ProviderAPI;
import com.tencent.polaris.api.exception.PolarisException;
import com.tencent.polaris.api.rpc.InstanceDeregisterRequest;
import com.tencent.polaris.api.rpc.InstanceRegisterRequest;
import com.tencent.polaris.api.rpc.InstanceRegisterResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Tests for {@link AgentscopePolarisAutoConfiguration} and
 * {@link AgentscopeA2aPolarisAutoConfiguration}.
 *
 * <p>Covers the conditional-switch behavior and property binding. The {@link PolarisContextManager} bean builds a
 * real SDK connection on construction, so the happy-path connection is not exercised here — it is verified
 * end-to-end by the example apps. These tests stay off the real connection by omitting
 * {@code agentscope.polaris.address} and injecting a stub {@link PolarisContextManager} when feature beans
 * must be constructed, or by mocking construction when the auto-config itself must create the context.
 */
class AgentscopePolarisAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    AgentscopePolarisAutoConfiguration.class,
                    AgentscopeA2aPolarisAutoConfiguration.class));

    @Test
    void shouldNotCreateA2aBeansWhenA2aDisabled() {
        runner.withPropertyValues("agentscope.polaris.a2a.enabled=false")
                .withBean(PolarisContextManager.class, AgentscopePolarisAutoConfigurationTest::stubContextManager)
                .run(context -> {
                    assertThat(context).hasSingleBean(PolarisContextManager.class);
                    assertThat(context).doesNotHaveBean(AgentRegistry.class);
                    assertThat(context).doesNotHaveBean(AgentCardResolver.class);
                });
    }

    @Test
    void shouldNotCreateContextWhenPolarisDisabled() {
        try (MockedConstruction<PolarisContextManager> ignored = Mockito.mockConstruction(PolarisContextManager.class)) {
            runner.withPropertyValues(
                            "agentscope.polaris.enabled=false",
                            "agentscope.polaris.address=127.0.0.1:8091")
                    .run(context -> {
                        assertThat(context).doesNotHaveBean(PolarisContextManager.class);
                        assertThat(context).doesNotHaveBean(AgentRegistry.class);
                        assertThat(context).doesNotHaveBean(AgentCardResolver.class);
                    });
        }
    }

    @Test
    void shouldNotCreateContextWhenAddressMissing() {
        runner.run(context -> {
            assertThat(context).doesNotHaveBean(PolarisContextManager.class);
            assertThat(context).doesNotHaveBean(AgentRegistry.class);
            assertThat(context).doesNotHaveBean(AgentCardResolver.class);
        });
    }

    @Test
    void shouldNotCreateRegistryBeanWhenRegistryDisabled() {
        runner.withPropertyValues(
                        "agentscope.polaris.a2a.enabled=true",
                        "agentscope.polaris.a2a.registry.enabled=false")
                .withBean(PolarisContextManager.class, AgentscopePolarisAutoConfigurationTest::stubContextManager)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(AgentRegistry.class);
                    assertThat(context).hasSingleBean(AgentCardResolver.class);
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 18080})
    void shouldUseDefaultOrConfiguredPortForRegistrationAndDeregistration(int port) throws PolarisException {
        PolarisContextManager sharedContext = stubContextManager();
        ProviderAPI provider = sharedContext.providerAPI();
        when(provider.registerInstance(any(InstanceRegisterRequest.class)))
                .thenReturn(new InstanceRegisterResponse("inst-configured", false));
        AgentCard card = new AgentCard.Builder()
                .name("echo")
                .description("echo")
                .version("1.0.0")
                .url("http://localhost:8080/")
                .capabilities(new AgentCapabilities(false, false, false, List.of()))
                .defaultInputModes(List.of("text"))
                .defaultOutputModes(List.of("text"))
                .skills(List.of())
                .build();

        ApplicationContextRunner registrationRunner = port == 1 ? runner
                : runner.withPropertyValues("agentscope.polaris.a2a.registry.port=" + port);
        registrationRunner.withBean(PolarisContextManager.class, () -> sharedContext)
                .run(context -> context.getBean(AgentRegistry.class).register(card, List.of(
                        TransportProperties.builder("JSONRPC").host("localhost").port(8080).build())));

        ArgumentCaptor<InstanceRegisterRequest> register = ArgumentCaptor.forClass(InstanceRegisterRequest.class);
        verify(provider).registerInstance(register.capture());
        assertThat(register.getValue().getPort()).isEqualTo(port);
        assertThat(register.getValue().getProtocol()).isEmpty();
        ArgumentCaptor<InstanceDeregisterRequest> deregister = ArgumentCaptor.forClass(InstanceDeregisterRequest.class);
        verify(provider).deRegister(deregister.capture());
        assertThat(deregister.getValue().getPort()).isEqualTo(port);
        assertThat(deregister.getValue().getInstanceID()).isEqualTo("inst-configured");
    }

    @Test
    void shouldNotCreateDiscoveryBeanWhenDiscoveryDisabled() {
        runner.withPropertyValues(
                        "agentscope.polaris.a2a.enabled=true",
                        "agentscope.polaris.a2a.discovery.enabled=false")
                .withBean(PolarisContextManager.class, AgentscopePolarisAutoConfigurationTest::stubContextManager)
                .run(context -> {
                    assertThat(context).doesNotHaveBean(AgentCardResolver.class);
                    assertThat(context).hasSingleBean(AgentRegistry.class);
                });
    }

    @Test
    void shouldCreateRegistryAndDiscoveryWhenEnabled() {
        runner.withPropertyValues("agentscope.polaris.a2a.enabled=true")
                .withBean(PolarisContextManager.class, AgentscopePolarisAutoConfigurationTest::stubContextManager)
                .run(context -> {
                    assertThat(context).hasSingleBean(AgentRegistry.class);
                    assertThat(context).hasSingleBean(AgentCardResolver.class);
                    assertThat(context.getBean(AgentScopeA2aPolarisProperties.class).getRegistry().getPort())
                            .isEqualTo(1);
                });
    }

    @Test
    void shouldKeepUserSuppliedAgentRegistry() {
        AgentRegistry customRegistry = mock(AgentRegistry.class);

        runner.withPropertyValues("agentscope.polaris.a2a.enabled=true")
                .withBean(PolarisContextManager.class, AgentscopePolarisAutoConfigurationTest::stubContextManager)
                .withBean(AgentRegistry.class, () -> customRegistry)
                .run(context -> {
                    assertThat(context).hasSingleBean(AgentRegistry.class);
                    assertThat(context.getBean(AgentRegistry.class)).isSameAs(customRegistry);
                });
    }

    @Test
    void shouldKeepUserSuppliedAgentCardResolver() {
        AgentCardResolver customResolver = mock(AgentCardResolver.class);

        runner.withPropertyValues("agentscope.polaris.a2a.enabled=true")
                .withBean(PolarisContextManager.class, AgentscopePolarisAutoConfigurationTest::stubContextManager)
                .withBean(AgentCardResolver.class, () -> customResolver)
                .run(context -> {
                    assertThat(context).hasSingleBean(AgentCardResolver.class);
                    assertThat(context.getBean(AgentCardResolver.class)).isSameAs(customResolver);
                });
    }

    /**
     * Regression: A2A beans must appear when {@link PolarisContextManager} is created by this
     * starter's own auto-configuration, not only when a user bean is registered first.
     */
    @Test
    void shouldCreateA2aBeansWhenContextManagerIsCreatedByAutoConfiguration() {
        try (MockedConstruction<PolarisContextManager> ignored = Mockito.mockConstruction(
                PolarisContextManager.class,
                (mock, construction) -> {
                    when(mock.getNamespace()).thenReturn("default");
                    when(mock.getProperties()).thenReturn(new com.tencent.ai.polaris.core.PolarisServerProperties());
                    when(mock.providerAPI())
                            .thenReturn(mock(com.tencent.polaris.api.core.ProviderAPI.class));
                    when(mock.consumerAPI())
                            .thenReturn(mock(com.tencent.polaris.api.core.ConsumerAPI.class));
                })) {
            runner.withPropertyValues(
                            "agentscope.polaris.address=127.0.0.1:8091",
                            "agentscope.polaris.a2a.enabled=true")
                    .run(context -> {
                        assertThat(context).hasSingleBean(PolarisContextManager.class);
                        assertThat(context).hasSingleBean(AgentRegistry.class);
                        assertThat(context).hasSingleBean(AgentCardResolver.class);
                    });
        }
    }

    /**
     * Bind properties via a minimal context that only enables the properties classes — bypassing the
     * auto-config so no {@link PolarisContextManager} connection is attempted.
     */
    @Test
    void shouldCopySkillAddressOntoSharedContext() {
        AgentScopePolarisProperties[] seen = new AgentScopePolarisProperties[1];
        try (MockedConstruction<PolarisContextManager> constructed = Mockito.mockConstruction(
                PolarisContextManager.class,
                (mock, construction) -> {
                    seen[0] = (AgentScopePolarisProperties) construction.arguments().get(0);
                    when(mock.getNamespace()).thenReturn("default");
                })) {
            runner.withPropertyValues(
                            "agentscope.polaris.address=127.0.0.1:8091",
                            "agentscope.polaris.skill.address=127.0.0.1:8094",
                            "agentscope.polaris.a2a.enabled=false")
                    .run(context -> assertThat(constructed.constructed()).hasSize(1));
        }
        assertThat(seen[0].getSkillAddress()).isEqualTo("127.0.0.1:8094");
    }

    @Test
    void nestedContextConditionsCanBeConstructed() {
        assertThat(new AgentscopePolarisAutoConfiguration.OnPolarisContextEnabled()).isNotNull();
        assertThat(new AgentscopePolarisAutoConfiguration.OnPolarisContextEnabled.Enabled()).isNotNull();
        assertThat(new AgentscopePolarisAutoConfiguration.OnPolarisContextEnabled.AddressPresent())
                .isNotNull();
    }

    @Test
    void shouldBindPullModeAndAdminEndpoint() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropertiesOnlyConfig.class)
                .withPropertyValues(
                        "agentscope.polaris.call-reporting.enabled=true",
                        "agentscope.polaris.call-reporting.mode=pull",
                        "agentscope.polaris.admin.host=0.0.0.0",
                        "agentscope.polaris.admin.port=29080")
                .run(context -> {
                    var properties = context.getBean(AgentScopePolarisProperties.class);
                    var reporting = properties.getCallReporting();
                    assertThat(reporting.isEnabled()).isTrue();
                    assertThat(reporting.getMode().name()).isEqualTo("PULL");
                    assertThat(properties.getAdmin().getHost()).isEqualTo("0.0.0.0");
                    assertThat(properties.getAdmin().getPort()).isEqualTo(29080);
                });
    }

    @Test
    void shouldBindPropertiesFromPrefix() {
        new ApplicationContextRunner()
                .withUserConfiguration(PropertiesOnlyConfig.class)
                .withPropertyValues(
                        "agentscope.polaris.address=10.0.0.1:8091",
                        "agentscope.polaris.skill-address=10.0.0.1:8094",
                        "agentscope.polaris.namespace=prod",
                        "agentscope.polaris.token=secret",
                        "agentscope.polaris.call-reporting.enabled=true",
                        "agentscope.polaris.call-reporting.push-gateway-address=10.0.0.3:9091",
                        "agentscope.polaris.a2a.enabled=true",
                        "agentscope.polaris.a2a.registry.ttl=10",
                        "agentscope.polaris.a2a.registry.port=18080")
                .run(context -> {
                    AgentScopePolarisProperties polarisProps =
                            context.getBean(AgentScopePolarisProperties.class);
                    assertThat(polarisProps.getAddress()).isEqualTo("10.0.0.1:8091");
                    assertThat(polarisProps.getSkillAddress()).isEqualTo("10.0.0.1:8094");
                    assertThat(polarisProps.getNamespace()).isEqualTo("prod");
                    assertThat(polarisProps.getToken()).isEqualTo("secret");
                    assertThat(polarisProps.getCallReporting().isEnabled()).isTrue();
                    assertThat(polarisProps.getCallReporting().getMode().name()).isEqualTo("PUSH");
                    assertThat(polarisProps.getCallReporting().getPushGatewayAddress()).isEqualTo("10.0.0.3:9091");

                    AgentScopeA2aPolarisProperties a2aProps =
                            context.getBean(AgentScopeA2aPolarisProperties.class);
                    assertThat(a2aProps.isEnabled()).isTrue();
                    assertThat(a2aProps.getRegistry().getTtl()).isEqualTo(10);
                    assertThat(a2aProps.getRegistry().getPort()).isEqualTo(18080);
                    assertThat(a2aProps.getDiscovery().isEnabled()).isTrue();
                });
    }

    private static PolarisContextManager stubContextManager() {
        PolarisContextManager ctx = mock(PolarisContextManager.class);
        when(ctx.getNamespace()).thenReturn("default");
        when(ctx.getProperties()).thenReturn(new com.tencent.ai.polaris.core.PolarisServerProperties());
        when(ctx.providerAPI()).thenReturn(mock(com.tencent.polaris.api.core.ProviderAPI.class));
        when(ctx.consumerAPI()).thenReturn(mock(com.tencent.polaris.api.core.ConsumerAPI.class));
        return ctx;
    }

    @Configuration
    @EnableConfigurationProperties({AgentScopePolarisProperties.class, AgentScopeA2aPolarisProperties.class})
    static class PropertiesOnlyConfig {
    }
}
