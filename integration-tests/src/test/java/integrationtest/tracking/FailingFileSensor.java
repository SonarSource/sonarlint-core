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
package integrationtest.tracking;

import java.io.IOException;
import java.io.UncheckedIOException;
import org.sonar.api.batch.fs.InputFile;
import org.sonar.api.batch.sensor.Sensor;
import org.sonar.api.batch.sensor.SensorContext;
import org.sonar.api.batch.sensor.SensorDescriptor;
import org.sonar.api.rule.RuleKey;

public class FailingFileSensor implements Sensor {

  @Override
  public void describe(SensorDescriptor descriptor) {
    descriptor.name("FailingFileSensor");
  }

  @Override
  public void execute(SensorContext context) {
    for (var inputFile : context.fileSystem().inputFiles(context.fileSystem().predicates().all())) {
      var content = readContent(inputFile);
      if (content.contains("ISSUE_1")) {
        raiseIssue(context, inputFile, "rule1", "Issue 1");
      }
      if (content.contains("ISSUE_2")) {
        raiseIssue(context, inputFile, "rule2", "Issue 2");
      }
      if (content.contains("FAIL")) {
        context.newAnalysisError().onFile(inputFile).message("Simulated failure").save();
      }
    }
  }

  private static String readContent(InputFile inputFile) {
    try {
      return inputFile.contents();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void raiseIssue(SensorContext context, InputFile inputFile, String rule, String message) {
    var newIssue = context.newIssue();
    var location = newIssue.newLocation()
      .message(message)
      .at(inputFile.newRange(1, 0, 1, 1))
      .on(inputFile);
    newIssue.at(location).forRule(RuleKey.of("repo", rule)).save();
  }
}
