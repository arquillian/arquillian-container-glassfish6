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

package org.jboss.arquillian.container.glassfish;

import org.jboss.arquillian.container.spi.client.container.DeploymentException;
import org.jboss.arquillian.container.spi.client.container.LifecycleException;
import org.jboss.arquillian.container.spi.client.protocol.metadata.HTTPContext;
import org.jboss.arquillian.container.spi.client.protocol.metadata.ProtocolMetaData;
import org.jboss.arquillian.container.spi.client.protocol.metadata.Servlet;
import org.jboss.shrinkwrap.api.Archive;
import org.jboss.shrinkwrap.api.exporter.ZipExporter;

import ee.omnifish.glassfish.admin.rest.AdminConnection;
import ee.omnifish.glassfish.admin.rest.AdminRestClient;
import ee.omnifish.glassfish.admin.rest.DeployOptions;
import ee.omnifish.glassfish.admin.rest.GlassFishClientException;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Single entry point for the GlassFish admin API. It encapsulates the
 * server topology discovery, the deployment/undeployment of ShrinkWrap
 * {@link Archive}s and the DAS health check.
 * <p>
 * The administration calls are delegated to the official GlassFish admin REST
 * client ({@link AdminRestClient} from {@code ee.omnifish.glassfish:glassfish-admin-rest}),
 * replacing the previous custom {@code java.net.http.HttpClient} based client.
 * <p>
 * Extracted from the GlassFish 3.1 remote container.
 */
public class GlassFishAdminClient {

    /**
     * Admin Server key for the admin request.
     */
    public static final String ADMINSERVER = "server";

    private static final Logger log = Logger.getLogger(GlassFishAdminClient.class.getName());

    private final String target;

    private final String adminBaseUrl;

    private final String DASUrl;

    private final GlassFishContainerConfiguration configuration;

    private NodeAddress nodeAddress = null;

    private final AdminRestClient restClient;

    /**
     * Package-private setter for testing. Allows tests to set a mock node address
     * without needing to run the full topology discovery in {@link #start()}.
     */
    void setNodeAddress(NodeAddress nodeAddress) {
        this.nodeAddress = nodeAddress;
    }

    /**
     * GlassFish admin client constructor. Builds an {@link AdminRestClient} for the
     * configured DAS.
     */
    public GlassFishAdminClient(GlassFishContainerConfiguration configuration) {
        this(configuration, createRestClient(configuration));
    }

    /**
     * Package-private constructor for testing with a mock {@link AdminRestClient}.
     */
    GlassFishAdminClient(GlassFishContainerConfiguration configuration, AdminRestClient restClient) {
        this.configuration = configuration;
        this.target = configuration.getTarget();

        String scheme = configuration.isAdminHttps() ? "https://" : "http://";
        DASUrl = scheme + configuration.getAdminHost() + ":" + configuration.getAdminPort();
        adminBaseUrl = DASUrl + "/management/domain";

        this.restClient = restClient;
    }

    private static AdminRestClient createRestClient(GlassFishContainerConfiguration configuration) {
        String scheme = configuration.isAdminHttps() ? "https://" : "http://";
        String adminUrl = scheme + configuration.getAdminHost() + ":" + configuration.getAdminPort();
        AdminConnection connection = new AdminConnection(
            configuration.getAdminHost(),
            configuration.getAdminPort(),
            configuration.isAdminHttps(),
            configuration.isAuthorisation() ? configuration.getAdminUser() : null,
            configuration.getAdminPassword(),
            false, // ignoreCertificates: the admin listener uses a self-signed cert
            configuration.getTarget());
        return new AdminRestClient(connection);
    }

    /**
     * Start-up the client and discover the target node address.
     * <p>
     * {@link AdminRestClient#startUp()} performs the full topology discovery:
     * it resolves the target (admin server, standalone instance or cluster),
     * finds an instance with RUNNING status and returns its node address
     * (host + HTTP/HTTPS ports).
     */
    public void start() throws LifecycleException {
        try {
            ee.omnifish.glassfish.admin.rest.NodeAddress gfNodeAddress = restClient.startUp();
            this.nodeAddress = new NodeAddress(
                target,
                gfNodeAddress.getHost(),
                gfNodeAddress.getHttpPort(),
                gfNodeAddress.getHttpsPort());
        } catch (GlassFishClientException e) {
            log.log(Level.SEVERE, "Startup failure", e);
            throw new LifecycleException("Could not connect to DAS on: " + getDASUrl() + " | " + e);
        }
    }

    /**
     * Deploy a ShrinkWrap {@link Archive} to the target server or cluster of GlassFish.
     *
     * @param archive - archive to be deployed
     * @return protocolMetaData - the metadata describing the deployed application
     * @throws DeploymentException when the deployment fails
     */
    public ProtocolMetaData deploy(Archive<?> archive) throws DeploymentException {
        Objects.requireNonNull(archive, "archive must not be null");
        final String archiveName = archive.getName();
        String deploymentName = extractDeploymentName(archiveName);
        final ProtocolMetaData protocolMetaData = new ProtocolMetaData();
        try (InputStream archiveData = archive.as(ZipExporter.class).exportAsInputStream()) {
            DeployOptions options = new DeployOptions()
                .libraries(configuration.getLibraries())
                .properties(configuration.getProperties());
            if ("osgi".equals(configuration.getType())) {
                options.type(configuration.getType());
            }
            String deployedName = restClient.deploy(archiveData, deploymentName, options);
            if (deployedName != null && !deployedName.isBlank() && !deployedName.equals(deploymentName)) {
                // GlassFish may rename the application; keep tracking the real name.
                deploymentName = deployedName;
            }
            HTTPContext httpContext = doDeploy(deploymentName);
            protocolMetaData.addContext(httpContext);
        } catch (GlassFishClientException | IOException e) {
            throw new DeploymentException("Could not deploy " + archiveName, e);
        }
        return protocolMetaData;
    }

    /**
     * Undeploy a previously deployed ShrinkWrap {@link Archive}.
     *
     * @param archive - archive to be undeployed
     * @throws DeploymentException when the undeployment fails
     */
    public void undeploy(Archive<?> archive) throws DeploymentException {
        Objects.requireNonNull(archive, "archive must not be null");
        String deploymentName = extractDeploymentName(archive.getName());
        try {
            doUndeploy(deploymentName);
        } catch (GlassFishClientException e) {
            throw new DeploymentException("Could not undeploy " + deploymentName, e);
        }
    }

    /**
     * Fetch the deployed application's sub-components and build the HTTP context.
     * Sub-component discovery is best-effort — if it fails or returns no servlets,
     * a fallback entry is added using the application's context root so that
     * Arquillian can still construct a base URI for testable=false tests.
     */
    private HTTPContext doDeploy(String name) {
        int port = nodeAddress.httpPort();
        HTTPContext httpContext = new HTTPContext(nodeAddress.host(), port);

        try {
            List<ee.omnifish.glassfish.admin.rest.AdminRestClient.Servlet> servlets = restClient.servlets(name);
            for (ee.omnifish.glassfish.admin.rest.AdminRestClient.Servlet servlet : servlets) {
                httpContext.add(new Servlet(servlet.name(), servlet.contextRoot()));
            }
        } catch (GlassFishClientException e) {
            // list-servlets may fail for EAR deployments where the module
            // name doesn't match the application name, or for apps without
            // web modules (EJB JARs, EARs without WARs).
            log.fine("Servlet discovery failed for " + name + ": " + e.getMessage());
        }

        if (httpContext.getServlets().isEmpty()) {
            // Fallback: add the context root as a placeholder servlet so that
            // Arquillian can construct a base URI even without discovered servlets.
            httpContext.add(new Servlet(name, "/" + name));
        }

        return httpContext;
    }

    private void doUndeploy(String name) throws GlassFishClientException {
        restClient.undeploy(name);
    }

    /**
     * Verify if the DAS is running or not.
     */
    public boolean isDASRunning() {
        return restClient.isDASRunning();
    }

    /**
     * Get the URL of the DAS server
     *
     * @return URL
     */
    private String getDASUrl() {
        return DASUrl;
    }

    /**
     * Create the deployment name from the archive filename, without the leading slash and without
     * the file extension.
     *
     * @param archiveName - name of the archive
     * @return deployment name
     */
    private String extractDeploymentName(String archiveName) {
        String correctedName = archiveName;
        if (correctedName.startsWith("/")) {
            correctedName = correctedName.substring(1);
        }
        if (correctedName.contains(".")) {
            correctedName = correctedName.substring(0, correctedName.lastIndexOf("."));
        }
        return correctedName;
    }

    /**
     * The network address of the target GlassFish instance used to build the
     * {@link HTTPContext} of a deployment.
     */
    public record NodeAddress(String serverName, String host, int httpPort, int httpsPort) {
        public static final String HTTP_PROTOCOL_PREFIX = "http://";
        public static final String HTTPS_PROTOCOL_PREFIX = "https://";

        public NodeAddress() {
            this("server", "localhost", 0, 0);
        }

        public NodeAddress(String host) {
            this("server", host, 0, 0);
        }

        public java.net.URI getURI() {
            return getURI(false);
        }

        public java.net.URI getURI(boolean secure) {
            return java.net.URI.create(getHttpProtocolPrefix(secure) + host + ":" + (!secure ? httpPort : httpsPort));
        }

        public static String getHttpProtocolPrefix(boolean secure) {
            return secure ? HTTPS_PROTOCOL_PREFIX : HTTP_PROTOCOL_PREFIX;
        }
    }
}
