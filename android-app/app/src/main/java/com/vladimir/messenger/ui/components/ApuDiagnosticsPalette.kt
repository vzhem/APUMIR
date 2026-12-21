package com.vladimir.messenger.ui.components

// =============================================================================
// APUDIAGNOSTICSPALETTE.KT — дополнение палитры окна «Логи» (2026-12-21)
// =============================================================================
// Индиго действий: кнопки PRIMARY, шапки и метки табов. Значения обязаны
// совпадать с ApuPremium.kt (единая палитра) — за этим следит контракт
// scripts/ci/check-settings-style.py::test_premium_style_is_one_palette_for_the_whole_app.
// Файл вынесен отдельно по правилу check-god-files: новый код — в новый файл
// рядом, а не в god-файл ApuDiagnosticsUi.kt.
// =============================================================================

import androidx.compose.ui.graphics.Color

/** Светлое индиго: верх градиента кнопок и свечение. */
internal val DiagIndigoLight: Color = Color(0xFF5A4CE6)

/** Индиго: основа действий окна. */
internal val DiagIndigo: Color = Color(0xFF4231D8)

/** Тёмное индиго: низ градиента, тени. */
internal val DiagIndigoDeep: Color = Color(0xFF2B1F92)
