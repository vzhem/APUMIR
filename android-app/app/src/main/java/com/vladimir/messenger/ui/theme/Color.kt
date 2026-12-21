package com.vladimir.messenger.ui.theme

// =============================================================================
// COLOR.KT — Цветовая палитра приложения
// =============================================================================
// Используем Material Design 3 цветовую систему.
// Два варианта: Light и Dark тема.
//
// Принцип именования Material3:
//   Primary       — основной акцентный цвет (кнопки, FAB)
//   Secondary     — вторичный акцент (чипы, второстепенные элементы)
//   Tertiary      — третичный акцент (редко используется)
//   Surface       — фон карточек, диалогов
//   Background    — фон экранов
//   On[Color]     — цвет текста/иконок НА данном фоне
//   [Color]Container — контейнер (менее насыщенный вариант)
// =============================================================================

import androidx.compose.ui.graphics.Color

// =============================================================================
// БАЗОВЫЕ ЦВЕТА (не зависят от темы)
// =============================================================================

// Основной синий — P2P ощущение, технологичность
val Blue10  = Color(0xFF140F4D)
val Blue20  = Color(0xFF221A84)
val Blue30  = Color(0xFF2B1F92)
val Blue40  = Color(0xFF4231D8)  // Primary Light
val Blue80  = Color(0xFF5A4CE6)  // Primary Dark
val Blue90  = Color(0xFFC8C2F8)
val Blue95  = Color(0xFFE9E6FC)

// Акцентный зелёный — онлайн статус, успешные операции
val Green10 = Color(0xFF04230F)
val Green20 = Color(0xFF0C3A20)
val Green30 = Color(0xFF125C33)
val Green40 = Color(0xFF17875A)  // Secondary Light
val Green80 = Color(0xFF5FD98B)  // Secondary Dark
val Green90 = Color(0xFFA2EFC1)

// Фиолетовый — каналы, групповые чаты (Фаза 2)
val Purple10 = Color(0xFF171048)
val Purple40 = Color(0xFF5B45E8)
val Purple80 = Color(0xFFBDB3FA)

// Нейтральные
val Neutral10  = Color(0xFF1A1C1E)
val Neutral20  = Color(0xFF2F3033)
val Neutral30  = Color(0xFF46474A)
val Neutral40  = Color(0xFF5E5E62)
val Neutral80  = Color(0xFFC7C6CA)
val Neutral90  = Color(0xFFE3E2E6)
val Neutral95  = Color(0xFFF1F0F4)
val Neutral99  = Color(0xFFFDFBFF)
val Neutral100 = Color(0xFFFFFFFF)

// Нейтрально-вариантные (с лёгким оттенком)
val NeutralVariant10 = Color(0xFF191C22)
val NeutralVariant20 = Color(0xFF2D3038)
val NeutralVariant30 = Color(0xFF44474F)
val NeutralVariant40 = Color(0xFF5C5E67)
val NeutralVariant80 = Color(0xFFC4C6D0)
val NeutralVariant90 = Color(0xFFE1E2EC)

// Ошибка
val Error10 = Color(0xFF450907)
val Error40 = Color(0xFFC6352F)
val Error80 = Color(0xFFFFB3A8)
val Error90 = Color(0xFFFFE0D9)

// =============================================================================
// СПЕЦИФИЧНЫЕ ЦВЕТА МЕССЕНДЖЕРА
// =============================================================================

// Фирменное золото APU (тот же оттенок, что в постах и премиальных элементах).
val ApuBrandGold = Color(0xFFF9C22E)
val ApuBrandGoldInk = Color(0xFF241703)

// Пузыри сообщений
val MessageBubbleOwn      = ApuBrandGold      // Мои сообщения — фирменное золото
val MessageBubbleOther    = Color(0xFFF0F0F0)   // Чужие сообщения (серый)
val MessageBubbleOwnDark  = ApuBrandGold      // Мои сообщения (тёмная тема)
val MessageBubbleOtherDark= Color(0xFF2D2D2D)   // Чужие сообщения (тёмная тема)

// Статус соединения
val StatusOnline      = Color(0xFF34C77E)  // Онлайн
val StatusOffline     = Color(0xFF9B98AC)  // Оффлайн
val StatusConnecting  = Color(0xFFF9C22E)  // Подключение
val StatusDegraded    = Color(0xFFF5892C)  // Деградированное соединение (через ретранслятор)