package com.zhixu.app

import androidx.compose.ui.graphics.Color
import com.zhixu.app.data.schedule.ResolvedCourseOccurrence
import com.zhixu.app.data.schedule.background.CourseBackgroundCropParams
import com.zhixu.app.data.schedule.background.CourseBackgroundEdgeBlurEngine
import com.zhixu.app.data.schedule.background.CourseBackgroundFillMode
import com.zhixu.app.data.schedule.background.CourseBackgroundIdentity
import com.zhixu.app.data.schedule.background.CourseBackgroundMath
import com.zhixu.app.data.schedule.background.CourseBackgroundMode
import com.zhixu.app.data.schedule.background.CourseBackgroundScope
import com.zhixu.app.data.schedule.background.CourseBlockBackground
import com.zhixu.app.data.schedule.background.GifFrameDecoder
import com.zhixu.app.data.schedule.background.GifPlaybackCoordinator
import com.zhixu.app.feature.schedule.components.BlurTransitionPhase
import com.zhixu.app.feature.schedule.components.CourseBackgroundBlurTransitionMath
import com.zhixu.app.feature.schedule.components.buildBackgroundTransitionEvent
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.WidgetCourseVisualStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.abs

class CourseBackgroundUnitTest {

    private fun sampleCourse(
        id: String,
        title: String = "高等数学",
        location: String = "教一 201",
        teacher: String = "张教授",
        dayOfWeek: Int = 1,
        startSection: Int = 1,
        endSection: Int = 2,
        source: CourseSource = CourseSource.SYNCED,
        remoteId: String? = null,
        remoteCourseId: String = "",
        courseNo: String = "",
        providerId: String? = "chaoxing_kb"
    ): CourseItem = CourseItem(
        id = id,
        title = title,
        location = location,
        teacher = teacher,
        dayOfWeek = dayOfWeek,
        startMinute = 8 * 60,
        endMinute = 9 * 60 + 40,
        startSection = startSection,
        endSection = endSection,
        source = source,
        remoteId = remoteId,
        remoteCourseId = remoteCourseId,
        courseNo = courseNo,
        providerId = providerId
    )

    @Test
    fun identityMatching_distinguishesCoursesStrictlyAndSurvivesSync() {
        // Two sessions of the same synced course (same remoteCourseId + title + teacher) match the same group
        val monMath = sampleCourse(
            id = "c1",
            dayOfWeek = 1,
            location = "教一 201",
            remoteId = "lesson_101",
            remoteCourseId = "cid_9001",
            courseNo = "MATH101"
        )
        val wedMath = sampleCourse(
            id = "c2",
            dayOfWeek = 3,
            location = "教二 305",
            remoteId = "lesson_102",
            remoteCourseId = "cid_9001",
            courseNo = "MATH101"
        )
        // Different course with identical title but different remoteCourseId / teacher MUST NOT match
        val otherMath = sampleCourse(
            id = "c3",
            dayOfWeek = 5,
            location = "教一 201",
            teacher = "李教授",
            remoteId = "lesson_201",
            remoteCourseId = "cid_9002",
            courseNo = "MATH102"
        )

        assertEquals(CourseBackgroundIdentity.groupKey(monMath), CourseBackgroundIdentity.groupKey(wedMath))
        assertNotEquals(CourseBackgroundIdentity.groupKey(monMath), CourseBackgroundIdentity.groupKey(otherMath))
        assertNotEquals(CourseBackgroundIdentity.instanceKey(monMath), CourseBackgroundIdentity.instanceKey(wedMath))

        // Re-synced instance with new local UUID but same remoteId keeps IDENTICAL instanceKey & groupKey
        val monMathResynced = monMath.copy(id = "resynced_uuid_999")
        assertEquals(CourseBackgroundIdentity.instanceKey(monMath), CourseBackgroundIdentity.instanceKey(monMathResynced))
        assertEquals(CourseBackgroundIdentity.groupKey(monMath), CourseBackgroundIdentity.groupKey(monMathResynced))

        // Manual courses without remote IDs strictly require title + location + teacher (never fuzzy title-only)
        val manualA = sampleCourse(
            id = "m1",
            title = "大学物理",
            location = "理学院 101",
            teacher = "王老师",
            source = CourseSource.MANUAL,
            providerId = null
        )
        val manualSame = sampleCourse(
            id = "m2",
            title = "  大学物理 ",
            location = "理学院   101",
            teacher = "王老师",
            dayOfWeek = 4,
            source = CourseSource.MANUAL,
            providerId = null
        )
        val manualDiffTeacher = manualSame.copy(id = "m3", teacher = "赵老师")
        val manualDiffLocation = manualSame.copy(id = "m4", location = "实验楼 202")

        assertEquals(CourseBackgroundIdentity.groupKey(manualA), CourseBackgroundIdentity.groupKey(manualSame))
        assertNotEquals(CourseBackgroundIdentity.groupKey(manualA), CourseBackgroundIdentity.groupKey(manualDiffTeacher))
        assertNotEquals(CourseBackgroundIdentity.groupKey(manualA), CourseBackgroundIdentity.groupKey(manualDiffLocation))
        assertEquals(2, CourseBackgroundIdentity.countMatchingGroupBlocks(manualA, listOf(manualA, manualSame, manualDiffTeacher, manualDiffLocation)))
    }

    @Test
    fun resolutionPriority_instanceOverridesGroupIncludingExplicitDefaultRestore() {
        val mon = sampleCourse(id = "c1", dayOfWeek = 1, remoteId = "L1", remoteCourseId = "C1")
        val wed = sampleCourse(id = "c2", dayOfWeek = 3, remoteId = "L2", remoteCourseId = "C1")
        val grpKey = CourseBackgroundIdentity.groupKey(mon)
        val monInstKey = CourseBackgroundIdentity.instanceKey(mon)
        val wedInstKey = CourseBackgroundIdentity.instanceKey(wed)

        val groupBg = CourseBlockBackground(
            targetKey = grpKey,
            scope = CourseBackgroundScope.GROUP,
            mode = CourseBackgroundMode.SOLID,
            colorHex = "#2E7D32"
        )
        val monOverrideBg = CourseBlockBackground(
            targetKey = monInstKey,
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.IMAGE,
            imageFileName = "bg_mon.jpg"
        )
        val wedDefaultOverride = CourseBlockBackground(
            targetKey = wedInstKey,
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.DEFAULT
        )

        // 1. Group only -> both blocks inherit group background
        val mapGroupOnly = mapOf(grpKey to groupBg)
        assertEquals(groupBg, CourseBackgroundIdentity.resolve(mon, mapGroupOnly).effectiveConfig)
        assertEquals(groupBg, CourseBackgroundIdentity.resolve(wed, mapGroupOnly).effectiveConfig)

        // 2. Instance custom override beats Group, while sibling keeps Group
        val mapWithInstance = mapOf(grpKey to groupBg, monInstKey to monOverrideBg)
        assertEquals(monOverrideBg, CourseBackgroundIdentity.resolve(mon, mapWithInstance).effectiveConfig)
        assertEquals(groupBg, CourseBackgroundIdentity.resolve(wed, mapWithInstance).effectiveConfig)

        // 3. Explicit INSTANCE DEFAULT override restores ONLY that block while sibling keeps Group
        val mapWithDefaultTombstone = mapOf(grpKey to groupBg, monInstKey to monOverrideBg, wedInstKey to wedDefaultOverride)
        assertEquals(monOverrideBg, CourseBackgroundIdentity.resolve(mon, mapWithDefaultTombstone).effectiveConfig)
        val wedResolved = CourseBackgroundIdentity.resolve(wed, mapWithDefaultTombstone)
        assertNull("Instance DEFAULT override must revert single block to default", wedResolved.effectiveConfig)
        assertTrue(wedResolved.isInstanceOverridingGroup)
    }

    @Test
    fun contrastAndHsvMath_guaranteesReadableTextOnLightDarkAndBusyBackgrounds() {
        // Dark solid background -> white ink
        val darkStyle = CourseBackgroundMath.adaptiveTextStyleForSolid(0xFF1A237E.toInt())
        assertTrue(darkStyle.useLightText)

        // Bright pastel/yellow solid background -> dark ink
        val brightStyle = CourseBackgroundMath.adaptiveTextStyleForSolid(0xFFFFF59D.toInt())
        assertFalse(brightStyle.useLightText)

        // Clean bright image -> dark ink + light vertical scrim; busy/dark image -> white ink + darker scrim
        val brightImg = CourseBackgroundMath.adaptiveTextStyleForImage(meanLuminance = 0.80f, isHighVariance = false)
        assertFalse(brightImg.useLightText)
        assertTrue("Bright image uses translucent white top scrim", brightImg.topScrimColor.alpha in 0.25f..0.55f)
        assertTrue("Top scrim is stronger than bottom scrim", brightImg.topScrimColor.alpha > brightImg.bottomScrimColor.alpha)

        val busyBrightImg = CourseBackgroundMath.adaptiveTextStyleForImage(meanLuminance = 0.72f, isHighVariance = true)
        assertTrue("High-variance image flips to white ink for reliable contrast", busyBrightImg.useLightText)
        assertTrue("Busy bright image adds stronger dark top scrim", busyBrightImg.topScrimColor.alpha >= 0.50f)

        val darkImg = CourseBackgroundMath.adaptiveTextStyleForImage(meanLuminance = 0.18f, isHighVariance = false)
        assertTrue(darkImg.useLightText)
        assertTrue("Dark image keeps subtle scrim", darkImg.topScrimColor.alpha in 0.20f..0.45f)

        // Solid background needs no image scrim
        assertEquals(Color.Transparent, darkStyle.topScrimColor)
        assertEquals(Color.Transparent, brightStyle.topScrimColor)

        // HSV <-> ARGB round-trip preserves chosen hex cleanly
        val testHexes = listOf("#3A82F6", "#E5456A", "#2CA858", "#FFF59D", "#1E293B")
        for (hex in testHexes) {
            val argb = CourseBackgroundMath.parseHexToArgb(hex)!!
            val (h, s, v) = CourseBackgroundMath.argbToHsv(argb)
            val roundTripped = CourseBackgroundMath.hsvToArgb(h, s, v)
            assertEquals("HSV round-trip should match $hex", argb, roundTripped)
        }
    }

    @Test
    fun cropSourceRect_maintainsTargetAspectRatioAndClampsWithinSourceBounds() {
        // Landscape photo (1600x900) cropped to vertical course block (aspect 0.56)
        val centered = CourseBackgroundMath.computeCropSourceRect(
            sourceWidth = 1600,
            sourceHeight = 900,
            targetAspectRatio = 0.56f,
            scale = 1f,
            offsetX = 0f,
            offsetY = 0f
        )
        assertEquals(900, centered.height)
        assertEquals((900f * 0.56f).toInt(), centered.width)
        assertTrue(abs((centered.width.toFloat() / centered.height.toFloat()) - 0.56f) < 0.01f)

        // Zoomed 2x + extreme pan right (+1f -> left edge 0) and bottom (-1f -> bottom edge)
        val zoomedTopLeft = CourseBackgroundMath.computeCropSourceRect(
            sourceWidth = 1600,
            sourceHeight = 900,
            targetAspectRatio = 0.56f,
            scale = 2f,
            offsetX = 1f,
            offsetY = 1f
        )
        assertEquals(0, zoomedTopLeft.left)
        assertEquals(0, zoomedTopLeft.top)
        assertEquals(450, zoomedTopLeft.height)

        val zoomedBottomRight = CourseBackgroundMath.computeCropSourceRect(
            sourceWidth = 1600,
            sourceHeight = 900,
            targetAspectRatio = 0.56f,
            scale = 2f,
            offsetX = -1f,
            offsetY = -1f
        )
        assertEquals(1600, zoomedBottomRight.left + zoomedBottomRight.width)
        assertEquals(900, zoomedBottomRight.top + zoomedBottomRight.height)

        // Continuous free-angle normalization wraps cleanly into (-180f, 180f]
        assertEquals(0f, CourseBackgroundCropParams.normalizeAngleDeg(0f), 1e-4f)
        assertEquals(170f, CourseBackgroundCropParams.normalizeAngleDeg(-190f), 1e-4f)
        assertEquals(-160f, CourseBackgroundCropParams.normalizeAngleDeg(200f), 1e-4f)
        assertEquals(0f, CourseBackgroundCropParams.normalizeAngleDeg(360f), 1e-4f)

        // Relaxed free-crop geometry: allows zoom-out (<1x), rotation without forced zoom, and out-of-bounds pan
        assertEquals(0.45f, CourseBackgroundCropParams(scale = 0.45f).normalized().scale, 1e-4f)
        assertEquals(CourseBackgroundCropParams.MIN_SCALE, CourseBackgroundCropParams(scale = 0.05f).normalized().scale, 1e-4f)
        assertTrue(CourseBackgroundCropParams().isDefaultIdentity)
        assertFalse(CourseBackgroundCropParams(scale = 0.7f).isDefaultIdentity)
        assertFalse(CourseBackgroundCropParams(rotationDeg = 12f).isDefaultIdentity)

        val srcW = 1600
        val srcH = 1000
        val vw = 358f
        val vh = 640f

        // Default centered cover crop has zero out-of-bounds area (fast path skips edge-blur)
        val defaultGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
            sourceWidth = srcW,
            sourceHeight = srcH,
            viewportWidth = vw,
            viewportHeight = vh,
            rotationDeg = 0f,
            userScale = 1f,
            offsetX = 0f,
            offsetY = 0f
        )
        assertFalse("Default full-cover crop should not trigger edge-blur", defaultGeom.hasOutOfBoundsArea)
        assertEquals(1f, defaultGeom.effectiveScale, 1e-4f)

        // Zooming out below 1x exposes out-of-bounds area without forcing scale back up to 1x
        val zoomedOutGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
            sourceWidth = srcW,
            sourceHeight = srcH,
            viewportWidth = vw,
            viewportHeight = vh,
            rotationDeg = 0f,
            userScale = 0.55f,
            offsetX = 0f,
            offsetY = 0f
        )
        assertTrue("Zoomed-out crop must report out-of-bounds area for edge-blur fill", zoomedOutGeom.hasOutOfBoundsArea)
        assertEquals(0.55f, zoomedOutGeom.effectiveScale, 1e-4f)

        // Rotating at 1x without zooming preserves exact scale and detects exposed corners
        val rotatedGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
            sourceWidth = 1000,
            sourceHeight = 1000,
            viewportWidth = 400f,
            viewportHeight = 400f,
            rotationDeg = 25f,
            userScale = 1f,
            offsetX = 0f,
            offsetY = 0f
        )
        assertEquals(1f, rotatedGeom.effectiveScale, 1e-4f)
        assertTrue("Rotated 1x crop must report out-of-bounds corners for edge-blur fill", rotatedGeom.hasOutOfBoundsArea)

        // Panning past edges cleanly triggers out-of-bounds area
        val pannedOutGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
            sourceWidth = srcW,
            sourceHeight = srcH,
            viewportWidth = vw,
            viewportHeight = vh,
            rotationDeg = 0f,
            userScale = 1f,
            offsetX = 0.85f,
            offsetY = 0.85f
        )
        assertTrue("Far pan past image edges must report out-of-bounds area", pannedOutGeom.hasOutOfBoundsArea)

        // Generously zoomed-in centered rotated crop stays fully inside image -> zero edge-blur overhead
        val zoomedInRotatedGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
            sourceWidth = srcW,
            sourceHeight = srcH,
            viewportWidth = vw,
            viewportHeight = vh,
            rotationDeg = 20f,
            userScale = 2.4f,
            offsetX = 0f,
            offsetY = 0f
        )
        assertFalse("Generously zoomed-in crop stays inside source bounds", zoomedInRotatedGeom.hasOutOfBoundsArea)
    }

    @Test
    fun edgeBlurEngine_usesNormalOrderRepeatForBothStitchAndProgressiveBlur() {
        // Strictly normal-order repeat index: 1234 -> 1234-1234-1234 (NEVER mirrored 4321)
        assertEquals(3, CourseBackgroundEdgeBlurEngine.repeatIndex(-1, 4))
        assertEquals(2, CourseBackgroundEdgeBlurEngine.repeatIndex(-2, 4))
        assertEquals(1, CourseBackgroundEdgeBlurEngine.repeatIndex(-3, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.repeatIndex(-4, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.repeatIndex(4, 4))
        assertEquals(1, CourseBackgroundEdgeBlurEngine.repeatIndex(5, 4))
        assertEquals(3, CourseBackgroundEdgeBlurEngine.repeatIndex(7, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.repeatIndex(5, 1))

        // 1. Verify IMAGE_STITCH repeats exact pixel order 1234 -> 1234-1234-1234 horizontally & vertically without blur or mirroring
        val c1 = 0xFFFF0000.toInt() // 1: Red
        val c2 = 0xFF00FF00.toInt() // 2: Green
        val c3 = 0xFF0000FF.toInt() // 3: Blue
        val c4 = 0xFFFFFF00.toInt() // 4: Yellow
        val rowPattern = intArrayOf(c1, c2, c3, c4)
        val pw = 4
        val ph = 4
        val patternPixels = IntArray(pw * ph) { idx ->
            val x = idx % pw
            rowPattern[x]
        }
        val exactStitched = CourseBackgroundEdgeBlurEngine.buildStitchedExtensionPixels(
            sourcePixels = patternPixels,
            sourceWidth = pw,
            sourceHeight = ph,
            padRatio = 1.0f
        )
        assertEquals(CourseBackgroundFillMode.IMAGE_STITCH, exactStitched.fillMode)
        val midRow = exactStitched.padPx + 1
        // Left of column 0 MUST be 4,3,2,1 going left (i.e. reading left-to-right: ...1,2,3,4 | 1,2,3,4 | 1,2,3,4...)
        assertEquals("Pixel immediately left of 1 must be 4 (normal repeat, NOT mirrored 1)", c4, exactStitched.pixelsArgb[midRow * exactStitched.width + exactStitched.padPx - 1])
        assertEquals(c3, exactStitched.pixelsArgb[midRow * exactStitched.width + exactStitched.padPx - 2])
        assertEquals(c2, exactStitched.pixelsArgb[midRow * exactStitched.width + exactStitched.padPx - 3])
        assertEquals(c1, exactStitched.pixelsArgb[midRow * exactStitched.width + exactStitched.padPx - 4])
        // Right of column 3 MUST be 1,2,3,4 going right (NOT mirrored 4,3,2,1)
        assertEquals("Pixel immediately right of 4 must be 1 (normal repeat, NOT mirrored 4)", c1, exactStitched.pixelsArgb[midRow * exactStitched.width + exactStitched.padPx + pw])
        assertEquals(c2, exactStitched.pixelsArgb[midRow * exactStitched.width + exactStitched.padPx + pw + 1])
        assertEquals(c3, exactStitched.pixelsArgb[midRow * exactStitched.width + exactStitched.padPx + pw + 2])
        assertEquals(c4, exactStitched.pixelsArgb[midRow * exactStitched.width + exactStitched.padPx + pw + 3])

        // Verify vertical normal-order repeat as well
        val vPattern = IntArray(pw * ph) { idx -> rowPattern[idx / pw] }
        val vStitched = CourseBackgroundEdgeBlurEngine.buildStitchedExtensionPixels(
            sourcePixels = vPattern,
            sourceWidth = pw,
            sourceHeight = ph,
            padRatio = 1.0f
        )
        val col = vStitched.padPx + 1
        assertEquals("Pixel immediately above row 0 must be row 3 (normal repeat)", c4, vStitched.pixelsArgb[(vStitched.padPx - 1) * vStitched.width + col])
        assertEquals("Pixel immediately below row 3 must be row 0 (normal repeat)", c1, vStitched.pixelsArgb[(vStitched.padPx + ph) * vStitched.width + col])

        // 2. Verify GRADIENT_BLUR builds on the EXACT same normal-order repeat (left of Red half = Blue right half!) and deepens blur outward
        val w = 32
        val h = 24
        val twoTone = IntArray(w * h) { idx ->
            val x = idx % w
            val y = idx / w
            when {
                x == 0 && y == 0 -> 0x00000000 // transparent corner -> flattened cleanly to opaque
                x < w / 2 -> 0xFFE63946.toInt() // left half = red
                else -> 0xFF1D6FE2.toInt() // right half = blue
            }
        }
        val progTwoTone = CourseBackgroundEdgeBlurEngine.buildProgressiveBlurPixels(
            sourcePixels = twoTone,
            sourceWidth = w,
            sourceHeight = h,
            padRatio = 0.80f
        )
        for (px in progTwoTone.pixelsArgb) {
            assertEquals("Extended backdrop pixel must be opaque", 0xFF, (px ushr 24) and 0xFF)
        }
        val midY = progTwoTone.padPx + h / 2
        // Under normal-order repeat [Red|Blue] -> [Red|Blue][Red|Blue][Red|Blue]:
        // Immediately left of the center image's Red edge sits the repeated tile's Blue right half!
        // Immediately right of the center image's Blue edge sits the repeated tile's Red left half!
        val leftAdjacent = progTwoTone.pixelsArgb[midY * progTwoTone.width + progTwoTone.padPx - 2]
        val rightAdjacent = progTwoTone.pixelsArgb[midY * progTwoTone.width + progTwoTone.padPx + w + 1]
        assertTrue(
            "Normal-order repeat places right-half Blue immediately left of left-half Red",
            (leftAdjacent and 0xFF) > ((leftAdjacent ushr 16) and 0xFF) + 40
        )
        assertTrue(
            "Normal-order repeat places left-half Red immediately right of right-half Blue",
            ((rightAdjacent ushr 16) and 0xFF) > (rightAdjacent and 0xFF) + 40
        )

        // 3. Verify progressive outward blur intensifies smoothly from crisp near-edge -> softer far-edge
        val tw = 48
        val th = 36
        val textured = IntArray(tw * th) { idx ->
            val x = idx % tw
            val y = idx / tw
            val stripe = ((y / 2) % 2 == 0)
            if (x < tw / 2) {
                if (stripe) 0xFFE63946.toInt() else 0xFFFFF1E6.toInt()
            } else {
                if (stripe) 0xFF1D6FE2.toInt() else 0xFFFFD166.toInt()
            }
        }
        val progBlur = CourseBackgroundEdgeBlurEngine.buildProgressiveBlurPixels(
            sourcePixels = textured,
            sourceWidth = tw,
            sourceHeight = th,
            padRatio = 0.80f,
            gradientSpanScale = 0.78f
        )
        assertEquals(CourseBackgroundFillMode.GRADIENT_BLUR, progBlur.fillMode)
        fun verticalEdgeContrastAtColumn(buf: IntArray, bufW: Int, colIdx: Int, yStart: Int, yEnd: Int): Float {
            var acc = 0f
            var count = 0
            for (y in yStart until yEnd) {
                val a = buf[y * bufW + colIdx]
                val b = buf[(y + 1) * bufW + colIdx]
                val dr = abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF))
                val dg = abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF))
                val db = abs((a and 0xFF) - (b and 0xFF))
                acc += (dr + dg + db) / 3f
                count++
            }
            return if (count > 0) acc / count else 0f
        }
        val y0 = progBlur.padPx + 2
        val y1 = progBlur.padPx + th - 3
        val nearEdgeContrast = verticalEdgeContrastAtColumn(progBlur.pixelsArgb, progBlur.width, progBlur.padPx - 1, y0, y1)
        val farEdgeContrast = verticalEdgeContrastAtColumn(progBlur.pixelsArgb, progBlur.width, (progBlur.padPx * 0.15f).toInt().coerceAtLeast(1), y0, y1)
        assertTrue(
            "Progressive blur must stay crisper near edge ($nearEdgeContrast) and deepen outward ($farEdgeContrast)",
            nearEdgeContrast > farEdgeContrast + 15f
        )

        // 4. Verify dynamic span buckets adapt to small vs large overflow and fillMode separates cacheKeys
        val smallRotGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(1000, 1000, 400f, 400f, 10f, 1f, 0f, 0f)
        val largeZoomOutGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(1000, 1000, 400f, 400f, 0f, 0.35f, 0f, 0f)
        val (smallBucket, _) = CourseBackgroundEdgeBlurEngine.computeDynamicSpanBucket(smallRotGeom, 400f, 400f)
        val (largeBucket, _) = CourseBackgroundEdgeBlurEngine.computeDynamicSpanBucket(largeZoomOutGeom, 400f, 400f)
        assertTrue("Larger zoom-out overflow selects wider gradient blur bucket", largeBucket > smallBucket)

        val blurParams = CourseBackgroundCropParams(scale = 0.6f, fillMode = CourseBackgroundFillMode.GRADIENT_BLUR)
        val stitchParams = CourseBackgroundCropParams(scale = 0.6f, fillMode = CourseBackgroundFillMode.IMAGE_STITCH)
        assertNotEquals("Different fill modes must generate distinct cache keys", blurParams.cacheKey, stitchParams.cacheKey)
    }

    @Test
    fun blurTransitionMath_executes3Phase20PxSequenceAndScopesBothSolidAndImageSaves() {
        // Exact 1.2s total duration split evenly into three 0.4s sequential phases
        assertEquals(400, CourseBackgroundBlurTransitionMath.PHASE_BLUR_IN_DURATION_MS)
        assertEquals(400, CourseBackgroundBlurTransitionMath.PHASE_CROSSFADE_DURATION_MS)
        assertEquals(400, CourseBackgroundBlurTransitionMath.PHASE_BLUR_OUT_DURATION_MS)
        assertEquals(1200, CourseBackgroundBlurTransitionMath.TOTAL_DURATION_MS)
        assertEquals(1f / 3f, CourseBackgroundBlurTransitionMath.PHASE_BLUR_IN_END, 1e-5f)
        assertEquals(2f / 3f, CourseBackgroundBlurTransitionMath.PHASE_CROSSFADE_END, 1e-5f)

        // Phase 1 (0.0s..0.4s): Nonlinear Blur In (0 -> 20px, oldAlpha=1, newAlpha=0)
        val fStart = CourseBackgroundBlurTransitionMath.evaluateFrame(0f)
        assertEquals(BlurTransitionPhase.BLUR_IN, fStart.phase)
        assertEquals(0f, fStart.blurRadiusPx, 1e-4f)
        assertEquals(1f, fStart.oldAlpha, 1e-4f)
        assertEquals(0f, fStart.newAlpha, 1e-4f)

        val fBlurMid = CourseBackgroundBlurTransitionMath.evaluateFrame(1f / 6f) // 0.2s (midpoint of phase 1)
        assertEquals(BlurTransitionPhase.BLUR_IN, fBlurMid.phase)
        assertTrue(fBlurMid.blurRadiusPx in 2f..19.5f)
        assertTrue("Blur-in must remain nonlinear (not 10px at exact midpoint)", abs(fBlurMid.blurRadiusPx - 10f) > 0.5f)
        assertEquals(1f, fBlurMid.oldAlpha, 1e-4f)
        assertEquals(0f, fBlurMid.newAlpha, 1e-4f)

        // Phase 2 (0.4s..0.8s): Peak 20px Blur + Smooth Crossfade
        val fPeakStart = CourseBackgroundBlurTransitionMath.evaluateFrame(CourseBackgroundBlurTransitionMath.PHASE_BLUR_IN_END)
        assertEquals(BlurTransitionPhase.CROSSFADE, fPeakStart.phase)
        assertEquals(20f, fPeakStart.blurRadiusPx, 1e-4f)
        assertEquals(20, fPeakStart.quantizedBlurPx)

        val fCrossMid = CourseBackgroundBlurTransitionMath.evaluateFrame(0.50f) // 0.6s (midpoint of phase 2)
        assertEquals(BlurTransitionPhase.CROSSFADE, fCrossMid.phase)
        assertEquals(20f, fCrossMid.blurRadiusPx, 1e-4f)
        assertTrue(fCrossMid.oldAlpha in 0.1f..0.9f)
        assertEquals(1f, fCrossMid.oldAlpha + fCrossMid.newAlpha, 1e-4f)

        // Phase 3 (0.8s..1.2s): Nonlinear Blur Out (20 -> 0px, oldAlpha=0, newAlpha=1)
        val fOutMid = CourseBackgroundBlurTransitionMath.evaluateFrame(5f / 6f) // 1.0s (midpoint of phase 3)
        assertEquals(BlurTransitionPhase.BLUR_OUT, fOutMid.phase)
        assertTrue(fOutMid.blurRadiusPx in 0.5f..19.5f)
        assertTrue("Blur-out must remain nonlinear (not 10px at exact midpoint)", abs(fOutMid.blurRadiusPx - 10f) > 0.5f)
        assertEquals(0f, fOutMid.oldAlpha, 1e-4f)
        assertEquals(1f, fOutMid.newAlpha, 1e-4f)

        // Completed: crystal clear, zero blur, 100% new background
        val fDone = CourseBackgroundBlurTransitionMath.evaluateFrame(1f)
        assertEquals(BlurTransitionPhase.COMPLETED, fDone.phase)
        assertEquals(0f, fDone.blurRadiusPx, 1e-4f)
        assertEquals(0, fDone.quantizedBlurPx)
        assertEquals(0f, fDone.oldAlpha, 1e-4f)
        assertEquals(1f, fDone.newAlpha, 1e-4f)

        // Stagger delay stays compact and bounded
        assertEquals(0L, CourseBackgroundBlurTransitionMath.computeStaggerDelayMs(0))
        assertTrue(CourseBackgroundBlurTransitionMath.computeStaggerDelayMs(1) > 0L)
        assertTrue(CourseBackgroundBlurTransitionMath.computeStaggerDelayMs(20) <= CourseBackgroundBlurTransitionMath.MAX_STAGGER_MS)

        // Scope targeting for BOTH solid & image saves
        val mon = sampleCourse(id = "c1", dayOfWeek = 1, remoteId = "L1", remoteCourseId = "C1")
        val wed = sampleCourse(id = "c2", dayOfWeek = 3, remoteId = "L2", remoteCourseId = "C1")
        val fri = sampleCourse(id = "c3", dayOfWeek = 5, remoteId = "L3", remoteCourseId = "C1")
        val other = sampleCourse(id = "c4", title = "大学英语", dayOfWeek = 2, remoteId = "L4", remoteCourseId = "C2")
        val all = listOf(mon, wed, fri, other)

        val friKey = CourseBackgroundIdentity.instanceKey(fri)
        val existingMap = mapOf(
            friKey to CourseBlockBackground(
                targetKey = friKey,
                scope = CourseBackgroundScope.INSTANCE,
                mode = CourseBackgroundMode.SOLID,
                colorHex = "#222222"
            )
        )

        // Group solid save affects Mon & Wed, spares Fri (independent instance override) & Other
        val groupSolidEvent = buildBackgroundTransitionEvent(
            eventId = 3001L,
            editedCourse = mon,
            applyScope = CourseBackgroundScope.GROUP,
            targetMode = CourseBackgroundMode.SOLID,
            targetSolidHex = "#1E88E5",
            isNewCroppedImage = false,
            reusedImageFileName = null,
            allCourses = all,
            previousBackgrounds = existingMap,
            resolveDefaultFill = { Color(0xFF3A82F6) }
        )
        assertTrue(groupSolidEvent != null)
        assertEquals(
            setOf(CourseBackgroundIdentity.instanceKey(mon), CourseBackgroundIdentity.instanceKey(wed)),
            groupSolidEvent!!.affectedInstanceKeys
        )
        assertEquals(0, groupSolidEvent.staggerOrderByInstanceKey[CourseBackgroundIdentity.instanceKey(mon)])
        assertEquals(1, groupSolidEvent.staggerOrderByInstanceKey[CourseBackgroundIdentity.instanceKey(wed)])

        // Re-saving exact same solid color produces null (no spurious replay)
        val noOpSolid = buildBackgroundTransitionEvent(
            eventId = 3002L,
            editedCourse = fri,
            applyScope = CourseBackgroundScope.INSTANCE,
            targetMode = CourseBackgroundMode.SOLID,
            targetSolidHex = "#222222",
            isNewCroppedImage = false,
            reusedImageFileName = null,
            allCourses = all,
            previousBackgrounds = existingMap,
            resolveDefaultFill = { Color(0xFF3A82F6) }
        )
        assertNull("Unchanged solid color must not trigger transition", noOpSolid)

        // Image save on instance affects ONLY Mon
        val instImageEvent = buildBackgroundTransitionEvent(
            eventId = 3003L,
            editedCourse = mon,
            applyScope = CourseBackgroundScope.INSTANCE,
            targetMode = CourseBackgroundMode.IMAGE,
            targetSolidHex = null,
            isNewCroppedImage = true,
            reusedImageFileName = null,
            allCourses = all,
            previousBackgrounds = existingMap,
            resolveDefaultFill = { Color(0xFF3A82F6) }
        )
        assertEquals(setOf(CourseBackgroundIdentity.instanceKey(mon)), instImageEvent!!.affectedInstanceKeys)

        // GIF save reuses the same 3-phase 20px blur transition and skips unchanged GIF saves
        val gifGroupEvent = buildBackgroundTransitionEvent(
            eventId = 3004L,
            editedCourse = mon,
            applyScope = CourseBackgroundScope.GROUP,
            targetMode = CourseBackgroundMode.GIF,
            targetSolidHex = null,
            isNewCroppedImage = true,
            reusedImageFileName = null,
            allCourses = all,
            previousBackgrounds = existingMap,
            resolveDefaultFill = { Color(0xFF3A82F6) }
        )
        assertNotNull(gifGroupEvent)
        assertEquals(
            setOf(CourseBackgroundIdentity.instanceKey(mon), CourseBackgroundIdentity.instanceKey(wed)),
            gifGroupEvent!!.affectedInstanceKeys
        )

        val monGifKey = CourseBackgroundIdentity.instanceKey(mon)
        val gifExistingMap = mapOf(
            monGifKey to CourseBlockBackground(
                targetKey = monGifKey,
                scope = CourseBackgroundScope.INSTANCE,
                mode = CourseBackgroundMode.GIF,
                imageFileName = "course_bg_demo.gif"
            )
        )
        val noOpGif = buildBackgroundTransitionEvent(
            eventId = 3005L,
            editedCourse = mon,
            applyScope = CourseBackgroundScope.INSTANCE,
            targetMode = CourseBackgroundMode.GIF,
            targetSolidHex = null,
            isNewCroppedImage = false,
            reusedImageFileName = "course_bg_demo.gif",
            allCourses = all,
            previousBackgrounds = gifExistingMap,
            resolveDefaultFill = { Color(0xFF3A82F6) }
        )
        assertNull("Unchanged GIF file must not replay transition", noOpGif)
    }

    @Test
    fun gifDecoder_decodesAnimatedGif89aDownscalesAndCapsFrames() {
        assertFalse(GifFrameDecoder.isGifHeader("PNGDATA".toByteArray()))
        assertNull(GifFrameDecoder.decode("NOT_A_GIF_FILE_12345".toByteArray()))

        // 1. Small 4x4 2-frame GIF89a with distinct solid colors and frame delays (60ms, 120ms)
        val smallGif = buildSyntheticGif89a(
            width = 4,
            height = 4,
            frameColorIndices = intArrayOf(0, 1),
            frameDelaysCs = intArrayOf(6, 12)
        )
        assertTrue(GifFrameDecoder.isGifHeader(smallGif))
        val decodedSmall = GifFrameDecoder.decode(smallGif, maxEdgePx = 320, maxFrames = 40)
        assertNotNull(decodedSmall)
        decodedSmall!!
        assertEquals(4, decodedSmall.width)
        assertEquals(4, decodedSmall.height)
        assertEquals(2, decodedSmall.framesArgb.size)
        assertEquals(60, decodedSmall.durationsMs[0])
        assertEquals(120, decodedSmall.durationsMs[1])
        assertFalse(decodedSmall.wasDownscaled)
        assertFalse(decodedSmall.wasFrameCapped)
        // Color 0 = red (#FFFF0000), Color 1 = blue (#FF0000FF)
        assertEquals(0xFFFF0000.toInt(), decodedSmall.framesArgb[0][0])
        assertEquals(0xFF0000FF.toInt(), decodedSmall.framesArgb[1][0])

        // 2. Oversized 64x48 6-frame GIF -> downscaled to <= 32px & capped to 3 frames with accumulated cadence
        val bigGif = buildSyntheticGif89a(
            width = 64,
            height = 48,
            frameColorIndices = intArrayOf(0, 1, 0, 1, 0, 1),
            frameDelaysCs = intArrayOf(5, 5, 5, 5, 5, 5)
        )
        val decodedBig = GifFrameDecoder.decode(bigGif, maxEdgePx = 32, maxFrames = 3)
        assertNotNull(decodedBig)
        decodedBig!!
        assertTrue(decodedBig.wasDownscaled)
        assertTrue(decodedBig.wasFrameCapped)
        assertEquals(32, decodedBig.width)
        assertEquals(24, decodedBig.height)
        assertEquals(3, decodedBig.framesArgb.size)
        assertEquals(6, decodedBig.sourceFrameCount)
        assertTrue("Accumulated loop duration should stay close to 300ms+", decodedBig.durationsMs.sum() >= 250)
    }

    @Test
    fun gifPlaybackCoordinator_throttlesAndCapsConcurrentAnimations() {
        GifPlaybackCoordinator.clearAllForTest()
        try {
            assertEquals(1.0f, GifPlaybackCoordinator.computeDelayMultiplier(1), 1e-4f)
            assertEquals(1.0f, GifPlaybackCoordinator.computeDelayMultiplier(3), 1e-4f)
            assertEquals(1.45f, GifPlaybackCoordinator.computeDelayMultiplier(4), 1e-4f)
            assertEquals(1.45f, GifPlaybackCoordinator.computeDelayMultiplier(6), 1e-4f)
            assertEquals(1.75f, GifPlaybackCoordinator.computeDelayMultiplier(7), 1e-4f)

            for (i in 1..8) {
                GifPlaybackCoordinator.registerVisible("slot_$i")
            }
            assertEquals(8, GifPlaybackCoordinator.activeCount())
            assertTrue(GifPlaybackCoordinator.shouldSlotAnimate("slot_1"))
            assertTrue(GifPlaybackCoordinator.shouldSlotAnimate("slot_6"))
            assertFalse("Slots beyond MAX_CONCURRENT_ANIMATING hold static frame 0", GifPlaybackCoordinator.shouldSlotAnimate("slot_7"))
            assertFalse(GifPlaybackCoordinator.shouldSlotAnimate("slot_8"))

            // Unregistering an active slot promotes slot_7 into the animating budget
            GifPlaybackCoordinator.unregister("slot_1")
            assertTrue(GifPlaybackCoordinator.shouldSlotAnimate("slot_7"))
            assertFalse(GifPlaybackCoordinator.shouldSlotAnimate("slot_8"))
        } finally {
            GifPlaybackCoordinator.clearAllForTest()
        }
    }

    @Test
    fun widgetBackgroundSync_respectsScopePriorityAndInvalidatesFingerprint() {
        val mon = sampleCourse(id = "c1", dayOfWeek = 1, remoteId = "L1", remoteCourseId = "C1")
        val wed = sampleCourse(id = "c2", dayOfWeek = 3, remoteId = "L2", remoteCourseId = "C1")
        val grpKey = CourseBackgroundIdentity.groupKey(mon)
        val monInstKey = CourseBackgroundIdentity.instanceKey(mon)
        val wedInstKey = CourseBackgroundIdentity.instanceKey(wed)

        val syncedGroupGif = CourseBlockBackground(
            targetKey = grpKey,
            scope = CourseBackgroundScope.GROUP,
            mode = CourseBackgroundMode.GIF,
            imageFileName = "course_bg_group.gif",
            syncToWidget = true,
            updatedAt = 100L
        )
        val unsyncedMonOverride = CourseBlockBackground(
            targetKey = monInstKey,
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.SOLID,
            colorHex = "#E91E63",
            syncToWidget = false,
            updatedAt = 200L
        )
        val wedDefaultTombstone = CourseBlockBackground(
            targetKey = wedInstKey,
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.DEFAULT,
            syncToWidget = false,
            updatedAt = 250L
        )

        // Synced group applies to both blocks when no instance override exists
        val mapGroupOnly = mapOf(grpKey to syncedGroupGif)
        assertEquals(syncedGroupGif, CourseBackgroundIdentity.resolveForWidget(mon, mapGroupOnly))
        assertEquals(syncedGroupGif, CourseBackgroundIdentity.resolveForWidget(wed, mapGroupOnly))

        // Instance override with syncToWidget=false opts OUT of widget sync without touching sibling
        val mapWithOptOut = mapOf(grpKey to syncedGroupGif, monInstKey to unsyncedMonOverride)
        assertNull(CourseBackgroundIdentity.resolveForWidget(mon, mapWithOptOut))
        assertEquals(syncedGroupGif, CourseBackgroundIdentity.resolveForWidget(wed, mapWithOptOut))

        // Instance DEFAULT tombstone also suppresses synced group on that instance
        val mapWithTombstone = mapOf(grpKey to syncedGroupGif, wedInstKey to wedDefaultTombstone)
        assertNull(CourseBackgroundIdentity.resolveForWidget(wed, mapWithTombstone))

        // Widget render fingerprint MUST invalidate when a synced background is added or updated
        val occ = ResolvedCourseOccurrence(
            instanceKey = monInstKey,
            course = mon,
            day = CalendarDayInfo(year = 2026, month = 12, dayOfMonth = 14, dayOfWeek = 1, isToday = true),
            teachingWeek = 5,
            startMinute = 8 * 60,
            endMinute = 9 * 60 + 40,
            startMillis = 1_797_206_400_000L,
            endMillis = 1_797_212_400_000L,
            isAllDay = false,
            colorHex = "#3A82F6",
            sectionLabel = "1-2节",
            contentHash = "hash_mon"
        )
        val fpDefault = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 5,
            todayIso = "2026-12-14",
            selectedDayIso = "2026-12-14",
            occurrences = listOf(occ),
            statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220,
            isDark = false,
            targetPage = 0,
            courseBackgrounds = emptyMap()
        )
        val fpSynced = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 5,
            todayIso = "2026-12-14",
            selectedDayIso = "2026-12-14",
            occurrences = listOf(occ),
            statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220,
            isDark = false,
            targetPage = 0,
            courseBackgrounds = mapGroupOnly
        )
        val fpUnsyncedOverride = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 5,
            todayIso = "2026-12-14",
            selectedDayIso = "2026-12-14",
            occurrences = listOf(occ),
            statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220,
            isDark = false,
            targetPage = 0,
            courseBackgrounds = mapWithOptOut
        )
        assertNotEquals("Adding synced GIF background must invalidate widget fingerprint", fpDefault, fpSynced)
        assertEquals("Unsynced instance override keeps default widget fingerprint", fpDefault, fpUnsyncedOverride)

        // Resizing widget width OR updating independent widget crop MUST invalidate render fingerprint
        val fpResizedWide = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 5,
            todayIso = "2026-12-14",
            selectedDayIso = "2026-12-14",
            occurrences = listOf(occ),
            statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220,
            isDark = false,
            targetPage = 0,
            courseBackgrounds = mapGroupOnly,
            minWidthDp = 320
        )
        assertNotEquals("Widget width resize must invalidate render fingerprint", fpSynced, fpResizedWide)

        val mapWithIndependentWidgetCrop = mapOf(
            grpKey to syncedGroupGif.copy(
                widgetCropParams = CourseBackgroundCropParams(
                    scale = 1.6f,
                    offsetX = 0.35f,
                    offsetY = -0.25f,
                    aspectRatio = 3.6f,
                    rotationDeg = 12f
                )
            )
        )
        val fpCustomWidgetCrop = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1,
            targetWeekOffset = 0,
            targetDay = 1,
            teachingWeek = 5,
            todayIso = "2026-12-14",
            selectedDayIso = "2026-12-14",
            occurrences = listOf(occ),
            statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220,
            isDark = false,
            targetPage = 0,
            courseBackgrounds = mapWithIndependentWidgetCrop
        )
        assertNotEquals("Updating independent widget crop must invalidate fingerprint", fpSynced, fpCustomWidgetCrop)
    }

    @Test
    fun widgetHorizontalScrimAndResizeCropAndMetaLine_meetReadabilityAndStreamliningRules() {
        // 1. Left-to-right horizontal fade scrim: strong on left, monotonically decreasing to 0% on right
        for ((lum, highVar, expectedLightText) in listOf(
            Triple(0.18f, false, true),
            Triple(0.55f, true, true),
            Triple(0.82f, false, false)
        )) {
            val spec = CourseBackgroundMath.widgetHorizontalScrimSpec(lum, highVar)
            assertEquals(expectedLightText, spec.useLightText)
            assertEquals(spec.stopPositions.size, spec.stopColors.size)
            assertTrue("Left edge must keep readable scrim", spec.stopColors.first().alpha >= 0.45f)
            assertEquals("Right edge must be completely transparent", 0f, spec.stopColors.last().alpha, 1e-5f)
            for (i in 1 until spec.stopColors.size) {
                assertTrue(
                    "Alpha must decrease monotonically left-to-right",
                    spec.stopColors[i].alpha <= spec.stopColors[i - 1].alpha + 1e-5f
                )
            }
        }

        // 2. Dynamic widget slot sizing adapts cleanly across narrow 2-col and wide 4-col widths
        val narrowAspect = ScheduleWidgetProvider.estimateSlotAspectRatioForWidthDp(156)
        val wideAspect = ScheduleWidgetProvider.estimateSlotAspectRatioForWidthDp(320)
        assertTrue("Wide widget slot has larger aspect ratio than narrow slot", wideAspect > narrowAspect)
        val (narrowW, narrowH) = ScheduleWidgetProvider.computeSlotBitmapSize(156)
        val (wideW, wideH) = ScheduleWidgetProvider.computeSlotBitmapSize(320)
        assertTrue(wideW > narrowW)
        assertTrue(abs((narrowW.toFloat() / narrowH.toFloat()) - narrowAspect) < 0.2f)
        assertTrue(abs((wideW.toFloat() / wideH.toFloat()) - wideAspect) < 0.25f)

        // Independent widget crop supports wide aspect ratios without distorting cacheKey or bounds
        val mainCrop = CourseBackgroundCropParams(scale = 1.2f, offsetX = 0.1f, offsetY = -0.1f, aspectRatio = 0.56f, rotationDeg = 5f)
        val widgetCrop = CourseBackgroundCropParams(scale = 1.5f, offsetX = -0.3f, offsetY = 0.2f, aspectRatio = 4.2f, rotationDeg = -8f)
        assertNotEquals(mainCrop.cacheKey, widgetCrop.cacheKey)
        assertEquals(4.2f, widgetCrop.normalized().aspectRatio, 1e-4f)

        // 3. Streamlined widget course line 2: NO "已结束" text and NO leading dot decoration
        val endedMeta = ScheduleWidgetProvider.formatCourseMetaLine(
            status = WidgetCourseVisualStatus.ENDED,
            formattedStartTime = "08:00",
            location = "教一 201"
        )
        assertEquals("08:00 · 教一 201", endedMeta)
        assertFalse("Ended courses must never display 已结束", endedMeta.contains("已结束"))
        assertFalse(endedMeta.startsWith("·"))
        assertFalse(endedMeta.startsWith("•"))

        val upcomingLaterMeta = ScheduleWidgetProvider.formatCourseMetaLine(
            status = WidgetCourseVisualStatus.UPCOMING_LATER,
            formattedStartTime = "· 14:00",
            location = "• 实验楼 302"
        )
        assertEquals("14:00 · 实验楼 302", upcomingLaterMeta)
        assertFalse(upcomingLaterMeta.startsWith("·"))

        assertEquals(
            "进行中 · 10:00 · 教二 105",
            ScheduleWidgetProvider.formatCourseMetaLine(WidgetCourseVisualStatus.ONGOING, "10:00", "教二 105")
        )
        assertEquals(
            "即将开始 · 14:00 · 教三 202",
            ScheduleWidgetProvider.formatCourseMetaLine(WidgetCourseVisualStatus.UPCOMING_NEXT, "14:00", "教三 202")
        )
        assertEquals(
            "教一 201",
            ScheduleWidgetProvider.formatCourseMetaLine(WidgetCourseVisualStatus.ENDED, "", "· 教一 201")
        )
    }

    /**
     * Generates a standards-compliant GIF89a byte stream with 4-color Global Color Table
     * (0=Red, 1=Blue, 2=Green, 3=White) and per-frame Graphic Control Extension delays.
     */
    private fun buildSyntheticGif89a(
        width: Int,
        height: Int,
        frameColorIndices: IntArray,
        frameDelaysCs: IntArray
    ): ByteArray {
        val out = ByteArrayOutputStream()
        fun writeU16(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }
        // Header + Logical Screen Descriptor
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeU16(width)
        writeU16(height)
        out.write(0x91) // GCT flag=1, colorRes=1, sort=0, size=1 (4 colors)
        out.write(0x00) // bg color index
        out.write(0x00) // aspect ratio
        // Global Color Table: 4 entries * 3 bytes
        out.write(byteArrayOf(
            0xFF.toByte(), 0x00, 0x00, // 0: Red
            0x00, 0x00, 0xFF.toByte(), // 1: Blue
            0x00, 0xFF.toByte(), 0x00, // 2: Green
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte() // 3: White
        ))

        val pixelCount = width * height
        for (f in frameColorIndices.indices) {
            val colorIdx = frameColorIndices[f] and 0x03
            val delayCs = frameDelaysCs.getOrElse(f) { 10 }
            // Graphic Control Extension
            out.write(0x21)
            out.write(0xF9)
            out.write(0x04)
            out.write(0x04) // disposal=1, no transparency
            writeU16(delayCs)
            out.write(0x00)
            out.write(0x00)
            // Image Descriptor
            out.write(0x2C)
            writeU16(0)
            writeU16(0)
            writeU16(width)
            writeU16(height)
            out.write(0x00) // no LCT, not interlaced
            // LZW minimum code size = 2 (Clear=4, EOI=5, 3-bit codes when emitting Clear per pixel)
            out.write(0x02)
            val lzwBytes = ByteArrayOutputStream()
            var bitBuf = 0
            var bitCount = 0
            fun emitCode3(code: Int) {
                bitBuf = bitBuf or ((code and 0x07) shl bitCount)
                bitCount += 3
                while (bitCount >= 8) {
                    lzwBytes.write(bitBuf and 0xFF)
                    bitBuf = bitBuf ushr 8
                    bitCount -= 8
                }
            }
            for (p in 0 until pixelCount) {
                emitCode3(4) // Clear code keeps codeSize locked at 3 bits cleanly
                emitCode3(colorIdx)
            }
            emitCode3(5) // EOI
            if (bitCount > 0) {
                lzwBytes.write(bitBuf and 0xFF)
            }
            val rawLzw = lzwBytes.toByteArray()
            var offset = 0
            while (offset < rawLzw.size) {
                val chunkLen = minOf(255, rawLzw.size - offset)
                out.write(chunkLen)
                out.write(rawLzw, offset, chunkLen)
                offset += chunkLen
            }
            out.write(0x00) // block terminator
        }
        out.write(0x3B) // Trailer
        return out.toByteArray()
    }
}
