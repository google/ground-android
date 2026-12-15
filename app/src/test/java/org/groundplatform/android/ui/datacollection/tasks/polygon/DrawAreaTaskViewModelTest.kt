/*
 * Copyright 2021 Google LLC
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
@file:OptIn(ExperimentalCoroutinesApi::class)

package org.groundplatform.android.ui.datacollection.tasks.polygon

import androidx.lifecycle.LiveData
import androidx.lifecycle.asLiveData
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jraska.livedata.TestObserver
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import org.groundplatform.android.BaseHiltTest
import org.groundplatform.android.data.local.LocalValueStore
import org.groundplatform.android.data.local.stores.LocalLocationOfInterestStore
import org.groundplatform.android.data.local.stores.LocalSurveyStore
import org.groundplatform.android.ui.datacollection.components.ButtonAction
import org.groundplatform.android.ui.datacollection.tasks.TaskPositionInterface
import org.groundplatform.android.ui.datacollection.tasks.polygon.PolygonDrawingSession.Companion.DISTANCE_THRESHOLD_DP
import org.groundplatform.android.ui.map.Feature
import org.groundplatform.android.ui.map.NewCameraPositionViaBounds
import org.groundplatform.android.ui.map.NewCameraPositionViaCoordinates
import org.groundplatform.domain.model.geometry.Coordinates
import org.groundplatform.domain.model.geometry.LineString
import org.groundplatform.domain.model.geometry.LinearRing
import org.groundplatform.domain.model.geometry.Polygon
import org.groundplatform.domain.model.job.Job
import org.groundplatform.domain.model.job.Style
import org.groundplatform.domain.model.map.Bounds
import org.groundplatform.domain.model.settings.MeasurementUnits
import org.groundplatform.domain.model.submission.DrawAreaTaskData
import org.groundplatform.domain.model.submission.DrawAreaTaskIncompleteData
import org.groundplatform.domain.model.submission.TaskData
import org.groundplatform.domain.model.task.Task
import org.groundplatform.testing.FakeDataGenerator
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
class DrawAreaTaskViewModelTest : BaseHiltTest() {

  @Inject lateinit var viewModel: DrawAreaTaskViewModel
  @Inject lateinit var localValueStore: LocalValueStore
  @Inject lateinit var localSurveyStore: LocalSurveyStore
  @Inject lateinit var localLoiStore: LocalLocationOfInterestStore

  private lateinit var featureTestObserver: TestObserver<Feature>
  private lateinit var draftAreaObserver: TestObserver<Feature?>
  private lateinit var mergedFeatureFlow: Flow<Feature>
  private lateinit var mergedFeatureLiveData: LiveData<Feature>

  override fun setUp() {
    super.setUp()
    mergedFeatureFlow = viewModel.draftArea.filterNotNull()

    mergedFeatureLiveData = mergedFeatureFlow.asLiveData()
    featureTestObserver = TestObserver.test(mergedFeatureLiveData)
    draftAreaObserver = TestObserver.test(viewModel.draftArea.asLiveData())
  }

  @Test
  fun `Initializes with null task data`() {
    setupViewModel()

    assertGeometry(0)
    assertThat(viewModel.isMarkedComplete()).isFalse()
  }

  @Test
  fun `Initializes with complete polygon`() {
    val polygon =
      Polygon(LinearRing(listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3, COORDINATE_1)))
    setupViewModel(taskData = DrawAreaTaskData(area = polygon))

    assertGeometry(4, isLineString = true)
    assertThat(viewModel.isMarkedComplete()).isTrue()
  }

  @Test
  fun `Initializes with incomplete polygon`() {
    val lineString = LineString(coordinates = listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3))
    setupViewModel(taskData = DrawAreaTaskIncompleteData(lineString))

    assertGeometry(3, isLineString = true)
    assertThat(viewModel.isMarkedComplete()).isFalse()
  }

  @Test
  fun `getDefaultViewPort returns null when nothing has been drawn`() {
    setupViewModel()

    assertThat(viewModel.getDefaultViewPort()).isNull()
  }

  @Test
  fun `getDefaultViewPort centers on the first vertex`() {
    setupViewModel()

    updateLastVertexAndAdd(COORDINATE_1)

    assertThat(viewModel.getDefaultViewPort())
      .isEqualTo(NewCameraPositionViaCoordinates(COORDINATE_1))
  }

  @Test
  fun `getDefaultViewPort centers on a restored draft of a single vertex`() {
    setupViewModel(taskData = DrawAreaTaskIncompleteData(LineString(listOf(COORDINATE_1))))

    assertThat(viewModel.getDefaultViewPort())
      .isEqualTo(NewCameraPositionViaCoordinates(COORDINATE_1))
  }

  @Test
  fun `getDefaultViewPort fits the camera to a draft covering an area`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)

    updateLastVertex(COORDINATE_2)

    assertThat(viewModel.getDefaultViewPort())
      .isEqualTo(
        NewCameraPositionViaBounds(
          Bounds.fromCoordinates(listOf(COORDINATE_1, COORDINATE_2))!!,
          padding = 200,
        )
      )
  }

  @Test
  fun `Removing last vertex on complete polygon`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertexAndAdd(COORDINATE_3)
    updateLastVertex(COORDINATE_4, true)

    viewModel.removeLastVertex()

    assertGeometry(3, isLineString = true)
  }

  @Test
  fun `Removing last vertex on one vertex clears geometry`() {
    setupViewModel()
    updateLastVertex(COORDINATE_1)

    viewModel.removeLastVertex()

    assertGeometry(0)
  }

  @Test
  fun `Removing last vertex on no vertices does nothing`() {
    setupViewModel()

    viewModel.removeLastVertex()

    assertGeometry(0)
  }

  @Test
  fun `Check distance between Vertices`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertexAndAdd(COORDINATE_3)
    updateLastVertex(COORDINATE_4, true)

    assertThat(featureTestObserver.value()?.tooltipText).isEqualTo("3,106,126 m")
  }

  @Test
  fun `Detects when last coordinate is close to starting one for three vertices`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)

    updateLastVertex(COORDINATE_3, true)

    assertGeometry(3, isLineString = true)
  }

  @Test
  fun `Detects when last coordinate is close to starting one for four vertices`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertexAndAdd(COORDINATE_3)

    updateLastVertex(COORDINATE_4, true)

    assertGeometry(4, isLineString = true)
  }

  @Test
  fun `Check distance between Vertices keeping last vertex far from starting point`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertexAndAdd(COORDINATE_3)
    updateLastVertex(COORDINATE_4, false)

    assertThat(featureTestObserver.value()?.tooltipText).isEqualTo("1,497,148 m")
  }

  @Test
  fun `Tooltip is not rendered`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)

    viewModel.removeLastVertex()
    assertThat(featureTestObserver.value()?.tooltipText).isEqualTo(null)
  }

  @Test
  fun `Tooltip is rendered and removed`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)

    viewModel.removeLastVertex()

    assertThat(featureTestObserver.value()?.tooltipText).isEqualTo("1,565,109 m")

    viewModel.removeLastVertex()

    assertThat(featureTestObserver.value()?.tooltipText).isEqualTo(null)
  }

  @Test
  fun `Completes a polygon`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertexAndAdd(COORDINATE_3)
    updateLastVertex(COORDINATE_4, true)

    viewModel.completePolygon()
    assertGeometry(4, isLineString = true)
  }

  @Test
  fun `Cannot complete polygon when polygon is not complete`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertex(COORDINATE_3, false)

    kotlin.test.assertFailsWith<IllegalStateException> { viewModel.completePolygon() }
  }

  @Test
  fun `Completing a polygon populates polygonArea with the correct value in hectares`() {
    setupViewModel()
    localValueStore.selectedLengthUnit = MeasurementUnits.METRIC.name

    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertexAndAdd(COORDINATE_3)
    updateLastVertex(COORDINATE_4, true)

    viewModel.completePolygon()

    with(viewModel.polygonArea.value) {
      assert((this?.split(" ")?.first()?.toDouble() ?: 0.0) > 0.0)
      assertEquals(this?.endsWith("ha"), true)
    }
  }

  @Test
  fun `Completing a polygon populates polygonArea with the correct value in acres`() {
    localValueStore.selectedLengthUnit = MeasurementUnits.IMPERIAL.name
    setupViewModel()

    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertexAndAdd(COORDINATE_3)
    updateLastVertex(COORDINATE_4, true)

    viewModel.completePolygon()

    with(viewModel.polygonArea.value) {
      assert((this?.split(" ")?.first()?.toDouble() ?: 0.0) > 0.0)
      assertEquals(this?.endsWith("ac"), true)
    }
  }

  @Test
  fun `First feature is emitted on draftArea`() = runWithTestDispatcher {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)
    advanceUntilIdle()

    val feature = viewModel.draftArea.value
    assertThat(feature).isNotNull()
    assertThat(feature!!.geometry).isInstanceOf(LineString::class.java)
  }

  @Test
  fun `Tooltip is null for a single vertex`() = runWithTestDispatcher {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    advanceUntilIdle()

    assertThat(viewModel.draftArea.value!!.tooltipText).isNull()
  }

  @Test
  fun `Subsequent vertex move updates draftArea geometry while keeping a stable tag`() =
    runWithTestDispatcher {
      setupViewModel()
      updateLastVertexAndAdd(COORDINATE_1)
      updateLastVertexAndAdd(COORDINATE_2)
      advanceUntilIdle()

      val initialTag = viewModel.draftArea.value!!.tag

      updateLastVertex(Coordinates(15.0, 15.0), isNearFirstVertex = false)
      advanceUntilIdle()

      val updated = viewModel.draftArea.value!!
      assertThat(updated.tag).isEqualTo(initialTag)
      val ls = updated.geometry as LineString
      assertThat(ls.coordinates.last()).isEqualTo(Coordinates(15.0, 15.0))
      assertThat(updated.tooltipText).isNotNull()
    }

  @Test
  fun `draftArea always holds the full current geometry`() = runWithTestDispatcher {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    advanceUntilIdle()
    val firstLine = viewModel.draftArea.value!!.geometry as LineString
    val firstSize = firstLine.coordinates.size

    updateLastVertexAndAdd(COORDINATE_2)
    updateLastVertexAndAdd(COORDINATE_3)
    advanceUntilIdle()

    val secondLine = viewModel.draftArea.value!!.geometry as LineString
    assertThat(secondLine.coordinates.size).isGreaterThan(firstSize)
    assertThat(secondLine.coordinates).contains(COORDINATE_3)
  }

  @Test
  fun `Button states survive subscriber teardown and re-subscription after completion`() =
    runWithTestDispatcher {
      setupViewModel()
      updateLastVertexAndAdd(COORDINATE_1)
      updateLastVertexAndAdd(COORDINATE_2)
      updateLastVertexAndAdd(COORDINATE_3)
      updateLastVertex(COORDINATE_4, isNearFirstVertex = true)
      viewModel.onButtonClick(ButtonAction.COMPLETE)
      advanceUntilIdle()
      assertThat(viewModel.isMarkedComplete()).isTrue()

      // First subscriber
      viewModel.taskActionButtonStates.test {
        assertThat(awaitItem()).isNotEmpty()
        cancelAndIgnoreRemainingEvents()
      }

      // No subscribers for longer than the WhileSubscribed(5_000) timeout
      advanceTimeBy(6.seconds)
      advanceUntilIdle()

      // Recreated fragment re-subscribes.
      val states = viewModel.taskActionButtonStates.first()

      with(requireNotNull(states.find { it.action == ButtonAction.ADD_POINT })) {
        assertFalse(isVisible)
      }
      with(requireNotNull(states.find { it.action == ButtonAction.NEXT })) { assertTrue(isVisible) }
    }

  @Test
  fun `isTooClose is true after committing a vertex until the map is moved`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)

    assertThat(viewModel.sessionState.value.isTooClose).isTrue()
  }

  @Test
  fun `isTooClose is true after adding a vertex if size is greater than 1`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)

    viewModel.addLastVertex()

    assertThat(viewModel.sessionState.value.isTooClose).isTrue()
  }

  @Test
  fun `isTooClose is true when last vertex is close to previous vertex`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)

    updateLastVertex(COORDINATE_3, isNearFirstVertex = false)
    viewModel.updateLastVertexAndMaybeCompletePolygon(COORDINATE_3) { _, _ ->
      DISTANCE_THRESHOLD_DP.toDouble()
    }

    assertThat(viewModel.sessionState.value.isTooClose).isTrue()
  }

  @Test
  fun `isTooClose is false when last vertex is far from previous vertex`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)

    viewModel.updateLastVertexAndMaybeCompletePolygon(COORDINATE_3) { _, _ ->
      DISTANCE_THRESHOLD_DP.toDouble() + 1
    }

    assertThat(viewModel.sessionState.value.isTooClose).isFalse()
  }

  @Test
  fun `Should have the correct action buttons in the proper order`() = runWithTestDispatcher {
    setupViewModel()
    advanceUntilIdle()

    val states = viewModel.taskActionButtonStates.first()

    assertThat(states.map { it.action })
      .containsExactly(
        ButtonAction.PREVIOUS,
        ButtonAction.SKIP,
        ButtonAction.UNDO,
        ButtonAction.REDO,
        ButtonAction.ADD_POINT,
        ButtonAction.COMPLETE,
      )
      .inOrder()
  }

  @Test
  fun `UNDO button is always visible but disabled if there is no data yet`() =
    runWithTestDispatcher {
      setupViewModel()
      advanceUntilIdle()

      val states = viewModel.taskActionButtonStates.first()

      with(requireNotNull(states.find { it.action == ButtonAction.UNDO })) {
        assertTrue(isVisible)
        assertFalse(isEnabled)
      }
    }

  @Test
  fun `UNDO button is visible and enabled if there is data to undo`() = runWithTestDispatcher {
    val polygon =
      Polygon(LinearRing(listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3, COORDINATE_1)))
    setupViewModel(taskData = DrawAreaTaskData(area = polygon))
    advanceUntilIdle()

    val states = viewModel.taskActionButtonStates.first()

    with(requireNotNull(states.find { it.action == ButtonAction.UNDO })) {
      assertTrue(isVisible)
      assertTrue(isEnabled)
    }
  }

  @Test
  fun `REDO button is visible and disabled when there is no data yet`() = runWithTestDispatcher {
    setupViewModel()
    advanceUntilIdle()

    val states = viewModel.taskActionButtonStates.first()

    with(requireNotNull(states.find { it.action == ButtonAction.REDO })) {
      assertTrue(isVisible)
      assertFalse(isEnabled)
    }
  }

  @Test
  fun `REDO button is visible and enabled when there is something to redo`() =
    runWithTestDispatcher {
      val polygon =
        Polygon(LinearRing(listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3, COORDINATE_1)))
      setupViewModel(taskData = DrawAreaTaskData(area = polygon))
      viewModel.removeLastVertex()
      advanceUntilIdle()

      val states = viewModel.taskActionButtonStates.first()

      with(requireNotNull(states.find { it.action == ButtonAction.REDO })) {
        assertTrue(isVisible)
        assertTrue(isEnabled)
      }
    }

  @Test
  fun `REDO button is visible and enabled when there is something to redo even if vertices become empty`() =
    runWithTestDispatcher {
      setupViewModel()
      updateLastVertexAndAdd(COORDINATE_1)
      viewModel.removeLastVertex()
      advanceUntilIdle()

      val states = viewModel.taskActionButtonStates.first()

      with(requireNotNull(states.find { it.action == ButtonAction.REDO })) {
        assertTrue(isVisible)
        assertTrue(isEnabled)
      }
    }

  @Test
  fun `ADD_POINT is disabled right after committing a vertex and before moving the map`() =
    runWithTestDispatcher {
      setupViewModel()
      viewModel.onCameraMoved(COORDINATE_1)

      viewModel.addLastVertex()
      advanceUntilIdle()

      val states = viewModel.taskActionButtonStates.first()
      with(requireNotNull(states.find { it.action == ButtonAction.ADD_POINT })) {
        assertFalse(isEnabled)
      }
    }

  @Test
  fun `ADD_POINT is visible and enabled when polygon is not finished yet`() =
    runWithTestDispatcher {
      setupViewModel()
      advanceUntilIdle()

      val states = viewModel.taskActionButtonStates.first()

      with(requireNotNull(states.find { it.action == ButtonAction.ADD_POINT })) {
        assertTrue(isVisible)
        assertTrue(isEnabled)
      }
    }

  @Test
  fun `COMPLETE is shown instead of ADD_POINT when the polygon is ready to be closed`() =
    runWithTestDispatcher {
      val polygon =
        Polygon(LinearRing(listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3, COORDINATE_1)))
      setupViewModel(taskData = DrawAreaTaskData(area = polygon))
      viewModel.removeLastVertex()
      viewModel.redoLastVertex()
      advanceUntilIdle()

      val states = viewModel.taskActionButtonStates.first()

      with(requireNotNull(states.find { it.action == ButtonAction.COMPLETE })) {
        assertTrue(isVisible)
        assertTrue(isEnabled)
      }
      with(requireNotNull(states.find { it.action == ButtonAction.ADD_POINT })) {
        assertFalse(isVisible)
      }
    }

  @Test
  fun `NEXT is only shown when the polygon is marked complete`() = runWithTestDispatcher {
    val polygon =
      Polygon(LinearRing(listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3, COORDINATE_1)))
    setupViewModel(taskData = DrawAreaTaskData(area = polygon))
    advanceUntilIdle()

    val states = viewModel.taskActionButtonStates.first()

    with(requireNotNull(states.find { it.action == ButtonAction.NEXT })) {
      assertTrue(isVisible)
      assertTrue(isEnabled)
    }
  }

  @Test
  fun `onButtonClick ADD_POINT adds a vertex to the polygon`() = runWithTestDispatcher {
    setupViewModel()
    updateLastVertex(COORDINATE_1)
    advanceUntilIdle()

    viewModel.onButtonClick(ButtonAction.ADD_POINT)
    advanceUntilIdle()

    assertThat(viewModel.draftArea.value).isNotNull()
  }

  @Test
  fun `onButtonClick UNDO removes the last vertex`() = runWithTestDispatcher {
    val polygon =
      Polygon(LinearRing(listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3, COORDINATE_1)))
    setupViewModel(taskData = DrawAreaTaskData(area = polygon))
    advanceUntilIdle()

    viewModel.onButtonClick(ButtonAction.UNDO)
    advanceUntilIdle()

    assertEquals(COORDINATE_3, viewModel.getLastVertex())
  }

  @Test
  fun `onButtonClick REDO restores the last undone vertex`() = runWithTestDispatcher {
    val polygon =
      Polygon(LinearRing(listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3, COORDINATE_1)))
    setupViewModel(taskData = DrawAreaTaskData(area = polygon))
    viewModel.removeLastVertex()
    advanceUntilIdle()

    assertEquals(COORDINATE_3, viewModel.getLastVertex())
    viewModel.onButtonClick(ButtonAction.REDO)
    advanceUntilIdle()

    assertEquals(COORDINATE_1, viewModel.getLastVertex())
  }

  @Test
  fun `redoLastVertex re-adds last vertex`() {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    updateLastVertexAndAdd(COORDINATE_2)

    viewModel.removeLastVertex()
    assertGeometry(2, isLineString = true)

    viewModel.redoLastVertex()
    assertGeometry(3, isLineString = true)
  }

  @Test
  fun `redoLastVertex when redo stack is empty does nothing`() = runWithTestDispatcher {
    setupViewModel()
    updateLastVertexAndAdd(COORDINATE_1)
    advanceUntilIdle()

    val initialGeometry = featureTestObserver.value()?.geometry

    viewModel.redoLastVertex()
    advanceUntilIdle()

    assertThat(featureTestObserver.value()?.geometry).isEqualTo(initialGeometry)
  }

  @Test
  fun `onButtonClick COMPLETE marks the polygon as complete`() = runWithTestDispatcher {
    val polygon =
      Polygon(LinearRing(listOf(COORDINATE_1, COORDINATE_2, COORDINATE_3, COORDINATE_1)))
    setupViewModel(taskData = DrawAreaTaskData(area = polygon))
    viewModel.removeLastVertex()
    viewModel.redoLastVertex()
    advanceUntilIdle()

    viewModel.onButtonClick(ButtonAction.COMPLETE)
    advanceUntilIdle()

    assertThat(viewModel.isMarkedComplete()).isTrue()
  }

  @Test
  fun `ADD_POINT warns instead of adding a vertex inside an existing area`() =
    runWithTestDispatcher {
      addExistingArea()
      setupViewModel(task = ADD_LOI_TASK)
      awaitExistingAreas()
      updateLastVertex(INSIDE_EXISTING_AREA)

      viewModel.onButtonClick(ButtonAction.ADD_POINT)
      advanceUntilIdle()

      assertThat(viewModel.pendingOverlapAction.value).isEqualTo(ButtonAction.ADD_POINT)
      assertThat(viewModel.taskTaskData.value).isNull()
    }

  @Test
  fun `ADD_POINT warns when the new edge crosses an existing area`() = runWithTestDispatcher {
    addExistingArea()
    setupViewModel(task = ADD_LOI_TASK)
    awaitExistingAreas()
    updateLastVertexAndAdd(WEST_OF_EXISTING_AREA)
    updateLastVertex(EAST_OF_EXISTING_AREA)
    val taskDataBefore = viewModel.taskTaskData.value

    viewModel.onButtonClick(ButtonAction.ADD_POINT)
    advanceUntilIdle()

    assertThat(viewModel.pendingOverlapAction.value).isEqualTo(ButtonAction.ADD_POINT)
    assertThat(viewModel.taskTaskData.value).isEqualTo(taskDataBefore)
  }

  @Test
  fun `Confirming the overlap warning adds the vertex`() = runWithTestDispatcher {
    addExistingArea()
    setupViewModel(task = ADD_LOI_TASK)
    awaitExistingAreas()
    updateLastVertex(INSIDE_EXISTING_AREA)
    viewModel.onButtonClick(ButtonAction.ADD_POINT)

    viewModel.confirmOverlap()
    advanceUntilIdle()

    assertThat(viewModel.pendingOverlapAction.value).isNull()
    assertThat(viewModel.taskTaskData.value).isInstanceOf(DrawAreaTaskIncompleteData::class.java)
  }

  @Test
  fun `Cancelling the overlap warning leaves the drawing unchanged`() = runWithTestDispatcher {
    addExistingArea()
    setupViewModel(task = ADD_LOI_TASK)
    awaitExistingAreas()
    updateLastVertex(INSIDE_EXISTING_AREA)
    viewModel.onButtonClick(ButtonAction.ADD_POINT)

    viewModel.cancelOverlap()
    advanceUntilIdle()

    assertThat(viewModel.pendingOverlapAction.value).isNull()
    assertThat(viewModel.taskTaskData.value).isNull()
  }

  @Test
  fun `ADD_POINT does not warn about areas of other jobs`() = runWithTestDispatcher {
    addExistingArea(job = OTHER_JOB)
    setupViewModel(task = ADD_LOI_TASK)
    assertThat(awaitExistingAreas()).isEmpty()
    updateLastVertex(INSIDE_EXISTING_AREA)

    viewModel.onButtonClick(ButtonAction.ADD_POINT)
    advanceUntilIdle()

    assertThat(viewModel.pendingOverlapAction.value).isNull()
    assertThat(viewModel.taskTaskData.value).isInstanceOf(DrawAreaTaskIncompleteData::class.java)
  }

  @Test
  fun `ADD_POINT does not warn about overlaps outside of the add LOI task`() =
    runWithTestDispatcher {
      addExistingArea()
      setupViewModel(task = TASK)
      advanceUntilIdle()
      assertThat(viewModel.existingAreas.value).isNull()
      updateLastVertex(INSIDE_EXISTING_AREA)

      viewModel.onButtonClick(ButtonAction.ADD_POINT)
      advanceUntilIdle()

      assertThat(viewModel.pendingOverlapAction.value).isNull()
      assertThat(viewModel.taskTaskData.value).isInstanceOf(DrawAreaTaskIncompleteData::class.java)
    }

  @Test
  fun `COMPLETE warns when the area encloses an existing area and completes once confirmed`() =
    runWithTestDispatcher {
      addExistingArea()
      setupViewModel(task = ADD_LOI_TASK)
      awaitExistingAreas()
      ENCLOSING_AREA.forEach { updateLastVertexAndAdd(it) }
      updateLastVertex(ENCLOSING_AREA.first(), isNearFirstVertex = true)

      viewModel.onButtonClick(ButtonAction.COMPLETE)
      advanceUntilIdle()

      assertThat(viewModel.pendingOverlapAction.value).isEqualTo(ButtonAction.COMPLETE)
      assertThat(viewModel.isMarkedComplete()).isFalse()

      viewModel.confirmOverlap()
      advanceUntilIdle()

      assertThat(viewModel.pendingOverlapAction.value).isNull()
      assertThat(viewModel.isMarkedComplete()).isTrue()
    }

  @Test
  fun `ADD_POINT does not warn again once an overlap was accepted`() = runWithTestDispatcher {
    addExistingArea()
    setupViewModel(task = ADD_LOI_TASK)
    awaitExistingAreas()
    updateLastVertex(INSIDE_EXISTING_AREA)
    viewModel.onButtonClick(ButtonAction.ADD_POINT)
    viewModel.confirmOverlap()
    updateLastVertex(ANOTHER_POINT_INSIDE_EXISTING_AREA)

    viewModel.onButtonClick(ButtonAction.ADD_POINT)
    advanceUntilIdle()

    assertThat(viewModel.pendingOverlapAction.value).isNull()
    assertThat(viewModel.getLastVertex()).isEqualTo(ANOTHER_POINT_INSIDE_EXISTING_AREA)
    assertThat(viewModel.sessionState.value.isTooClose).isTrue()
  }

  @Test
  fun `ADD_POINT warns again after undoing the accepted overlap`() = runWithTestDispatcher {
    addExistingArea()
    setupViewModel(task = ADD_LOI_TASK)
    awaitExistingAreas()
    updateLastVertex(WEST_OF_EXISTING_AREA)
    viewModel.onButtonClick(ButtonAction.ADD_POINT)
    updateLastVertex(INSIDE_EXISTING_AREA)
    viewModel.onButtonClick(ButtonAction.ADD_POINT)
    viewModel.confirmOverlap()
    viewModel.removeLastVertex()
    updateLastVertex(EAST_OF_EXISTING_AREA)

    viewModel.onButtonClick(ButtonAction.ADD_POINT)
    advanceUntilIdle()

    assertThat(viewModel.pendingOverlapAction.value).isEqualTo(ButtonAction.ADD_POINT)
  }

  private fun assertGeometry(
    expectedVerticesCount: Int,
    isLineString: Boolean = false,
    isLinearRing: Boolean = false,
    isPolygon: Boolean = false,
  ) {
    if (expectedVerticesCount == 0) {
      assertThat(draftAreaObserver.value()).isNull()
      return
    }

    val geometry = featureTestObserver.value()?.geometry
    assertNotNull(geometry)
    val vertices =
      when (geometry) {
        is LineString -> geometry.coordinates
        is LinearRing -> geometry.coordinates
        is Polygon -> geometry.shell.coordinates
        else -> emptyList()
      }
    assertWithMessage(vertices.toString()).that(vertices.size).isEqualTo(expectedVerticesCount)
    assertThat(geometry)
      .isInstanceOf(
        when {
          isLineString -> LineString::class.java
          isLinearRing -> LinearRing::class.java
          isPolygon -> Polygon::class.java
          else -> error("Must be one of LineString, LinearRing, or Polygon")
        }
      )
  }

  /** Overwrites the last vertex and also adds a new one. */
  private fun updateLastVertexAndAdd(coordinate: Coordinates) {
    updateLastVertex(coordinate, false)
    viewModel.addLastVertex()
  }

  /** Updates the last vertex of the polygon with the given vertex. */
  private fun updateLastVertex(coordinate: Coordinates, isNearFirstVertex: Boolean = false) {
    val threshold = DISTANCE_THRESHOLD_DP.toDouble()
    val distanceInPixels = if (isNearFirstVertex) threshold else threshold + 1
    viewModel.updateLastVertexAndMaybeCompletePolygon(coordinate) { _, _ -> distanceInPixels }
  }

  private suspend fun awaitExistingAreas() = viewModel.existingAreas.filterNotNull().first()

  private suspend fun addExistingArea(job: Job = JOB) {
    localSurveyStore.insertOrUpdateSurvey(
      FakeDataGenerator.newSurvey(
        id = SURVEY_ID,
        jobMap = mapOf(JOB.id to JOB, OTHER_JOB.id to OTHER_JOB),
      )
    )
    localLoiStore.merge(
      FakeDataGenerator.newLocationOfInterest(
        surveyId = SURVEY_ID,
        job = job,
        geometry = EXISTING_AREA,
      )
    )
  }

  private fun setupViewModel(job: Job = JOB, task: Task = TASK, taskData: TaskData? = null) {
    viewModel.initialize(
      job = job,
      task = task,
      taskData = taskData,
      taskPositionInterface =
        object : TaskPositionInterface {
          override fun isFirst() = false

          override fun isLastWithValue(taskData: TaskData?) = false
        },
      surveyId = SURVEY_ID,
      eventReporter = {},
    )
  }

  companion object {
    private val COORDINATE_1 = Coordinates(0.0, 0.0)
    private val COORDINATE_2 = Coordinates(10.0, 10.0)
    private val COORDINATE_3 = Coordinates(20.0, 20.0)
    private val COORDINATE_4 = Coordinates(30.0, 30.0)

    private val TASK =
      Task(
        id = "task_1",
        index = 0,
        type = Task.Type.DRAW_AREA,
        label = "Task for drawing a polygon",
        isRequired = false,
      )
    private val JOB = Job("job", Style("#112233"))

    private const val SURVEY_ID = "survey_id"
    private val ADD_LOI_TASK = TASK.copy(isAddLoiTask = true)
    private val OTHER_JOB = Job("other_job", Style("#445566"))

    private val EXISTING_AREA =
      Polygon(
        LinearRing(
          listOf(
            Coordinates(50.0, 50.0),
            Coordinates(50.0, 60.0),
            Coordinates(60.0, 60.0),
            Coordinates(60.0, 50.0),
            Coordinates(50.0, 50.0),
          )
        )
      )
    private val INSIDE_EXISTING_AREA = Coordinates(55.0, 55.0)
    private val ANOTHER_POINT_INSIDE_EXISTING_AREA = Coordinates(57.0, 57.0)
    private val WEST_OF_EXISTING_AREA = Coordinates(55.0, 45.0)
    private val EAST_OF_EXISTING_AREA = Coordinates(55.0, 65.0)
    private val ENCLOSING_AREA =
      listOf(
        Coordinates(40.0, 40.0),
        Coordinates(40.0, 70.0),
        Coordinates(70.0, 70.0),
        Coordinates(70.0, 40.0),
      )
  }
}
