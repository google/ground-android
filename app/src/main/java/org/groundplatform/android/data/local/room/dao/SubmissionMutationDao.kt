/*
 * Copyright 2019 Google LLC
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
package org.groundplatform.android.data.local.room.dao

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow
import org.groundplatform.android.data.local.room.entity.SubmissionMutationEntity
import org.groundplatform.android.data.local.room.fields.MutationEntitySyncStatus
import org.groundplatform.android.data.local.room.fields.MutationEntityType

data class LoiSubmissionCount(val loiId: String, val count: Int)

/** Data access object for database operations related to [SubmissionMutationEntity]. */
@Dao
interface SubmissionMutationDao : BaseDao<SubmissionMutationEntity> {
  @Query("SELECT * FROM submission_mutation")
  fun getAllMutationsFlow(): Flow<List<SubmissionMutationEntity>>

  @Query(
    "SELECT * FROM submission_mutation " +
      "WHERE location_of_interest_id = :locationOfInterestId AND state IN (:allowedStates)"
  )
  suspend fun findByLocationOfInterestId(
    locationOfInterestId: String,
    vararg allowedStates: MutationEntitySyncStatus,
  ): List<SubmissionMutationEntity>

  @Query(
    "SELECT COUNT(*) FROM submission_mutation " +
      "WHERE location_of_interest_id = :loiId AND state IN (:allowedStates) " +
      "AND type = :mutationType"
  )
  suspend fun getSubmissionMutationCount(
    loiId: String,
    mutationType: MutationEntityType,
    vararg allowedStates: MutationEntitySyncStatus,
  ): Int

  /** Returns the number of creates minus the number of deletes for each LOI that has either. */
  @Query(
    "SELECT location_of_interest_id AS loiId, " +
      "SUM(CASE WHEN type = :createType THEN 1 ELSE -1 END) AS count " +
      "FROM submission_mutation " +
      "WHERE survey_id = :surveyId AND state = :state AND type IN (:createType, :deleteType) " +
      "GROUP BY location_of_interest_id"
  )
  suspend fun getNetSubmissionCounts(
    surveyId: String,
    createType: MutationEntityType,
    deleteType: MutationEntityType,
    state: MutationEntitySyncStatus,
  ): List<LoiSubmissionCount>

  @Query(
    "SELECT * FROM submission_mutation " +
      "WHERE submission_id = :submissionId AND state IN (:allowedStates)"
  )
  suspend fun findBySubmissionId(
    submissionId: String,
    vararg allowedStates: MutationEntitySyncStatus,
  ): List<SubmissionMutationEntity>

  @Query(
    "SELECT * FROM submission_mutation " +
      "WHERE location_of_interest_id = :locationOfInterestId AND state IN (:allowedStates)"
  )
  fun findByLoiIdFlow(
    locationOfInterestId: String,
    vararg allowedStates: MutationEntitySyncStatus,
  ): Flow<List<SubmissionMutationEntity>>
}
