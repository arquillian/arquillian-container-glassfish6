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

import java.io.File;
import java.io.FilenameFilter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.jboss.arquillian.container.spi.ConfigurationException;
import org.jboss.arquillian.container.spi.client.container.ContainerConfiguration;

/**
 * Configuration for the embedded GlassFish container.
 *
 * @author <a href="mailto:aslak@redhat.com">Aslak Knutsen</a>
 */
public class GlassFishConfiguration implements ContainerConfiguration {

    private int bindHttpPort = 8181;
    private boolean bindHttpPortSet;
    private int bindHttpsPort = 8182;
    private boolean bindHttpsPortSet;
    private String instanceRoot;
    private String installRoot;
    private boolean configurationReadOnly = true;
    private String configurationXml;
    private boolean cleanup = true;
    private String postBootCommands;
    private List<String> postBootCommandList = Collections.emptyList();
    private String resourcesXml;

    @Override
    public void validate() throws ConfigurationException {
        new GlassFishConfigProcessor().processConfig();
    }

    public int getBindHttpPort() {
        return bindHttpPort;
    }

    public void setBindHttpPort(int bindHttpPort) {
        this.bindHttpPort = bindHttpPort;
        bindHttpPortSet = true;
    }

    boolean isBindHttpPortSet() {
        return bindHttpPortSet;
    }

    public int getBindHttpsPort() {
        return bindHttpsPort;
    }

    public void setBindHttpsPort(int bindHttpsPort) {
        this.bindHttpsPort = bindHttpsPort;
        bindHttpsPortSet = true;
    }

    boolean isBindHttpsPortSet() {
        return bindHttpsPortSet;
    }

    public String getInstanceRoot() {
        return instanceRoot;
    }

    public void setInstanceRoot(String instanceRoot) {
        this.instanceRoot = instanceRoot;
    }

    public String getInstallRoot() {
        return installRoot;
    }

    public void setInstallRoot(String installRoot) {
        this.installRoot = installRoot;
    }

    public boolean isConfigurationReadOnly() {
        return configurationReadOnly;
    }

    public void setConfigurationReadOnly(boolean configurationReadOnly) {
        this.configurationReadOnly = configurationReadOnly;
    }

    public String getConfigurationXml() {
        return configurationXml;
    }

    public void setConfigurationXml(String configurationXml) {
        this.configurationXml = configurationXml;
    }

    public boolean getCleanup() {
        return cleanup;
    }

    public void setCleanup(boolean cleanup) {
        this.cleanup = cleanup;
    }

    public String getPostBootCommands() {
        return postBootCommands;
    }

    public void setPostBootCommands(String postBootCommands) {
        this.postBootCommands = postBootCommands;
    }

    public List<String> getPostBootCommandList() {
        return postBootCommandList;
    }

    public String getResourcesXml() {
        return resourcesXml;
    }

    public void setResourcesXml(String resourcesXml) {
        this.resourcesXml = resourcesXml;
    }

    List<String> getResourcesXmlList() {
        if (resourcesXml == null) {
            return Collections.emptyList();
        }
        List<String> resources = new ArrayList<>();
        for (String resource : resourcesXml.split(",")) {
            resources.add(resource.trim());
        }
        return resources;
    }

    /**
     * Validates and normalises the configuration properties.
     */
    class GlassFishConfigProcessor {

        void processConfig() {
            if (installRoot != null) {
                verifyInstallRoot(installRoot);
            }

            if (instanceRoot != null) {
                if (configurationXml != null) {
                    verifyInstanceRoot(instanceRoot, false);
                } else {
                    verifyInstanceRoot(instanceRoot, true);
                }
            }

            if (configurationXml != null) {
                verifyConfigurationXml(configurationXml);
            }

            List<String> resourcesXmlList = getResourcesXmlList();
            for (String resourceXml : resourcesXmlList) {
                verifyResourcesXml(resourceXml);
            }

            if (postBootCommands != null) {
                postBootCommandList = postBootCommands.lines()
                    .map(String::trim)
                    .filter(Predicate.not(String::isEmpty))
                    .filter(e -> !e.startsWith("#"))
                    .collect(Collectors.toList());
            }
        }

        private void verifyInstallRoot(String installRoot) {
            File installRootPath = new File(installRoot);
            if (!installRootPath.isDirectory()) {
                throw new IllegalArgumentException(
                    "The installRoot property should be a directory. Instead, it was a file.");
            }
            File[] requiredDirs = installRootPath.listFiles(new InstallRootFilter());
            if (requiredDirs.length != 2) {
                throw new IllegalArgumentException(
                    "The GlassFish installRoot directory does not appear to be valid."
                    + " It does not contain the 'domains' and 'lib' sub-directories.");
            }
        }

        private void verifyInstanceRoot(String instanceRoot, boolean ignoreConfigXml) {
            File instanceRootPath = new File(instanceRoot);
            if (!instanceRootPath.isDirectory()) {
                throw new IllegalArgumentException(
                    "The instanceRoot property should be a directory. Instead, it was a file.");
            }
            File[] requiredDirs = instanceRootPath.listFiles(new InstanceRootFilter(ignoreConfigXml));
            if (requiredDirs.length != 2) {
                throw new IllegalArgumentException(
                    "The GlassFish instanceRoot directory " + instanceRoot + " does not appear to be valid."
                    + " It should contain the 'config' and 'docroot' sub-directories.");
            }
        }

        private void verifyConfigurationXml(String configurationXml) {
            File configXmlFile = new File(configurationXml);
            if (!configXmlFile.isAbsolute()) {
                throw new IllegalArgumentException(
                    "The configurationXml property should be absolute: " + configXmlFile);
            }
            if (!configXmlFile.exists()) {
                throw new IllegalArgumentException(
                    "The configurationXml property does not appear to be a valid file path: " + configXmlFile);
            }
        }

        private void verifyResourcesXml(String resourcesXml) {
            File resourcesXmlPath = new File(resourcesXml);
            if (!resourcesXmlPath.exists()) {
                throw new IllegalArgumentException(
                    "The resourcesXml property does not appear to be a valid file path: " + resourcesXmlPath);
            }
        }
    }
}

/**
 * Verifies whether a directory contains the {@code domains} and {@code lib}
 * sub-directories typical of a GlassFish installation root.
 */
class InstallRootFilter implements FilenameFilter {

    @Override
    public boolean accept(File dir, String name) {
        return name.equals("domains") || name.equals("lib");
    }
}

/**
 * Verifies whether a directory contains the {@code config} and {@code docroot}
 * sub-directories typical of a GlassFish instance root.
 */
class InstanceRootFilter implements java.io.FileFilter {

    private final boolean ignoreConfigXml;

    InstanceRootFilter(boolean ignoreConfigXml) {
        this.ignoreConfigXml = ignoreConfigXml;
    }

    @Override
    public boolean accept(File pathname) {
        if (pathname.getName().equals("docroot")) {
            return true;
        }

        if (pathname.getName().equals("config") && pathname.isDirectory()) {
            if (ignoreConfigXml) {
                return true;
            }
            java.util.List<String> files = java.util.Arrays.asList(pathname.list());
            if (files.contains("domain.xml")) {
                System.err.println(
                    "A domain.xml file was found in the instanceRoot. The file specified in the configurationXml property might be ignored by embedded GlassFish.");
            }
            return true;
        }

        return false;
    }
}
