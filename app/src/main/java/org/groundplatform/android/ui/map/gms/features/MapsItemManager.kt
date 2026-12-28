/*
 * Copyright 2024 Google LLC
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

package org.groundplatform.android.ui.map.gms.features

import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.Polygon as MapsPolygon
import com.google.android.gms.maps.model.Polyline
import com.google.maps.android.PolyUtil.containsLocation
import org.groundplatform.android.ui.map.Feature
import org.groundplatform.domain.model.geometry.LineString
import org.groundplatform.domain.model.geometry.MultiPolygon
import org.groundplatform.domain.model.geometry.Point
import org.groundplatform.domain.model.geometry.Polygon
import timber.log.Timber

/** Manages [Feature]s displayed on the map as Maps SDK items (marker, polyline, etc). */
class MapsItemManager(
  private val map: GoogleMap,
  private val pointRenderer: PointRenderer,
  private val polygonRenderer: PolygonRenderer,
  private val lineStringRenderer: LineStringRenderer,
) {
  private val itemsByTag = mutableMapOf<Feature.Tag, List<Any>>()

  /**
   * Adds one or more items to the map representing the specified [Feature], replacing and existing
   * items associated with same tag are replaced.
   */
  fun put(feature: Feature, visible: Boolean) =
    with(feature) {
      val replacedItems = itemsByTag[tag]
      // Add item to map and index.
      itemsByTag[tag] =
        when (geometry) {
          is Point -> listOf(pointRenderer.add(map, tag, geometry, style, selected, visible))
          is Polygon -> listOf(polygonRenderer.add(map, tag, geometry, style, selected, visible))
          is MultiPolygon ->
            geometry.polygons.map { polygonRenderer.add(map, tag, it, style, selected, visible) }
          is LineString ->
            listOf(
              lineStringRenderer.add(map, tag, geometry, style, selected, visible, tooltipText)
            )
          else -> error("Render ${geometry.javaClass} geometry not supported")
        }
      // Only remove replaced items once the new ones are on the map, to keep flicker to a minimum.
      replacedItems?.let(::removeFromMap)
    }

  /** Returns whether map items are currently allocated for the specified feature's tag. */
  fun contains(tag: Feature.Tag): Boolean = itemsByTag.containsKey(tag)

  /** Removes map items associated with the specified feature's tag. */
  fun remove(tag: Feature.Tag) {
    itemsByTag.remove(tag)?.let(::removeFromMap)
  }

  private fun removeFromMap(items: List<Any>) = items.forEach {
    when (it) {
      is Marker -> it.remove()
      is Polyline -> it.remove()
      is MapsPolygon -> it.remove()
      else -> error("${it.javaClass.simpleName} map item not supported")
    }
  }

  /**
   * Updates an already-rendered feature with new geometry and style. Logs an error and returns
   * false if the item can't be updated.
   */
  fun update(feature: Feature): Boolean =
    with(feature) {
      val items = itemsByTag[tag] ?: return false
      items.all { item ->
        if (item is Polyline) {
          lineStringRenderer.update(map, item, geometry as LineString, tooltipText)
          true
        } else {
          Timber.e("Unsupported map feature: ${item::class.java}")
          false
        }
      }
    }

  /**
   * Shows or hides the items associated with the specified tag. Does nothing if there are no items
   * with that tag present.
   */
  fun setVisible(tag: Feature.Tag, visible: Boolean) =
    itemsByTag[tag]?.forEach {
      when (it) {
        is Marker -> it.isVisible = visible
        is Polyline -> it.isVisible = visible
        is MapsPolygon -> it.isVisible = visible
        else -> error("${it.javaClass.simpleName} map item not supported")
      }
    }

  /**
   * Returns the feature tags associated with of polygon map items which overlap with the specified
   * coordinates.
   */
  fun getIntersectingPolygonTags(latLng: LatLng): Set<Feature.Tag> {
    val flattenedItems = itemsByTag.values.flatten()
    val polygons = flattenedItems.filterIsInstance<MapsPolygon>()
    return polygons
      .filter { containsLocation(latLng, it.points, false) }
      .filter { it.holes.none { hole -> containsLocation(latLng, hole, false) } }
      .map { it.tag as Feature.Tag }
      .toSet()
  }
}
