package com.davoyans.idea3d.core

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

class SheetTransferTest {
    private val front = ModelPlane.FRONT
    private fun shape(name: String, pts: List<Vec3>, holes: List<List<Vec3>> = emptyList(), curved: Boolean = false, plane: ModelPlane = front) =
        SheetTransfer.Shape(name, plane.label, pts, holes, curved, plane.right, plane.up, plane.toward)
    private fun v(x: Double, y: Double, z: Double = 0.0) = Vec3(x, y, z)
    private fun width(p: SheetTransfer.FlatPart) = p.outline.maxOf { it.x } - p.outline.minOf { it.x }
    private fun height(p: SheetTransfer.FlatPart) = p.outline.maxOf { it.y } - p.outline.minOf { it.y }

    @Test fun frontTrapezoidKeepsItsOutlineAndOrientation() {
        val p = SheetTransfer.flatten(shape("S1", listOf(v(100.0, 50.0), v(900.0, 50.0), v(700.0, 450.0), v(300.0, 450.0))))
        assertTrue(p.ok)
        assertEquals(listOf(Vec2(0.0, 0.0), Vec2(800.0, 0.0), Vec2(600.0, 400.0), Vec2(200.0, 400.0)), p.outline.map { Vec2(r(it.x), r(it.y)) })
    }

    @Test fun shapeTiltedInDepthIsSentAtTrueSize() {
        // Drawn 600 wide in the front view, but its right side is 800 mm further back: real width 1000.
        val p = SheetTransfer.flatten(shape("S2", listOf(v(0.0, 0.0, 0.0), v(600.0, 0.0, -800.0), v(600.0, 300.0, -800.0), v(0.0, 300.0, 0.0))))
        assertTrue(p.ok)
        assertEquals(1000.0, width(p), 1e-6)
        assertEquals(300.0, height(p), 1e-6)
        assertTrue(p.notes.any { it.contains("true size") })
    }

    @Test fun topAndProfileViewsUseTheirOwnAxes() {
        val top = SheetTransfer.flatten(shape("S3", listOf(v(0.0, 0.0, 0.0), v(500.0, 0.0, 0.0), v(500.0, 0.0, -200.0), v(0.0, 0.0, -200.0)), plane = ModelPlane.TOP))
        assertTrue(top.ok); assertEquals(500.0, width(top), 1e-9); assertEquals(200.0, height(top), 1e-9)
        val side = SheetTransfer.flatten(shape("S4", listOf(v(0.0, 0.0, 0.0), v(0.0, 0.0, -300.0), v(0.0, 700.0, -300.0), v(0.0, 700.0, 0.0)), plane = ModelPlane.PROFILE))
        assertTrue(side.ok); assertEquals(300.0, width(side), 1e-9); assertEquals(700.0, height(side), 1e-9)
    }

    @Test fun unsupportedGeometryIsMarkedNotChanged() {
        val curved = SheetTransfer.flatten(shape("S5", listOf(v(0.0, 0.0), v(100.0, 0.0), v(100.0, 100.0), v(0.0, 100.0)), curved = true))
        assertFalse(curved.ok); assertTrue(curved.problems[0].contains("curved"))
        val warped = SheetTransfer.flatten(shape("S6", listOf(v(0.0, 0.0, 0.0), v(100.0, 0.0, 0.0), v(100.0, 100.0, 30.0), v(0.0, 100.0, 0.0))))
        assertFalse(warped.ok); assertTrue(warped.problems.joinToString().contains("not flat"))
        val crossing = SheetTransfer.flatten(shape("S7", listOf(v(0.0, 0.0), v(100.0, 100.0), v(0.0, 100.0), v(100.0, 0.0))))
        assertFalse(crossing.ok)
        assertEquals(4, crossing.outline.size) // sent as drawn
    }

    @Test fun holesMoveWithTheOutline() {
        val p = SheetTransfer.flatten(shape("S8", listOf(v(1000.0, 1000.0), v(1400.0, 1000.0), v(1400.0, 1300.0), v(1000.0, 1300.0)),
            holes = listOf(listOf(v(1100.0, 1100.0), v(1200.0, 1100.0), v(1200.0, 1200.0), v(1100.0, 1200.0)))))
        assertTrue(p.ok)
        assertEquals(100.0, p.holes[0].minOf { it.x }, 1e-9)
        assertEquals(100.0, p.holes[0].minOf { it.y }, 1e-9)
    }

    @Test fun bentSurfaceUnfoldsToItsFlatPattern() {
        // An L-shaped line 400 + 300 mm grown 250 mm into depth: one 700 × 250 sheet with one bend at 400.
        val s = SheetTransfer.unfold(SheetTransfer.Surface("F1", "Front", listOf(v(0.0, 0.0), v(400.0, 0.0), v(400.0, 300.0)), false, 250.0, front.toward))
        assertTrue(s.ok)
        assertEquals(700.0, width(s), 1e-9); assertEquals(250.0, height(s), 1e-9)
        assertEquals(1, s.bends.size); assertEquals(400.0, s.bends[0].first.x, 1e-9)
        assertEquals(700.0 * 250.0, abs(SheetTransfer.area(s.outline)), 1e-6)
    }

    @Test fun surfaceSlopingInDepthIsAParallelogram() {
        val s = SheetTransfer.unfold(SheetTransfer.Surface("F2", "Front", listOf(v(0.0, 0.0, 0.0), v(300.0, 0.0, -400.0)), false, 200.0, front.toward))
        assertTrue(s.ok)
        assertEquals(4, s.outline.size)
        assertEquals(300.0 * 200.0, abs(SheetTransfer.area(s.outline)), 1e-6)
        assertEquals(500.0, sqrt(sq(s.outline[1].x - s.outline[0].x) + sq(s.outline[1].y - s.outline[0].y)), 1e-6)
    }

    @Test fun turnedCopiesAreGroupedMirroredAreNot() {
        val a = SheetTransfer.flatten(shape("S1", listOf(v(0.0, 0.0), v(600.0, 0.0), v(0.0, 300.0))))
        val turned = SheetTransfer.flatten(shape("S2", listOf(v(0.0, 0.0), v(0.0, 600.0), v(-300.0, 0.0))))
        val mirrored = SheetTransfer.flatten(shape("S3", listOf(v(0.0, 0.0), v(600.0, 0.0), v(600.0, 300.0))))
        val groups = SheetTransfer.group(listOf(a, turned, mirrored))
        assertEquals(2, groups.size)
        assertEquals(listOf("S1", "S2"), groups[0].instances)
        assertNotEquals(SheetTransfer.signature(a.outline), SheetTransfer.signature(mirrored.outline))
    }

    @Test fun jsonCarriesEverythingSuperCutNeeds() {
        val o = contract()
        assertEquals("idea3d-supercut", o.getString("format")); assertEquals(2, o.getInt("version")); assertEquals("mm", o.getString("unit"))
        val m = o.getJSONObject("material")
        assertEquals("Plywood 18 mm", m.getString("name")); assertEquals(18.0, m.getDouble("thicknessMm"), 0.0); assertEquals(2440.0, m.getDouble("stockWidthMm"), 0.0)
        val parts = o.getJSONArray("parts")
        assertEquals(4, parts.length())
        val tri = parts.getJSONObject(0)
        assertEquals(2, tri.getInt("quantity")); assertEquals("S1", tri.getJSONArray("instances").getString(0)); assertEquals("ok", tri.getString("status"))
        assertEquals("unsupported", parts.getJSONObject(2).getString("status"))
        // The same file is used by Super Cut's import tests (super-cut/app/src/test/resources/idea3d-contract.json).
        val expected = javaClass.classLoader!!.getResource("idea3d-contract.json")?.readText()
        if (expected != null) assertEquals(JSONObject(expected).toString(), o.toString())
        else File("build/idea3d-contract.json").writeText(o.toString(1))
    }

    private fun contract(): JSONObject {
        val parts = listOf(
            SheetTransfer.flatten(shape("S1", listOf(v(0.0, 0.0), v(600.0, 0.0), v(0.0, 300.0)))),
            SheetTransfer.flatten(shape("S2", listOf(v(0.0, 0.0), v(0.0, 600.0), v(-300.0, 0.0)))),
            SheetTransfer.flatten(shape("S3", listOf(v(0.0, 0.0), v(800.0, 0.0), v(600.0, 400.0), v(200.0, 400.0)))),
            SheetTransfer.flatten(shape("S4", listOf(v(0.0, 0.0), v(100.0, 0.0), v(100.0, 100.0), v(0.0, 100.0)), curved = true)),
            SheetTransfer.unfold(SheetTransfer.Surface("F1", "Front", listOf(v(0.0, 0.0), v(400.0, 0.0), v(400.0, 300.0)), false, 250.0, front.toward)))
        return SheetTransfer.json("Test shelf", "Idea 3D test", SheetTransfer.MaterialInfo("ply18", "Plywood 18 mm", 18.0, "Wood", 2440.0, 1220.0), SheetTransfer.group(parts))
    }

    private fun sq(x: Double) = x * x
    private fun r(x: Double) = Math.round(x * 1e6) / 1e6
}
