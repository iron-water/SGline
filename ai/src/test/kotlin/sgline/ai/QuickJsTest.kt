package sgline.ai

import org.junit.Test

class QuickJsTest {
    @Test(expected = IllegalArgumentException::class)
    fun rejectsZeroTimeoutBeforeLoadingTheLibrary() {
        QuickJs.eval("1", timeoutMs = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsTimeoutAboveTheExecutionLimit() {
        QuickJs.eval("1", timeoutMs = 201)
    }

    @Test(expected = IllegalArgumentException::class)
    fun checksUtf8SourceSizeBeforeLoadingTheLibrary() {
        QuickJs.eval("文".repeat(400_000))
    }

    @Test(expected = IllegalArgumentException::class)
    fun enforcesTheSourceLimitForCurvesToo() {
        QuickJs.curve("a".repeat((1 shl 20) + 1))
    }
}
