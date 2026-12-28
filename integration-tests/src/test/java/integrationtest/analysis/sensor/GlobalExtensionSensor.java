/*
 * SonarLint Core - Integration Tests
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
package integrationtest.analysis.sensor;

import org.sonar.api.batch.sensor.Sensor;
import org.sonar.api.batch.sensor.SensorContext;
import org.sonar.api.batch.sensor.SensorDescriptor;
import org.sonar.api.rule.RuleKey;

public class GlobalExtensionSensor implements Sensor {
  private final GlobalExtension globalExtension;

  public GlobalExtensionSensor(GlobalExtension globalExtension) {
    this.globalExtension = globalExtension;
  }

  @Override
  public void describe(SensorDescriptor descriptor) {
    descriptor.name("Global")
      .onlyOnLanguage("xml");
  }

  @Override
  public void execute(SensorContext context) {
    for (var inputFile : context.fileSystem().inputFiles(context.fileSystem().predicates().all())) {
      var issue = context.newIssue();
      issue
        .forRule(RuleKey.of("global", "inc"))
        .at(issue.newLocation().on(inputFile).message("Issue number " + globalExtension.getAndInc()))
        .save();
    }
  }
}
