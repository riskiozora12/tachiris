package eu.kanade.presentation.theme.custom

import androidx.compose.ui.graphics.Color
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

/**
 * SY-specific file
 */
class ReadableColorOnTest {

    @Test
    fun `pastel primary on near white is replaced with a readable color`() {
        val inverseSurface = Color(0xFFF5F0FA)
        val pastelPrimary = Color(0xFFD8B4FE)

        val result = readableColorOn(inverseSurface, pastelPrimary)

        (contrastRatio(result, inverseSurface) >= 4.5f) shouldBe true
    }

    @Test
    fun `a preferred color that already reads is kept`() {
        readableColorOn(Color.Black, Color(0xFFFFD54F)) shouldBe Color(0xFFFFD54F)
        readableColorOn(Color.White, Color(0xFF1A237E)) shouldBe Color(0xFF1A237E)
    }

    @Test
    fun `mid gray background still gets AA contrast`() {
        val gray = Color(0xFF808080)

        val result = readableColorOn(gray, gray)

        (contrastRatio(result, gray) >= 4.5f) shouldBe true
    }

    @Test
    fun `contrast ratio of black on white is 21`() {
        val ratio = contrastRatio(Color.Black, Color.White)
        (ratio > 20.9f && ratio < 21.1f) shouldBe true
    }
}
