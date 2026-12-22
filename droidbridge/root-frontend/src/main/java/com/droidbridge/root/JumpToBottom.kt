/*
 * Copyright 2020 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

// Borrowed from Jetchat (android/compose-samples, Apache-2.0, main branch,
// Jetchat/app/src/main/java/com/example/compose/jetchat/conversation/JumpToBottom.kt):
// updateTransition + animateDp slide-in/out structure kept, package changed
// to com.droidbridge.root. Adapted to this app (not a verbatim copy):
// - Jetchat's ExtendedFloatingActionButton + backdropMagnifier blur lens
//   replaced by the v5.1-accepted Muse design: 40dp round button with the
//   downward caret (no text label, no Jetchat blur package dependency,
//   no R.string.jumpBottom resource in this project).
// - v6.3: previously an opaque M3 surface so the button stayed readable over
//   messages in light and dark alike.
// - v7.1.2 step3: glass pill via museCardFillAlpha + 1dp highlight border,
//   consistent with the public Muse glass layer (MuseCard/MuseServicePill).
// - Jetchat's `enabled` semantics kept: true = user scrolled away from the
//   latest message (reverseLayout: firstVisibleItemIndex > threshold).

package com.droidbridge.root

import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.droidbridge.ui.R

private enum class Visibility {
    VISIBLE,
    GONE,
}

/**
 * Shows a button that lets the user scroll to the bottom.
 */
@Composable
fun JumpToBottom(enabled: Boolean, onClicked: () -> Unit, modifier: Modifier = Modifier) {
    // Show Jump to Bottom button
    val transition = updateTransition(
        if (enabled) Visibility.VISIBLE else Visibility.GONE,
        label = "JumpToBottom visibility animation",
    )
    val bottomOffset by transition.animateDp(label = "JumpToBottom offset animation") {
        if (it == Visibility.GONE) {
            (-32).dp
        } else {
            32.dp
        }
    }

    if (bottomOffset > 0.dp) {
        val palette = LocalMuseAppearance.current.palette
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .offset { IntOffset(x = 0, y = -bottomOffset.roundToPx()) }
                .size(40.dp)
                .shadow(4.dp, CircleShape, clip = false)
                .clip(CircleShape)
                // v7.1.2 step3：回到底部按钮改玻璃胶囊（museCardFillAlpha 公共口径
                // + 1dp 高光描边），不再用 M3 surfaceContainerHigh 实底。
                .background(
                    palette.card.copy(
                        alpha = museCardFillAlpha(palette.dark, palette.cardAlpha, 0.6f, palette.glass),
                    ),
                    CircleShape,
                )
                .border(1.dp, palette.outline, CircleShape)
                .clickable { onClicked() },
        ) {
            Icon(
                painterResource(R.drawable.ic_arrow_downward),
                contentDescription = "回到底部",
                tint = palette.accent,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
