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

import org.sonar.api.rules.RuleType;
import org.sonar.api.server.rule.RulesDefinition;

public class FailingFileRulesDefinition implements RulesDefinition {

  @Override
  public void define(Context context) {
    var repository = context.createRepository("repo", "java");
    repository.createRule("rule1")
      .setType(RuleType.BUG)
      .setName("Rule 1")
      .setActivatedByDefault(true)
      .setHtmlDescription("desc");
    repository.createRule("rule2")
      .setType(RuleType.BUG)
      .setName("Rule 2")
      .setActivatedByDefault(true)
      .setHtmlDescription("desc");
    repository.done();
  }
}
