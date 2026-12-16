package org.jboss.arquillian.container.glassfish;

import ee.omnifish.glassfish.admin.rest.AdminRestClient;
import org.jboss.arquillian.container.spi.client.container.DeploymentException;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GlassFishAdminClientTest {

    private AdminRestClient restClient;
    private GlassFishAdminClient adminClient;
    private WebArchive war;

    @BeforeEach
    void setUp() {
        restClient = mock(AdminRestClient.class);
        var config = new GlassFishContainerConfiguration();
        config.setAdminHost("localhost");
        config.setAdminPort(4848);
        config.setAdminUser("admin");
        config.setAdminPassword("adminadmin");
        adminClient = new GlassFishAdminClient(config, restClient);
        adminClient.setNodeAddress(new GlassFishAdminClient.NodeAddress("server", "localhost", 8080, 8181));

        war = ShrinkWrap.create(WebArchive.class, "test.war")
            .add(new StringAsset("<html/>"), "index.html");
    }

    @Test
    void shouldThrowOnNullArchive() {
        assertThrows(NullPointerException.class, () -> adminClient.deploy(null));
        assertThrows(NullPointerException.class, () -> adminClient.undeploy(null));
    }

    @Test
    void shouldDeploySuccessfully() throws IOException, DeploymentException {
        when(restClient.deploy(any(), any(), any())).thenReturn(null);
        when(restClient.servlets("test")).thenReturn(List.of());

        var metadata = adminClient.deploy(war);
        assertNotNull(metadata);
        assertFalse(metadata.getContexts().isEmpty());
    }

    @Test
    void shouldDeploySuccessfullyWithServlets() throws IOException, DeploymentException {
        when(restClient.deploy(any(), any(), any())).thenReturn("test");
        when(restClient.servlets("test")).thenReturn(List.of());

        var metadata = adminClient.deploy(war);
        assertNotNull(metadata);
    }

    @Test
    void shouldUndeploySuccessfully() throws IOException, DeploymentException {
        assertDoesNotThrow(() -> adminClient.undeploy(war));
    }

    @Test
    void shouldReportDASNotRunning() {
        when(restClient.isDASRunning()).thenReturn(false);
        assertFalse(adminClient.isDASRunning());
    }

    @Test
    void shouldReportDASRunning() {
        when(restClient.isDASRunning()).thenReturn(true);
        assertTrue(adminClient.isDASRunning());
    }
}
