/*
 * JBoss, Home of Professional Open Source
 * Copyright 2011, Red Hat Middleware LLC, and individual contributors
 * by the @authors tag. See the copyright.txt in the distribution for a
 * full listing of individual contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.jboss.arquillian.container.glassfish.embedded;

import java.util.Collections;
import java.util.List;

import org.jboss.arquillian.container.spi.ConfigurationException;
import org.jboss.arquillian.container.spi.client.container.ContainerConfiguration;

/**
 * Minimal configuration for the embedded GlassFish container. Only the
 * properties needed to bootstrap GlassFish in-process are exposed; everything
 * else uses sensible defaults.
 *
 * @see ManagedContainerConfiguration
 */
public class EmbeddedContainerConfiguration implements ContainerConfiguration {

    private int bindHttpPort = 8181;
    private int bindHttpsPort = 8182;
    private String installRoot;
    private String instanceRoot;
    private String configurationXml;
    private boolean configurationReadOnly = true;
    private boolean cleanup = true;
    private String resourcesXml;
    private String postBootCommands;

    public int getBindHttpPort() {
        return bindHttpPort;
    }

    public void setBindHttpPort(int bindHttpPort) {
        this.bindHttpPort = bindHttpPort;
    }

    public int getBindHttpsPort() {
        return bindHttpsPort;
    }

    public void setBindHttpsPort(int bindHttpsPort) {
        this.bindHttpsPort = bindHttpsPort;
    }

    public String getInstallRoot() {
        return installRoot;
    }

    public void setInstallRoot(String installRoot) {
        this.installRoot = installRoot;
    }

    public String getInstanceRoot() {
        return instanceRoot;
    }

    public void setInstanceRoot(String instanceRoot) {
        this.instanceRoot = instanceRoot;
    }

    public String getConfigurationXml() {
        return configurationXml;
    }

    public void setConfigurationXml(String configurationXml) {
        this.configurationXml = configurationXml;
    }

    public boolean isConfigurationReadOnly() {
        return configurationReadOnly;
    }

    public void setConfigurationReadOnly(boolean configurationReadOnly) {
        this.configurationReadOnly = configurationReadOnly;
    }

    public boolean isCleanup() {
        return cleanup;
    }

    public void setCleanup(boolean cleanup) {
        this.cleanup = cleanup;
    }

    public String getResourcesXml() {
        return resourcesXml;
    }

    public void setResourcesXml(String resourcesXml) {
        this.resourcesXml = resourcesXml;
    }

    public String getPostBootCommands() {
        return postBootCommands;
    }

    public void setPostBootCommands(String postBootCommands) {
        this.postBootCommands = postBootCommands;
    }

    public List<String> getResourcesXmlList() {
        if (resourcesXml == null) {
            return Collections.emptyList();
        }
        List<String> resources = new java.util.ArrayList<>();
        for (String resource : resourcesXml.split(",")) {
            resources.add(resource.trim());
        }
        return resources;
    }

    public List<String> getPostBootCommandList() {
        if (postBootCommands == null) {
            return Collections.emptyList();
        }
        return java.util.Arrays.stream(postBootCommands.lines().toArray(String[]::new))
            .map(String::trim)
            .filter(s -> !s.isEmpty() && !s.startsWith("#"))
            .toList();
    }

    @Override
    public void validate() throws ConfigurationException {
        if (installRoot != null) {
            java.io.File installRootPath = new java.io.File(installRoot);
            if (!installRootPath.isDirectory()) {
                throw new IllegalArgumentException(
                    "The installRoot property should be a directory. Instead, it was a file: " + installRoot);
            }
        }
        if (instanceRoot != null) {
            java.io.File instanceRootPath = new java.io.File(instanceRoot);
            if (!instanceRootPath.isDirectory()) {
                throw new IllegalArgumentException(
                    "The instanceRoot property should be a directory. Instead, it was a file: " + instanceRoot);
            }
        }
        if (configurationXml != null) {
            java.io.File configXmlFile = new java.io.File(configurationXml);
            if (!configXmlFile.isAbsolute()) {
                throw new IllegalArgumentException(
                    "The configurationXml property should be absolute: " + configXmlFile);
            }
            if (!configXmlFile.exists()) {
                throw new IllegalArgumentException(
                    "The configurationXml property does not appear to be a valid file path: " + configXmlFile);
            }
        }
        for (String resourceXml : getResourcesXmlList()) {
            java.io.File resourcesXmlPath = new java.io.File(resourceXml);
            if (!resourcesXmlPath.exists()) {
                throw new IllegalArgumentException(
                    "The resourcesXml property does not appear to be a valid file path: " + resourcesXmlPath);
            }
        }
    }
}
