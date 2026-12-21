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
package org.groundplatform.android.ui.home.mapcontainer.jobs

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import ground_android.core.ui.generated.resources.Res
import ground_android.core.ui.generated.resources.qr_code_content_too_large
import ground_android.core.ui.generated.resources.scan_this_qr_to_download_geojson
import ground_android.core.ui.generated.resources.share
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.groundplatform.android.R
import org.groundplatform.android.getString
import org.groundplatform.domain.model.locationofinterest.LoiReport
import org.groundplatform.testing.FakeDataGenerator
import org.groundplatform.ui.components.loireport.LoiReportAction
import org.groundplatform.ui.components.loireport.TEST_TAG_PDF_ITEM
import org.groundplatform.ui.components.qrcode.TEST_TAG_GROUND_QR_CODE
import org.groundplatform.ui.theme.AppTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ShareLocationModalTest {
  @get:Rule val composeTestRule = createComposeRule()

  @Test
  fun `Modal is displayed correctly and shows the QR code with the LOI geometry`() {
    composeTestRule.setContent {
      AppTheme {
        ShareLocationModal(loiReport = LOI_REPORT, onDismiss = {}, onLoiReportAction = {})
      }
    }
    composeTestRule.onNodeWithText(getString(R.string.share_location)).assertIsDisplayed()
    composeTestRule.onNodeWithText(LOI_NAME).assertIsDisplayed()
    composeTestRule.onNodeWithTag(TEST_TAG_GROUND_QR_CODE).assertIsDisplayed()
    composeTestRule
      .onNodeWithText(getString(Res.string.scan_this_qr_to_download_geojson))
      .performScrollTo()
      .assertIsDisplayed()
    composeTestRule.onNodeWithText(getString(R.string.close)).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `Shows a message instead of the QR code when the geometry is too large to encode`() {
    composeTestRule.setContent {
      AppTheme {
        ShareLocationModal(loiReport = LARGE_LOI_REPORT, onDismiss = {}, onLoiReportAction = {})
      }
    }

    val message = getString(Res.string.qr_code_content_too_large)
    // The QR code is encoded off the main thread, which the test rule doesn't wait for.
    composeTestRule.waitUntil {
      composeTestRule.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty()
    }
    composeTestRule.onNodeWithText(message).performScrollTo().assertIsDisplayed()
    composeTestRule
      .onNodeWithText(getString(Res.string.scan_this_qr_to_download_geojson))
      .assertDoesNotExist()
  }

  @Test
  fun `Shows the PDF item when submissions is not null`() {
    composeTestRule.setContent {
      AppTheme {
        ShareLocationModal(
          loiReport = LOI_REPORT.copy(submissionDetails = FakeDataGenerator.newSubmissionDetails()),
          onDismiss = {},
          onLoiReportAction = {},
        )
      }
    }

    composeTestRule.onNodeWithTag(TEST_TAG_PDF_ITEM).performScrollTo().assertIsDisplayed()
  }

  @Test
  fun `Does not show the PDF item when submissions is null`() {
    composeTestRule.setContent {
      AppTheme {
        ShareLocationModal(
          loiReport = LOI_REPORT.copy(submissionDetails = null),
          onDismiss = {},
          onLoiReportAction = {},
        )
      }
    }

    composeTestRule.onNodeWithTag(TEST_TAG_PDF_ITEM).assertDoesNotExist()
  }

  @Test
  fun `Clicking the PDF item triggers OnPdfItemClicked`() {
    var action: LoiReportAction? = null
    val details = FakeDataGenerator.newSubmissionDetails()

    composeTestRule.setContent {
      AppTheme {
        ShareLocationModal(
          loiReport = LOI_REPORT.copy(submissionDetails = details),
          onDismiss = {},
          onLoiReportAction = { action = it },
        )
      }
    }

    composeTestRule.onNodeWithTag(TEST_TAG_PDF_ITEM).performScrollTo()
    composeTestRule.onNodeWithText(details.surveyName).performClick()

    composeTestRule.runOnIdle {
      assertEquals(LoiReportAction.OnPdfItemClicked(details.submissions.first()), action)
    }
  }

  @Test
  fun `Clicking the share button triggers OnShareClicked`() {
    var action: LoiReportAction? = null
    val details = FakeDataGenerator.newSubmissionDetails()

    composeTestRule.setContent {
      AppTheme {
        ShareLocationModal(
          loiReport = LOI_REPORT.copy(submissionDetails = details),
          onDismiss = {},
          onLoiReportAction = { action = it },
        )
      }
    }

    composeTestRule.onNodeWithText(getString(Res.string.share)).performScrollTo().performClick()

    composeTestRule.runOnIdle {
      assertEquals(LoiReportAction.OnShareClicked(details.submissions.first()), action)
    }
  }

  @Test
  fun `onDismiss callback is triggered when close button is clicked`() {
    var dismissed = false

    composeTestRule.setContent {
      ShareLocationModal(
        loiReport = LOI_REPORT,
        onDismiss = { dismissed = true },
        onLoiReportAction = {},
      )
    }

    composeTestRule.onNodeWithText(getString(R.string.close)).performScrollTo().performClick()

    composeTestRule.runOnIdle { assertTrue(dismissed) }
  }

  private companion object {
    const val LOI_NAME = "Test Loi"
    val LOI_REPORT =
      LoiReport(
        loiName = LOI_NAME,
        geoJson =
          JsonObject(
            mapOf(
              "type" to JsonPrimitive("Feature"),
              "properties" to JsonObject(mapOf("name" to JsonPrimitive(LOI_NAME))),
              "geometry" to
                JsonObject(
                  mapOf(
                    "type" to JsonPrimitive("Point"),
                    "coordinates" to JsonArray(listOf(JsonPrimitive(20.0), JsonPrimitive(20.0))),
                  )
                ),
            )
          ),
        submissionDetails = null,
      )

    /** A line with enough vertices that its GeoJSON exceeds the capacity of a QR code. */
    val LARGE_LOI_REPORT =
      LOI_REPORT.copy(
        geoJson =
          JsonObject(
            mapOf(
              "type" to JsonPrimitive("Feature"),
              "properties" to JsonObject(mapOf("name" to JsonPrimitive(LOI_NAME))),
              "geometry" to
                JsonObject(
                  mapOf(
                    "type" to JsonPrimitive("LineString"),
                    "coordinates" to
                      JsonArray(
                        List(200) {
                          JsonArray(
                            listOf(JsonPrimitive(-122.123456 + it), JsonPrimitive(37.123456))
                          )
                        }
                      ),
                  )
                ),
            )
          )
      )
  }
}
