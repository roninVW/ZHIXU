# 液态玻璃（Liquid Glass）UI 框架技术调研与架构说明

## 1. Backdrop 官方教程完整阅读清单（10/10 已阅读）

1. ✅ [Get started](https://kyant.gitbook.io/backdrop)
2. ✅ [Glass Bottom Bar](https://kyant.gitbook.io/backdrop/tutorials/glass-bottom-bar)
3. ✅ [Interactive Glass Bottom Bar](https://kyant.gitbook.io/backdrop/tutorials/interactive-glass-bottom-bar)
4. ✅ [Glass Bottom Sheet](https://kyant.gitbook.io/backdrop/tutorials/glass-bottom-sheet)
5. ✅ [Glass Slider](https://kyant.gitbook.io/backdrop/tutorials/glass-slider)
6. ✅ [Smoother rounded corners](https://kyant.gitbook.io/backdrop/tutorials/smoother-rounded-corners)
7. ✅ [Progressive blur](https://kyant.gitbook.io/backdrop/tutorials/progressive-blur)
8. ✅ [Backdrops](https://kyant.gitbook.io/backdrop/api/backdrops)
9. ✅ [Backdrop effects](https://kyant.gitbook.io/backdrop/api/backdrop-effects)
10. ✅ [FAQ](https://kyant.gitbook.io/backdrop/faq)

## 2. 核心依赖与真实渲染方案

- 真实液态玻璃引擎：`io.github.kyant0:backdrop:2.0.2`
- G2 连续圆角几何：`io.github.kyant0:shapes:1.2.1`
- 效果链顺序：`colorFilter / vibrancy()` -> `blur()` -> `lens(refractionHeight, refractionAmount, depthEffect, chromaticAberration)`
- 交互防错位：全部按压/拖拽形变放入 `drawBackdrop(..., layerBlock = { ... })`
- 玻璃叠玻璃：采用双层 Backdrop（`ambientBackdrop` 供页面内卡片采样，`rootBackdrop` 供顶部渐进模糊、悬浮 Dock 与子菜单采样）+ `exportedBackdrop` 导出，彻底避免 RenderThread 循环采样崩溃。

## 3. 模块化目录结构 (`app/src/main/kotlin/com/liquidglass/app/`)

- `core/`：`AppState.kt`、`UISensor.kt`、`ProgressConverter.kt`
- `ui/theme/`：`Color.kt`、`Theme.kt`、`GlassTokens.kt`
- `glass/`：`DampedDragAnimation.kt`、`DragGestureInspector.kt`、`InteractiveHighlight.kt`、`LiquidGlassSurface.kt`、`LiquidButton.kt`、`LiquidToggle.kt`、`LiquidSlider.kt`、`LiquidMorphMenu.kt`
- `ui/components/`：`AmbientCanvas.kt`、`TopProgressiveBlur.kt`、`GlassCards.kt`
- `navigation/`：`AppDestination.kt`、`LiquidGlassDock.kt`、`LiquidGlassScaffold.kt`
- `feature/schedule/`：`ScheduleScreen.kt`
- `feature/homework/`：`HomeworkScreen.kt`
- `feature/files/`：`FilesScreen.kt`
- `feature/settings/`：`SettingsScreen.kt`
