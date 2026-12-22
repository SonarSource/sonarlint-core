/*
 * SonarLint Core - Test Utils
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
package org.sonarsource.sonarlint.core.test.utils.plugins;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.Attributes;
import java.util.jar.Manifest;
import net.bytebuddy.ByteBuddy;
import net.bytebuddy.description.type.TypeDescription;
import net.bytebuddy.implementation.Implementation;
import net.bytebuddy.implementation.bytecode.collection.ArrayFactory;
import net.bytebuddy.implementation.bytecode.constant.ClassConstant;
import net.bytebuddy.implementation.bytecode.member.MethodReturn;
import org.sonar.api.batch.sensor.Sensor;
import org.sonar.api.server.rule.RulesDefinition;
import org.sonarsource.sonarlint.core.test.utils.plugins.src.DefaultPlugin;
import org.sonarsource.sonarlint.core.test.utils.plugins.src.DefaultRulesDefinition;
import org.sonarsource.sonarlint.core.test.utils.plugins.src.DefaultSensor;

import static net.bytebuddy.matcher.ElementMatchers.named;

public class SonarPluginBuilder {

  /**
   * @param pluginKey a plugin key from the whitelist, see {@link org.sonarsource.sonarlint.core.commons.api.SonarLanguage#containsPlugin(String)}
   */
  public static SonarPluginBuilder newSonarPlugin(String pluginKey) {
    return new SonarPluginBuilder(pluginKey);
  }

  private Class<? extends Sensor> sensorClass = DefaultSensor.class;

  private Class<? extends RulesDefinition> rulesDefinitionClass = DefaultRulesDefinition.class;
  private final List<Class<?>> extensionClasses = new ArrayList<>();
  private final String pluginKey;

  private SonarPluginBuilder(String pluginKey) {
    this.pluginKey = pluginKey;
  }

  public SonarPluginBuilder withSensor(Class<? extends Sensor> sensorClass) {
    this.sensorClass = sensorClass;
    return this;
  }

  public SonarPluginBuilder withRulesDefinition(Class<? extends RulesDefinition> rulesDefinitionClass) {
    this.rulesDefinitionClass = rulesDefinitionClass;
    return this;
  }

  /**
   * Registers any other extension, e.g. a component annotated with {@code @SonarLintSide}. Unlike the sensor and the rules definition,
   * the class keeps its name, so that other classes of the plugin can depend on it.
   */
  public SonarPluginBuilder withExtension(Class<?> extensionClass) {
    this.extensionClasses.add(extensionClass);
    return this;
  }

  public Path generate(Path folder) {
    var pluginPath = folder.resolve("my.jar");
    try (var pluginClass = new ByteBuddy()
      .redefine(DefaultPlugin.class)
      .method(named("additionalExtensions"))
      .intercept(returnClasses(extensionClasses))
      .make();
      var sensorType = new ByteBuddy()
        .redefine(sensorClass)
        .name(DefaultSensor.class.getName())
        .make();
      var rulesDefinitionType = new ByteBuddy()
        .redefine(rulesDefinitionClass)
        .name(DefaultRulesDefinition.class.getName())
        .make()) {
      pluginClass.toJar(pluginPath.toFile(), generateManifest());
      sensorType.inject(pluginPath.toFile());
      rulesDefinitionType.inject(pluginPath.toFile());
      for (var extensionClass : extensionClasses) {
        try (var extensionType = new ByteBuddy().redefine(extensionClass).make()) {
          extensionType.inject(pluginPath.toFile());
        }
      }
    } catch (IOException exception) {
      throw new IllegalStateException("Error when generating the plugin", exception);
    }

    return pluginPath;
  }

  private static Implementation returnClasses(List<Class<?>> classes) {
    var classConstants = classes.stream()
      .map(c -> ClassConstant.of(TypeDescription.ForLoadedType.of(c)))
      .toList();
    var array = ArrayFactory.forType(TypeDescription.ForLoadedType.of(Object.class).asGenericType())
      .withValues(classConstants);
    return new Implementation.Simple(array, MethodReturn.REFERENCE);
  }

  private Manifest generateManifest() {
    var manifest = new Manifest();
    manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
    manifest.getMainAttributes().put(new Attributes.Name("SonarLint-Supported"), "true");
    manifest.getMainAttributes().put(new Attributes.Name("Plugin-Class"), DefaultPlugin.class.getName());
    manifest.getMainAttributes().put(new Attributes.Name("Plugin-Key"), pluginKey);
    manifest.getMainAttributes().put(new Attributes.Name("Plugin-Version"), "10.0.0");
    return manifest;
  }
}
