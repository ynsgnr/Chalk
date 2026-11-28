package chalk.core

/** Hand-written DXF (R2000 LWPOLYLINE/CIRCLE), SVG and measurements.json. All in sheet mm, origin top-left, y down. */
object Export {
    private fun all(p: Part) = listOf(p.outer) + p.holes

    fun dxf(p: Part): ByteArray {
        val sb = StringBuilder("0\nSECTION\n2\nHEADER\n9\n\$ACADVER\n1\nAC1015\n9\n\$INSUNITS\n70\n4\n0\nENDSEC\n0\nSECTION\n2\nENTITIES\n")
        for (s in all(p)) {
            val c = s.circle
            if (c != null) {
                sb.append("0\nCIRCLE\n8\n0\n10\n${f(c.cx)}\n20\n${f(c.cy)}\n30\n0.0\n40\n${f(c.r)}\n")
            } else {
                sb.append("0\nLWPOLYLINE\n8\n0\n90\n${s.pts.size}\n70\n1\n")
                for ((x, y) in s.pts) sb.append("10\n${f(x)}\n20\n${f(y)}\n")
            }
        }
        sb.append("0\nENDSEC\n0\nEOF\n")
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

    fun measurements(id: String, p: Part, residualMm: Double): ByteArray {
        val holes = p.holes.joinToString(",") { h ->
            val c = h.circle ?: equivalentCircle(h)
            """{"cxMm":${f(c.cx)},"cyMm":${f(c.cy)},"dMm":${f(2 * c.r)}}"""
        }
        return ("""{"id":"$id","sheetMm":[210,297],"pxPerMm":10,"outline":{"widthMm":${f(p.widthMm)},"heightMm":${f(p.heightMm)},""" +
            """"areaMm2":${f(p.areaMm2)}},"holes":[$holes],"residualMm":${f(residualMm)}}""").toByteArray()
    }

    /** Non-circular hole: centroid of its vertices and the diameter of the circle with the same area. */
    private fun equivalentCircle(s: Shape): Circle =
        Circle(s.pts.sumOf { it.first } / s.pts.size, s.pts.sumOf { it.second } / s.pts.size, Math.sqrt(Segment.polyArea(s.pts) / Math.PI))
}
