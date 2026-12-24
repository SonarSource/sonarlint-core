/*
 * SonarLint Core - Commons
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
package org.sonarsource.sonarlint.core.commons.util.git;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;

class EditorContentTest {

  @ParameterizedTest
  @CsvSource({
    "UTF-16LE, FF, FE",
    "UTF-16BE, FE, FF",
    "UTF-16BE, , "
  })
  void should_keep_the_byte_order_of_a_utf_16_file(String fileEncoding, String firstMarkByte, String secondMarkByte, @TempDir Path dir) throws IOException {
    var bytes = new ByteArrayOutputStream();
    if (firstMarkByte != null) {
      bytes.write(Integer.parseInt(firstMarkByte, 16));
      bytes.write(Integer.parseInt(secondMarkByte, 16));
    }
    bytes.write("first\r\nsecond\r\n".getBytes(fileEncoding));
    var file = Files.write(dir.resolve("file.txt"), bytes.toByteArray());

    var content = new EditorContent("first\nsecond\n", StandardCharsets.UTF_16);

    assertThat(content.toBytesMatching(file)).isEqualTo(bytes.toByteArray());
  }

}
