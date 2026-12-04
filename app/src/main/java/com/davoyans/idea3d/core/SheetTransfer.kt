package com.davoyans.idea3d.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * Sheet parts for Super Cut ("idea3d-supercut" version 2, millimetres).
 *
 * Every part is sent with its true flat outline: closed shapes are flattened in their own plane (so a shape tilted
 * in depth keeps its real size), surfaces (lines grown into a bent sheet) are unfolded into their flat pattern with
 * bend lines. What Super Cut can't plan is sent marked as unsupported with the reason, never changed to fit.
 */
object SheetTransfer {
    const val FORMAT = "idea3d-supercut"
    const val VERSION = 2
    const val FLAT_TOLERANCE_MM = 0.5

    /** A closed shape drawn with a sheet material, as 3D points in model millimetres. */
    data class Shape(val name: String, val view: String, val outline: List<Vec3>, val holes: List<List<Vec3>>, val curved: Boolean,
                     val right: Vec3, val up: Vec3, val toward: Vec3)
    /** A line grown into a surface: the chain of points is swept by [depthMm] along −[toward]. */
    data class Surface(val name: String, val view: String, val chain: List<Vec3>, val curved: Boolean, val depthMm: Double, val toward: Vec3)
    data class MaterialInfo(val id: String, val name: String, val thicknessMm: Double?, val finish: String, val stockWidthMm: Double?, val stockHeightMm: Double?)

    /** A flat part ready to send. [problems] non-empty = Super Cut must not plan it. */
    data class FlatPart(val name: String, val view: String, val kind: String, val outline: List<Vec2>, val holes: List<List<Vec2>> = emptyList(),
                        val bends: List<Pair<Vec2, Vec2>> = emptyList(), val problems: List<String> = emptyList(), val notes: List<String> = emptyList()) {
        val ok get() = problems.isEmpty()
    }
    data class Group(val part: FlatPart, val instances: List<String>)

    /** Flattens a planar 3D polygon into its own plane, X along the view's right (or up), as seen by the view's viewer. */
    fun flatten(shape: Shape): FlatPart {
        val problems = mutableListOf<String>()
        val notes = mutableListOf<String>()
        if (shape.curved) problems += "curved edges: Super Cut plans straight edges only"
        val pts = dedupe(shape.outline)
        if (pts.size < 3) return FlatPart(shape.name, shape.view, "shape", pts.map { Vec2(it.x, it.y) }, problems = problems + "the outline has fewer than 3 corners")
        var n = newell(pts).normalized()
        if (n.length < 0.5) return FlatPart(shape.name, shape.view, "shape", pts.map { Vec2(it.x, it.y) }, problems = problems + "the outline has no area")
        if ((n dot shape.toward) < 0) n = n * -1.0
        val origin = pts[0]
        val off = (pts + shape.holes.flatten()).maxOf { abs((it - origin) dot n) }
        if (off > FLAT_TOLERANCE_MM) problems += "not flat: corners are up to ${fmt(off)} mm out of one plane"
        var u = shape.right - n * (shape.right dot n)
        if (u.length < 1e-6) u = shape.up - n * (shape.up dot n)
        u = u.normalized()
        val v = n cross u
        fun flat(p: Vec3) = Vec2((p - origin) dot u, (p - origin) dot v)
        val tilt = Math.toDegrees(kotlin.math.acos((n dot shape.toward.normalized()).coerceIn(-1.0, 1.0)))
        if (tilt > 0.05 && problems.isEmpty()) notes += "Tilted ${fmt(tilt)}° to the ${shape.view} view: this is its true size, larger than it looks in that view."
        val raw = pts.map(::flat)
        val x0 = raw.minOf { it.x }; val y0 = raw.minOf { it.y }
        val outline = raw.map { Vec2(it.x - x0, it.y - y0) }
        val holes = shape.holes.map { h -> dedupe(h).map(::flat).map { Vec2(it.x - x0, it.y - y0) } }
        if (holes.isNotEmpty()) notes += "${holes.size} hole(s) inside"
        if (problems.isEmpty() && !simple(outline)) problems += "the outline crosses itself"
        return FlatPart(shape.name, shape.view, "shape", outline, holes, problems = problems, notes = notes)
    }

    /** The flat pattern of a surface: panels unfolded along their shared (sweep) edges; exact for straight segments. */
    fun unfold(s: Surface): FlatPart {
        val problems = mutableListOf<String>()
        if (s.curved) problems += "curved surface: Super Cut plans straight edges only"
        if (!(s.depthMm > 0)) problems += "the surface has no depth"
        val t = (s.toward * -1.0).normalized()
        val pts = dedupe(s.chain)
        if (pts.size < 2) return FlatPart(s.name, s.view, "surface", emptyList(), problems = problems + "the line has no length")
        val bottom = mutableListOf(Vec2(0.0, 0.0))
        for (i in 0 until pts.size - 1) {
            val d = pts[i + 1] - pts[i]
            val along = d dot t
            val across = (d - t * along).length
            if (across < 1e-6) { problems += "a segment runs along the depth direction"; break }
            val last = bottom.last()
            bottom += Vec2(last.x + across, last.y + along)
        }
        val depth = s.depthMm.coerceAtLeast(0.0)
        val outline = bottom + bottom.reversed().map { Vec2(it.x, it.y + depth) }
        val bends = bottom.drop(1).dropLast(1).map { it to Vec2(it.x, it.y + depth) }
        val notes = mutableListOf<String>()
        if (bends.isNotEmpty()) notes += "Bent sheet with ${bends.size} bend(s): flat pattern along the centre line, no bend allowance"
        val minY = outline.minOf { it.y }
        val moved = outline.map { Vec2(it.x, it.y - minY) }
        return FlatPart(s.name, s.view, "surface", flat2(moved), bends = bends.map { (a, b) -> Vec2(a.x, a.y - minY) to Vec2(b.x, b.y - minY) }, problems = problems, notes = notes)
    }

    /** Parts with the same outline (turned, not mirrored), no holes and no bends are sent once with a quantity. */
    fun group(parts: List<FlatPart>): List<Group> {
        val groups = mutableListOf<Pair<String?, MutableList<FlatPart>>>()
        for (p in parts) {
            val key = if (p.ok && p.holes.isEmpty() && p.bends.isEmpty()) signature(p.outline) else null
            val home = if (key == null) null else groups.firstOrNull { it.first == key }
            if (home != null) home.second += p else groups += key to mutableListOf(p)
        }
        return groups.map { (_, list) -> Group(list.first(), list.map { it.name }) }
    }

    /** The outline's edge lengths and corner angles from its "smallest" corner: equal for turned copies. */
    fun signature(outline: List<Vec2>): String? {
        val p = ccw(outline)
        val n = p.size
        if (n < 3) return null
        val tokens = (0 until n).map { i ->
            val a = p[(i + n - 1) % n]; val b = p[i]; val c = p[(i + 1) % n]
            val len = hypot(c.x - b.x, c.y - b.y)
            val turn = Math.toDegrees(atan2((b - a) cross (c - b), (b.x - a.x) * (c.x - b.x) + (b.y - a.y) * (c.y - b.y)))
            "${(len * 100).roundToLong()}/${(turn * 100).roundToLong()}"
        }
        return (0 until n).map { s -> (0 until n).joinToString(";") { tokens[(it + s) % n] } }.minOrNull()
    }

    fun json(project: String, createdBy: String, material: MaterialInfo, groups: List<Group>, warnings: List<String> = emptyList()): JSONObject {
        fun ring(points: List<Vec2>) = JSONArray().apply { points.forEach { put(JSONArray().put(r(it.x)).put(r(it.y))) } }
        val m = JSONObject().put("id", material.id).put("name", material.name).put("finish", material.finish)
        material.thicknessMm?.let { m.put("thicknessMm", it) }
        material.stockWidthMm?.let { m.put("stockWidthMm", it) }
        material.stockHeightMm?.let { m.put("stockHeightMm", it) }
        val parts = JSONArray()
        groups.forEach { g ->
            val p = g.part
            val minX = p.outline.minOfOrNull { it.x } ?: 0.0; val maxX = p.outline.maxOfOrNull { it.x } ?: 0.0
            val minY = p.outline.minOfOrNull { it.y } ?: 0.0; val maxY = p.outline.maxOfOrNull { it.y } ?: 0.0
            parts.put(JSONObject().put("name", p.name).put("kind", p.kind).put("view", p.view).put("quantity", g.instances.size)
                .put("instances", JSONArray(g.instances)).put("outline", ring(p.outline))
                .put("holes", JSONArray().apply { p.holes.forEach { put(ring(it)) } })
                .put("bends", JSONArray().apply { p.bends.forEach { (a, b) -> put(JSONArray().put(r(a.x)).put(r(a.y)).put(r(b.x)).put(r(b.y))) } })
                .put("widthMm", r(maxX - minX)).put("heightMm", r(maxY - minY)).put("areaMm2", r(abs(area(p.outline))))
                .put("status", if (p.ok) "ok" else "unsupported").put("problems", JSONArray(p.problems)).put("notes", JSONArray(p.notes)))
        }
        return JSONObject().put("format", FORMAT).put("version", VERSION).put("unit", "mm").put("project", project).put("createdBy", createdBy)
            .put("material", m).put("parts", parts).put("warnings", JSONArray(warnings))
    }

    private fun r(v: Double) = Math.round(v * 10000.0) / 10000.0
    private fun fmt(v: Double) = java.text.DecimalFormat("0.##").format(v)
    private fun dedupe(p: List<Vec3>): List<Vec3> {
        val out = mutableListOf<Vec3>()
        p.forEach { if (out.isEmpty() || (it - out.last()).length > 1e-6) out += it }
        while (out.size > 1 && (out.first() - out.last()).length <= 1e-6) out.removeAt(out.lastIndex)
        return out
    }
    private fun newell(p: List<Vec3>): Vec3 = p.indices.fold(Vec3.ZERO) { acc, i -> acc + (p[i] cross p[(i + 1) % p.size]) }
    fun area(p: List<Vec2>): Double = p.indices.sumOf { i -> p[i] cross p[(i + 1) % p.size] } / 2
    private fun ccw(p: List<Vec2>) = if (area(p) >= 0) p else p.reversed()
    /** Moves a flat outline so its bounding box starts at 0, 0. */
    private fun flat2(p: List<Vec2>): List<Vec2> {
        if (p.isEmpty()) return p
        val x0 = p.minOf { it.x }; val y0 = p.minOf { it.y }
        return p.map { Vec2(it.x - x0, it.y - y0) }
    }
    fun simple(p: List<Vec2>): Boolean {
        val n = p.size
        if (n < 3 || abs(area(p)) < 1e-9) return false
        fun cross(a: Vec2, b: Vec2, c: Vec2) = (b - a) cross (c - a)
        for (i in 0 until n) for (j in i + 1 until n) {
            if (j == i + 1 || (i == 0 && j == n - 1)) continue
            val a = p[i]; val b = p[(i + 1) % n]; val c = p[j]; val d = p[(j + 1) % n]
            val d1 = cross(a, b, c); val d2 = cross(a, b, d); val d3 = cross(c, d, a); val d4 = cross(c, d, b)
            if (((d1 > 1e-9 && d2 < -1e-9) || (d1 < -1e-9 && d2 > 1e-9)) && ((d3 > 1e-9 && d4 < -1e-9) || (d3 < -1e-9 && d4 > 1e-9))) return false
        }
        return true
    }
}
