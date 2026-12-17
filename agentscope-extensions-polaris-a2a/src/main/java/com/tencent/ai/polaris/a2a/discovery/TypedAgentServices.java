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

package com.tencent.ai.polaris.a2a.discovery;

import com.tencent.polaris.api.core.ConsumerAPI;
import com.tencent.polaris.api.pojo.ServiceEventKey;
import com.tencent.polaris.api.pojo.ServiceInfo;
import com.tencent.polaris.api.pojo.ServiceKey;
import com.tencent.polaris.api.rpc.GetServicesRequest;

import java.lang.reflect.Method;
import java.util.List;

/** Isolates the new SDK surface so existing deployments can keep the released SDK with auto-discovery off. */
final class TypedAgentServices {

    private final ConsumerAPI consumer;
    private final GetServicesRequest request;
    private final ServiceEventKey eventKey;
    private final Object agentServiceType;
    private final Method getServiceType;

    TypedAgentServices(ConsumerAPI consumer, String namespace) {
        this.consumer = consumer;
        try {
            getServiceType = ServiceInfo.class.getMethod("getServiceType");
            Class<?> type = getServiceType.getReturnType();
            agentServiceType = type.getField("AI_AGENT").get(null);
            request = GetServicesRequest.builder().namespace(namespace).build();
            GetServicesRequest.class.getMethod("setServiceType", type).invoke(request, agentServiceType);
            eventKey = ServiceEventKey.class.getConstructor(ServiceKey.class, ServiceEventKey.EventType.class, type)
                    .newInstance(new ServiceKey(namespace, ""), ServiceEventKey.EventType.SERVICE, agentServiceType);
        } catch (ReflectiveOperationException incompatibleSdk) {
            throw new IllegalStateException("Polaris A2A auto-discovery requires an SDK with typed getServices support",
                    incompatibleSdk);
        }
    }

    ServiceEventKey eventKey() {
        return eventKey;
    }

    List<ServiceInfo> get() {
        List<ServiceInfo> result = consumer.getServices(request).getServices();
        for (ServiceInfo service : result) {
            try {
                if (getServiceType.invoke(service) != agentServiceType) {
                    throw new IllegalStateException("Polaris returned a non-Agent service in a typed Agent list");
                }
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("Unable to read the service type from Polaris SDK", error);
            }
        }
        return result;
    }
}
