package chalk.core

/**
 * Hand-written DXF (R2000 LWPOLYLINE/CIRCLE), SVG and measurements.json, in sheet mm with the origin at the top-left of the sheet.
 * SVG and measurements.json are y-down (as the image). DXF is y-up (y' = -y) so CAD shows the part upright.
 */
object Export {
    private fun all(p: Part) = listOf(p.outer) + p.holes

    fun dxf(p: Part): ByteArray {
        val sb = StringBuilder()
        fun g(code: Int, v: Any) { sb.append(code).append('\n').append(v).append('\n') }
        var handle = 0x30
        fun entity(type: String, sub: String) { g(0, type); g(5, Integer.toHexString(handle++).uppercase()); g(100, "AcDbEntity"); g(8, "0"); g(100, sub) }

        g(0, "SECTION"); g(2, "HEADER"); g(9, "\$ACADVER"); g(1, "AC1015"); g(9, "\$HANDSEED"); g(5, "FFFF"); g(9, "\$INSUNITS"); g(70, 4); g(0, "ENDSEC")
        g(0, "SECTION"); g(2, "TABLES")
        g(0, "TABLE"); g(2, "LTYPE"); g(5, "10"); g(100, "AcDbSymbolTable"); g(70, 1)
        g(0, "LTYPE"); g(5, "11"); g(100, "AcDbSymbolTableRecord"); g(100, "AcDbLinetypeTableRecord"); g(2, "CONTINUOUS"); g(70, 0)
        g(3, "Solid line"); g(72, 65); g(73, 0); g(40, 0.0); g(0, "ENDTAB")
        g(0, "TABLE"); g(2, "LAYER"); g(5, "12"); g(100, "AcDbSymbolTable"); g(70, 1)
        g(0, "LAYER"); g(5, "13"); g(100, "AcDbSymbolTableRecord"); g(100, "AcDbLayerTableRecord"); g(2, "0"); g(70, 0); g(62, 7); g(6, "CONTINUOUS"); g(0, "ENDTAB")
        g(0, "ENDSEC")
        g(0, "SECTION"); g(2, "ENTITIES")
        for (s in all(p)) {
            val c = s.circle
            if (c != null) {
                entity("CIRCLE", "AcDbCircle"); g(10, f(c.cx)); g(20, f(-c.cy)); g(30, "0.0"); g(40, f(c.r))
            } else {
                entity("LWPOLYLINE", "AcDbPolyline"); g(90, s.pts.size); g(70, 1)
                for ((x, y) in s.pts) { g(10, f(x)); g(20, f(-y)) }
            }
        }
        g(0, "ENDSEC"); g(0, "EOF")
        return sb.toString().toByteArray()
    }

    fun svg(p: Part): ByteArray {
        val sb = StringBuilder("""<svg xmlns="http://www.w3.org/2000/svg" width="210mm" height="297mm" viewBox="0 0 210 297">""" + "\n")
        sb.append("""<g fill="none" stroke="black" stroke-width="0.2">""" + "\n")
        for (s in all(p)) {
            val c = s.circle
            if (c != null) sb.append("""<circle cx="${f(c.cx)}" cy="${f(c.cy)}" r="${f(c.r)}"/>""" + "\n")
            else sb.append("""<polygon points="${s.pts.joinToString(" ") { "${f(it.first)},${f(it.second)}" }}"/>""" + "\n")
        }
        sb.append("</g>\n</svg>\n")
        return sb.toString().toByteArray()
    }

    fun measurements(id: String, p: Part, residualMm: Double, partHeightMm: Double = 0.0, cameraHeightMm: Double = 0.0, edgeOffsetMm: Double = 0.0): ByteArray {
        val holes = p.holes.joinToString(",") { h ->
            val c = h.circle ?: equivalentCircle(h)
            """{"cxMm":${f(c.cx)},"cyMm":${f(c.cy)},"dMm":${f(2 * c.r)}}"""
        }
        return ("""{"id":"$id","sheetMm":[210,297],"pxPerMm":10,"outline":{"widthMm":${f(p.widthMm)},"heightMm":${f(p.heightMm)},""" +
            """"areaMm2":${f(p.areaMm2)}},"holes":[$holes],"residualMm":${f(residualMm)}""" +
            (if (partHeightMm > 0) ""","partHeightMm":${f(partHeightMm)},"cameraHeightMm":${f(cameraHeightMm)}""" else "") +
            (if (edgeOffsetMm != 0.0) ""","edgeOffsetMm":${f(edgeOffsetMm)}""" else "") + "}").toByteArray()
    }

    /** Non-circular hole: area centroid and the diameter of the circle with the same area. */
    private fun equivalentCircle(s: Shape): Circle =
        Segment.centroid(s.pts).let { Circle(it.first, it.second, Math.sqrt(Segment.polyArea(s.pts) / Math.PI)) }
}
