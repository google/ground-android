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
package org.groundplatform.ui.components.qrcode

import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import ground_android.core.ui.generated.resources.Res
import ground_android.core.ui.generated.resources.qr_code_content_too_large
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.groundplatform.ui.theme.sizes
import org.jetbrains.compose.resources.stringResource

@VisibleForTesting const val TEST_TAG_GROUND_QR_CODE = "TEST_TAG_GROUND_QR_CODE"

@Composable
fun GroundQrCode(
  modifier: Modifier = Modifier,
  title: String,
  content: String,
  contentDescription: String,
  centerLogoPainter: Painter?,
  footer: String,
) {
  val fitsLogo = remember(content) { fitsLogoCapacity(content) }
  val showLogo = centerLogoPainter != null && fitsLogo

  // Null while encoding. Encoding fails when the content exceeds the QR code capacity, e.g. the
  // GeoJSON of an area with many vertices or properties.
  val qrBitmap by
    produceState<Result<ImageBitmap>?>(initialValue = null, key1 = content, key2 = showLogo) {
      value =
        withContext(Dispatchers.Default) {
          try {
            Result.success(encodeQrBitmap(content = content, useHighEcc = showLogo))
          } catch (e: Exception) {
            Result.failure(e)
          }
        }
    }

  Column(
    modifier = modifier.fillMaxWidth().testTag(TEST_TAG_GROUND_QR_CODE),
    horizontalAlignment = Alignment.CenterHorizontally,
  ) {
    Text(
      text = title,
      style = MaterialTheme.typography.titleMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (qrBitmap?.isFailure == true) {
      QrCodeUnavailable()
    } else {
      QrCodeImage(
        qrBitmap = qrBitmap?.getOrNull(),
        contentDescription = contentDescription,
        centerLogoPainter = centerLogoPainter.takeIf { showLogo },
      )
      Text(
        text = footer,
        style = MaterialTheme.typography.bodySmall,
        fontWeight = FontWeight.Normal,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
      )
    }
  }
}

@Composable
private fun QrCodeImage(
  qrBitmap: ImageBitmap?,
  contentDescription: String,
  centerLogoPainter: Painter?,
) {
  Box(modifier = Modifier.aspectRatio(1f).sizeIn(minWidth = 142.dp, minHeight = 142.dp)) {
    qrBitmap?.let {
      Image(
        modifier = Modifier.align(Alignment.Center).fillMaxSize(),
        bitmap = it,
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
      )
      centerLogoPainter?.let { logo ->
        Image(
          painter = logo,
          contentDescription = null,
          modifier = Modifier.align(Alignment.Center).fillMaxSize(LOGO_SIZE_FRACTION),
        )
      }
    }
      ?: run {
        CircularProgressIndicator(
          modifier =
            Modifier.size(MaterialTheme.sizes.progressIndicatorSize).align(Alignment.Center),
          color = MaterialTheme.colorScheme.primary,
          strokeWidth = MaterialTheme.sizes.progressIndicatorStrokeWidth,
        )
      }
  }
}

@Composable
private fun QrCodeUnavailable() {
  Text(
    modifier = Modifier.padding(vertical = 16.dp),
    text = stringResource(Res.string.qr_code_content_too_large),
    style = MaterialTheme.typography.bodyMedium,
    textAlign = TextAlign.Center,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
  )
}

@Preview
@Composable
private fun GroundQrCodePreview() {
  MaterialTheme {
    Surface {
      GroundQrCode(
        modifier = Modifier.padding(16.dp).size(400.dp),
        title = "Test QR code",
        content = "https://www.google.com",
        contentDescription = "Google",
        footer = "Scan this QR",
        centerLogoPainter = null,
      )
    }
  }
}
