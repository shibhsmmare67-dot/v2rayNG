package com.livetranslator.app

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionColorTest {
    private fun channels(color: Int) = listOf(16, 8, 0).map { color shr it and 0xFF }

    private fun luminance(channels: List<Int>): Double {
        val (r, g, b) = channels.map { c -> (c / 255.0).let { if (it <= 0.03928) it / 12.92 else ((it + 0.055) / 1.055).pow(2.4) } }
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** Contrast as defined by WCAG, over the video that is worst for this glass. */
    private fun contrast(color: CaptionColor, glassFraction: Double): Double {
        val glass = channels(color.glass.body)
        val video = if (color.glass == Glass.DARK) 255 else 0
        val behind = luminance(glass.map { (it * glassFraction + video * (1 - glassFraction)).toInt() })
        val text = luminance(channels(color.text))
        return (maxOf(text, behind) + 0.05) / (minOf(text, behind) + 0.05)
    }

    @Test
    fun everyColourIsReadableOverAnyVideo() {
        for (color in CaptionColor.entries) {
            val usual = color.opacity(Settings.DEFAULT_OPACITY) / 100.0
            val lowest = color.opacity(Settings.MIN_OPACITY) / 100.0
            println("CONTRAST $color ${contrast(color, usual)} ${contrast(color, usual * Glass.WEAKEST)} ${contrast(color, lowest)}")
            assertTrue("$color", contrast(color, usual) >= 4.5)
            assertTrue("$color where the glass is thinnest", contrast(color, usual * Glass.WEAKEST) >= 3)
        }
    }

    @Test
    fun opacitySliderKeepsItsEffect() {
        for (color in CaptionColor.entries) {
            assertEquals(100, color.opacity(100))
            assertTrue(color.opacity(Settings.MIN_OPACITY) < color.opacity(Settings.DEFAULT_OPACITY))
        }
        assertEquals("the look of earlier versions stays", Settings.DEFAULT_OPACITY, CaptionColor.BLACK.opacity(Settings.DEFAULT_OPACITY))
    }

    @Test
    fun unknownNamesFallBackToBlack() = assertEquals(CaptionColor.BLACK, CaptionColor.fromName("PINK"))
}
