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
package org.groundplatform.android.ui.datacollection.tasks.polygon

import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted.Companion.WhileSubscribed
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.groundplatform.android.R
import org.groundplatform.android.data.local.LocalValueStore
import org.groundplatform.android.data.uuid.OfflineUuidGenerator
import org.groundplatform.android.ui.common.SharedViewModel
import org.groundplatform.android.ui.datacollection.components.ButtonAction
import org.groundplatform.android.ui.datacollection.components.ButtonActionState
import org.groundplatform.android.ui.datacollection.tasks.AbstractMapTaskViewModel
import org.groundplatform.android.ui.datacollection.tasks.DataCollectionEvent
import org.groundplatform.android.ui.datacollection.tasks.TaskPositionInterface
import org.groundplatform.android.ui.map.CameraUpdateRequest
import org.groundplatform.android.ui.map.Feature
import org.groundplatform.android.ui.map.NewCameraPositionViaBounds
import org.groundplatform.android.ui.map.NewCameraPositionViaCoordinates
import org.groundplatform.android.ui.util.LocaleAwareMeasureFormatter
import org.groundplatform.android.ui.util.VibrationHelper
import org.groundplatform.android.ui.util.getDefaultColor
import org.groundplatform.android.util.distanceTo
import org.groundplatform.android.util.penult
import org.groundplatform.domain.model.geometry.Coordinates
import org.groundplatform.domain.model.geometry.Geometry
import org.groundplatform.domain.model.geometry.LineString
import org.groundplatform.domain.model.geometry.LinearRing
import org.groundplatform.domain.model.geometry.MultiPolygon
import org.groundplatform.domain.model.geometry.Polygon
import org.groundplatform.domain.model.job.Job
import org.groundplatform.domain.model.map.Bounds
import org.groundplatform.domain.model.settings.MeasurementUnits
import org.groundplatform.domain.model.submission.DrawAreaTaskData
import org.groundplatform.domain.model.submission.DrawAreaTaskIncompleteData
import org.groundplatform.domain.model.submission.TaskData
import org.groundplatform.domain.model.task.Task
import org.groundplatform.domain.repository.LocationOfInterestRepositoryInterface
import org.groundplatform.domain.repository.SurveyRepositoryInterface
import org.groundplatform.domain.usecases.user.GetUserSettingsUseCase
import org.groundplatform.ui.util.getFormattedArea
import org.jetbrains.annotations.VisibleForTesting
import timber.log.Timber

/** Min. distance between the last two vertices required for distance tooltip to be shown shown. */
const val TOOLTIP_MIN_DISTANCE_METERS = 0.1

@SharedViewModel
class DrawAreaTaskViewModel
@Inject
internal constructor(
  private val localValueStore: LocalValueStore,
  private val uuidGenerator: OfflineUuidGenerator,
  private val vibrationHelper: VibrationHelper,
  private val localeAwareMeasureFormatter: LocaleAwareMeasureFormatter,
  private val getUserSettingsUseCase: GetUserSettingsUseCase,
  private val surveyRepository: SurveyRepositoryInterface,
  private val locationOfInterestRepository: LocationOfInterestRepositoryInterface,
) : AbstractMapTaskViewModel() {

  /** Polygon [Feature] being drawn by the user. */
  private val _draftArea: MutableStateFlow<Feature?> = MutableStateFlow(null)
  val draftArea: StateFlow<Feature?> = _draftArea.asStateFlow()

  /**
   * Unique identifier for the currently active draft polygon or line being drawn.
   *
   * This tag helps the ViewModel distinguish between multiple user-created features and ensures
   * that updates are applied to the correct draft feature until completion.
   */
  private var draftTag: Feature.Tag? = null

  /** Channel for one-shot camera movement events. Fragment collects to move map. */
  private val _cameraMoveEvents = Channel<Coordinates>(Channel.CONFLATED)
  val cameraMoveEvents = _cameraMoveEvents.receiveAsFlow()

  /** Whether the instructions dialog has been shown or not. */
  internal var instructionsDialogShown: Boolean by localValueStore::drawAreaInstructionsShown

  private val _polygonArea = MutableLiveData<String>()
  val polygonArea: LiveData<String> = _polygonArea

  private var currentCameraTarget: Coordinates? = null

  private val session: PolygonDrawingSession = PolygonDrawingSessionImpl()

  private val _sessionState = MutableStateFlow(PolygonDrawingSession.State())
  val sessionState: StateFlow<PolygonDrawingSession.State> = _sessionState.asStateFlow()

  val showSelfIntersectionDialog = mutableStateOf(false)

  val pendingOverlapAction = mutableStateOf<ButtonAction?>(null)

  /** Only LOIs visible to the user are stored locally, so this honours the data visibility. */
  private val _existingAreas = MutableStateFlow<List<Polygon>?>(null)
  @VisibleForTesting val existingAreas: StateFlow<List<Polygon>?> = _existingAreas.asStateFlow()

  private lateinit var featureStyle: Feature.Style
  lateinit var measurementUnits: MeasurementUnits

  override val taskActionButtonStates: StateFlow<List<ButtonActionState>> by lazy {
    combine(taskTaskData, sessionState) { taskData, state ->
        listOfNotNull(
          getPreviousButton(),
          getSkipButton(taskData),
          getUndoButton(taskData, true),
          getRedoButton(state.canRedo),
          getAddPointButton(state.isClosed, state.isTooClose),
          getCompleteButton(state.isClosed, state.isMarkedComplete, state.hasSelfIntersection),
          getNextButton(taskData).takeIf { state.isMarkedComplete },
        )
      }
      .distinctUntilChanged()
      .stateIn(viewModelScope, WhileSubscribed(5_000), emptyList())
  }

  /** Restores the viewport to the area drawn so far or null if nothing has been drawn yet. */
  fun getDefaultViewPort(): CameraUpdateRequest? {
    val vertices = session.vertices.distinct()
    return when (vertices.size) {
      0 -> null
      1 -> NewCameraPositionViaCoordinates(vertices.first())
      else ->
        Bounds.fromCoordinates(vertices)?.let {
          NewCameraPositionViaBounds(it, padding = 200, shouldAnimate = false)
        }
    }
  }

  override fun initialize(
    job: Job,
    task: Task,
    taskData: TaskData?,
    taskPositionInterface: TaskPositionInterface,
    surveyId: String,
    eventReporter: (DataCollectionEvent) -> Unit,
  ) {
    super.initialize(job, task, taskData, taskPositionInterface, surveyId, eventReporter)
    viewModelScope.launch { measurementUnits = getUserSettingsUseCase.invoke().measurementUnits }
    featureStyle = Feature.Style(job.getDefaultColor(), Feature.VertexStyle.CIRCLE)
    // Areas drawn for other tasks belong to an existing LOI, which they're expected to overlap.
    if (task.isAddLoiTask) loadExistingAreas(job, surveyId)

    // Apply saved state if it exists.
    when (taskData) {
      is DrawAreaTaskIncompleteData -> {
        updateVertices(taskData.lineString.coordinates)
      }
      is DrawAreaTaskData -> {
        updateVertices(taskData.area.shell.coordinates)
        try {
          completePolygon()
        } catch (e: IllegalStateException) {
          // This state can theoretically happen if the coordinates form an incomplete ring, but
          // construction of a DrawAreaTaskData is impossible without a complete ring anyway so it
          // is
          // unlikely to happen. This can also happen if `isMarkedComplete` is true at
          // initialization
          // time, which is also unlikely.
          Timber.e(e, "Error when loading draw area from saved state")
          updateVertices(listOf())
        }
      }
    }
  }

  private fun loadExistingAreas(job: Job, surveyId: String) {
    viewModelScope.launch {
      surveyRepository.getOfflineSurvey(surveyId)?.let { survey ->
        locationOfInterestRepository
          .getValidLois(survey)
          .map { lois -> lois.filter { it.job.id == job.id }.flatMap { it.geometry.toPolygons() } }
          .collect { _existingAreas.value = it }
      }
    }
  }

  private fun Geometry.toPolygons(): List<Polygon> =
    when (this) {
      is Polygon -> listOf(this)
      is MultiPolygon -> polygons
      else -> emptyList()
    }

  fun dismissDrawAreaInstructions() {
    instructionsDialogShown = true
    dismissInstructions()
  }

  fun maybeShowInstructions() {
    if (!instructionsDialogShown) {
      showInstructions()
    }
  }

  fun isMarkedComplete(): Boolean = sessionState.value.isMarkedComplete

  /** Returns the last vertex of the polygon, if any. */
  @VisibleForTesting fun getLastVertex() = session.vertices.lastOrNull()

  private fun syncSessionState() {
    _sessionState.value = session.state
  }

  private fun onSelfIntersectionDetected() {
    showSelfIntersectionDialog.value = true
  }

  /**
   * If the distance between the last added vertex and the given [target] is more than the
   * configured threshold, then updates the last vertex with the given [target]. Otherwise, snaps to
   * the first vertex to complete the polygon.
   */
  fun updateLastVertexAndMaybeCompletePolygon(
    target: Coordinates,
    calculateDistanceInPixels: (c1: Coordinates, c2: Coordinates) -> Double,
  ) {
    check(!sessionState.value.isMarkedComplete) {
      "Attempted to update last vertex after completing the drawing"
    }

    session.updateTentativeVertex(target, calculateDistanceInPixels)
    syncSessionState()
    refreshMap()
  }

  /** Attempts to remove the last vertex of drawn polygon, if any. */
  @VisibleForTesting
  fun removeLastVertex() {
    val result = session.removeLastVertex()
    if (!result) return

    syncSessionState()
    refreshMap()

    val updatedVertices = session.vertices
    if (updatedVertices.isEmpty()) {
      setValue(null)
    } else {
      setValue(DrawAreaTaskIncompleteData(LineString(updatedVertices)))
    }
  }

  fun redoLastVertex() {
    if (!_sessionState.value.canRedo) {
      Timber.e("redoVertexStack is already empty")
      return
    }

    session.redoLastVertex()
    syncSessionState()

    refreshMap()
    setValue(DrawAreaTaskIncompleteData(LineString(session.vertices)))
  }

  fun onCameraMoved(newTarget: Coordinates) {
    currentCameraTarget = newTarget
  }

  /** Adds the last vertex to the polygon. */
  @VisibleForTesting
  fun addLastVertex() {
    check(!sessionState.value.isMarkedComplete) {
      "Attempted to add last vertex after completing the drawing"
    }
    val vertices = session.commitTentativeVertex(currentCameraTarget)
    syncSessionState()
    if (vertices != null) {
      setValue(DrawAreaTaskIncompleteData(LineString(vertices)))
      refreshMap()
    }
  }

  private fun checkVertexIntersection(): Boolean {
    val intersected = session.checkVertexIntersection()
    if (intersected) {
      onSelfIntersectionDetected()
      syncSessionState()
      refreshMap()
    }
    return intersected
  }

  private fun isValidPolygon(): Boolean {
    val valid = session.isValidPolygon()
    if (!valid && session.hasSelfIntersection) {
      onSelfIntersectionDetected()
    }
    return valid
  }

  private fun updateVertices(newVertices: List<Coordinates>) {
    session.setVertices(newVertices)
    syncSessionState()
    refreshMap()
  }

  @VisibleForTesting
  fun completePolygon() {
    session.complete()
    syncSessionState()

    refreshMap()
    val polygon = Polygon(LinearRing(session.vertices))
    setValue(DrawAreaTaskData(polygon))
    _polygonArea.value = getFormattedArea(polygon.area(), measurementUnits)
  }

  /**
   * Emits the current draft polygon or line feature state to the map.
   *
   * This function is responsible for keeping the map view in sync with the user's drawing
   * interactions:
   * - When vertices are empty → clears the current draft from the map.
   * - On the first vertex → creates a new [Feature.Tag].
   * - On subsequent updates → reuses the same [Feature.Tag] and emits updated geometry through
   *   [_draftArea].
   *
   * This coroutine runs on [viewModelScope] to ensure lifecycle safety.
   */
  private fun refreshMap() = viewModelScope.launch {
    if (session.vertices.isEmpty()) {
      _draftArea.emit(null)
      draftTag = null
    } else {
      val isFirstFeature = draftTag == null
      val feature = buildPolygonFeature(id = draftTag?.id)
      if (isFirstFeature) {
        draftTag = feature.tag
      }
      _draftArea.emit(feature)
    }
  }

  private suspend fun buildPolygonFeature(id: String? = null) =
    Feature(
      id = id ?: uuidGenerator.generateUuid(),
      type = Feature.Type.USER_POLYGON,
      geometry = LineString(session.vertices),
      style = featureStyle,
      clusterable = false,
      selected = true,
      tooltipText = getDistanceTooltipText(),
    )

  /** Returns the distance in meters between the last two vertices for displaying in the tooltip. */
  private fun getDistanceTooltipText(): String? {
    if (sessionState.value.isMarkedComplete || session.vertices.size <= 1) return null
    val distance = session.vertices.penult().distanceTo(session.vertices.last())
    if (distance < TOOLTIP_MIN_DISTANCE_METERS) return null
    return localeAwareMeasureFormatter.formatDistance(distance, measurementUnits)
  }

  override fun validate(task: Task, taskData: TaskData?): Int? {
    // Invalid response for draw area task.
    if (task.type == Task.Type.DRAW_AREA && taskData is DrawAreaTaskIncompleteData) {
      return R.string.incomplete_area
    }
    return super.validate(task, taskData)
  }

  fun triggerVibration() {
    vibrationHelper.vibrate()
  }

  private fun getRedoButton(canRedo: Boolean): ButtonActionState =
    ButtonActionState(action = ButtonAction.REDO, isEnabled = canRedo, isVisible = true)

  private fun getAddPointButton(isPolygonClosed: Boolean, isTooClose: Boolean): ButtonActionState =
    ButtonActionState(
      action = ButtonAction.ADD_POINT,
      isEnabled = !isPolygonClosed && !isTooClose,
      isVisible = !isPolygonClosed,
    )

  private fun getCompleteButton(
    isClosed: Boolean,
    isMarkedComplete: Boolean,
    hasSelfIntersection: Boolean,
  ): ButtonActionState =
    ButtonActionState(
      action = ButtonAction.COMPLETE,
      isEnabled = isClosed && !isMarkedComplete && !hasSelfIntersection,
      isVisible = isClosed && !isMarkedComplete,
    )

  override fun onButtonClick(action: ButtonAction) {
    when (action) {
      ButtonAction.UNDO -> {
        removeLastVertex()
        getLastVertex()?.let { _cameraMoveEvents.trySend(it) }
      }
      ButtonAction.REDO -> {
        redoLastVertex()
        getLastVertex()?.let { _cameraMoveEvents.trySend(it) }
      }
      ButtonAction.ADD_POINT -> {
        // Self-intersecting vertices get rejected anyway.
        if (!session.hasSelfIntersection && overlapsExistingArea()) {
          pendingOverlapAction.value = action
        } else {
          addPoint()
        }
      }
      ButtonAction.COMPLETE -> {
        if (!isValidPolygon()) return
        if (overlapsExistingArea()) {
          pendingOverlapAction.value = action
        } else {
          completePolygon()
        }
      }
      else -> {
        super.onButtonClick(action)
      }
    }
  }

  fun confirmOverlap() {
    val action = pendingOverlapAction.value ?: return
    pendingOverlapAction.value = null
    session.acceptTentativeVertexOverlap(currentCameraTarget)
    when (action) {
      ButtonAction.ADD_POINT -> addPoint()
      ButtonAction.COMPLETE -> completePolygon()
      else -> error("Unexpected action held back by overlap warning: $action")
    }
  }

  fun cancelOverlap() {
    pendingOverlapAction.value = null
  }

  private fun overlapsExistingArea(): Boolean =
    session.tentativeVertexOverlaps(existingAreas.value.orEmpty(), currentCameraTarget)

  private fun addPoint() {
    addLastVertex()
    val intersected = checkVertexIntersection()
    if (!intersected) triggerVibration()
  }
}
