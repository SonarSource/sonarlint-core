/*
 * SonarLint Core - Implementation
 * Copyright (C) SonarSource Sàrl
 * mailto:info AT sonarsource DOT com
 *
 * This program is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 3 of the License, or (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public License
 * along with this program; if not, write to the Free Software Foundation,
 * Inc., 51 Franklin Street, Fifth Floor, Boston, MA  02110-1301, USA.
 */
package org.sonarsource.sonarlint.core.plugin.source.binaries;

import java.io.BufferedInputStream;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.annotation.CheckForNull;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.bouncycastle.openpgp.PGPCompressedData;
import org.bouncycastle.openpgp.PGPException;
import org.bouncycastle.openpgp.PGPObjectFactory;
import org.bouncycastle.openpgp.PGPPublicKey;
import org.bouncycastle.openpgp.PGPPublicKeyRingCollection;
import org.bouncycastle.openpgp.PGPSignature;
import org.bouncycastle.openpgp.PGPSignatureList;
import org.bouncycastle.openpgp.PGPUtil;
import org.bouncycastle.openpgp.operator.jcajce.JcaKeyFingerprintCalculator;
import org.bouncycastle.openpgp.operator.jcajce.JcaPGPContentVerifierBuilderProvider;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;
import org.sonarsource.sonarlint.core.plugin.resources.ResourceIntegrity;

/**
 * Verifies downloaded artifacts: the PGP signature with the SonarSource public keys, or the bundled hash for a ZIP plugin.
 */
public class BinariesSignatureVerifier {

  private static final SonarLintLogger LOG = SonarLintLogger.get();
  private static final List<String> SONAR_PUBLIC_KEYS = List.of(
    "ondemand/sonarsource-public.key",
    // Kept temporarily for artifacts signed before the November 2026 signing key rotation
    "ondemand/sonarsource-public-legacy.key");
  private static final BouncyCastleProvider BOUNCY_CASTLE_PROVIDER = new BouncyCastleProvider();

  /**
   * The JAR of a ZIP plugin is checked against the SHA-256 and size bundled in its resources manifest, any other plugin against
   * its bundled PGP signature.
   */
  boolean verify(Path artifactFile, BinariesArtifact artifact) {
    var manifest = artifact.manifest();
    if (manifest.isEmpty()) {
      return verify(artifactFile, artifact.signatureResourcePath());
    }
    try {
      ResourceIntegrity.verify(artifactFile, manifest.get().jar(), "Plugin " + artifact.artifactKey());
      return true;
    } catch (IllegalStateException | UncheckedIOException e) {
      LOG.error("Integrity check failed: {}", e.getMessage());
      return false;
    }
  }

  boolean verify(Path artifactFile, String signatureResourcePath) {
    var keyRings = loadPublicKeyRings();
    if (keyRings == null) {
      return false;
    }
    var isValid = verifyPgpSignature(artifactFile, signatureResourcePath, keyRings);
    if (isValid) {
      LOG.debug("Artifact file signature verified successfully");
    }
    return isValid;
  }

  private List<PGPPublicKeyRingCollection> loadPublicKeyRings() {
    var keyRings = new ArrayList<PGPPublicKeyRingCollection>();
    for (var publicKeyResourcePath : SONAR_PUBLIC_KEYS) {
      try (var keyStream = getClass().getClassLoader().getResourceAsStream(publicKeyResourcePath)) {
        if (keyStream == null) {
          throw new FileNotFoundException("PGP key not found in resources: " + publicKeyResourcePath);
        }

        var decoder = PGPUtil.getDecoderStream(new BufferedInputStream(keyStream));
        keyRings.add(new PGPPublicKeyRingCollection(decoder, new JcaKeyFingerprintCalculator()));
      } catch (IOException | PGPException e) {
        LOG.error("Error loading public key ring from " + publicKeyResourcePath, e);
        return null;
      }
    }
    return keyRings;
  }

  /**
   * Whether the bundled signature was made with one of the bundled public keys. Unlike {@link #verify(Path, String)}, this
   * does not need the signed file.
   */
  boolean hasPublicKeyFor(String signatureResourcePath) {
    var keyRings = loadPublicKeyRings();
    if (keyRings == null) {
      return false;
    }
    try {
      var signature = readBundledSignature(signatureResourcePath);
      return signature != null && findPublicKey(keyRings, signature.getKeyID()) != null;
    } catch (IOException | PGPException e) {
      LOG.error("Error reading PGP signature", e);
      return false;
    }
  }

  @CheckForNull
  private PGPSignature readBundledSignature(String signatureResourcePath) throws IOException, PGPException {
    try (var signatureStream = getClass().getClassLoader().getResourceAsStream(signatureResourcePath)) {
      if (signatureStream == null) {
        LOG.error("Could not find bundled signature at resource path: {}", signatureResourcePath);
        return null;
      }

      try (var decoderStream = PGPUtil.getDecoderStream(new BufferedInputStream(signatureStream))) {
        var pgpFact = new PGPObjectFactory(decoderStream, new JcaKeyFingerprintCalculator());

        // Handle both compressed and uncompressed signature formats
        var signatureList = extractSignatureList(pgpFact);
        if (signatureList == null || signatureList.isEmpty()) {
          LOG.error("No signatures found in signature file");
          return null;
        }
        return signatureList.get(0);
      }
    }
  }

  private boolean verifyPgpSignature(Path dataFile, String signatureResourcePath, List<PGPPublicKeyRingCollection> keyRings) {
    try {
      var signature = readBundledSignature(signatureResourcePath);
      if (signature == null) {
        return false;
      }

      var publicKey = findPublicKey(keyRings, signature.getKeyID());
      if (publicKey == null) {
        LOG.error("Public key not found for signature keyID={}", signature.getKeyID());
        return false;
      }

      signature.init(new JcaPGPContentVerifierBuilderProvider().setProvider(BOUNCY_CASTLE_PROVIDER), publicKey);

      try (var dataIn = new FileInputStream(dataFile.toFile())) {
        var buffer = new byte[8192];
        int bytesRead;
        while ((bytesRead = dataIn.read(buffer)) != -1) {
          signature.update(buffer, 0, bytesRead);
        }
      }

      return signature.verify();
    } catch (IOException | PGPException e) {
      LOG.error("Error verifying PGP signature", e);
      return false;
    }
  }

  private static PGPPublicKey findPublicKey(List<PGPPublicKeyRingCollection> keyRings, long keyId) {
    return keyRings.stream()
      .map(keyRing -> keyRing.getPublicKey(keyId))
      .filter(Objects::nonNull)
      .findFirst()
      .orElse(null);
  }

  private static PGPSignatureList extractSignatureList(PGPObjectFactory pgpFact) {
    try {
      var obj = pgpFact.nextObject();
      if (obj instanceof PGPCompressedData compressedData) {
        var innerFactory = new PGPObjectFactory(compressedData.getDataStream(), new JcaKeyFingerprintCalculator());
        var innerObj = innerFactory.nextObject();
        if (innerObj instanceof PGPSignatureList signatureList) {
          return signatureList;
        }
      } else if (obj instanceof PGPSignatureList signatureList) {
        return signatureList;
      }
    } catch (IOException | PGPException e) {
      LOG.error("Error extracting signature list", e);
    }
    return null;
  }

}
