package app.chalk

import chalk.core.CaptureSettings
import kotlin.test.Test
import kotlin.test.assertEquals

class PureTest {
    @Test fun focusClamped() {
        assertEquals(2.5f, focusDiopters(0.4f, 10f))
        assertEquals(5f, focusDiopters(0.1f, 5f))
        assertEquals(0f, focusDiopters(1f, 0f))
    }

    @Test fun nv21HandlesStrides() {
        // 4x2 image, row stride 6 for Y, chroma pixel stride 2, row stride 4
        val y = ByteArray(12) { it.toByte() }
        val u = byteArrayOf(10, 0, 11, 0)
        val v = byteArrayOf(20, 0, 21, 0)
        val out = yuvToNv21(4, 2, y, 6, u, v, 4, 2)
        assertEquals(listOf<Byte>(0, 1, 2, 3, 6, 7, 8, 9, 20, 10, 21, 11), out.toList())
    }

    @Test fun metaIsJson() {
        val s = CaptureSettings(2.5f, 10_000_000, 100, "daylight", false, 4000, 3000, "0")
        val j = metaJson(s, 5L, mapOf("note" to "a\"b", "none" to null))
        assertEquals(
            "{\"timeMs\":5,\"width\":4000,\"height\":3000,\"cameraId\":\"0\",\"focusDiopters\":2.5," +
                "\"exposureNs\":10000000,\"iso\":100,\"whiteBalance\":\"daylight\",\"ois\":false," +
                "\"note\":\"a\\\"b\",\"none\":null}", j,
        )
    }
}
