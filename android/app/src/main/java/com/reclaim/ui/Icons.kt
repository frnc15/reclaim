package com.reclaim.ui

import androidx.compose.material.icons.Icons as M
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * The handful of glyphs this screen needs, named by what they mean here rather than by their Material
 * file name. Only exists because "usage access" and "the wall" should not be re-decided per call site.
 */
internal object Icons {
    val Refresh: ImageVector = M.Filled.Refresh
    val DataUsage: ImageVector = M.Filled.DataUsage
    val Visibility: ImageVector = M.Filled.Visibility
    val Accessibility: ImageVector = M.Filled.AccessibilityNew
    val Battery: ImageVector = M.Filled.BatterySaver
    val Check: ImageVector = M.Filled.CheckCircle
    val Shield: ImageVector = M.Filled.Shield
    val Lock: ImageVector = M.Filled.Lock
    val Clock: ImageVector = M.Filled.Schedule
    val Bolt: ImageVector = M.Filled.Bolt
    val Notifications: ImageVector = M.Filled.Notifications
    val Warning: ImageVector = M.Filled.ErrorOutline
    val Globe: ImageVector = M.Filled.Public
    val Info: ImageVector = M.Filled.Info
    val Back: ImageVector = M.AutoMirrored.Filled.ArrowBack
}
