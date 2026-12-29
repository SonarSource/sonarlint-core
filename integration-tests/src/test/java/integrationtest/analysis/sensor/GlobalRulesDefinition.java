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

import org.sonar.api.server.rule.RuleParamType;
import org.sonar.api.server.rule.RulesDefinition;

/**
 * Declares a single rule, with one parameter of each type.
 */
public class GlobalRulesDefinition implements RulesDefinition {
  @Override
  public void define(Context context) {
    var repository = context.createRepository("global", "xml").setName("Global");
    var rule = repository.createRule("inc")
      .setActivatedByDefault(true)
      .setName("Increment")
      .setHtmlDescription("Increment message after every analysis");
    rule.createParam("stringParam")
      .setType(RuleParamType.STRING);
    rule.createParam("textParam")
      .setType(RuleParamType.TEXT)
      .setDefaultValue("text\nparameter");
    rule.createParam("intParam")
      .setType(RuleParamType.INTEGER)
      .setDefaultValue("42");
    rule.createParam("boolParam")
      .setType(RuleParamType.BOOLEAN)
      .setDefaultValue("true");
    rule.createParam("floatParam")
      .setType(RuleParamType.FLOAT)
      .setDefaultValue("3.14159265358");
    rule.createParam("enumParam")
      .setType(RuleParamType.singleListOfValues("enum1", "enum2", "enum3"))
      .setDefaultValue("enum1");
    rule.createParam("enumListParam")
      .setType(RuleParamType.multipleListOfValues("list1", "list2", "list3"))
      .setDefaultValue("list1,list2");
    rule.createParam("multipleIntegersParam")
      .setType(RuleParamType.parse("INTEGER,multiple=true,values=\"80,120,160\""));
    repository.done();
  }
}
