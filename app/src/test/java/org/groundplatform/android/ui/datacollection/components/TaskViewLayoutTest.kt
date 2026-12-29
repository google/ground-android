/*
 * Copyright 2026 Google LLC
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
package org.groundplatform.android.ui.datacollection.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.Text
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TaskViewLayoutTest {

  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun footerIsPlacedAboveBottomWindowInset() {
    composeTestRule.setContent {
      TaskViewLayout(
        footerWindowInsets = WindowInsets(0, 0, 0, 100.dp),
        footer = { Text("Footer") },
        content = { Text("Content") },
      )
    }

    val rootHeight = composeTestRule.onRoot().fetchSemanticsNode().size.height
    val footerBounds =
      composeTestRule
        .onNodeWithText("Footer")
        .fetchSemanticsNode()
        .layoutInfo
        .coordinates
        .boundsInRoot()

    val bottomInsetPx = with(composeTestRule.density) { 100.dp.toPx() }
    assertThat(footerBounds.bottom).isEqualTo(rootHeight - bottomInsetPx)
  }
}
