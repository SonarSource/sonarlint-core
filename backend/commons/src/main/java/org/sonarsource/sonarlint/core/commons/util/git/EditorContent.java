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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.sonarsource.sonarlint.core.commons.log.SonarLintLogger;

/**
 * The content of a file as it is in the editor, which may not be saved yet.
 *
 * @param charset the encoding of the file on disk
 */
public record EditorContent(String text, Charset charset) {
  private static final SonarLintLogger LOG = SonarLintLogger.get();
  private static final String BYTE_ORDER_MARK = "\uFEFF";

  /**
   * The bytes that saving this content to the given file would produce. Editors do not always keep the line endings and the
   * byte order mark of a file in the content, while they are part of the committed lines.
   */
  byte[] toBytesMatching(Path file) {
    try {
      var fileCharset = withByteOrderOf(file);
      return matchFileFormat(readFirstLine(file, fileCharset)).getBytes(fileCharset);
    } catch (IOException e) {
      LOG.debug("Unable to read {}", file, e);
      return text.getBytes(charset);
    }
  }

  /**
   * Java drops the byte order mark when decoding UTF-16, and always encodes it as big endian. Naming the byte order keeps
   * the mark as a character, so that it is written back only if the file has one.
   */
  private Charset withByteOrderOf(Path file) throws IOException {
    if (!StandardCharsets.UTF_16.equals(charset)) {
      return charset;
    }
    try (var inputStream = Files.newInputStream(file)) {
      var mark = inputStream.readNBytes(2);
      var isLittleEndian = mark.length == 2 && mark[0] == (byte) 0xFF && mark[1] == (byte) 0xFE;
      return isLittleEndian ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
    }
  }

  private static String readFirstLine(Path file, Charset charset) throws IOException {
    // unlike Files.newBufferedReader, does not fail on bytes which are invalid in the charset
    try (var reader = new BufferedReader(new InputStreamReader(Files.newInputStream(file), charset))) {
      var line = new StringBuilder();
      int character;
      while ((character = reader.read()) != -1) {
        line.append((char) character);
        if (character == '\n') {
          break;
        }
      }
      return line.toString();
    }
  }

  private String matchFileFormat(String firstLine) {
    var result = text;
    var firstLineFeed = firstLine.indexOf('\n');
    if (firstLineFeed >= 0) {
      var unixText = text.replace("\r\n", "\n");
      var hasWindowsLineEndings = firstLineFeed > 0 && firstLine.charAt(firstLineFeed - 1) == '\r';
      result = hasWindowsLineEndings ? unixText.replace("\n", "\r\n") : unixText;
    }
    if (!result.startsWith(BYTE_ORDER_MARK) && firstLine.startsWith(BYTE_ORDER_MARK)) {
      result = BYTE_ORDER_MARK + result;
    }
    return result;
  }
}
