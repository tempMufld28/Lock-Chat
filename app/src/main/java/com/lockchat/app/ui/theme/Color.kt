package com.lockchat.app.ui.theme

import androidx.compose.ui.graphics.Color

// ─────────────────────────────────────────────────
// Lock-Chat — Paleta de colores  (modo terminal)
// ─────────────────────────────────────────────────

val Black         = Color(0xFF000000)
val Green400      = Color(0xFF00FF41)
val Green900      = Color(0xFF003B0F)
val Green600      = Color(0xFF00CC33)
val Green200      = Color(0xFF80FF90)
val Gray900       = Color(0xFF0D0D0D)
val Gray800       = Color(0xFF1A1A1A)
val Gray500       = Color(0xFF4D4D4D)
val Gray300       = Color(0xFF9E9E9E)
val White         = Color(0xFFFFFFFF)
val Red500        = Color(0xFFFF3333)
val Red900        = Color(0xFF3B0000)
val Yellow400     = Color(0xFFFFD700)
val Yellow900     = Color(0xFF3B2D00)
val Cyan400       = Color(0xFF00E5FF)
val Cyan700       = Color(0xFF007B8A)

data class LockChatColors(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val primary: Color,
    val primaryDim: Color,
    val onPrimary: Color,
    val onBackground: Color,
    val onSurface: Color,
    val onSurfaceVariant: Color,
    val error: Color,
    val warning: Color,
    val warningContainer: Color,
    val online: Color,
    val outline: Color,
    val lora: Color,
    val queued: Color
)

val LockChatDarkColors = LockChatColors(
    background        = Black,
    surface           = Gray900,
    surfaceVariant    = Gray800,
    primary           = Green400,
    primaryDim        = Green600,
    onPrimary         = Black,
    onBackground      = White,
    onSurface         = White,
    onSurfaceVariant  = Gray300,
    error             = Red500,
    warning           = Yellow400,
    warningContainer  = Yellow900,
    online            = Green400,
    outline           = Gray500,
    lora              = Cyan400,
    queued            = Yellow400
)

val LockChatLightColors = LockChatColors(
    background        = White,
    surface           = Color(0xFFF5F5F5),
    surfaceVariant    = Color(0xFFE5E5E5),
    primary           = Green600,
    primaryDim        = Green900,
    onPrimary         = White,
    onBackground      = Black,
    onSurface         = Black,
    onSurfaceVariant  = Color(0xFF333333),
    error             = Red500,
    warning           = Color(0xFFB8860B),
    warningContainer  = Color(0xFFFFF9C4),
    online            = Green600,
    outline           = Color(0xFF7F7F7F),
    lora              = Cyan700,
    queued            = Color(0xFFB8860B)
)
