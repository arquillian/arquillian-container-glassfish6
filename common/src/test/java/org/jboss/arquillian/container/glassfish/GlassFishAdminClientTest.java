package org.jboss.arquillian.container.glassfish;

import org.jboss.arquillian.container.spi.client.container.DeploymentException;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Unit tests for {@link GlassFishAdminClient} that do not require a running
 * GlassFish instance (the official {@link org.glassfish.admin.rest.client.RestClient}
 * is constructed but no connection is attempted unless {@link #start()} or
 * {@link #isDASRunning()} is invoked).
 */
class GlassFishAdminClientTest {

    private GlassFishAdminClient newClient() {
        GlassFishContainerConfiguration config = new GlassFishContainerConfiguration();
        config.setAdminHost("localhost");
        config.setAdminPort(4848);
        config.setAdminUser("admin");
        config.setAdminPassword("adminadmin");
        return new GlassFishAdminClient(config);
    }

    @Test
    void shouldThrowOnNullArchive() {
        GlassFishAdminClient adminClient = newClient();
        assertThrows(NullPointerException.class, () -> adminClient.deploy(null));
        assertThrows(NullPointerException.class, () -> adminClient.undeploy(null));
    }

    @Test
    void shouldReportDASNotRunningWhenUnreachable() {
        GlassFishAdminClient adminClient = newClient();
        // No GlassFish is running in unit tests, so the DAS health check must fail gracefully.
        assertFalse(adminClient.isDASRunning());
    }

    @Test
    void shouldExtractDeploymentName() {
        GlassFishAdminClient adminClient = newClient();

        assertEquals("test", adminClient.extractDeploymentName("test.war"));
        assertEquals("path/to/test", adminClient.extractDeploymentName("/path/to/test.ear"));
        assertEquals("my-app", adminClient.extractDeploymentName("my-app.war"));
        assertEquals("app", adminClient.extractDeploymentName("app"));
    }

    @Test
    void deployWithNullArchiveThrowsBeforeAnyNetworkCall() throws Exception {
        GlassFishAdminClient adminClient = newClient();
        WebArchive war = null;
        assertThrows(NullPointerException.class, () -> adminClient.deploy(war));
        assertThrows(NullPointerException.class, () -> adminClient.undeploy(war));
    }

    @Test
    void shouldCreateClientWithConfiguration() {
        GlassFishContainerConfiguration config = new GlassFishContainerConfiguration();
        config.setAdminHost("the-host");
        config.setAdminPort(9999);
        config.setAdminHttps(true);
        config.setAdminUser("the-user");
        config.setAdminPassword("the-pass");
        GlassFishAdminClient adminClient = new GlassFishAdminClient(config);
        assertNotNull(adminClient);
        assertFalse(adminClient.isDASRunning());
    }
}
