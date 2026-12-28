/**
 * openCloud Android client application
 *
 * Copyright (C) 2026 OpenCloud GmbH.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package eu.opencloud.android.workers

import org.junit.Assert.assertEquals
import org.junit.Test

class ExportDocumentNamesTest {

    @Test
    fun `a free name is kept`() {
        assertEquals("report.pdf", ExportDocumentNames.available("report.pdf", setOf("notes.txt")))
    }

    @Test
    fun `a name in use gets a number before the extension`() {
        assertEquals("report (1).pdf", ExportDocumentNames.available("report.pdf", setOf("report.pdf")))
    }

    @Test
    fun `a name that differs only in case counts as in use`() {
        assertEquals("Report (1).pdf", ExportDocumentNames.available("Report.pdf", setOf("report.PDF")))
    }

    @Test
    fun `numbers already in use are skipped`() {
        val inUse = setOf("report.pdf", "report (1).pdf", "report (2).pdf")
        assertEquals("report (3).pdf", ExportDocumentNames.available("report.pdf", inUse))
    }

    @Test
    fun `a name without extension gets the number at the end`() {
        assertEquals("Makefile (1)", ExportDocumentNames.available("Makefile", setOf("Makefile")))
    }

    @Test
    fun `only the last extension is kept apart`() {
        assertEquals("backup.tar (1).gz", ExportDocumentNames.available("backup.tar.gz", setOf("backup.tar.gz")))
    }

    @Test
    fun `a leading dot is part of the name`() {
        assertEquals(".profile (1)", ExportDocumentNames.available(".profile", setOf(".profile")))
    }

    @Test
    fun `dots at the end of a name are dropped`() {
        assertEquals("Notes", ExportDocumentNames.available("Notes.", emptySet()))
        assertEquals("_", ExportDocumentNames.available("...", emptySet()))
    }
}
