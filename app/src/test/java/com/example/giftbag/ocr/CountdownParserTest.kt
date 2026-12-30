package com.example.giftbag.ocr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CountdownParserTest {
    @Test
    fun parsesStandardClockFormats() {
        assertEquals(25, CountdownParser.parse("00:25").first().seconds)
        assertEquals(248, CountdownParser.parse("04:08").first().seconds)
        assertEquals(811, CountdownParser.parse("13:31").first().seconds)
        assertEquals(155, CountdownParser.parse("02：35").first().seconds)
        assertEquals(155, CountdownParser.parse("02 : 35").first().seconds)
        assertEquals(155, CountdownParser.parse("02；35").first().seconds)
        assertEquals(352, CountdownParser.parse("4人 成功参与 / 05 : 52 后开奖").first().seconds)
        assertEquals(352, CountdownParser.parse("17人 成功参与 /05:52后开奖").first().seconds)
        assertEquals(352, CountdownParser.parse("17人 成功参与 / 05 . 52 后开奖").first().seconds)
        assertEquals(352, CountdownParser.parse("05 52 后开奖").first().seconds)
        assertEquals(352, CountdownParser.parse("05:52后开奖").first().seconds)
    }

    @Test
    fun parsesSecondsAndChineseFormats() {
        assertEquals(25, CountdownParser.parse("25秒").first().seconds)
        assertEquals(25, CountdownParser.parse("还剩25秒").first().seconds)
        assertEquals(45, CountdownParser.parse("45s").first().seconds)
        assertEquals(25, CountdownParser.parse("还剩二十五秒").first().seconds)
        assertEquals(150, CountdownParser.parse("2分30秒").first().seconds)
        assertEquals(150, CountdownParser.parse("两分三十秒").first().seconds)
        assertEquals(65, CountdownParser.parse("一分零五秒").first().seconds)
        assertEquals(120, CountdownParser.parse("2分钟").first().seconds)
    }

    @Test
    fun fixesCommonOcrDigitErrors() {
        assertEquals(248, CountdownParser.parse("O4:08").first().seconds)
        assertEquals(85, CountdownParser.parse("0l:25").first().seconds)
        assertEquals(155, CountdownParser.parse("02:3S").first().seconds)
        assertEquals(28, CountdownParser.parse("00:Z8").first().seconds)
        assertEquals(88, CountdownParser.parse("01:Z8").first().seconds)
        assertEquals(128, CountdownParser.parse("02:0B").first().seconds)
    }

    @Test
    fun rejectsPricesCountsAndInvalidTimes() {
        assertTrue(CountdownParser.parse("¥459.8").isEmpty())
        assertTrue(CountdownParser.parse("领券立减18元").isEmpty())
        assertTrue(CountdownParser.parse("789人正在看").isEmpty())
        assertTrue(CountdownParser.parse("99:99").isEmpty())
        assertTrue(CountdownParser.parse("02:75").isEmpty())
        assertTrue(CountdownParser.parse("00:00").isEmpty())
        assertTrue(CountdownParser.parse("II:OO").isEmpty())
    }

    @Test
    fun parsesManualInputs() {
        assertEquals(45, CountdownParser.parseManualInput("45"))
        assertEquals(155, CountdownParser.parseManualInput("155"))
        assertEquals(155, CountdownParser.parseManualInput("02:35"))
        assertEquals(155, CountdownParser.parseManualInput("2：35"))
        assertNull(CountdownParser.parseManualInput("0"))
        assertNull(CountdownParser.parseManualInput("02:90"))
        assertNull(CountdownParser.parseManualInput("abc"))
    }
}
