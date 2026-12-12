package com.zhixu.app

import androidx.compose.ui.graphics.Color
import com.zhixu.app.data.schedule.CourseSubjectClassifier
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
import com.zhixu.app.feature.schedule.components.buildWeekSwitchBackgroundTransitionEvent
import com.zhixu.app.feature.schedule.components.shouldTriggerWeekSwitchBackgroundBlur
import com.zhixu.app.feature.schedule.model.CalendarDayInfo
import com.zhixu.app.feature.schedule.model.CourseIdentityMatcher
import com.zhixu.app.feature.schedule.model.CourseItem
import com.zhixu.app.feature.schedule.model.CourseSource
import com.zhixu.app.feature.schedule.model.DayCourseOccurrence
import com.zhixu.app.feature.schedule.model.TrackedWeekCourseSlot
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetProvider
import com.zhixu.app.feature.schedule.widget.ScheduleWidgetSettings
import com.zhixu.app.feature.schedule.widget.WidgetCourseVisualStatus
import com.zhixu.app.feature.schedule.widget.WidgetTextScrimMode
import com.zhixu.app.navigation.PageMotionController
import org.json.JSONObject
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
    fun edgeBlurEngine_supportsRepeatAndMirrorTilingWithOrthogonalProgressiveBlur() {
        // 1. Normal-order repeat index: 1234 -> ...1234-1234-1234...
        assertEquals(3, CourseBackgroundEdgeBlurEngine.repeatIndex(-1, 4))
        assertEquals(2, CourseBackgroundEdgeBlurEngine.repeatIndex(-2, 4))
        assertEquals(1, CourseBackgroundEdgeBlurEngine.repeatIndex(-3, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.repeatIndex(-4, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.repeatIndex(4, 4))
        assertEquals(1, CourseBackgroundEdgeBlurEngine.repeatIndex(5, 4))
        assertEquals(3, CourseBackgroundEdgeBlurEngine.repeatIndex(7, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.repeatIndex(5, 1))

        // 2. Alternating mirror tile index: 1234 -> ...4321-1234-4321... (1:1 with Shader.TileMode.MIRROR)
        assertEquals(0, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(-1, 4))
        assertEquals(1, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(-2, 4))
        assertEquals(2, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(-3, 4))
        assertEquals(3, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(-4, 4))
        assertEquals(3, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(-5, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(0, 4))
        assertEquals(3, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(3, 4))
        assertEquals(3, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(4, 4))
        assertEquals(2, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(5, 4))
        assertEquals(1, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(6, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(7, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(8, 4))
        assertEquals(0, CourseBackgroundEdgeBlurEngine.mirrorTileIndex(-3, 1))

        // 3. Verify crisp REPEAT (1234 -> 1234-1234-1234) and MIRROR (1234 -> 4321-1234-4321) horizontally & vertically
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
        val exactRepeat = CourseBackgroundEdgeBlurEngine.buildStitchedExtensionPixels(
            sourcePixels = patternPixels,
            sourceWidth = pw,
            sourceHeight = ph,
            fillMode = CourseBackgroundFillMode.REPEAT,
            padRatio = 1.0f
        )
        assertEquals(CourseBackgroundFillMode.REPEAT, exactRepeat.fillMode)
        assertFalse(exactRepeat.progressiveBlur)
        val midRow = exactRepeat.padPx + 1
        // REPEAT: reading left-to-right ...1,2,3,4 | 1,2,3,4 | 1,2,3,4...
        assertEquals("REPEAT: pixel immediately left of 1 must be 4", c4, exactRepeat.pixelsArgb[midRow * exactRepeat.width + exactRepeat.padPx - 1])
        assertEquals(c3, exactRepeat.pixelsArgb[midRow * exactRepeat.width + exactRepeat.padPx - 2])
        assertEquals(c2, exactRepeat.pixelsArgb[midRow * exactRepeat.width + exactRepeat.padPx - 3])
        assertEquals(c1, exactRepeat.pixelsArgb[midRow * exactRepeat.width + exactRepeat.padPx - 4])
        assertEquals("REPEAT: pixel immediately right of 4 must be 1", c1, exactRepeat.pixelsArgb[midRow * exactRepeat.width + exactRepeat.padPx + pw])
        assertEquals(c2, exactRepeat.pixelsArgb[midRow * exactRepeat.width + exactRepeat.padPx + pw + 1])
        assertEquals(c3, exactRepeat.pixelsArgb[midRow * exactRepeat.width + exactRepeat.padPx + pw + 2])
        assertEquals(c4, exactRepeat.pixelsArgb[midRow * exactRepeat.width + exactRepeat.padPx + pw + 3])

        val exactMirror = CourseBackgroundEdgeBlurEngine.buildStitchedExtensionPixels(
            sourcePixels = patternPixels,
            sourceWidth = pw,
            sourceHeight = ph,
            fillMode = CourseBackgroundFillMode.MIRROR,
            padRatio = 1.0f
        )
        assertEquals(CourseBackgroundFillMode.MIRROR, exactMirror.fillMode)
        assertFalse(exactMirror.progressiveBlur)
        val mirrorMidRow = exactMirror.padPx + 1
        // MIRROR: reading left-to-right ...4,3,2,1 | 1,2,3,4 | 4,3,2,1...
        assertEquals("MIRROR: pixel immediately left of 1 must be 1", c1, exactMirror.pixelsArgb[mirrorMidRow * exactMirror.width + exactMirror.padPx - 1])
        assertEquals(c2, exactMirror.pixelsArgb[mirrorMidRow * exactMirror.width + exactMirror.padPx - 2])
        assertEquals(c3, exactMirror.pixelsArgb[mirrorMidRow * exactMirror.width + exactMirror.padPx - 3])
        assertEquals(c4, exactMirror.pixelsArgb[mirrorMidRow * exactMirror.width + exactMirror.padPx - 4])
        assertEquals("MIRROR: pixel immediately right of 4 must be 4", c4, exactMirror.pixelsArgb[mirrorMidRow * exactMirror.width + exactMirror.padPx + pw])
        assertEquals(c3, exactMirror.pixelsArgb[mirrorMidRow * exactMirror.width + exactMirror.padPx + pw + 1])
        assertEquals(c2, exactMirror.pixelsArgb[mirrorMidRow * exactMirror.width + exactMirror.padPx + pw + 2])
        assertEquals(c1, exactMirror.pixelsArgb[mirrorMidRow * exactMirror.width + exactMirror.padPx + pw + 3])

        // Verify vertical REPEAT vs MIRROR
        val vPattern = IntArray(pw * ph) { idx -> rowPattern[idx / pw] }
        val vRepeat = CourseBackgroundEdgeBlurEngine.buildStitchedExtensionPixels(
            sourcePixels = vPattern,
            sourceWidth = pw,
            sourceHeight = ph,
            fillMode = CourseBackgroundFillMode.REPEAT,
            padRatio = 1.0f
        )
        val col = vRepeat.padPx + 1
        assertEquals("REPEAT: pixel immediately above row 0 must be row 3", c4, vRepeat.pixelsArgb[(vRepeat.padPx - 1) * vRepeat.width + col])
        assertEquals("REPEAT: pixel immediately below row 3 must be row 0", c1, vRepeat.pixelsArgb[(vRepeat.padPx + ph) * vRepeat.width + col])

        val vMirror = CourseBackgroundEdgeBlurEngine.buildStitchedExtensionPixels(
            sourcePixels = vPattern,
            sourceWidth = pw,
            sourceHeight = ph,
            fillMode = CourseBackgroundFillMode.MIRROR,
            padRatio = 1.0f
        )
        val mCol = vMirror.padPx + 1
        assertEquals("MIRROR: pixel immediately above row 0 must be row 0", c1, vMirror.pixelsArgb[(vMirror.padPx - 1) * vMirror.width + mCol])
        assertEquals("MIRROR: pixel immediately below row 3 must be row 3", c4, vMirror.pixelsArgb[(vMirror.padPx + ph) * vMirror.width + mCol])

        // 4. Verify progressive blur switch layers cleanly over BOTH REPEAT and MIRROR bases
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
        val progRepeat = CourseBackgroundEdgeBlurEngine.buildProgressiveBlurPixels(
            sourcePixels = twoTone,
            sourceWidth = w,
            sourceHeight = h,
            fillMode = CourseBackgroundFillMode.REPEAT,
            padRatio = 0.80f
        )
        for (px in progRepeat.pixelsArgb) {
            assertEquals("Extended backdrop pixel must be opaque", 0xFF, (px ushr 24) and 0xFF)
        }
        val midY = progRepeat.padPx + h / 2
        // REPEAT [Red|Blue] -> [Red|Blue][Red|Blue][Red|Blue]: Blue sits left of Red, Red sits right of Blue
        val repeatLeftAdj = progRepeat.pixelsArgb[midY * progRepeat.width + progRepeat.padPx - 2]
        val repeatRightAdj = progRepeat.pixelsArgb[midY * progRepeat.width + progRepeat.padPx + w + 1]
        assertTrue(
            "REPEAT progressive blur places right-half Blue immediately left of left-half Red",
            (repeatLeftAdj and 0xFF) > ((repeatLeftAdj ushr 16) and 0xFF) + 40
        )
        assertTrue(
            "REPEAT progressive blur places left-half Red immediately right of right-half Blue",
            ((repeatRightAdj ushr 16) and 0xFF) > (repeatRightAdj and 0xFF) + 40
        )

        val progMirror = CourseBackgroundEdgeBlurEngine.buildProgressiveBlurPixels(
            sourcePixels = twoTone,
            sourceWidth = w,
            sourceHeight = h,
            fillMode = CourseBackgroundFillMode.MIRROR,
            padRatio = 0.80f
        )
        assertEquals(CourseBackgroundFillMode.MIRROR, progMirror.fillMode)
        assertTrue(progMirror.progressiveBlur)
        val mMidY = progMirror.padPx + h / 2
        // MIRROR [Red|Blue] -> [Blue|Red][Red|Blue][Blue|Red]: Red sits left of Red, Blue sits right of Blue
        val mirrorLeftAdj = progMirror.pixelsArgb[mMidY * progMirror.width + progMirror.padPx - 2]
        val mirrorRightAdj = progMirror.pixelsArgb[mMidY * progMirror.width + progMirror.padPx + w + 1]
        assertTrue(
            "MIRROR progressive blur places mirrored Red immediately left of left-half Red",
            ((mirrorLeftAdj ushr 16) and 0xFF) > (mirrorLeftAdj and 0xFF) + 40
        )
        assertTrue(
            "MIRROR progressive blur places mirrored Blue immediately right of right-half Blue",
            (mirrorRightAdj and 0xFF) > ((mirrorRightAdj ushr 16) and 0xFF) + 40
        )

        // 5. Verify progressive outward blur intensifies smoothly from crisp near-edge -> softer far-edge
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
            fillMode = CourseBackgroundFillMode.MIRROR,
            padRatio = 0.80f,
            gradientSpanScale = 0.78f
        )
        assertEquals(CourseBackgroundFillMode.MIRROR, progBlur.fillMode)
        assertTrue(progBlur.progressiveBlur)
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

        // 6. Verify dynamic span buckets adapt to overflow and all 4 (fillMode x progressiveBlur) combos have unique cacheKeys
        val smallRotGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(1000, 1000, 400f, 400f, 10f, 1f, 0f, 0f)
        val largeZoomOutGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(1000, 1000, 400f, 400f, 0f, 0.35f, 0f, 0f)
        val (smallBucket, _) = CourseBackgroundEdgeBlurEngine.computeDynamicSpanBucket(smallRotGeom, 400f, 400f)
        val (largeBucket, _) = CourseBackgroundEdgeBlurEngine.computeDynamicSpanBucket(largeZoomOutGeom, 400f, 400f)
        assertTrue("Larger zoom-out overflow selects wider gradient blur bucket", largeBucket > smallBucket)

        val keys = setOf(
            CourseBackgroundCropParams(scale = 0.6f, fillMode = CourseBackgroundFillMode.REPEAT, progressiveBlur = true).cacheKey,
            CourseBackgroundCropParams(scale = 0.6f, fillMode = CourseBackgroundFillMode.REPEAT, progressiveBlur = false).cacheKey,
            CourseBackgroundCropParams(scale = 0.6f, fillMode = CourseBackgroundFillMode.MIRROR, progressiveBlur = true).cacheKey,
            CourseBackgroundCropParams(scale = 0.6f, fillMode = CourseBackgroundFillMode.MIRROR, progressiveBlur = false).cacheKey
        )
        assertEquals("All 4 (fillMode x progressiveBlur) combinations must produce distinct cache keys", 4, keys.size)

        // Wire compatibility check: legacy values map cleanly while mirror stays MIRROR
        assertEquals(CourseBackgroundFillMode.MIRROR, CourseBackgroundFillMode.fromWire("mirror"))
        assertEquals(CourseBackgroundFillMode.REPEAT, CourseBackgroundFillMode.fromWire("repeat"))
        assertEquals(CourseBackgroundFillMode.REPEAT, CourseBackgroundFillMode.fromWire("gradient_blur"))
        assertEquals(CourseBackgroundFillMode.REPEAT, CourseBackgroundFillMode.fromWire("image_stitch"))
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

    @Test
    fun widgetAspectLockProgressiveBlurScrimAndWeekendHiding_workAccurately() {
        // 1. Strict crop-aspect lock prevents stretching across wide & narrow widgets
        val (wideRefW, wideRefH) = CourseBackgroundEdgeBlurEngine.computeAspectLockedViewport(600f, 100f, 3.6f)
        assertEquals(360f, wideRefW, 1e-3f)
        assertEquals(100f, wideRefH, 1e-3f)
        val wideGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(1080, 300, wideRefW, wideRefH, 0f, 1f, 0f, 0f)
        assertTrue(
            "Wider widget than crop ratio must trigger out-of-bounds fill instead of stretching",
            CourseBackgroundEdgeBlurEngine.hasOutOfBoundsForViewport(wideGeom, 600f, 100f)
        )

        val (narrowRefW, narrowRefH) = CourseBackgroundEdgeBlurEngine.computeAspectLockedViewport(240f, 100f, 3.6f)
        assertEquals(240f, narrowRefW, 1e-3f)
        assertEquals(240f / 3.6f, narrowRefH, 1e-3f)
        val narrowGeom = CourseBackgroundMath.computeFreeRotatedCropGeometry(1080, 300, narrowRefW, narrowRefH, 0f, 1f, 0f, 0f)
        assertTrue(
            "Narrower widget than crop ratio must trigger out-of-bounds fill instead of squeezing",
            CourseBackgroundEdgeBlurEngine.hasOutOfBoundsForViewport(narrowGeom, 240f, 100f)
        )

        // Orientation-aware effective width picks maxWidth in landscape and minWidth in portrait
        assertEquals(160, ScheduleWidgetProvider.resolveEffectiveWidthDp(160, 290, isLandscape = false))
        assertEquals(290, ScheduleWidgetProvider.resolveEffectiveWidthDp(160, 290, isLandscape = true))

        // 2. Left-to-right progressive Gaussian blur scrim: strong left, monotonically fading to 0% right
        assertEquals(1f, CourseBackgroundEdgeBlurEngine.horizontalProgressiveBlurWeight(0.0f), 1e-4f)
        assertEquals(1f, CourseBackgroundEdgeBlurEngine.horizontalProgressiveBlurWeight(0.20f), 1e-4f)
        assertTrue(CourseBackgroundEdgeBlurEngine.horizontalProgressiveBlurWeight(0.50f) in 0.35f..0.65f)
        assertEquals(0f, CourseBackgroundEdgeBlurEngine.horizontalProgressiveBlurWeight(0.80f), 1e-4f)
        assertEquals(0f, CourseBackgroundEdgeBlurEngine.horizontalProgressiveBlurWeight(1.0f), 1e-4f)

        val w = 160
        val h = 48
        val striped = IntArray(w * h) { idx ->
            val y = idx / w
            if ((y / 2) % 2 == 0) 0xFF1E88E5.toInt() else 0xFFFFEB3B.toInt()
        }
        val blurScrimmed = CourseBackgroundEdgeBlurEngine.applyHorizontalProgressiveBlurPixels(
            pixels = striped,
            width = w,
            height = h,
            meanLuminance = 0.52f,
            isHighVariance = true
        )
        // Right side (x >= 80%) must remain 100% crisp & untouched
        for (y in 0 until h) {
            assertEquals(striped[y * w + (w - 4)], blurScrimmed[y * w + (w - 4)])
        }
        fun colContrast(buf: IntArray, col: Int): Float {
            var acc = 0f
            for (y in 2 until h - 2) {
                val a = buf[y * w + col]
                val b = buf[(y + 1) * w + col]
                acc += (abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)) +
                    abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)) +
                    abs((a and 0xFF) - (b and 0xFF))) / 3f
            }
            return acc / (h - 4)
        }
        val leftContrast = colContrast(blurScrimmed, 12)
        val midContrast = colContrast(blurScrimmed, w / 2)
        val rightContrast = colContrast(blurScrimmed, w - 12)
        assertTrue("Left side must be strongly blurred ($leftContrast < $midContrast)", leftContrast < midContrast)
        assertTrue("Mid transition must sit between left & right ($midContrast < $rightContrast)", midContrast < rightContrast)

        // Configurable progressive blur scrim width: clamping + curve scaling + pixel range
        assertEquals(ScheduleWidgetSettings.MIN_PROGRESSIVE_BLUR_WIDTH, ScheduleWidgetSettings.clampProgressiveBlurWidth(0.05f), 1e-4f)
        assertEquals(ScheduleWidgetSettings.MAX_PROGRESSIVE_BLUR_WIDTH, ScheduleWidgetSettings.clampProgressiveBlurWidth(1.50f), 1e-4f)
        assertEquals(ScheduleWidgetSettings.DEFAULT_PROGRESSIVE_BLUR_WIDTH, ScheduleWidgetSettings.clampProgressiveBlurWidth(Float.NaN), 1e-4f)

        assertEquals(0f, CourseBackgroundEdgeBlurEngine.horizontalProgressiveBlurWeight(0.45f, widthFraction = 0.40f), 1e-4f)
        assertTrue(CourseBackgroundEdgeBlurEngine.horizontalProgressiveBlurWeight(0.80f, widthFraction = 1.00f) > 0.05f)
        val narrowScrimmed = CourseBackgroundEdgeBlurEngine.applyHorizontalProgressiveBlurPixels(
            pixels = striped,
            width = w,
            height = h,
            meanLuminance = 0.52f,
            isHighVariance = true,
            widthFraction = 0.40f
        )
        // At 40% width, midpoint (x = 50%) is strictly outside blur range and stays 100% crisp
        for (y in 0 until h) {
            assertEquals(striped[y * w + (w / 2)], narrowScrimmed[y * w + (w / 2)])
        }
        assertTrue("Left side remains blurred under narrow 40% width", colContrast(narrowScrimmed, 8) < colContrast(narrowScrimmed, w / 2))

        // 3. Weekend hiding logic covers all 4 course combinations + disabled mode + day stepping
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6, 7),
            ScheduleWidgetProvider.resolveVisibleDaysOfWeek(false, saturdayHasCourses = false, sundayHasCourses = false)
        )
        val monToFri = ScheduleWidgetProvider.resolveVisibleDaysOfWeek(true, saturdayHasCourses = false, sundayHasCourses = false)
        assertEquals(listOf(1, 2, 3, 4, 5), monToFri)
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6),
            ScheduleWidgetProvider.resolveVisibleDaysOfWeek(true, saturdayHasCourses = true, sundayHasCourses = false)
        )
        assertEquals(
            listOf(1, 2, 3, 4, 5, 7),
            ScheduleWidgetProvider.resolveVisibleDaysOfWeek(true, saturdayHasCourses = false, sundayHasCourses = true)
        )
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6, 7),
            ScheduleWidgetProvider.resolveVisibleDaysOfWeek(true, saturdayHasCourses = true, sundayHasCourses = true)
        )

        // Hidden weekend selection snaps cleanly to last visible weekday; stepping wraps within visible days
        assertEquals(5, ScheduleWidgetProvider.resolveEffectiveSelectedDay(6, monToFri))
        assertEquals(5, ScheduleWidgetProvider.resolveEffectiveSelectedDay(7, monToFri))
        assertEquals(1, ScheduleWidgetProvider.stepVisibleDay(5, monToFri, +1))
        assertEquals(5, ScheduleWidgetProvider.stepVisibleDay(1, monToFri, -1))

        // Fingerprint invalidates on EITHER weekend visibility change OR text scrim mode switch
        val mon = sampleCourse(id = "c1", dayOfWeek = 1, remoteId = "L1", remoteCourseId = "C1")
        val monInstKey = CourseBackgroundIdentity.instanceKey(mon)
        val occ = ResolvedCourseOccurrence(
            instanceKey = monInstKey,
            course = mon,
            day = CalendarDayInfo(2026, 12, 14, 1, true),
            teachingWeek = 5,
            startMinute = 480,
            endMinute = 580,
            startMillis = 1_797_206_400_000L,
            endMillis = 1_797_212_400_000L,
            isAllDay = false,
            colorHex = "#3A82F6",
            sectionLabel = "1-2节",
            contentHash = "h1"
        )
        val fpAlpha7 = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1, targetWeekOffset = 0, targetDay = 1, teachingWeek = 5,
            todayIso = "2026-12-14", selectedDayIso = "2026-12-14",
            occurrences = listOf(occ), statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220, isDark = false, targetPage = 0,
            visibleDays = listOf(1, 2, 3, 4, 5, 6, 7), textScrimMode = WidgetTextScrimMode.GRADIENT_ALPHA
        )
        val fpBlur7 = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1, targetWeekOffset = 0, targetDay = 1, teachingWeek = 5,
            todayIso = "2026-12-14", selectedDayIso = "2026-12-14",
            occurrences = listOf(occ), statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220, isDark = false, targetPage = 0,
            visibleDays = listOf(1, 2, 3, 4, 5, 6, 7), textScrimMode = WidgetTextScrimMode.PROGRESSIVE_BLUR
        )
        val fpAlpha5 = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1, targetWeekOffset = 0, targetDay = 1, teachingWeek = 5,
            todayIso = "2026-12-14", selectedDayIso = "2026-12-14",
            occurrences = listOf(occ), statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220, isDark = false, targetPage = 0,
            visibleDays = monToFri, textScrimMode = WidgetTextScrimMode.GRADIENT_ALPHA
        )
        val fpBlurNarrow = ScheduleWidgetProvider.computeRenderFingerprint(
            appWidgetId = 1, targetWeekOffset = 0, targetDay = 1, teachingWeek = 5,
            todayIso = "2026-12-14", selectedDayIso = "2026-12-14",
            occurrences = listOf(occ), statusMap = mapOf(monInstKey to WidgetCourseVisualStatus.UPCOMING_LATER),
            minHeightDp = 220, isDark = false, targetPage = 0,
            visibleDays = listOf(1, 2, 3, 4, 5, 6, 7),
            textScrimMode = WidgetTextScrimMode.PROGRESSIVE_BLUR,
            progressiveBlurWidth = 0.45f
        )
        assertNotEquals("Switching text scrim mode must invalidate fingerprint", fpAlpha7, fpBlur7)
        assertNotEquals("Changing progressive blur width must invalidate fingerprint", fpBlur7, fpBlurNarrow)
        assertNotEquals("Hiding empty weekend must invalidate fingerprint", fpAlpha7, fpAlpha5)
    }

    @Test
    fun weekSwitchBackgroundTransition_reuses20pxBlurCrossfadeForDefaultToCustomAndSparesUnchanged() {
        val imgA = CourseBlockBackground(
            targetKey = "kA",
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.IMAGE,
            imageFileName = "bg_a.jpg"
        )
        val imgB = CourseBlockBackground(
            targetKey = "kB",
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.IMAGE,
            imageFileName = "bg_b.jpg"
        )
        val solidA = CourseBlockBackground(
            targetKey = "kS",
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.SOLID,
            colorHex = "#E91E63"
        )

        // Pure predicate checks
        assertFalse(shouldTriggerWeekSwitchBackgroundBlur(null, null))
        assertTrue(shouldTriggerWeekSwitchBackgroundBlur(null, imgA))
        assertTrue(shouldTriggerWeekSwitchBackgroundBlur(null, solidA))
        assertTrue(shouldTriggerWeekSwitchBackgroundBlur(imgA, null))
        assertFalse(shouldTriggerWeekSwitchBackgroundBlur(imgA, imgA.copy(targetKey = "otherKey")))
        assertTrue(shouldTriggerWeekSwitchBackgroundBlur(imgA, imgB))

        val mon = CalendarDayInfo(2026, 12, 14, 1, false)
        val tue = CalendarDayInfo(2026, 12, 15, 2, false)
        val wed = CalendarDayInfo(2026, 12, 16, 3, false)
        val thu = CalendarDayInfo(2026, 12, 17, 4, false)

        // Slot 0 (Mon 1-2): Default-bg Physics -> Custom-image Math (different course, same slot)
        val prevPhys = sampleCourse(id = "p1", title = "大学物理", location = "教一 101", dayOfWeek = 1, remoteId = "R_P1")
        val nextMathCustom = sampleCourse(id = "m1", title = "高等数学", location = "教二 202", dayOfWeek = 1, remoteId = "R_M1")

        // Slot 1 (Tue 1-2 -> Wed 3-4): Same course identity moving across weeks, default -> custom solid
        val prevOsDefault = sampleCourse(id = "o1", title = "操作系统", location = "教三 301", dayOfWeek = 2, remoteId = "R_O1")
        val nextOsSolid = sampleCourse(id = "o2", title = "操作系统", location = "教三 301", dayOfWeek = 3, remoteId = "R_O2")

        // Slot 2 (Thu 1-2): Default -> Default different course (MUST keep standard exit/enter, NOT blur-swap)
        val prevEngDefault = sampleCourse(id = "e1", title = "大学英语", location = "外语楼 102", dayOfWeek = 4, remoteId = "R_E1")
        val nextHistDefault = sampleCourse(id = "h1", title = "近代史", location = "人文楼 201", dayOfWeek = 4, remoteId = "R_H1")

        // Slot 3 (Thu 3-4): Same custom background across both weeks (MUST NOT replay blur)
        val staticCustom = sampleCourse(id = "s1", title = "数据结构", location = "信息楼 401", dayOfWeek = 4, remoteId = "R_S1")

        val nextMathKey = CourseBackgroundIdentity.instanceKey(nextMathCustom)
        val nextOsKey = CourseBackgroundIdentity.instanceKey(nextOsSolid)
        val staticCustomKey = CourseBackgroundIdentity.instanceKey(staticCustom)
        val bgMap = mapOf(
            nextMathKey to imgA.copy(targetKey = nextMathKey),
            nextOsKey to solidA.copy(targetKey = nextOsKey),
            staticCustomKey to imgB.copy(targetKey = staticCustomKey)
        )

        val prevSlots = listOf(
            TrackedWeekCourseSlot("s0", DayCourseOccurrence(prevPhys, mon, false, 480, 580), true),
            TrackedWeekCourseSlot("s1", DayCourseOccurrence(prevOsDefault, tue, false, 480, 580), true),
            TrackedWeekCourseSlot("s2", DayCourseOccurrence(prevEngDefault, thu, false, 480, 580), true),
            TrackedWeekCourseSlot("s3", DayCourseOccurrence(staticCustom, thu, false, 600, 700), true)
        )
        val nextOccurrences = listOf(
            DayCourseOccurrence(nextMathCustom, mon, false, 480, 580),
            DayCourseOccurrence(nextOsSolid, wed, false, 600, 700),
            DayCourseOccurrence(nextHistDefault, thu, false, 480, 580),
            DayCourseOccurrence(staticCustom, thu, false, 600, 700)
        )

        var seq = 10
        val reconciled = CourseIdentityMatcher.reconcileWeekSlots(
            previousActiveSlots = prevSlots,
            nextOccurrences = nextOccurrences,
            allocateSlotKey = { "s${seq++}" },
            canReuseSlotOnOverlap = { prevOcc, nextOcc ->
                val prevBg = CourseBackgroundIdentity.resolve(prevOcc.course, bgMap).effectiveConfig
                val nextBg = CourseBackgroundIdentity.resolve(nextOcc.course, bgMap).effectiveConfig
                shouldTriggerWeekSwitchBackgroundBlur(prevBg, nextBg)
            }
        )

        // Slot 0 reused in-place for default -> custom-image replacement
        val mathSlot = reconciled.first { it.occurrence.course.id == "m1" }
        assertEquals("Default -> custom background at same slot must reuse slotKey", "s0", mathSlot.slotKey)
        assertTrue(mathSlot.isVisible)

        // Slot 1 reused for moved same-identity course (default -> custom-solid)
        val osSlot = reconciled.first { it.occurrence.course.id == "o2" }
        assertEquals("s1", osSlot.slotKey)
        assertTrue(osSlot.movedFromPrevious)

        // Slot 2 (default -> default different course) must NOT reuse s2
        val histSlot = reconciled.first { it.occurrence.course.id == "h1" }
        assertNotEquals("Default -> default swap keeps standard enter/exit", "s2", histSlot.slotKey)
        assertFalse(reconciled.first { it.slotKey == "s2" }.isVisible)

        val defaultFillPhys = Color(0xFF2196F3)
        val defaultFillOs = Color(0xFF4CAF50)
        val event = buildWeekSwitchBackgroundTransitionEvent(
            eventId = 7777L,
            previousSlots = prevSlots,
            reconciledSlots = reconciled,
            courseBackgrounds = bgMap,
            resolveDefaultFill = { c ->
                when (c.id) {
                    "p1" -> defaultFillPhys
                    "o1" -> defaultFillOs
                    else -> Color(0xFF607D8B)
                }
            },
            resolveCachedImage = { null }
        )

        assertNotNull(event)
        event!!
        assertEquals("Week switch blur transition must start immediately with zero sheet delay", 0L, event.initialDelayMs)
        assertEquals(setOf(nextMathKey, nextOsKey), event.affectedInstanceKeys)
        assertEquals(defaultFillPhys, event.previousByInstanceKey[nextMathKey]?.solidColor)
        assertEquals(defaultFillOs, event.previousByInstanceKey[nextOsKey]?.solidColor)
        assertFalse("Unchanged custom background must not replay blur", staticCustomKey in event.affectedInstanceKeys)
    }

    @Test
    fun subjectClassificationAndSubjectBackgroundScope_preserveHierarchyAndOverrides() {
        val genericJson = JSONObject("""{"typeName":"课程","courseType":"必修"}""")
        assertNull(CourseSubjectClassifier.extractRemoteSubjectHint(genericJson))
        val explicitJson = JSONObject("""{"subjectName":"计算机科学","typeName":"课程"}""")
        assertEquals("计算机科学", CourseSubjectClassifier.extractRemoteSubjectHint(explicitJson))
        assertEquals(
            "计算机",
            CourseSubjectClassifier.classifyCourse(
                title = "专题研讨",
                explicitRemoteSubject = CourseSubjectClassifier.extractRemoteSubjectHint(explicitJson)
            )
        )

        assertEquals("数学", CourseSubjectClassifier.classifyCourse("高等数学 A"))
        assertEquals("数学", CourseSubjectClassifier.classifyCourse("线性代数"))
        assertEquals("外语", CourseSubjectClassifier.classifyCourse("大学英语视听说"))
        assertEquals("体育", CourseSubjectClassifier.classifyCourse("羽毛球"))
        assertEquals("数学", CourseSubjectClassifier.classifyCourse("专题课", courseNo = "MATH201"))

        val calc = sampleCourse(id = "c1", title = "高等数学", dayOfWeek = 1, remoteId = "L1", remoteCourseId = "C_CALC")
        val linAlg = sampleCourse(id = "c2", title = "线性代数", teacher = "李教授", dayOfWeek = 3, remoteId = "L2", remoteCourseId = "C_LIN")
        val eng = sampleCourse(id = "c3", title = "大学英语", teacher = "王老师", dayOfWeek = 5, remoteId = "L3", remoteCourseId = "C_ENG")

        val mathSubjKey = CourseBackgroundIdentity.subjectKey(calc)
        assertEquals(mathSubjKey, CourseBackgroundIdentity.subjectKey(linAlg))
        assertNotEquals(mathSubjKey, CourseBackgroundIdentity.subjectKey(eng))

        val mathSubjectBg = CourseBlockBackground(
            targetKey = mathSubjKey,
            scope = CourseBackgroundScope.SUBJECT,
            mode = CourseBackgroundMode.IMAGE,
            imageFileName = "math_subj.jpg",
            syncToWidget = true
        )
        val calcInstanceBg = CourseBlockBackground(
            targetKey = CourseBackgroundIdentity.instanceKey(calc),
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.SOLID,
            colorHex = "#1E88E5",
            syncToWidget = true
        )
        val linAlgDefaultTombstone = CourseBlockBackground(
            targetKey = CourseBackgroundIdentity.instanceKey(linAlg),
            scope = CourseBackgroundScope.INSTANCE,
            mode = CourseBackgroundMode.DEFAULT
        )

        val subjOnly = mapOf(mathSubjKey to mathSubjectBg)
        assertEquals(mathSubjectBg, CourseBackgroundIdentity.resolve(calc, subjOnly).effectiveConfig)
        assertEquals(mathSubjectBg, CourseBackgroundIdentity.resolve(linAlg, subjOnly).effectiveConfig)
        assertNull(CourseBackgroundIdentity.resolve(eng, subjOnly).effectiveConfig)
        assertEquals(mathSubjectBg, CourseBackgroundIdentity.resolveForWidget(linAlg, subjOnly))

        val withInstOverride = mapOf(
            mathSubjKey to mathSubjectBg,
            CourseBackgroundIdentity.instanceKey(calc) to calcInstanceBg
        )
        assertEquals(calcInstanceBg, CourseBackgroundIdentity.resolve(calc, withInstOverride).effectiveConfig)
        assertEquals(mathSubjectBg, CourseBackgroundIdentity.resolve(linAlg, withInstOverride).effectiveConfig)

        val withTombstone = withInstOverride + (CourseBackgroundIdentity.instanceKey(linAlg) to linAlgDefaultTombstone)
        assertNull(CourseBackgroundIdentity.resolve(linAlg, withTombstone).effectiveConfig)
        assertEquals(calcInstanceBg, CourseBackgroundIdentity.resolve(calc, withTombstone).effectiveConfig)

        val overrides = mapOf(CourseBackgroundIdentity.groupKey(eng) to "数学")
        assertEquals("数学", CourseSubjectClassifier.resolveCategory(eng, overrides))
        assertEquals(mathSubjectBg, CourseBackgroundIdentity.resolve(eng, subjOnly, overrides).effectiveConfig)

        val subjEvent = buildBackgroundTransitionEvent(
            eventId = 9001L,
            editedCourse = calc,
            applyScope = CourseBackgroundScope.SUBJECT,
            targetMode = CourseBackgroundMode.SOLID,
            targetSolidHex = "#43A047",
            isNewCroppedImage = false,
            reusedImageFileName = null,
            allCourses = listOf(calc, linAlg, eng),
            previousBackgrounds = emptyMap(),
            resolveDefaultFill = { Color(0xFF3A82F6) }
        )
        assertNotNull(subjEvent)
        assertEquals(
            setOf(CourseBackgroundIdentity.instanceKey(calc), CourseBackgroundIdentity.instanceKey(linAlg)),
            subjEvent!!.affectedInstanceKeys
        )
    }

    @Test
    fun highRefreshRatePolicy_fullResProgressiveBlur_andEndedWidgetDimDesaturate_meetQualityTargets() {
        val modes120 = listOf(
            DisplayRefreshMode(1, 1080, 2400, 60f),
            DisplayRefreshMode(2, 1080, 2400, 120f),
            DisplayRefreshMode(3, 1440, 3200, 120f)
        )
        val picked120 = DisplayRefreshRatePolicy.selectPreferredMode(modes120, 1080, 2400, 60f)
        assertNotNull(picked120)
        assertEquals(2, picked120!!.modeId)
        assertEquals(120f, picked120.refreshRateHz, 0.1f)

        val modes60Only = listOf(DisplayRefreshMode(1, 1080, 2400, 60f))
        assertNull("60Hz-only panel must not force high refresh mode", DisplayRefreshRatePolicy.selectPreferredMode(modes60Only, 1080, 2400, 60f))

        val subOffsets = PageMotionController.computeSubpixelTrackOffsetsPx(pageWidthPx = 1080, trackPosition = 0.37f)
        assertEquals(4, subOffsets.size)
        for (i in 0 until 3) {
            assertEquals(1080f, subOffsets[i + 1] - subOffsets[i], 1e-3f)
        }

        // Temporary cropper extended canvas MUST hold at least 1.5x1.5 of original image dimensions
        // AND stay strictly bounded against OOM / GPU texture overflow even on huge or panoramic photos
        for ((sw, sh) in listOf(600 to 800, 1440 to 1080, 1080 to 1920, 2048 to 2048, 4000 to 3000, 4000 to 400)) {
            val (px, py) = CourseBackgroundEdgeBlurEngine.computeTempCropperPadding(sw, sh)
            val extW = sw + px * 2
            val extH = sh + py * 2
            assertTrue("Temp cropper width ($extW) must be >= 1.5x source ($sw)", extW >= kotlin.math.ceil(sw * 1.5).toInt())
            assertTrue("Temp cropper height ($extH) must be >= 1.5x source ($sh)", extH >= kotlin.math.ceil(sh * 1.5).toInt())

            val plan = CourseBackgroundEdgeBlurEngine.computeSafeTempCropperPlan(sw, sh)
            assertTrue("Safe plan extW (${plan.extW}) must be >= 1.5x workSrcW (${plan.workSrcW})", plan.extW >= kotlin.math.ceil(plan.workSrcW * 1.5).toInt())
            assertTrue("Safe plan extH (${plan.extH}) must be >= 1.5x workSrcH (${plan.workSrcH})", plan.extH >= kotlin.math.ceil(plan.workSrcH * 1.5).toInt())
            assertTrue("Safe plan edge must stay <= 1600px (got ${plan.extW}x${plan.extH})", plan.extW <= 1600 && plan.extH <= 1600)
            assertTrue("Safe plan total pixels must stay <= 2.1M to prevent OOM (got ${plan.extW.toLong() * plan.extH})", plan.extW.toLong() * plan.extH.toLong() <= 2_100_000L)
        }

        val w = 120
        val h = 120
        val geom = CourseBackgroundMath.computeFreeRotatedCropGeometry(
            sourceWidth = 60,
            sourceHeight = 60,
            viewportWidth = w.toFloat(),
            viewportHeight = h.toFloat(),
            rotationDeg = 0f,
            userScale = 0.50f,
            offsetX = 0f,
            offsetY = 0f
        )
        val fullResBase = IntArray(w * h) { idx ->
            val y = idx / w
            if ((y / 2) % 2 == 0) 0xFFE63946.toInt() else 0xFFFFF1E6.toInt()
        }
        val fullResOut = CourseBackgroundEdgeBlurEngine.applyFullResProgressiveBlurPixels(
            baseTiledPixels = fullResBase,
            width = w,
            height = h,
            geom = geom,
            gradientSpanScale = 0.78f
        )
        for (y in 45 until 75) {
            for (x in 45 until 75) {
                assertEquals("Subject interior pixel ($x,$y) must remain untouched full-res", fullResBase[y * w + x], fullResOut[y * w + x])
            }
        }
        fun colEdgeContrast(buf: IntArray, col: Int): Float {
            var acc = 0f
            for (y in 35 until 85) {
                val a = buf[y * w + col]
                val b = buf[(y + 1) * w + col]
                acc += (abs(((a ushr 16) and 0xFF) - ((b ushr 16) and 0xFF)) +
                    abs(((a ushr 8) and 0xFF) - ((b ushr 8) and 0xFF)) +
                    abs((a and 0xFF) - (b and 0xFF))) / 3f
            }
            return acc / 50f
        }
        val insideContrast = colEdgeContrast(fullResOut, 60)
        val nearOutContrast = colEdgeContrast(fullResOut, 28)
        val farOutContrast = colEdgeContrast(fullResOut, 4)
        assertTrue("Full-res interior ($insideContrast) stays crisper than far out-of-bounds ($farOutContrast)", insideContrast > farOutContrast + 25f)
        assertTrue("Near out-of-bounds ($nearOutContrast) stays crisper than far out-of-bounds ($farOutContrast)", nearOutContrast > farOutContrast + 5f)

        val vibrantRed = 0xFFFF3030.toInt()
        val vibrantBlue = 0xFF2080FF.toInt()
        val brightWhite = 0xFFF5F5F5.toInt()
        val darkGray = 0xFF282828.toInt()
        val dimmedPixels = CourseBackgroundEdgeBlurEngine.applyEndedDimDesaturatePixels(
            intArrayOf(vibrantRed, vibrantBlue, brightWhite, darkGray)
        )
        fun chroma(argb: Int): Int {
            val r = (argb ushr 16) and 0xFF
            val g = (argb ushr 8) and 0xFF
            val b = argb and 0xFF
            return maxOf(r, g, b) - minOf(r, g, b)
        }
        assertTrue("Ended red chroma must drop by >=75%", chroma(dimmedPixels[0]) < chroma(vibrantRed) * 0.25)
        assertTrue("Ended blue chroma must drop by >=75%", chroma(dimmedPixels[1]) < chroma(vibrantBlue) * 0.25)
        assertTrue(
            "Ended bright pixel must darken significantly",
            CourseBackgroundMath.relativeLuminance(dimmedPixels[2]) < CourseBackgroundMath.relativeLuminance(brightWhite) * 0.50f
        )
        assertTrue(
            "Texture contrast between bright & dark areas must remain recognizable",
            CourseBackgroundMath.relativeLuminance(dimmedPixels[2]) > CourseBackgroundMath.relativeLuminance(dimmedPixels[3]) + 0.08f
        )

        val endedSolid = CourseBackgroundMath.dimAndDesaturateArgbForEnded(vibrantRed)
        assertTrue(chroma(endedSolid) < chroma(vibrantRed) * 0.25)
        val endedFg = CourseBackgroundMath.endedWidgetForegroundStyle()
        val fgTitleArgb = (0xFF shl 24) or
            ((endedFg.titleColor.red * 255f).toInt() shl 16) or
            ((endedFg.titleColor.green * 255f).toInt() shl 8) or
            (endedFg.titleColor.blue * 255f).toInt()
        val titleContrast = CourseBackgroundMath.contrastRatio(
            CourseBackgroundMath.relativeLuminance(fgTitleArgb),
            CourseBackgroundMath.relativeLuminance(endedSolid)
        )
        assertTrue("Ended custom widget title contrast ($titleContrast) must stay legible >= 4.5:1", titleContrast >= 4.5f)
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
