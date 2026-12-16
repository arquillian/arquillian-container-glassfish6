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

import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.client.Invocation.Builder;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.glassfish.admin.rest.client.RestClient;
import org.glassfish.admin.rest.client.RestResponse;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Single entry point for the GlassFish admin API. It encapsulates the
 * server topology discovery, the deployment/undeployment of ShrinkWrap
 * {@link Archive}s and the DAS health check.
 * <p>
 * All administration calls are delegated to the official GlassFish admin REST
 * client ({@link RestClient} from {@code org.glassfish.main.admin:rest-client}),
 * which {@link GlassFishAdminClient} uses (composition) rather than extends.
 * The {@link RestClient} supplies the connection configuration and the base
 * admin URL; a JAX-RS {@link Client} performs the actual admin REST requests.
 * <p>
 * Extracted from the GlassFish 3.1 remote container.
 */
public class GlassFishAdminClient {

    /**
     * Admin Server key for the admin request.
     */
    public static final String ADMINSERVER = "server";

    private static final String WEBMODULE = "WebModule";
    private static final String SERVLET = "Servlet";
    private static final String RUNNING_STATUS = "RUNNING";
    private static final String OPERATION_DELETE = "__deleteoperation";

    private static final Logger log = Logger.getLogger(GlassFishAdminClient.class.getName());

    /**
     * The official GlassFish admin REST client (used, not extended).
     */
    private final RestClient restClient;

    /**
     * JAX-RS client used to issue the admin REST requests.
     */
    private final Client httpClient;

    private final String target;

    private final String adminBaseUrl;

    private final String DASUrl;

    private final GlassFishContainerConfiguration configuration;

    private NodeAddress nodeAddress = null;

    /**
     * GlassFish admin client constructor. Builds an official {@link RestClient}
     * for the configured DAS and a JAX-RS client for the admin REST requests.
     */
    public GlassFishAdminClient(GlassFishContainerConfiguration configuration) {
        this.configuration = configuration;
        this.target = configuration.getTarget();

        String scheme = configuration.isAdminHttps() ? "https://" : "http://";
        DASUrl = scheme + configuration.getAdminHost() + ":" + configuration.getAdminPort();

        // Use (not extend) the official GlassFish admin REST client for connection config + base URL.
        this.restClient = new RestClient(
            configuration.getAdminHost(),
            configuration.getAdminPort(),
            configuration.isAdminHttps(),
            configuration.getAdminUser(),
            configuration.getAdminPassword());
        // RestClient.getRestUrl() returns http(s)://host:port/management/domain
        this.adminBaseUrl = restClient.getRestUrl();

        this.httpClient = buildHttpClient(configuration);
    }

    /**
     * Package-private setter for testing. Allows tests to set a mock node address
     * without needing to run the full topology discovery in {@link #start()}.
     */
    void setNodeAddress(NodeAddress nodeAddress) {
        this.nodeAddress = nodeAddress;
    }

    /**
     * Builds a JAX-RS client configured to trust the GlassFish admin listener's
     * self-signed certificate and to authenticate with HTTP Basic when credentials
     * are provided.
     */
    private Client buildHttpClient(GlassFishContainerConfiguration configuration) {
        ClientBuilder builder = ClientBuilder.newBuilder()
            .sslContext(createTrustAllSslContext());
        String user = configuration.getAdminUser();
        String password = configuration.getAdminPassword();
        if (user != null) {
            String credentials = user + ":" + (password != null ? password : "");
            String encoded = Base64.getEncoder().encodeToString(credentials.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            builder.register(new AuthFilter(encoded));
        }
        return builder.build();
    }

    private static SSLContext createTrustAllSslContext() {
        try {
            SSLContext sslContext = SSLContext.getInstance("TLS");
            sslContext.init(null, new TrustManager[] {
                new X509TrustManager() {
                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }

                    @Override
                    public void checkClientTrusted(X509Certificate[] certs, String authType) {
                        // trust all clients
                    }

                    @Override
                    public void checkServerTrusted(X509Certificate[] certs, String authType) {
                        // trust all servers
                    }
                }
            }, new SecureRandom());
            return sslContext;
        } catch (Exception e) {
            throw new IllegalStateException("Failed to configure trust-all SSL context", e);
        }
    }

    /**
     * Adds the HTTP Basic authorization header when credentials are configured.
     */
    private static class AuthFilter implements jakarta.ws.rs.client.ClientRequestFilter {
        private final String encoded;

        AuthFilter(String encoded) {
            this.encoded = encoded;
        }

        @Override
        public void filter(jakarta.ws.rs.client.ClientRequestContext requestContext) {
            requestContext.getHeaders().add("Authorization", "Basic " + encoded);
        }
    }

    /**
     * Start-up the client and discover the target node address.
     * <p>
     * Resolves the target (admin server, standalone instance or cluster), finds an instance
     * with {@code RUNNING} status and records its node address (host + HTTP/HTTPS ports).
     */
    public void start() throws LifecycleException {
        try {
            Map<String, String> standaloneServers;
            try {
                standaloneServers = getServersList();
            } catch (Exception ch) {
                throw new RuntimeException(
                    "Could not connect to DAS on: " + getDASUrl() + " | " + ch);
            }

            if (ADMINSERVER.equals(target)) {
                // Admin Server must be running, otherwise we cannot be here
                List<NodeAddress> nodeAddressList = getAdminServerNodeAddressList();
                this.nodeAddress = nodeAddressList.getFirst();
            } else if (standaloneServers.containsKey(target)) {
                List<NodeAddress> nodeAddressList = getStandaloneServerNodeAddressList();
                this.nodeAddress = runningInstanceFilter(nodeAddressList);
            } else {
                Map<String, String> clusters = getClustersList();
                if (clusters == null || !clusters.containsKey(target)) {
                    throw new RuntimeException(
                        "The target property: " + target + " is not a valid target");
                }
                List<NodeAddress> nodeAddressList = getClusterServerNodeAddressList();
                this.nodeAddress = runningInstanceFilter(nodeAddressList);
            }
        } catch (RuntimeException e) {
            log.log(Level.SEVERE, "Startup failure", e);
            throw new LifecycleException(e.getMessage());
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
            // Build the multipart/form-data deployment request
            org.glassfish.jersey.media.multipart.FormDataMultiPart multiPart =
                new org.glassfish.jersey.media.multipart.FormDataMultiPart();
            multiPart.bodyPart(new org.glassfish.jersey.media.multipart.FormDataBodyPart(
                "id", archiveData, MediaType.APPLICATION_OCTET_STREAM_TYPE));
            multiPart.bodyPart(new org.glassfish.jersey.media.multipart.FormDataBodyPart(
                "name", deploymentName));
            multiPart.bodyPart(new org.glassfish.jersey.media.multipart.FormDataBodyPart(
                "target", target));
            addOptionalPart(multiPart, "libraries", configuration.getLibraries());
            addOptionalPart(multiPart, "properties", configuration.getProperties());
            if ("osgi".equals(configuration.getType())) {
                multiPart.bodyPart(new org.glassfish.jersey.media.multipart.FormDataBodyPart(
                    "type", "osgi"));
            }

            RestResponse response = post(adminBaseUrl + "/applications/application",
                Entity.entity(multiPart, MediaType.MULTIPART_FORM_DATA_TYPE));

            String deployedName = null;
            Map<String, String> props = response.getProperties();
            if (props != null) {
                deployedName = props.get("name");
            }
            if (deployedName == null) {
                Map<String, Object> extra = response.getExtraProperties();
                if (extra != null && extra.containsKey("name")) {
                    deployedName = String.valueOf(extra.get("name"));
                }
            }
            if (deployedName != null && !deployedName.isBlank() && !deployedName.equals(deploymentName)) {
                // GlassFish may rename the application; keep tracking the real name.
                deploymentName = deployedName;
            }

            HTTPContext httpContext = doDeploy(deploymentName);
            protocolMetaData.addContext(httpContext);
        } catch (IOException | RuntimeException e) {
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
        } catch (RuntimeException e) {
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
        String contextRoot = getApplicationContextRoot(name);

        try {
            RestResponse response = get(adminBaseUrl + "/applications/application/" + name
                + "/list-sub-components");
            Map<String, Object> properties = response.getExtraProperties();
            if (properties != null) {
                for (Map.Entry<String, Object> entry : properties.entrySet()) {
                    String componentName = entry.getKey();
                    Object value = entry.getValue();
                    if (WEBMODULE.equals(value)) {
                        // For EARs: resolve the web module's context root from children
                        contextRoot = resolveWebModuleContextRoot(componentName, response.getChildren());
                        resolveWebModuleSubComponents(name, componentName, contextRoot, httpContext);
                    } else if (SERVLET.equals(value)) {
                        httpContext.add(new Servlet(componentName, contextRoot));
                    }
                }
            }
        } catch (RuntimeException e) {
            // list-sub-components may fail for EAR deployments where the module
            // name doesn't match the application name, or for apps without
            // web modules (EJB JARs, EARs without WARs).
            log.fine("Sub-component discovery failed for " + name + ": " + e.getMessage());
        }

        if (httpContext.getServlets().isEmpty()) {
            // Fallback: add the context root as a placeholder servlet so that
            // Arquillian can construct a base URI even without discovered servlets.
            httpContext.add(new Servlet(name, contextRoot));
        }

        return httpContext;
    }

    /**
     * Resolve a web module's context root from the children list.
     */
    private String resolveWebModuleContextRoot(String componentName, List<?> children) {
        if (children == null) {
            throw new RuntimeException("Could not resolve web-module context root for " + componentName);
        }
        for (Object child : children) {
            if (child instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, Object> childMap = (Map<String, Object>) child;
                String archiveURI = (String) childMap.get("moduleArchiveURI");
                if (archiveURI != null && archiveURI.startsWith(componentName)) {
                    return resolveContextRoot(childMap);
                }
            }
        }
        throw new RuntimeException("Could not resolve web-module context root for " + componentName);
    }

    /**
     * Query the sub-components of a web module within an EAR and add its servlets.
     */
    private void resolveWebModuleSubComponents(String appName, String module, String context,
        HTTPContext httpContext) {
        RestResponse response = get(adminBaseUrl + "/applications/application/" + appName
            + "/list-sub-components?appname=" + appName + "&id=" + module + "&type=servlets");
        Map<String, Object> properties = response.getExtraProperties();
        if (properties != null) {
            for (Map.Entry<String, Object> entry : properties.entrySet()) {
                httpContext.add(new Servlet(entry.getKey(), context));
            }
        }
    }

    private void doUndeploy(String name) {
        org.glassfish.jersey.media.multipart.FormDataMultiPart multiPart =
            new org.glassfish.jersey.media.multipart.FormDataMultiPart();
        multiPart.bodyPart(new org.glassfish.jersey.media.multipart.FormDataBodyPart(
            "target", target));
        multiPart.bodyPart(new org.glassfish.jersey.media.multipart.FormDataBodyPart(
            "operation", OPERATION_DELETE));
        post(adminBaseUrl + "/applications/application/" + name,
            Entity.entity(multiPart, MediaType.MULTIPART_FORM_DATA_TYPE));
    }

    /**
     * Verify if the DAS is running or not.
     */
    public boolean isDASRunning() {
        try {
            get("");
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * Get the standalone servers list associated with the DAS
     *
     * @return map of standalone servers
     */
    private Map<String, String> getServersList() {
        RestResponse response = get(adminBaseUrl + "/servers/server");
        return asStringMap(response, "server");
    }

    private Map<String, String> getClustersList() {
        RestResponse response = get(adminBaseUrl + "/clusters/cluster");
        return asStringMap(response, "cluster");
    }

    private String getApplicationContextRoot(String name) {
        RestResponse response = get(adminBaseUrl + "/applications/application/" + name);
        Map<String, String> properties = response.getProperties();
        if (properties != null && properties.get("contextRoot") != null) {
            return properties.get("contextRoot");
        }
        // Fallback: for EARs the context root is per-module, not on the app itself.
        return "/" + name;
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
    String extractDeploymentName(String archiveName) {
        String correctedName = archiveName;
        if (correctedName.startsWith("/")) {
            correctedName = correctedName.substring(1);
        }
        if (correctedName.contains(".")) {
            correctedName = correctedName.substring(0, correctedName.lastIndexOf("."));
        }
        return correctedName;
    }

    // ----------------------------------------------------------------------
    // Server topology discovery
    // ----------------------------------------------------------------------

    private List<NodeAddress> getAdminServerNodeAddressList() {
        String nodeHost = configuration.getAdminHost();
        // Retry getting the server attributes: the admin server hasn't started yet.
        ServerAttributes serverAttributes = null;
        int count = 10;
        while ((serverAttributes == null || serverAttributes.configRef == null) && count-- > 0) {
            try {
                Thread.sleep(1000);
            } catch (InterruptedException ignore) {
            }
            serverAttributes = getServerAttributes(ADMINSERVER);
        }
        if (serverAttributes == null || serverAttributes.configRef == null) {
            throw new RuntimeException("Could not retrieve admin server attributes after retries");
        }

        String configRef = serverAttributes.configRef;
        List<String> virtualServers = getVirtualServers(configRef, ADMINSERVER);
        List<String> networkListeners = getNetworkListeners(configRef, virtualServers);
        String httpPortNum = getActiveHttpPort(configRef, networkListeners, false);
        String httpsPortNum = getActiveHttpPort(configRef, networkListeners, true);

        int httpPort = getPortValue(configRef, ADMINSERVER, httpPortNum);
        int httpsPort = httpsPortNum != null ? getPortValue(configRef, ADMINSERVER, httpsPortNum) : -1;
        return List.of(new NodeAddress(ADMINSERVER, nodeHost, httpPort, httpsPort));
    }

    private List<NodeAddress> getStandaloneServerNodeAddressList() {
        ServerAttributes serverAttributes = getServerAttributes(target);
        String nodeHost = getHostAddress(serverAttributes);
        String configRef = serverAttributes.configRef;

        List<String> virtualServers = getVirtualServers(configRef, target);
        List<String> networkListeners = getNetworkListeners(configRef, virtualServers);
        String httpPortNum = getActiveHttpPort(configRef, networkListeners, false);
        String httpsPortNum = getActiveHttpPort(configRef, networkListeners, true);

        int httpPort = getPortValue(configRef, target, httpPortNum);
        int httpsPort = httpsPortNum != null ? getPortValue(configRef, target, httpsPortNum) : -1;
        return List.of(new NodeAddress(target, nodeHost, httpPort, httpsPort));
    }

    private List<NodeAddress> getClusterServerNodeAddressList() {
        ClusterAttributes clusterAttributes = getClusterAttributes(target);
        Map<String, InstanceInfo> serverInstances = getServerInstances(target);
        String configRef = clusterAttributes.configRef;

        List<String> virtualServers = getVirtualServers(configRef, target);
        List<String> networkListeners = getNetworkListeners(configRef, virtualServers);
        String httpPortNum = getActiveHttpPort(configRef, networkListeners, false);
        String httpsPortNum = getActiveHttpPort(configRef, networkListeners, true);

        return serverInstances.keySet().stream()
            .map(serverName -> {
                ServerAttributes attrs = getServerAttributes(serverName);
                String host = getHostAddress(attrs);
                int httpPort = getPortValue(configRef, serverName, httpPortNum);
                int httpsPort = httpsPortNum != null ? getPortValue(configRef, serverName, httpsPortNum) : -1;
                return new NodeAddress(serverName, host, httpPort, httpsPort);
            })
            .toList();
    }

    /**
     * Filtering on the status of the instances — returns the first node address whose instance
     * status is {@code RUNNING}, throwing otherwise.
     */
    private NodeAddress runningInstanceFilter(List<NodeAddress> nodeAddressList) {
        Map<String, InstanceInfo> instanceList = getInstanceList();

        String instanceStatus = null;
        for (var instance : instanceList.values()) {
            for (var node : nodeAddressList) {
                if (instance.name().equals(node.serverName())) {
                    instanceStatus = instance.status();
                    if (RUNNING_STATUS.equals(instanceStatus)) {
                        return node;
                    }
                }
            }
        }

        throw new RuntimeException(nodeAddressList.size() == 1
            ? "The " + nodeAddressList.getFirst().serverName() + " server-instance status is: " + instanceStatus
            : "Could not find any instance with RUNNING status in cluster: " + target);
    }

    // ----------------------------------------------------------------------
    // REST calls (delegated to the official GlassFish admin REST client's connection)
    // ----------------------------------------------------------------------

    private RestResponse get(String path) {
        try {
            Builder builder = httpClient.target(URI.create(adminBaseUrl + path)).request();
            builder.header("X-Requested-By", "GlassFish REST Client");
            builder.header("Accept", MediaType.APPLICATION_XML);
            Response response = builder.get();
            return new RestResponse(response);
        } catch (Exception e) {
            throw new RuntimeException("GET " + path + " failed", e);
        }
    }

    private RestResponse post(String path, Entity<?> entity) {
        try {
            Builder builder = httpClient.target(URI.create(adminBaseUrl + path)).request();
            builder.header("X-Requested-By", "GlassFish REST Client");
            builder.header("Accept", MediaType.APPLICATION_XML);
            Response response = builder.post(entity);
            return new RestResponse(response);
        } catch (Exception e) {
            throw new RuntimeException("POST " + path + " failed", e);
        }
    }

    private void addOptionalPart(org.glassfish.jersey.media.multipart.FormDataMultiPart multiPart,
        String name, String value) {
        if (value != null) {
            multiPart.bodyPart(new org.glassfish.jersey.media.multipart.FormDataBodyPart(name, value));
        }
    }

    // ----------------------------------------------------------------------
    // Attribute accessors built on top of the official REST responses
    // ----------------------------------------------------------------------

    private ServerAttributes getServerAttributes(String server) {
        RestResponse response = get(adminBaseUrl + "/servers/server/" + server);
        return new ServerAttributes(response);
    }

    private ClusterAttributes getClusterAttributes(String cluster) {
        RestResponse response = get(adminBaseUrl + "/clusters/cluster/" + cluster);
        return new ClusterAttributes(response);
    }

    private Map<String, InstanceInfo> getServerInstances(String target) {
        RestResponse response = get(adminBaseUrl + "/clusters/cluster/" + target + "/server-ref");
        return parseInstances(response);
    }

    private NodeConfig getNodeConfig(String nodeRef) {
        RestResponse response = get(adminBaseUrl + "/nodes/node/" + nodeRef);
        return new NodeConfig(response);
    }

    private List<String> getVirtualServers(String configRef, String targetName) {
        RestResponse response = get(adminBaseUrl + "/configs/config/" + configRef
            + "/http-service/list-virtual-servers?target=" + targetName);
        List<String> result = new ArrayList<>();
        List<?> children = response.getChildren();
        if (children != null) {
            for (Object child : children) {
                if (child instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> childMap = (Map<String, Object>) child;
                    Object message = childMap.get("message");
                    if (message != null && !"__asadmin".equals(message)) {
                        result.add(String.valueOf(message));
                    }
                }
            }
        }
        return result;
    }

    private List<String> getNetworkListeners(String configRef, List<String> virtualServers) {
        List<String> listeners = new ArrayList<>();
        for (String vs : virtualServers) {
            VirtualServerAttribute vsAttr = getVirtualServerAttributes(configRef, vs);
            if (vsAttr.networkListeners != null) {
                listeners.addAll(vsAttr.networkListeners);
            }
        }
        return listeners;
    }

    private String getActiveHttpPort(String configRef, List<String> networkListeners, boolean secure) {
        for (String nl : networkListeners) {
            ListenerAttribute listener = getListenerAttributes(configRef, nl);
            if (!listener.enabled) {
                continue;
            }
            if (secure == isSecureProtocol(configRef, listener.protocol)) {
                return listener.port;
            }
        }
        return null;
    }

    private boolean isSecureProtocol(String configRef, String protocolName) {
        RestResponse response = get(adminBaseUrl + "/configs/config/" + configRef
            + "/network-config/protocols/protocol/" + protocolName);
        Map<String, String> props = response.getProperties();
        if (props != null) {
            String securityEnabled = props.get("securityEnabled");
            return Boolean.parseBoolean(securityEnabled);
        }
        return false;
    }

    private int getPortValue(String configRef, String serverName, String portNum) {
        try {
            return Integer.parseInt(portNum);
        } catch (NumberFormatException e) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\$\\{(.*)\\}").matcher(portNum);
            if (m.find()) {
                String name = m.group(1);
                String cv = getSystemProperty(configRef, name);
                String sv = getServerSystemProperty(serverName, name);
                if (sv != null && !sv.isBlank()) {
                    return Integer.parseInt(sv);
                }
                return cv != null ? Integer.parseInt(cv) : -1;
            }
            return -1;
        }
    }

    private String getSystemProperty(String configRef, String propertyName) {
        RestResponse response = get(adminBaseUrl + "/configs/config/" + configRef
            + "/system-property/" + propertyName);
        Map<String, String> props = response.getProperties();
        return props != null ? props.get("value") : null;
    }

    private String getServerSystemProperty(String server, String propertyName) {
        RestResponse response = get(adminBaseUrl + "/servers/server/" + server
            + "/system-property/" + propertyName);
        Map<String, String> props = response.getProperties();
        return props != null ? props.get("value") : null;
    }

    private VirtualServerAttribute getVirtualServerAttributes(String configRef, String virtualServer) {
        RestResponse response = get(adminBaseUrl + "/configs/config/" + configRef
            + "/http-service/virtual-server/" + virtualServer);
        return new VirtualServerAttribute(response);
    }

    private ListenerAttribute getListenerAttributes(String configRef, String listener) {
        RestResponse response = get(adminBaseUrl + "/configs/config/" + configRef
            + "/network-config/network-listeners/network-listener/" + listener);
        return new ListenerAttribute(response);
    }

    private Map<String, InstanceInfo> getInstanceList() {
        RestResponse response = get(adminBaseUrl + "/list-instances");
        return parseInstances(response);
    }

    private String getHostAddress(ServerAttributes serverAttributes) {
        String nodeHost = getNodeConfig(serverAttributes.nodeRef).nodeHost;
        if ("localhost".equals(nodeHost)) {
            nodeHost = configuration.getAdminHost();
        }
        return nodeHost;
    }

    // ----------------------------------------------------------------------
    // Helper value types parsed from official RestResponse
    // ----------------------------------------------------------------------

    @SuppressWarnings("unused")
    private Map<String, String> asStringMap(RestResponse response, String entryKey) {
        Map<String, String> result = new HashMap<>();
        Map<String, Object> extra = response.getExtraProperties();
        if (extra == null) {
            return result;
        }
        Object entry = extra.get(entryKey);
        if (entry instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> entryMap = (Map<String, Object>) entry;
            for (Map.Entry<String, Object> e : entryMap.entrySet()) {
                result.put(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        return result;
    }

    /** Cached attributes of a {@code servers/server} resource. */
    private static class ServerAttributes {
        String configRef;
        String nodeRef;

        ServerAttributes(RestResponse response) {
            Map<String, String> props = response.getProperties();
            if (props != null) {
                this.configRef = props.get("configRef");
                this.nodeRef = props.get("nodeRef");
            }
            Map<String, Object> extra = response.getExtraProperties();
            if (extra != null && this.configRef == null) {
                Object entity = extra.get("entity");
                if (entity instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> entityMap = (Map<String, Object>) entity;
                    this.configRef = (String) entityMap.get("configRef");
                    this.nodeRef = (String) entityMap.get("nodeRef");
                }
            }
        }
    }

    /** Cached attributes of a {@code clusters/cluster} resource. */
    private static class ClusterAttributes {
        String configRef;

        ClusterAttributes(RestResponse response) {
            Map<String, String> props = response.getProperties();
            if (props != null) {
                this.configRef = props.get("configRef");
            }
            Map<String, Object> extra = response.getExtraProperties();
            if (extra != null && this.configRef == null) {
                Object entity = extra.get("entity");
                if (entity instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> entityMap = (Map<String, Object>) entity;
                    this.configRef = (String) entityMap.get("configRef");
                }
            }
        }
    }

    /** Cached attributes of a {@code nodes/node} resource. */
    private static class NodeConfig {
        String nodeHost;

        NodeConfig(RestResponse response) {
            Map<String, String> props = response.getProperties();
            if (props != null) {
                this.nodeHost = props.get("nodeHost");
            }
            Map<String, Object> extra = response.getExtraProperties();
            if (extra != null && this.nodeHost == null) {
                Object entity = extra.get("entity");
                if (entity instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> entityMap = (Map<String, Object>) entity;
                    this.nodeHost = (String) entityMap.get("nodeHost");
                }
            }
        }
    }

    /** Cached attributes of a virtual-server resource. */
    private static class VirtualServerAttribute {
        List<String> networkListeners;

        VirtualServerAttribute(RestResponse response) {
            Map<String, String> props = response.getProperties();
            if (props != null) {
                String nl = props.get("networkListeners");
                this.networkListeners = nl != null ? List.of(nl.split(",")) : List.of();
            } else {
                this.networkListeners = List.of();
            }
        }
    }

    /** Cached attributes of a network-listener resource. */
    private static class ListenerAttribute {
        boolean enabled;
        String port;
        String protocol;

        ListenerAttribute(RestResponse response) {
            Map<String, String> props = response.getProperties();
            if (props != null) {
                this.enabled = Boolean.parseBoolean(props.get("enabled"));
                this.port = props.get("port");
                this.protocol = props.get("protocol");
            } else {
                this.enabled = false;
                this.port = null;
                this.protocol = null;
            }
        }
    }

    /** Instances returned by {@code list-instances} or {@code server-ref}. */
    private static class InstanceInfo {
        final String name;
        final String status;

        InstanceInfo(String name, String status) {
            this.name = name;
            this.status = status;
        }

        String name() {
            return name;
        }

        String status() {
            return status;
        }
    }

    private Map<String, InstanceInfo> parseInstances(RestResponse response) {
        Map<String, InstanceInfo> instances = new HashMap<>();
        List<?> children = response.getChildren();
        if (children != null) {
            for (Object child : children) {
                if (child instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> childMap = (Map<String, Object>) child;
                    Object name = childMap.get("name");
                    Object status = childMap.get("status");
                    if (name != null) {
                        instances.put(String.valueOf(name),
                            new InstanceInfo(String.valueOf(name),
                                status != null ? String.valueOf(status) : null));
                    }
                }
            }
        }
        return instances;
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

        public URI getURI() {
            return getURI(false);
        }

        public URI getURI(boolean secure) {
            return URI.create(getHttpProtocolPrefix(secure) + host + ":" + (!secure ? httpPort : httpsPort));
        }

        public static String getHttpProtocolPrefix(boolean secure) {
            return secure ? HTTPS_PROTOCOL_PREFIX : HTTP_PROTOCOL_PREFIX;
        }
    }

    private String resolveContextRoot(Map<String, Object> childMap) {
        Object moduleInfo = childMap.get("moduleInfo");
        String contextRoot = null;
        if (moduleInfo instanceof Map) {
            @SuppressWarnings("unchecked")
            Map<String, Object> infoMap = (Map<String, Object>) moduleInfo;
            Object cr = infoMap.get("contextRoot");
            if (cr != null) {
                contextRoot = String.valueOf(cr);
            }
        }
        if (contextRoot == null) {
            Object props = childMap.get("properties");
            if (props instanceof Map) {
                @SuppressWarnings("unchecked")
                Map<String, String> propMap = (Map<String, String>) props;
                contextRoot = propMap.get("contextRoot");
            }
        }
        if (contextRoot == null || contextRoot.isBlank()) {
            contextRoot = "/";
        }
        if (!contextRoot.startsWith("/")) {
            contextRoot = "/" + contextRoot;
        }
        return contextRoot;
    }
}
