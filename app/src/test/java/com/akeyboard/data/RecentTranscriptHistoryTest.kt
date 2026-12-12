// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RecentTranscriptHistoryTest {

    @Test
    fun `appendRecentTranscript normalizes lines, ignores blanks, prepends, and caps at 3`() {
        val initial = emptyList<RecentTranscriptItem>()
        assertSame(initial, appendRecentTranscript(initial, 1L, "  \n \t "))

        val first = appendRecentTranscript(initial, 1L, " 第一句\n換行 ")
        assertEquals(listOf(RecentTranscriptItem(1L, "第一句 換行")), first)

        val second = appendRecentTranscript(first, 2L, "第二句")
        val third = appendRecentTranscript(second, 3L, "第三句")
        val fourth = appendRecentTranscript(third, 4L, "第四句")

        assertEquals(
            listOf(
                RecentTranscriptItem(4L, "第四句"),
                RecentTranscriptItem(3L, "第三句"),
                RecentTranscriptItem(2L, "第二句")
            ),
            fourth
        )
    }
}
