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
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;

import org.jboss.shrinkwrap.api.Archive;
import org.jboss.shrinkwrap.api.exporter.ZipExporter;

/**
 * Utility to turn a ShrinkWrap {@link Archive} into a {@link URI} that the
 * embedded GlassFish deployer can consume.
 */
public final class ShrinkWrapUtil {

    private ShrinkWrapUtil() {
    }

    /**
     * Exports the archive to a temporary file and returns its {@link URI}.
     *
     * @param archive - archive to export
     * @return URI of the exported archive
     * @throws IOException when the archive cannot be exported
     */
    public static URI toURL(Archive<?> archive) throws IOException {
        File temp = File.createTempFile("arquillian-deploy-", ".tmp");
        temp.deleteOnExit();
        try (InputStream in = archive.as(ZipExporter.class).exportAsInputStream();
             FileOutputStream out = new FileOutputStream(temp)) {
            in.transferTo(out);
        }
        return temp.toURI();
    }
}
