/*
 * SonarLint Core - Medium Tests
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
package mediumtest.hotspots;

import org.sonar.api.rules.RuleType;
import org.sonar.api.server.rule.RulesDefinition;

class MigratedRulesDefinition implements RulesDefinition {
  @Override
  public void define(Context context) {
    var repo = context.createRepository("java", "java");
    repo.createRule("S4790")
      .setName("Weak hash")
      .setHtmlDescription("Migrated vulnerability rule")
      .setType(RuleType.VULNERABILITY);
    repo.createRule("S100")
      .setName("Naming convention")
      .setHtmlDescription("Code smell rule")
      .setType(RuleType.CODE_SMELL);
    repo.done();
  }
}
