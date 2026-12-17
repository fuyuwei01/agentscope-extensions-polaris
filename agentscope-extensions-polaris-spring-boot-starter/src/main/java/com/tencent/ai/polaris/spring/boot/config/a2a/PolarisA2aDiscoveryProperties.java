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

package com.tencent.ai.polaris.spring.boot.config.a2a;

import com.tencent.ai.polaris.a2a.discovery.PolarisAgentCatalog;

import java.time.Duration;

/**
 * Discovery behavior properties ({@code agentscope.polaris.a2a.discovery}).
 */
public class PolarisA2aDiscoveryProperties {

    /** Whether to discover agents from Polaris. Default {@code true}. */
    private boolean enabled = true;
    private AutoMount autoMount = new AutoMount();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public AutoMount getAutoMount() {
        return autoMount;
    }

    public void setAutoMount(AutoMount autoMount) {
        this.autoMount = autoMount;
    }

    /** Opt-in settings for dynamically mounting visible A2A agents. */
    public static class AutoMount {

        private boolean enabled;
        private int maxExposedAgents = PolarisAgentCatalog.DEFAULT_MAX_EXPOSED_AGENTS;
        private int maxHops = PolarisAgentCatalog.DEFAULT_MAX_HOPS;
        private Duration fallbackCheckInterval = PolarisAgentCatalog.DEFAULT_FALLBACK_CHECK_INTERVAL;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getMaxExposedAgents() {
            return maxExposedAgents;
        }

        public void setMaxExposedAgents(int maxExposedAgents) {
            this.maxExposedAgents = maxExposedAgents;
        }

        public int getMaxHops() {
            return maxHops;
        }

        public void setMaxHops(int maxHops) {
            this.maxHops = maxHops;
        }

        public Duration getFallbackCheckInterval() {
            return fallbackCheckInterval;
        }

        public void setFallbackCheckInterval(Duration fallbackCheckInterval) {
            this.fallbackCheckInterval = fallbackCheckInterval;
        }
    }
}
