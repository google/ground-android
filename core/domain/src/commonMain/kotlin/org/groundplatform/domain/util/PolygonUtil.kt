/*
 * Copyright 2025 Google LLC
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
package org.groundplatform.domain.util

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan
import org.groundplatform.domain.model.geometry.Coordinates
import org.groundplatform.domain.model.geometry.Polygon

/** Earth's mean radius in meters used for spherical calculations. */
private const val EARTH_RADIUS_METERS = 6371009.0
private const val DEG_TO_RAD = PI / 180.0

private fun polarTriangleArea(tan1: Double, lng1: Double, tan2: Double, lng2: Double): Double {
  val deltaLng = lng1 - lng2
  val t = tan1 * tan2
  val num = t * sin(deltaLng)
  val denom = 1.0 + t * cos(deltaLng)
  return if (abs(num) < 1e-15 && abs(denom) < 1e-15) 0.0 else 2.0 * atan2(num, denom)
}

/**
 * Returns the area of a closed path on Earth's surface in square meters, assuming a spherical
 * Earth.
 */
fun calculateSphericalPolygonArea(
  coordinates: List<Coordinates>,
  radius: Double = EARTH_RADIUS_METERS,
): Double {
  val size = coordinates.size
  if (size < 3) return 0.0
  var total = 0.0
  val prev = coordinates[size - 1]
  var prevTanLat = tan((PI / 2.0 - prev.lat * DEG_TO_RAD) / 2.0)
  var prevLng = prev.lng * DEG_TO_RAD
  for (point in coordinates) {
    val tanLat = tan((PI / 2.0 - point.lat * DEG_TO_RAD) / 2.0)
    val lng = point.lng * DEG_TO_RAD
    total += polarTriangleArea(tanLat, lng, prevTanLat, prevLng)
    prevTanLat = tanLat
    prevLng = lng
  }
  return abs(total * (radius * radius))
}

/**
 * Checks if a polygon is self-intersecting.
 *
 * @param vertices Polygon vertices
 * @return true if self-intersecting
 */
fun isSelfIntersecting(vertices: List<Coordinates>): Boolean {
  if (vertices.size < 4) return false

  val edges = buildEdges(vertices)

  for (i in edges.indices) {
    for (j in i + 2 until edges.size) {
      // Skip if edges are adjacent (including wrap-around for closed polygons)
      val isAdjacent = j == i + 1 || (j == edges.size - 1 && i == 0 && isClosed(vertices))
      if (isAdjacent) continue

      if (segmentsIntersect(edges[i], edges[j])) return true
    }
  }
  return false
}

/** Builds edges from vertices, handling both open and closed polygons. */
private fun buildEdges(vertices: List<Coordinates>): List<Pair<Coordinates, Coordinates>> {
  val closed = isClosed(vertices)
  val points = if (closed) vertices.dropLast(1) else vertices

  return points
    .mapIndexed { i, point ->
      val nextIndex = if (closed) (i + 1) % points.size else i + 1
      if (nextIndex < points.size) point to points[nextIndex] else null
    }
    .filterNotNull()
}

/** Checks if polygon is closed (first == last vertex). */
fun isClosed(coordinates: List<Coordinates>): Boolean =
  coordinates.size >= 4 && coordinates.first() == coordinates.last()

/** Checks if two line segments intersect. */
fun segmentsIntersect(
  seg1: Pair<Coordinates, Coordinates>,
  seg2: Pair<Coordinates, Coordinates>,
): Boolean {
  val (p1, p2) = seg1
  val (q1, q2) = seg2

  val o1 = orientation(p1, p2, q1)
  val o2 = orientation(p1, p2, q2)
  val o3 = orientation(q1, q2, p1)
  val o4 = orientation(q1, q2, p2)

  return (o1 != o2 && o3 != o4) ||
    (o1 == 0 && onSegment(p1, p2, q1)) ||
    (o2 == 0 && onSegment(p1, p2, q2)) ||
    (o3 == 0 && onSegment(q1, q2, p1)) ||
    (o4 == 0 && onSegment(q1, q2, p2))
}

/**
 * Determines orientation of ordered triplet (a, b, c).
 *
 * @return 1 if clockwise, -1 if counter-clockwise, 0 if collinear
 */
private fun orientation(a: Coordinates, b: Coordinates, c: Coordinates): Int {
  val value = (b.lat - a.lat) * (c.lng - b.lng) - (b.lng - a.lng) * (c.lat - b.lat)
  return when {
    value > 0 -> 1
    value < 0 -> -1
    else -> 0
  }
}

/** Checks if the last vertex of [path], or the edge leading to it, overlaps [polygon]. */
fun isLastVertexOverlapping(path: List<Coordinates>, polygon: Polygon): Boolean {
  val last = path.lastOrNull() ?: return false
  val previous = path.getOrNull(path.lastIndex - 1)
  val closed = isClosed(path)
  // A closing vertex repeats the first one, which has already been checked.
  return (!closed && isInsidePolygon(last, polygon)) ||
    (previous != null && crossesBoundary(previous to last, polygon)) ||
    // Without crossing edges, the ring encloses the polygon only if it holds all its vertices.
    (closed && polygon.shell.coordinates.all { isInsideRing(it, path) })
}

private fun crossesBoundary(edge: Pair<Coordinates, Coordinates>, polygon: Polygon): Boolean =
  (listOf(polygon.shell) + polygon.holes).any { ring ->
    ring.coordinates.zipWithNext().any { segmentsIntersect(edge, it) }
  }

fun isInsidePolygon(point: Coordinates, polygon: Polygon): Boolean =
  isInsideRing(point, polygon.shell.coordinates) &&
    polygon.holes.none { isInsideRing(point, it.coordinates) }

/** Ray casting with the even-odd rule. */
private fun isInsideRing(point: Coordinates, ring: List<Coordinates>): Boolean {
  var inside = false
  var j = ring.lastIndex
  for (i in ring.indices) {
    val a = ring[i]
    val b = ring[j]
    val spansPointLat = a.lat > point.lat != b.lat > point.lat
    if (
      spansPointLat && point.lng < (b.lng - a.lng) * (point.lat - a.lat) / (b.lat - a.lat) + a.lng
    ) {
      inside = !inside
    }
    j = i
  }
  return inside
}

/** Checks if point c lies on line segment ab. */
private fun onSegment(a: Coordinates, b: Coordinates, c: Coordinates): Boolean =
  c.lat in minOf(a.lat, b.lat)..maxOf(a.lat, b.lat) &&
    c.lng in minOf(a.lng, b.lng)..maxOf(a.lng, b.lng)
