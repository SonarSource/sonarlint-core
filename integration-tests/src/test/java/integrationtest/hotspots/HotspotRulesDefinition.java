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
package integrationtest.hotspots;

import org.sonar.api.rules.RuleType;
import org.sonar.api.server.rule.RulesDefinition;

public class HotspotRulesDefinition implements RulesDefinition {

  @Override
  public void define(Context context) {
    var repository = context.createRepository("java", "java");
    repository.createRule("S2077")
      .setType(RuleType.SECURITY_HOTSPOT)
      .setName("Formatting SQL queries is security-sensitive")
      .setActivatedByDefault(true)
      .setHtmlDescription("Review the formatted SQL queries");
    repository.done();
  }
}
