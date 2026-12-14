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

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.groundplatform.domain.model.geometry.Coordinates
import org.groundplatform.domain.model.geometry.LinearRing
import org.groundplatform.domain.model.geometry.Polygon

class PolygonUtilTest {

  @Test
  fun `segments intersect at a point`() {
    assertTrue(segmentsIntersect(P1 to P2, Q1 to Q2))
  }

  @Test
  fun `collinear but non-overlapping segments`() {
    assertFalse(segmentsIntersect(P1 to COLLINEAR1, Q2 to COLLINEAR2))
  }

  @Test
  fun `completely separate segments`() {
    assertFalse(segmentsIntersect(P1 to SEPARATE1, SEPARATE2 to Q2))
  }

  @Test
  fun `segments touching at an endpoint`() {
    assertTrue(segmentsIntersect(P1 to TOUCHING, TOUCHING to P2))
  }

  @Test
  fun `parallel but non-overlapping segments`() {
    assertFalse(
      segmentsIntersect(PARALLEL1 to PARALLEL2, Coordinates(5.0, 2.0) to Coordinates(7.0, 2.0))
    )
  }

  @Test
  fun `collinear and overlapping segments`() {
    assertTrue(segmentsIntersect(P1 to COLLINEAR2, COLLINEAR1 to P2))
  }

  @Test
  fun `non intersecting polygon`() {
    assertFalse(isSelfIntersecting(NON_INTERSECTING))
  }

  @Test
  fun `self intersecting polygon`() {
    assertTrue(isSelfIntersecting(listOf(P1, P2, Q1, Q2)))
  }

  @Test
  fun `triangle does not self intersect`() {
    assertFalse(isSelfIntersecting(TRIANGLE))
  }

  @Test
  fun `empty list`() {
    assertFalse(isSelfIntersecting(emptyList()))
  }

  @Test
  fun `single point`() {
    assertFalse(isSelfIntersecting(SINGLE_POINT))
  }

  @Test
  fun `three points`() {
    assertFalse(isSelfIntersecting(THREE_POINTS))
  }

  @Test
  fun `four points forming an x`() {
    assertTrue(isSelfIntersecting(FOUR_POINTS_X))
  }

  @Test
  fun `closed non-intersecting polygon does not self intersect`() {
    val closedSquare = NON_INTERSECTING + NON_INTERSECTING.first() // close the ring
    assertFalse(isSelfIntersecting(closedSquare))
  }

  @Test
  fun `adjacent edges sharing a vertex are not treated as intersection`() {
    val square =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(1.0, 0.0),
        Coordinates(1.0, 1.0),
        Coordinates(0.0, 1.0),
        Coordinates(0.0, 0.0), // closed
      )
    assertFalse(isSelfIntersecting(square))
  }

  @Test
  fun `open polyline that crosses itself is detected`() {
    val openCross = listOf(P1, P2, Q1, Q2)
    assertTrue(isSelfIntersecting(openCross))
  }

  @Test
  fun calculateSphericalPolygonArea_smallSquare() {
    val coordinates =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(0.0, 0.00001),
        Coordinates(0.00001, 0.00001),
        Coordinates(0.00001, 0.0),
        Coordinates(0.0, 0.0),
      )

    val area = calculateSphericalPolygonArea(coordinates)
    assertEquals(1.24, area, 0.01)
  }

  @Test
  fun `isClosed returns true for closed polygon`() {
    val closedPolygon =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(1.0, 0.0),
        Coordinates(1.0, 1.0),
        Coordinates(0.0, 1.0),
        Coordinates(0.0, 0.0), // Same as first
      )
    assertTrue(isClosed(closedPolygon))
  }

  @Test
  fun `isClosed returns false for open polygon`() {
    val openPolygon =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(1.0, 0.0),
        Coordinates(1.0, 1.0),
        Coordinates(0.0, 1.0),
      )
    assertFalse(isClosed(openPolygon))
  }

  @Test
  fun `isClosed returns false for polygons with less than 4 points`() {
    assertFalse(isClosed(THREE_POINTS))
    assertFalse(isClosed(SINGLE_POINT))
    assertFalse(isClosed(emptyList()))
  }

  @Test
  fun calculateSphericalPolygonArea_lessThanThreeCoordinates_returnsZero() {
    assertEquals(0.0, calculateSphericalPolygonArea(emptyList()))
    assertEquals(0.0, calculateSphericalPolygonArea(listOf(Coordinates(0.0, 0.0))))
    assertEquals(
      0.0,
      calculateSphericalPolygonArea(listOf(Coordinates(0.0, 0.0), Coordinates(1.0, 1.0))),
    )
  }

  @Test
  fun calculateSphericalPolygonArea_unitSphereOctantTriangle() {
    val octantVertices =
      listOf(
        Coordinates(lat = 0.0, lng = 0.0),
        Coordinates(lat = 0.0, lng = 90.0),
        Coordinates(lat = 90.0, lng = 0.0),
      )

    val areaUnitSphere = calculateSphericalPolygonArea(octantVertices, radius = 1.0)
    assertEquals(kotlin.math.PI / 2.0, areaUnitSphere, 1e-9)

    val areaRadiusTwo = calculateSphericalPolygonArea(octantVertices, radius = 2.0)
    assertEquals(2.0 * kotlin.math.PI, areaRadiusTwo, 1e-9)
  }

  @Test
  fun calculateSphericalPolygonArea_orientationInvariance() {
    val ccw =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(0.0, 90.0),
        Coordinates(90.0, 0.0),
      )
    val cw =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(90.0, 0.0),
        Coordinates(0.0, 90.0),
      )

    val areaCcw = calculateSphericalPolygonArea(ccw, radius = 1.0)
    val areaCw = calculateSphericalPolygonArea(cw, radius = 1.0)
    assertEquals(areaCcw, areaCw, 1e-9)
  }

  @Test
  fun calculateSphericalPolygonArea_openAndClosedLoopsProduceSameArea() {
    val open =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(0.0, 1.0),
        Coordinates(1.0, 1.0),
        Coordinates(1.0, 0.0),
      )
    val closed = open + open.first()

    val openArea = calculateSphericalPolygonArea(open)
    val closedArea = calculateSphericalPolygonArea(closed)
    assertEquals(closedArea, openArea, 1e-6)
  }

  @Test
  fun calculateSphericalPolygonArea_collinearPoints_returnsZero() {
    val collinear =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(0.0, 10.0),
        Coordinates(0.0, 20.0),
      )
    assertEquals(0.0, calculateSphericalPolygonArea(collinear), 1e-9)
  }

  @Test
  fun calculateSphericalPolygonArea_antiMeridianCrossing() {
    val polygon =
      listOf(
        Coordinates(0.0, 179.0),
        Coordinates(0.0, -179.0),
        Coordinates(10.0, -179.0),
        Coordinates(10.0, 179.0),
      )
    val area = calculateSphericalPolygonArea(polygon)
    assertTrue(area > 0.0)
  }

  @Test
  fun calculateSphericalPolygonArea_southernAndWesternHemispheres() {
    val polygon =
      listOf(
        Coordinates(-20.0, -50.0),
        Coordinates(-20.0, -40.0),
        Coordinates(-10.0, -40.0),
        Coordinates(-10.0, -50.0),
      )
    val area = calculateSphericalPolygonArea(polygon)
    assertTrue(area > 0.0)
  }

  @Test
  fun `isInsidePolygon is true for a point inside the shell`() {
    assertTrue(isInsidePolygon(Coordinates(5.0, 5.0), SQUARE))
  }

  @Test
  fun `isInsidePolygon is false for a point outside the shell`() {
    assertFalse(isInsidePolygon(Coordinates(15.0, 5.0), SQUARE))
  }

  @Test
  fun `isInsidePolygon is false for a point inside a hole`() {
    assertFalse(isInsidePolygon(Coordinates(5.0, 5.0), SQUARE_WITH_HOLE))
  }

  @Test
  fun `isLastVertexOverlapping is false for an empty path`() {
    assertFalse(isLastVertexOverlapping(emptyList(), SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping is true when the first vertex is inside the polygon`() {
    assertTrue(isLastVertexOverlapping(listOf(Coordinates(5.0, 5.0)), SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping is false when the first vertex is outside the polygon`() {
    assertFalse(isLastVertexOverlapping(listOf(Coordinates(15.0, 5.0)), SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping is true when the new vertex is inside the polygon`() {
    val path = listOf(Coordinates(15.0, 15.0), Coordinates(20.0, 20.0), Coordinates(5.0, 5.0))

    assertTrue(isLastVertexOverlapping(path, SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping is true when the new edge crosses the polygon`() {
    val path = listOf(Coordinates(-5.0, 5.0), Coordinates(15.0, 5.0))

    assertTrue(isLastVertexOverlapping(path, SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping is true when the new edge touches the polygon`() {
    val path = listOf(Coordinates(-5.0, 10.0), Coordinates(0.0, 10.0))

    assertTrue(isLastVertexOverlapping(path, SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping is false when the new edge stays outside the polygon`() {
    val path = listOf(Coordinates(15.0, 0.0), Coordinates(15.0, 10.0))

    assertFalse(isLastVertexOverlapping(path, SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping ignores overlaps by earlier edges`() {
    val path = listOf(Coordinates(-5.0, 5.0), Coordinates(15.0, 5.0), Coordinates(15.0, 20.0))

    assertFalse(isLastVertexOverlapping(path, SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping is true when drawing from a hole into the polygon`() {
    val path = listOf(Coordinates(5.0, 5.0), Coordinates(5.0, 8.0))

    assertTrue(isLastVertexOverlapping(path, SQUARE_WITH_HOLE))
  }

  @Test
  fun `isLastVertexOverlapping is true when closing the path encloses the polygon`() {
    val path =
      listOf(
        Coordinates(-5.0, -5.0),
        Coordinates(-5.0, 15.0),
        Coordinates(15.0, 15.0),
        Coordinates(15.0, -5.0),
        Coordinates(-5.0, -5.0),
      )

    assertTrue(isLastVertexOverlapping(path, SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping is false when closing the path away from the polygon`() {
    val path =
      listOf(
        Coordinates(20.0, 20.0),
        Coordinates(20.0, 30.0),
        Coordinates(30.0, 30.0),
        Coordinates(30.0, 20.0),
        Coordinates(20.0, 20.0),
      )

    assertFalse(isLastVertexOverlapping(path, SQUARE))
  }

  @Test
  fun `isLastVertexOverlapping does not report the closing vertex again`() {
    val path =
      listOf(
        Coordinates(5.0, 5.0),
        Coordinates(5.0, 15.0),
        Coordinates(8.0, 15.0),
        Coordinates(8.0, 5.0),
        Coordinates(5.0, 5.0),
      )

    assertFalse(isLastVertexOverlapping(path, SQUARE))
  }

  companion object {
    val P1 = Coordinates(1.0, 1.0)
    val P2 = Coordinates(4.0, 4.0)
    val Q1 = Coordinates(1.0, 4.0)
    val Q2 = Coordinates(4.0, 1.0)
    val COLLINEAR1 = Coordinates(3.0, 3.0)
    val COLLINEAR2 = Coordinates(6.0, 6.0)
    val TOUCHING = Coordinates(3.0, 3.0)
    val PARALLEL1 = Coordinates(1.0, 2.0)
    val PARALLEL2 = Coordinates(4.0, 2.0)
    val SEPARATE1 = Coordinates(2.0, 2.0)
    val SEPARATE2 = Coordinates(3.0, 3.0)
    val NON_INTERSECTING =
      listOf(
        Coordinates(0.0, 0.0),
        Coordinates(4.0, 0.0),
        Coordinates(4.0, 4.0),
        Coordinates(0.0, 4.0),
      )
    val TRIANGLE = listOf(Coordinates(0.0, 0.0), Coordinates(4.0, 0.0), Coordinates(2.0, 3.0))
    val SINGLE_POINT = listOf(Coordinates(1.0, 1.0))
    val THREE_POINTS = listOf(Coordinates(0.0, 0.0), Coordinates(4.0, 4.0), Coordinates(8.0, 0.0))
    val FOUR_POINTS_X = listOf(P1, P2, Q1, Q2, P1) // Closing the polygon
    val SQUARE =
      Polygon(
        LinearRing(
          listOf(
            Coordinates(0.0, 0.0),
            Coordinates(0.0, 10.0),
            Coordinates(10.0, 10.0),
            Coordinates(10.0, 0.0),
            Coordinates(0.0, 0.0),
          )
        )
      )
    val SQUARE_WITH_HOLE =
      SQUARE.copy(
        holes =
          listOf(
            LinearRing(
              listOf(
                Coordinates(4.0, 4.0),
                Coordinates(4.0, 6.0),
                Coordinates(6.0, 6.0),
                Coordinates(6.0, 4.0),
                Coordinates(4.0, 4.0),
              )
            )
          )
      )
  }
}
