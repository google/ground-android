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
package org.groundplatform.android.repository

import javax.inject.Inject
import javax.inject.Singleton
import org.groundplatform.android.data.local.LocalValueStore
import org.groundplatform.android.data.local.stores.LocalSubmissionStore
import org.groundplatform.android.data.sync.MutationSyncWorkManager
import org.groundplatform.android.data.uuid.OfflineUuidGenerator
import org.groundplatform.domain.model.Survey
import org.groundplatform.domain.model.locationofinterest.LocationOfInterest
import org.groundplatform.domain.model.mutation.Mutation
import org.groundplatform.domain.model.mutation.Mutation.SyncStatus
import org.groundplatform.domain.model.mutation.SubmissionMutation
import org.groundplatform.domain.model.submission.DraftSubmission
import org.groundplatform.domain.model.submission.ValueDelta
import org.groundplatform.domain.repository.LocationOfInterestRepositoryInterface
import org.groundplatform.domain.repository.SubmissionRepositoryInterface
import org.groundplatform.domain.repository.UserRepositoryInterface
import timber.log.Timber

@Singleton
class SubmissionRepository
@Inject
constructor(
  private val localSubmissionStore: LocalSubmissionStore,
  private val localValueStore: LocalValueStore,
  private val locationOfInterestRepository: LocationOfInterestRepositoryInterface,
  private val mutationSyncWorkManager: MutationSyncWorkManager,
  private val userRepository: UserRepositoryInterface,
  private val uuidGenerator: OfflineUuidGenerator,
) : SubmissionRepositoryInterface {
  override suspend fun saveSubmission(
    surveyId: String,
    locationOfInterestId: String,
    deltas: List<ValueDelta>,
    collectionId: String,
  ) {
    val newId = uuidGenerator.generateUuid()
    val userId = userRepository.getAuthenticatedUser().id
    val job = locationOfInterestRepository.getOfflineLoi(surveyId, locationOfInterestId)?.job
    job?.let {
      val mutation =
        SubmissionMutation(
          job = job,
          submissionId = newId,
          deltas = deltas,
          type = Mutation.Type.CREATE,
          syncStatus = SyncStatus.PENDING,
          surveyId = surveyId,
          locationOfInterestId = locationOfInterestId,
          userId = userId,
          collectionId = collectionId,
        )
      applyAndEnqueue(mutation)
    } ?: run { Timber.w("Job not found for survey $surveyId and LOI $locationOfInterestId") }
  }

  override suspend fun getDraftSubmission(survey: Survey): DraftSubmission? {
    val draftId = localValueStore.draftSubmissionId
    val draft =
      if (draftId.isNullOrEmpty()) null
      else localSubmissionStore.getDraftSubmission(draftSubmissionId = draftId, survey = survey)
    if (draft != null && draft.surveyId != survey.id) {
      Timber.e("Skipping draft submission, survey id doesn't match")
      return null
    }
    return draft
  }

  override suspend fun getDraftSubmissionForSession(
    survey: Survey,
    jobId: String,
    loiId: String?,
  ): DraftSubmission? =
    getDraftSubmission(survey)?.takeIf { it.jobId == jobId && it.loiId == loiId }

  override suspend fun countDraftSubmissions() = localSubmissionStore.countDraftSubmissions()

  override suspend fun saveDraftSubmission(
    jobId: String,
    loiId: String?,
    surveyId: String,
    deltas: List<ValueDelta>,
    loiName: String?,
    currentTaskId: String,
  ) {
    val newId = uuidGenerator.generateUuid()
    val draft = DraftSubmission(newId, jobId, loiId, loiName, surveyId, deltas, currentTaskId)
    localSubmissionStore.saveDraftSubmission(draftSubmission = draft)
    localValueStore.draftSubmissionId = newId
  }

  override suspend fun deleteDraftSubmission() {
    localSubmissionStore.deleteDraftSubmissions()
    localValueStore.draftSubmissionId = null
  }

  private suspend fun applyAndEnqueue(mutation: SubmissionMutation) {
    localSubmissionStore.applyAndEnqueue(mutation)
    mutationSyncWorkManager.enqueueSyncWorker()
  }

  override suspend fun getTotalSubmissionCount(loi: LocationOfInterest) =
    loi.submissionCount + getPendingCreateCount(loi.id) - getPendingDeleteCount(loi.id)

  override suspend fun getPendingCreateCount(loiId: String) =
    localSubmissionStore.getPendingCreateCount(loiId)

  override suspend fun getPendingSubmissionCounts(surveyId: String) =
    localSubmissionStore.getPendingSubmissionCounts(surveyId)

  private suspend fun getPendingDeleteCount(loiId: String) =
    localSubmissionStore.getPendingDeleteCount(loiId)

  override suspend fun getSubmissions(loi: LocationOfInterest) =
    localSubmissionStore.getSubmissions(loi, loi.job.id)
}
