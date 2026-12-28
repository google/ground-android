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

package org.groundplatform.android.ui.home.mapcontainer

import android.os.Looper
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.UninstallModules
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import org.groundplatform.android.BaseHiltTest
import org.groundplatform.android.FakeData.ADHOC_JOB
import org.groundplatform.android.FakeData.DATA_SHARING_TERMS
import org.groundplatform.android.FakeData.JOB
import org.groundplatform.android.FakeData.LOCATION_OF_INTEREST
import org.groundplatform.android.FakeData.LOCATION_OF_INTEREST_FEATURE
import org.groundplatform.android.FakeData.LOCATION_OF_INTEREST_LOI_REPORT
import org.groundplatform.android.FakeData.SURVEY
import org.groundplatform.android.FakeData.USER
import org.groundplatform.android.R
import org.groundplatform.android.data.remote.FakeRemoteDataStore
import org.groundplatform.android.di.LocationOfInterestRepositoryModule
import org.groundplatform.android.system.auth.FakeAuthenticationManager
import org.groundplatform.android.ui.home.mapcontainer.jobs.AdHocDataCollectionButtonData
import org.groundplatform.android.ui.home.mapcontainer.jobs.JobMapComponentState
import org.groundplatform.android.ui.home.mapcontainer.jobs.SelectedLoiSheetData
import org.groundplatform.android.ui.map.Feature
import org.groundplatform.domain.model.Survey
import org.groundplatform.domain.model.geometry.Coordinates
import org.groundplatform.domain.model.geometry.LinearRing
import org.groundplatform.domain.model.geometry.Polygon
import org.groundplatform.domain.model.locationofinterest.LocationOfInterest
import org.groundplatform.domain.model.map.Bounds
import org.groundplatform.domain.model.map.CameraPosition
import org.groundplatform.domain.repository.LocationOfInterestRepositoryInterface
import org.groundplatform.domain.repository.UserRepositoryInterface
import org.groundplatform.domain.usecases.survey.ActivateSurveyUseCase
import org.groundplatform.domain.util.Constants.CLUSTERING_ZOOM_THRESHOLD
import org.groundplatform.testing.FakeDataGenerator
import org.groundplatform.ui.components.loireport.LoiReportAction
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mock
import org.mockito.Mockito.verify
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

@OptIn(ExperimentalCoroutinesApi::class)
@HiltAndroidTest
@UninstallModules(LocationOfInterestRepositoryModule::class)
@RunWith(RobolectricTestRunner::class)
class HomeScreenMapContainerViewModelTest : BaseHiltTest() {
  @Inject lateinit var viewModel: HomeScreenMapContainerViewModel
  @Inject lateinit var authenticationManager: FakeAuthenticationManager
  @Inject lateinit var remoteDataStore: FakeRemoteDataStore
  @Inject lateinit var userRepository: UserRepositoryInterface
  @Inject lateinit var activateSurvey: ActivateSurveyUseCase
  @BindValue @Mock lateinit var loiRepository: LocationOfInterestRepositoryInterface

  private var siteReads = 0
  private val storedLois = MutableStateFlow(setOf(LOCATION_OF_INTEREST))
  private val validLois = storedLois.onStart { siteReads++ }

  @Before
  override fun setUp() {
    super.setUp()
    runWithTestDispatcher {
      // Setup user
      authenticationManager.setUser(USER)
      userRepository.saveUserDetails(USER)

      // Setup survey and LOIs
      remoteDataStore.surveys = listOf(SURVEY)
      remoteDataStore.predefinedLois = listOf(LOCATION_OF_INTEREST)
      // Activating a survey syncs its LOIs, and the sync reports back where it left off.
      whenever(loiRepository.syncLocationsOfInterest(any(), any())).thenReturn(0L)
      whenever(loiRepository.getValidLois(any())).thenReturn(validLois)
      activateSurvey(SURVEY.id)
      advanceUntilIdle()
      whenever(loiRepository.getOfflineLoi(any(), any())).thenReturn(LOCATION_OF_INTEREST)
      viewModel.onMapCameraMoved(CAMERA_POSITION)
      advanceUntilIdle()
    }
  }

  @Test
  fun `renders the job card when zoomed into LOI and clicked on`() = runWithTestDispatcher {
    val state = stateAfterClicking(LOCATION_OF_INTEREST_FEATURE)
    val actualGeoJson = (state as JobMapComponentState.LoiSelected).loi.loiReport!!.geoJson
    assertThat(state)
      .isEqualTo(
        JobMapComponentState.LoiSelected(
          SelectedLoiSheetData(
            canCollectData = true,
            loi = LOCATION_OF_INTEREST,
            submissionCount = 0,
            showDeleteLoiButton = true,
            loiReport =
              LOCATION_OF_INTEREST_LOI_REPORT.copy(
                submissionDetails = null,
                geoJson = actualGeoJson,
              ),
          )
        )
      )
  }

  @Test
  fun `job card stays open when the shape of its LOI changes`() = runWithTestDispatcher {
    val states = viewModel.jobMapComponentState.launchIn(this)
    assertThat(stateAfterClicking(LOCATION_OF_INTEREST_FEATURE))
      .isInstanceOf(JobMapComponentState.LoiSelected::class.java)

    val updatedLoi = LOCATION_OF_INTEREST.copy(geometry = ONE_HECTARE_POLYGON)
    storedLois.value = setOf(updatedLoi)
    advanceUntilIdle()
    shadowOf(Looper.getMainLooper()).idle()
    advanceUntilIdle()

    val state = viewModel.processJobMapComponentState().first()
    assertThat((state as JobMapComponentState.LoiSelected).loi.loi).isEqualTo(updatedLoi)
    states.cancel()
  }

  @Test
  fun `job card shows the LOI area in the user's measurement units`() = runWithTestDispatcher {
    val areaLoi = LOCATION_OF_INTEREST.copy(geometry = ONE_HECTARE_POLYGON)
    storedLois.value = setOf(areaLoi)

    val state =
      stateAfterClicking(LOCATION_OF_INTEREST_FEATURE.copy(geometry = ONE_HECTARE_POLYGON))

    assertThat((state as JobMapComponentState.LoiSelected).loi.formattedArea).isEqualTo("1.00 ha")
  }

  @Test
  fun `moving the camera updates the LOIs in view without reading them again`() =
    runWithTestDispatcher {
      val features = viewModel.mapLoiFeatures.launchIn(this)
      val states = viewModel.jobMapComponentState.launchIn(this)
      suspend fun stateAfterClickingLoiWithin(bounds: Bounds): JobMapComponentState {
        viewModel.onMapCameraMoved(CAMERA_POSITION.copy(bounds = bounds))
        shadowOf(Looper.getMainLooper()).idle()
        advanceUntilIdle()
        viewModel.onFeatureClicked(setOf(LOCATION_OF_INTEREST_FEATURE))
        return viewModel.processJobMapComponentState().first()
      }

      assertThat(stateAfterClickingLoiWithin(BOUNDS))
        .isInstanceOf(JobMapComponentState.LoiSelected::class.java)
      assertThat(stateAfterClickingLoiWithin(BOUNDS_WITHOUT_LOIS))
        .isInstanceOf(JobMapComponentState.AddLoiButton::class.java)
      assertThat(stateAfterClickingLoiWithin(BOUNDS))
        .isInstanceOf(JobMapComponentState.LoiSelected::class.java)
      assertThat(siteReads).isEqualTo(1)

      features.cancel()
      states.cancel()
    }

  @Test
  fun `LOIs are loading until they are ready to be shown on the map`() = runWithTestDispatcher {
    val lois = MutableSharedFlow<Set<LocationOfInterest>>()
    whenever(loiRepository.getValidLois(any())).thenReturn(lois)

    viewModel.mapLoiFeatures.test {
      runCurrent()
      assertThat(viewModel.isLoadingLois.value).isTrue()

      lois.emit(setOf(LOCATION_OF_INTEREST))
      awaitItem()

      assertThat(viewModel.isLoadingLois.value).isFalse()
    }
  }

  @Test
  fun `map features skip intermediate changes when LOIs change in quick succession`() =
    runWithTestDispatcher {
      viewModel.mapLoiFeatures.test {
        assertThat(awaitItem().map { it.tag.id }).containsExactly(LOCATION_OF_INTEREST.id)

        for (page in 1..5) {
          storedLois.value += LOCATION_OF_INTEREST.copy(id = "added $page")
          delay(100.milliseconds)
        }

        assertThat(awaitItem()).hasSize(6)
        ensureAllEventsConsumed()
      }
    }

  @Test
  fun `map features are flagged when the LOI has submissions`() = runWithTestDispatcher {
    storedLois.value =
      setOf(LOCATION_OF_INTEREST, LOCATION_OF_INTEREST.copy(id = "submitted", submissionCount = 1))

    val features = viewModel.mapLoiFeatures.first()

    assertThat(features.associate { it.tag.id to it.flag })
      .containsExactly(LOCATION_OF_INTEREST.id, false, "submitted", true)
  }

  @Test
  fun `deleteLoi deletes the loi and deselects it`() = runWithTestDispatcher {
    viewModel.onFeatureClicked(setOf(LOCATION_OF_INTEREST_FEATURE))
    assertThat(viewModel.featureClicked.value).isNotNull()

    viewModel.deleteLoi(LOCATION_OF_INTEREST)
    advanceUntilIdle()

    verify(loiRepository).deleteLoi(LOCATION_OF_INTEREST)
    assertThat(viewModel.featureClicked.value).isNull()
  }

  @Test
  fun `job component state is JobSelectionModal when multiple jobs exist`() =
    runWithTestDispatcher {
      val state =
        JobMapComponentState.AddLoiButton(
          listOf(
            AdHocDataCollectionButtonData(canCollectData = true, job = ADHOC_JOB),
            AdHocDataCollectionButtonData(
              canCollectData = true,
              job = ADHOC_JOB.copy(id = "ADHOC_JOB_2", name = "Adhoc Job 2"),
            ),
          )
        )

      val result = viewModel.resolveAddLoiAction(state)

      assertThat(result).isNull()
      val updatedState = viewModel.processJobMapComponentState().first()
      assertThat(updatedState).isInstanceOf(JobMapComponentState.JobSelectionModal::class.java)
    }

  @Test
  fun `job component state is AddLoiButton when there are adhoc jobs and modal is not shown`() =
    runWithTestDispatcher {
      val state = viewModel.processJobMapComponentState().first()
      assertThat(state).isInstanceOf(JobMapComponentState.AddLoiButton::class.java)
      val addLoiState = state as JobMapComponentState.AddLoiButton
      assertThat(addLoiState.jobs.map { it.job }).containsExactly(ADHOC_JOB)
    }

  @Test
  fun `job component state is AddLoiButton below clustering threshold`() = runWithTestDispatcher {
    viewModel.onMapCameraMoved(CAMERA_POSITION.copy(zoomLevel = CLUSTERING_ZOOM_THRESHOLD - 1f))
    advanceUntilIdle()

    val state = viewModel.processJobMapComponentState().first()

    assertThat(state).isInstanceOf(JobMapComponentState.AddLoiButton::class.java)
    assertThat((state as JobMapComponentState.AddLoiButton).jobs.map { it.job })
      .containsExactly(ADHOC_JOB)
  }

  @Test
  fun `setJobSelectionModalVisibility hides map actions when modal is shown`() =
    runWithTestDispatcher {
      viewModel.setJobSelectionModalVisibility(true)

      assertThat(viewModel.shouldShowMapActions.value).isFalse()
    }

  @Test
  fun `setJobSelectionModalVisibility restores map actions when modal is hidden`() =
    runWithTestDispatcher {
      viewModel.setJobSelectionModalVisibility(true)
      viewModel.setJobSelectionModalVisibility(false)

      assertThat(viewModel.shouldShowMapActions.value).isTrue()
    }

  @Test
  fun `resolveAddLoiAction returns single job when only one exists`() = runWithTestDispatcher {
    val state = viewModel.processJobMapComponentState().first()
    assertThat(state).isInstanceOf(JobMapComponentState.AddLoiButton::class.java)

    val result = viewModel.resolveAddLoiAction(state)

    assertThat(result).isNotNull()
    assertThat(result!!.job).isEqualTo(ADHOC_JOB)
    // Modal should not be shown for a single job.
    val updatedState = viewModel.processJobMapComponentState().first()
    assertThat(updatedState).isInstanceOf(JobMapComponentState.AddLoiButton::class.java)
  }

  @Test
  fun `job component state is Hidden when no data is present`() = runWithTestDispatcher {
    val emptySurvey = SURVEY.copy(id = "EMPTY_SURVEY", jobMap = mapOf())
    remoteDataStore.surveys = listOf(emptySurvey)
    activateSurvey(emptySurvey.id)
    advanceUntilIdle()

    val state = viewModel.processJobMapComponentState().first()
    assertThat(state).isEqualTo(JobMapComponentState.Hidden)
  }

  @Test
  fun `resolveAddLoiAction returns null when state is not AddLoiButton`() = runWithTestDispatcher {
    val state = JobMapComponentState.Hidden

    val result = viewModel.resolveAddLoiAction(state)

    assertThat(result).isNull()
  }

  @Test
  fun `onCollectData emits ShowError when user cannot collect data`() = runWithTestDispatcher {
    val cardData = AdHocDataCollectionButtonData(canCollectData = false, job = ADHOC_JOB)

    viewModel.onCollectData(cardData)
    advanceUntilIdle()

    assertThat(viewModel.uiEffects.first())
      .isEqualTo(HomeScreenMapContainerUiEffect.ShowError(R.string.collect_data_viewer_error))
  }

  @Test
  fun `onCollectData emits ShowError when card has no valid tasks`() = runWithTestDispatcher {
    val cardData =
      SelectedLoiSheetData(
        canCollectData = true,
        loi = LOCATION_OF_INTEREST,
        submissionCount = 0,
        showDeleteLoiButton = false,
        loiReport = null,
      )

    viewModel.onCollectData(cardData)
    advanceUntilIdle()

    assertThat(viewModel.uiEffects.first())
      .isEqualTo(HomeScreenMapContainerUiEffect.ShowError(R.string.no_tasks_error))
  }

  @Test
  fun `onCollectData emits ShowDataSharingTerms when terms not yet accepted`() =
    runWithTestDispatcher {
      val cardData = AdHocDataCollectionButtonData(canCollectData = true, job = ADHOC_JOB)

      viewModel.onCollectData(cardData)
      advanceUntilIdle()

      assertThat(viewModel.uiEffects.first())
        .isEqualTo(
          HomeScreenMapContainerUiEffect.ShowDataSharingTerms(cardData, DATA_SHARING_TERMS)
        )
    }

  @Test
  fun `onCollectData emits NavigateToDataCollection when terms already accepted`() =
    runWithTestDispatcher {
      viewModel.grantDataSharingConsent()
      val cardData = AdHocDataCollectionButtonData(canCollectData = true, job = ADHOC_JOB)

      viewModel.onCollectData(cardData)
      advanceUntilIdle()

      assertThat(viewModel.uiEffects.first())
        .isEqualTo(HomeScreenMapContainerUiEffect.NavigateToDataCollection(cardData))
    }

  @Test
  fun `onCollectData emits ShowError when data sharing terms are invalid`() =
    runWithTestDispatcher {
      val survey =
        SURVEY.copy(
          id = "INVALID_TERMS_SURVEY",
          dataSharingTerms = Survey.DataSharingTerms.Custom(""),
        )
      remoteDataStore.surveys = listOf(survey)
      activateSurvey(survey.id)
      advanceUntilIdle()
      val cardData = AdHocDataCollectionButtonData(canCollectData = true, job = ADHOC_JOB)

      viewModel.onCollectData(cardData)
      advanceUntilIdle()

      assertThat(viewModel.uiEffects.first())
        .isEqualTo(HomeScreenMapContainerUiEffect.ShowError(R.string.invalid_data_sharing_terms))
    }

  @Test
  fun `showDataCollectionHint emits ShowInfo for read-only survey with no LOIs`() =
    runWithTestDispatcher {
      val readOnlySurvey = SURVEY.copy(id = "READ_ONLY_SURVEY", jobMap = mapOf(JOB.id to JOB))
      whenever(loiRepository.hasValidLois(readOnlySurvey.id)).thenReturn(false)
      remoteDataStore.surveys = listOf(readOnlySurvey)
      activateSurvey(readOnlySurvey.id)
      advanceUntilIdle()

      viewModel.showDataCollectionHint()
      advanceUntilIdle()

      assertThat(viewModel.uiEffects.first())
        .isEqualTo(HomeScreenMapContainerUiEffect.ShowInfo(R.string.read_only_data_collection_hint))
    }

  @Test
  fun `onLoiReportAction emits ShowError when no LOI is selected`() = runWithTestDispatcher {
    // No LOI is selected, so there is no report to export.
    viewModel.onLoiReportAction(LoiReportAction.OnShareClicked(FakeDataGenerator.newSubmission()))
    advanceUntilIdle()

    assertThat(viewModel.uiEffects.first())
      .isEqualTo(HomeScreenMapContainerUiEffect.ShowError(R.string.unexpected_error))
  }

  /** Clicks a feature while the state is being observed, as it is whenever the map is shown. */
  private suspend fun TestScope.stateAfterClicking(feature: Feature): JobMapComponentState {
    val states = viewModel.jobMapComponentState.launchIn(this)
    advanceUntilIdle()
    shadowOf(Looper.getMainLooper()).idle()
    advanceUntilIdle()
    viewModel.onFeatureClicked(setOf(feature))
    return viewModel.processJobMapComponentState().first().also { states.cancel() }
  }

  companion object {
    private val BOUNDS = Bounds(Coordinates(-1.0, -1.0), Coordinates(1.0, 1.0))
    private val BOUNDS_WITHOUT_LOIS = Bounds(Coordinates(10.0, 10.0), Coordinates(20.0, 20.0))
    private val ONE_HECTARE_POLYGON =
      Polygon(
        LinearRing(
          listOf(
            Coordinates(0.0, 0.0),
            Coordinates(0.0, 0.0009),
            Coordinates(0.0009, 0.0009),
            Coordinates(0.0009, 0.0),
            Coordinates(0.0, 0.0),
          )
        )
      )
    val CAMERA_POSITION =
      CameraPosition(
        coordinates = LOCATION_OF_INTEREST.geometry.center(),
        zoomLevel = 16f,
        bounds = BOUNDS,
      )
  }
}
