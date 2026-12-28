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

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.eclipse.jgit.diff.HistogramDiff;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;

public record BlameResult(List<Instant> lineCommitDates) {

  /**
   * Gives the dates of the lines of a modified version of the blamed content. Added and changed lines have no date.
   */
  BlameResult mappedTo(byte[] blamedContent, byte[] modifiedContent) {
    var blamedText = new RawText(blamedContent);
    var modifiedText = new RawText(modifiedContent);
    var dates = new ArrayList<>(Collections.<Instant>nCopies(modifiedText.size(), null));
    var blamedLine = 0;
    var modifiedLine = 0;
    for (var edit : new HistogramDiff().diff(RawTextComparator.WS_IGNORE_ALL, blamedText, modifiedText)) {
      while (blamedLine < edit.getBeginA() && blamedLine < lineCommitDates.size() && modifiedLine < dates.size()) {
        dates.set(modifiedLine, lineCommitDates.get(blamedLine));
        modifiedLine++;
        blamedLine++;
      }
      blamedLine = edit.getEndA();
      modifiedLine = edit.getEndB();
    }
    while (blamedLine < lineCommitDates.size() && modifiedLine < dates.size()) {
      dates.set(modifiedLine, lineCommitDates.get(blamedLine));
      modifiedLine++;
      blamedLine++;
    }
    return new BlameResult(dates);
  }

}
