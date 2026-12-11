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
package org.sonarsource.sonarlint.core.repository.connection;

import javax.annotation.Nullable;
import org.junit.jupiter.api.Test;
import org.sonarsource.sonarlint.core.SonarCloudRegion;

import static org.assertj.core.api.Assertions.assertThat;

class ConnectionConfigurationRepositoryTest {

  @Test
  void should_find_all_exact_organization_matches_despite_incomplete_connections() {
    var repository = new ConnectionConfigurationRepository();
    var firstMatch = cloudConnection("cloud-eu", "sonarsource", SonarCloudRegion.EU);
    var secondMatch = cloudConnection("cloud-us", "sonarsource", SonarCloudRegion.US);
    repository.addOrReplace(firstMatch);
    repository.addOrReplace(secondMatch);
    repository.addOrReplace(cloudConnection("incomplete-cloud", null, SonarCloudRegion.EU));
    repository.addOrReplace(new SonarQubeConnectionConfiguration("server", "https://sonarqube.example.com", false));

    assertThat(repository.findByOrganization("sonarsource")).containsExactlyInAnyOrder(firstMatch, secondMatch);
    assertThat(repository.findByOrganization("SonarSource")).isEmpty();
    assertThat(repository.findByOrganization(null)).isEmpty();
  }

  private static SonarCloudConnectionConfiguration cloudConnection(String id, @Nullable String organization, SonarCloudRegion region) {
    return new SonarCloudConnectionConfiguration(region.getProductionUri(), region.getApiProductionUri(), id, organization, region, false);
  }

}
