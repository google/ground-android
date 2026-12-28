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
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.groundplatform.android.data.local.room.entity.LocationOfInterestEntity
import org.groundplatform.android.data.local.room.fields.EntityDeletionState

/** Provides low-level read/write operations of [LocationOfInterestEntity] to/from the local db. */
@Dao
interface LocationOfInterestDao : BaseDao<LocationOfInterestEntity> {

  /** Inserts or updates all the given LOIs in a single transaction. */
  @Upsert suspend fun upsertAll(entities: List<LocationOfInterestEntity>)

  @Query("SELECT id FROM location_of_interest WHERE survey_id = :surveyId")
  suspend fun getIds(surveyId: String): List<String>

  /** Deletes the LOIs with the given IDs. Callers must respect [MAX_SQL_VARIABLES]. */
  @Query("DELETE FROM location_of_interest WHERE id IN (:ids)")
  suspend fun deleteByIds(ids: List<String>)

  @Query(
    "SELECT id FROM location_of_interest WHERE survey_id = :surveyId AND state = :deletionState"
  )
  suspend fun getIds(surveyId: String, deletionState: EntityDeletionState): List<String>

  /** Emits the number of LOIs of the survey now and again whenever any LOI is written. */
  @Query("SELECT COUNT(*) FROM location_of_interest WHERE survey_id = :surveyId")
  fun observeWrites(surveyId: String): Flow<Int>

  /**
   * Returns the LOIs with the given IDs. Runs in a transaction to ensure consistent reads across
   * cursor windows. Callers must respect [MAX_SQL_VARIABLES].
   */
  @Transaction
  @Query("SELECT * FROM location_of_interest WHERE id IN (:ids)")
  suspend fun getByIds(ids: List<String>): List<LocationOfInterestEntity>

  @Query(
    "SELECT COUNT(*) from location_of_interest WHERE survey_id = :surveyId AND state = :deletionState"
  )
  suspend fun countByDeletionState(surveyId: String, deletionState: EntityDeletionState): Int

  @Query("SELECT * FROM location_of_interest WHERE id = :id")
  suspend fun findById(id: String): LocationOfInterestEntity?
}
