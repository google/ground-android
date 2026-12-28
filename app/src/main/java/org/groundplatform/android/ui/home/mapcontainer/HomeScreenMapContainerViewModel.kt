/*
 * Copyright 2018 Google LLC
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
package org.groundplatform.android.ui.home.mapcontainer

import androidx.annotation.VisibleForTesting
import androidx.lifecycle.viewModelScope
import javax.inject.Inject
import kotlin.time.Duration.Companion.seconds
import kotlinx.collections.immutable.toPersistentSet
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.launch
import org.groundplatform.android.R
import org.groundplatform.android.di.coroutines.DefaultDispatcher
import org.groundplatform.android.system.LocationManager
import org.groundplatform.android.system.PermissionsManager
import org.groundplatform.android.system.SettingsManager
import org.groundplatform.android.ui.common.BaseMapViewModel
import org.groundplatform.android.ui.common.LocationOfInterestHelper
import org.groundplatform.android.ui.common.SharedViewModel
import org.groundplatform.android.ui.home.mapcontainer.jobs.AdHocDataCollectionButtonData
import org.groundplatform.android.ui.home.mapcontainer.jobs.DataCollectionEntryPointData
import org.groundplatform.android.ui.home.mapcontainer.jobs.JobMapComponentState
import org.groundplatform.android.ui.home.mapcontainer.jobs.SelectedLoiSheetData
import org.groundplatform.android.ui.map.Feature
import org.groundplatform.android.ui.util.getDefaultColor
import org.groundplatform.domain.model.Survey
import org.groundplatform.domain.model.job.Job
import org.groundplatform.domain.model.locationofinterest.LocationOfInterest
import org.groundplatform.domain.repository.LocationOfInterestRepositoryInterface
import org.groundplatform.domain.repository.MapStateRepositoryInterface
import org.groundplatform.domain.repository.OfflineAreaRepositoryInterface
import org.groundplatform.domain.repository.SubmissionRepositoryInterface
import org.groundplatform.domain.repository.SurveyRepositoryInterface
import org.groundplatform.domain.repository.UserRepositoryInterface
import org.groundplatform.domain.usecases.GetLoiReportUseCase
import org.groundplatform.domain.usecases.survey.GetDataSharingTermsUseCase
import org.groundplatform.domain.usecases.user.GetUserSettingsUseCase
import org.groundplatform.domain.util.Constants.CLUSTERING_ZOOM_THRESHOLD
import org.groundplatform.feature.pdf.LoiReportExporter
import org.groundplatform.ui.components.loireport.LoiReportAction
import org.groundplatform.ui.util.getFormattedArea
import timber.log.Timber

@OptIn(ExperimentalCoroutinesApi::class)
@SharedViewModel
class HomeScreenMapContainerViewModel
@Inject
internal constructor(
  private val getDataSharingTermsUseCase: GetDataSharingTermsUseCase,
  private val loiRepository: LocationOfInterestRepositoryInterface,
  private val mapStateRepository: MapStateRepositoryInterface,
  private val submissionRepository: SubmissionRepositoryInterface,
  locationManager: LocationManager,
  settingsManager: SettingsManager,
  offlineAreaRepository: OfflineAreaRepositoryInterface,
  permissionsManager: PermissionsManager,
  private val surveyRepository: SurveyRepositoryInterface,
  private val userRepository: UserRepositoryInterface,
  private val locationOfInterestHelper: LocationOfInterestHelper,
  private val getLoiReportUseCase: GetLoiReportUseCase,
  private val getUserSettingsUseCase: GetUserSettingsUseCase,
  private val loiReportExporter: LoiReportExporter,
  @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) :
  BaseMapViewModel(
    locationManager,
    mapStateRepository,
    settingsManager,
    offlineAreaRepository,
    permissionsManager,
    surveyRepository,
    loiRepository,
  ) {

  private val selectedLoiIdFlow = MutableStateFlow<String?>(null)

  private val activeSurvey: StateFlow<Survey?> = surveyRepository.activeSurveyFlow

  /** Captures essential, high-level derived properties for a given survey. */
  data class SurveyProperties(val addLoiPermitted: Boolean, val noLois: Boolean)

  /**
   * This flow emits [SurveyProperties] when the active survey changes. Callers can use this data to
   * determine if and how behavior should change based on differing survey properties.
   */
  val surveyUpdateFlow: Flow<SurveyProperties> =
    activeSurvey.filterNotNull().map { survey ->
      val addLoiPermitted = survey.jobs.any { job -> job.canDataCollectorsAddLois }
      SurveyProperties(
        addLoiPermitted = addLoiPermitted,
        noLois = !loiRepository.hasValidLois(survey.id),
      )
    }

  private val _isLoadingLois = MutableStateFlow(false)

  /** Whether the LOIs of the active survey are being read and aren't shown on the map yet. */
  val isLoadingLois: StateFlow<Boolean> = _isLoadingLois.asStateFlow()

  /**
   * Valid LOIs of the active survey. Shared so that a large survey is only read and held in memory
   * once, and dropped when the map is no longer shown.
   */
  private val validLois: SharedFlow<Set<LocationOfInterest>> =
    activeSurvey
      .flatMapLatest { survey ->
        if (survey == null) flowOf(setOf())
        else
          loiRepository.getValidLois(survey).flowOn(defaultDispatcher).onStart {
            _isLoadingLois.value = true
          }
      }
      .shareIn(viewModelScope, whileMapShown(replayExpirationMillis = 0), replay = 1)

  /** Set of [Feature] to render on the map. */
  val mapLoiFeatures: Flow<Set<Feature>>

  /**
   * List of [LocationOfInterest] for the active survey that are present within the viewport and
   * zoom level is clustering threshold or higher.
   */
  private val loisInViewport: StateFlow<List<LocationOfInterest>>

  /** [Feature] clicked by the user. */
  val featureClicked: MutableStateFlow<Feature?> = MutableStateFlow(null)

  /** List of [Job]s which allow LOIs to be added during field collection. */
  private val adHocLoiJobs: Flow<List<Job>>

  private val showJobSelectionModal = MutableStateFlow(false)

  /** Emits whether the current zoom has crossed the zoomed-in threshold or not to cluster LOIs. */
  private val isZoomedInFlow: Flow<Boolean>

  /**
   * Represents the state of map overlays related to jobs, such as the selected LOI sheet and the
   * buttons for creating new LOIs.
   */
  val jobMapComponentState: StateFlow<JobMapComponentState>

  private val _uiEffects = Channel<HomeScreenMapContainerUiEffect>(Channel.BUFFERED)
  val uiEffects: Flow<HomeScreenMapContainerUiEffect> = _uiEffects.receiveAsFlow()

  init {
    // THIS SHOULD NOT BE CALLED ON CONFIG CHANGE

    mapLoiFeatures =
      validLois
        .conflate()
        .transform {
          emit(it.toFeatures())
          // Limit how often the map is redrawn while LOIs keep changing, e.g. during a sync.
          delay(1.seconds)
        }
        .distinctUntilChanged()
        .flowOn(defaultDispatcher)
        .combine(selectedLoiIdFlow) { loiFeatures, selectedLoiId ->
          updatedLoiSelectedStates(loiFeatures, selectedLoiId)
        }
        .onEach { _isLoadingLois.value = false }

    isZoomedInFlow =
      getCurrentCameraPosition()
        .mapNotNull { it.zoomLevel }
        .map { it >= CLUSTERING_ZOOM_THRESHOLD }
        .distinctUntilChanged()

    loisInViewport =
      isZoomedInFlow
        .flatMapLatest { isZoomedIn ->
          if (!isZoomedIn) flowOf(listOf())
          else
            validLois.combine(getCurrentCameraPosition().mapNotNull { it.bounds }) { lois, bounds ->
              lois.filter { bounds.contains(it.geometry) }
            }
        }
        .stateIn(viewModelScope, whileMapShown(), listOf())

    adHocLoiJobs = activeSurvey.map { survey ->
      if (survey == null) listOf()
      else survey.jobs.filter { it.canDataCollectorsAddLois && it.getAddLoiTask() != null }
    }

    jobMapComponentState =
      processJobMapComponentState()
        .stateIn(
          scope = viewModelScope,
          started = whileMapShown(),
          initialValue = JobMapComponentState.Hidden,
        )
  }

  /** Enables the location lock if the active survey doesn't have a default camera position. */
  suspend fun maybeEnableLocationLock() {
    val surveyId = activeSurvey.filterNotNull().first().id

    // Note: This logic should be in sync with BaseMapViewModel.getLastSavedPositionOrDefaultBounds.
    if (loiRepository.hasValidLois(surveyId)) {
      // Skipping as there are valid LOIs. The camera position will be set to the LOI bounds.
    } else if (mapStateRepository.getCameraPosition(surveyId) != null) {
      // Skipping as the camera position is already set.
    } else {
      // Enabling location lock.
      enableLocationLockAndGetUpdates()
    }
  }

  fun getDataSharingTerms(): Result<Survey.DataSharingTerms?> = getDataSharingTermsUseCase()

  /**
   * Returns a flow of [JobMapComponentState] associated with the active survey's LOIs and adhoc
   * jobs for displaying the cards.
   */
  @VisibleForTesting
  fun processJobMapComponentState(): Flow<JobMapComponentState> =
    combine(loisInViewport, featureClicked, adHocLoiJobs, showJobSelectionModal) {
      loisInView,
      feature,
      jobs,
      isModalShown ->
      val canUserSubmitData = userRepository.canUserSubmitData()
      val loiCard =
        loisInView
          .firstOrNull { it.geometry == feature?.geometry }
          ?.let { loi ->
            val canDelete = userRepository.canDeleteLoi(loi)
            val loiReport =
              getLoiReportUseCase.invoke(
                loiName = locationOfInterestHelper.getDisplayLoiName(loi),
                loiId = loi.id,
                surveyId = activeSurvey.filterNotNull().first().id,
              )

            SelectedLoiSheetData(
              canCollectData = canUserSubmitData,
              loi = loi,
              submissionCount = submissionRepository.getTotalSubmissionCount(loi),
              showDeleteLoiButton = canDelete,
              loiReport = loiReport,
              formattedArea =
                loi.geometry
                  .area()
                  .takeIf { it > 0.0 }
                  ?.let { getFormattedArea(it, getUserSettingsUseCase().measurementUnits) },
            )
          }

      if (loiCard == null && feature != null) {
        // The feature is not in view anymore.
        featureClicked.value = null
      }

      val jobCards = jobs.map {
        AdHocDataCollectionButtonData(canCollectData = canUserSubmitData, job = it)
      }

      when {
        loiCard != null -> JobMapComponentState.LoiSelected(loiCard)
        isModalShown && jobCards.isNotEmpty() -> JobMapComponentState.JobSelectionModal(jobCards)
        jobCards.isNotEmpty() -> JobMapComponentState.AddLoiButton(jobCards)
        else -> JobMapComponentState.Hidden
      }
    }

  fun setJobSelectionModalVisibility(isVisible: Boolean) {
    showJobSelectionModal.value = isVisible
    onJobSelectionModalVisibilityChanged(isVisible)
  }

  /**
   * Resolves the result of an "Add LOI" button click based on the current UI state.
   *
   * @return The single available [AdHocDataCollectionButtonData], or `null` if a selection modal
   *   should be shown or the action is not applicable.
   */
  fun resolveAddLoiAction(currentState: JobMapComponentState): AdHocDataCollectionButtonData? {
    val state = currentState as? JobMapComponentState.AddLoiButton ?: return null

    return if (state.jobs.size > 1) {
      setJobSelectionModalVisibility(true)
      null
    } else {
      state.jobs.firstOrNull()
    }
  }

  private fun updatedLoiSelectedStates(
    features: Set<Feature>,
    selectedLoiId: String?,
  ): Set<Feature> =
    features
      .map {
        it.withSelected(
          it.tag.type == Feature.Type.LOCATION_OF_INTEREST && it.tag.id == selectedLoiId
        )
      }
      .toSet()

  /**
   * Intended as a callback for when a specific map [Feature] is clicked. If the click is ambiguous,
   * (list of features > 1), it chooses the [Feature] with the smallest area. If multiple features
   * have the same area, or in the case of points, no area, the first is chosen. Does nothing if the
   * list of provided features is empty.
   */
  fun onFeatureClicked(features: Set<Feature>) {
    featureClicked.value = features.minByOrNull { it.geometry.area() }
  }

  /** Records user consent to the data sharing terms of the active survey. */
  fun grantDataSharingConsent() {
    val survey = requireNotNull(surveyRepository.activeSurvey)
    surveyRepository.setDataSharingConsent(survey.id, true)
  }

  /**
   * Deletes the given LOI and all associated data. This should only be called for free-form jobs.
   */
  fun deleteLoi(loi: LocationOfInterest) {
    viewModelScope.launch {
      loiRepository.deleteLoi(loi)
      selectLocationOfInterest(null)
    }
  }

  private suspend fun Set<LocationOfInterest>.toFeatures(): Set<Feature> {
    val surveyId = firstOrNull()?.surveyId ?: return setOf()
    val pendingCounts = submissionRepository.getPendingSubmissionCounts(surveyId)
    return map { it.toFeature(it.submissionCount + (pendingCounts[it.id] ?: 0)) }.toPersistentSet()
  }

  private fun LocationOfInterest.toFeature(totalSubmissionCount: Int) =
    Feature(
      id = id,
      type = Feature.Type.LOCATION_OF_INTEREST,
      flag = totalSubmissionCount > 0,
      geometry = geometry,
      style = Feature.Style(job.getDefaultColor()),
      clusterable = true,
      selected = true,
    )

  fun selectLocationOfInterest(id: String?) {
    selectedLoiIdFlow.value = id
    if (id == null) {
      featureClicked.value = null
    }
  }

  fun onLoiReportAction(action: LoiReportAction) {
    val loiReport =
      (jobMapComponentState.value as? JobMapComponentState.LoiSelected)?.loi?.loiReport
    viewModelScope.launch {
      if (loiReport == null || loiReportExporter.export(loiReport, action).isFailure) {
        _uiEffects.send(HomeScreenMapContainerUiEffect.ShowError(R.string.unexpected_error))
      }
    }
  }

  /** Invoked when user clicks on the map cards to collect data. */
  fun onCollectData(cardUiData: DataCollectionEntryPointData) {
    viewModelScope.launch {
      when {
        !cardUiData.canCollectData ->
          // Skip data collection screen if the user can't submit any data.
          // TODO: Revisit UX for displaying view only mode
          // Issue URL: https://github.com/google/ground-android/issues/1667
          _uiEffects.send(
            HomeScreenMapContainerUiEffect.ShowError(R.string.collect_data_viewer_error)
          )
        !hasValidTasks(cardUiData) ->
          // NOTE(#2539): The DataCollectionFragment will crash if there are no tasks.
          _uiEffects.send(HomeScreenMapContainerUiEffect.ShowError(R.string.no_tasks_error))
        else ->
          getDataSharingTerms()
            .onSuccess { terms ->
              if (terms == null) {
                // Data sharing terms already accepted or missing.
                _uiEffects.send(HomeScreenMapContainerUiEffect.NavigateToDataCollection(cardUiData))
              } else {
                _uiEffects.send(
                  HomeScreenMapContainerUiEffect.ShowDataSharingTerms(cardUiData, terms)
                )
              }
            }
            .onFailure {
              Timber.e(it, "Failed to get data sharing terms")
              val messageId =
                if (it is GetDataSharingTermsUseCase.InvalidCustomSharingTermsException) {
                  R.string.invalid_data_sharing_terms
                } else {
                  R.string.something_went_wrong
                }
              _uiEffects.send(HomeScreenMapContainerUiEffect.ShowError(messageId))
            }
      }
    }
  }

  private fun hasValidTasks(cardUiData: DataCollectionEntryPointData) =
    when (cardUiData) {
      // LOI tasks are filtered out of the tasks list for pre-defined tasks.
      is SelectedLoiSheetData -> cardUiData.loi.job.tasks.values.count { !it.isAddLoiTask } > 0
      is AdHocDataCollectionButtonData -> cardUiData.job.tasks.values.isNotEmpty()
    }

  /**
   * Displays a popup hint informing users how to begin collecting data.
   *
   * This method should only be called after view creation and should only trigger once per view
   * create.
   */
  fun showDataCollectionHint() {
    viewModelScope.launch {
      val properties = surveyUpdateFlow.first()
      if (properties.noLois && !properties.addLoiPermitted) {
        _uiEffects.send(
          HomeScreenMapContainerUiEffect.ShowInfo(R.string.read_only_data_collection_hint)
        )
      }
    }
  }

  /** Keeps a flow active while the map is shown, and across configuration changes. */
  private fun whileMapShown(replayExpirationMillis: Long = Long.MAX_VALUE) =
    SharingStarted.WhileSubscribed(5_000, replayExpirationMillis)
}
