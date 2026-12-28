/*
 * Copyright 2023 Google LLC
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
package org.groundplatform.android.data.local.room.stores

import androidx.room.withTransaction
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.flow.receiveAsFlow
import org.groundplatform.android.data.local.room.LocalDataStoreException
import org.groundplatform.android.data.local.room.LocalDatabase
import org.groundplatform.android.data.local.room.converter.toLocalDataStoreObject
import org.groundplatform.android.data.local.room.converter.toModelObject
import org.groundplatform.android.data.local.room.dao.LocationOfInterestDao
import org.groundplatform.android.data.local.room.dao.LocationOfInterestMutationDao
import org.groundplatform.android.data.local.room.dao.MAX_SQL_VARIABLES
import org.groundplatform.android.data.local.room.dao.insertOrUpdate
import org.groundplatform.android.data.local.room.entity.LocationOfInterestMutationEntity
import org.groundplatform.android.data.local.room.fields.EntityDeletionState
import org.groundplatform.android.data.local.room.fields.MutationEntitySyncStatus
import org.groundplatform.android.data.local.room.fields.MutationEntityType
import org.groundplatform.android.data.local.stores.LocalLocationOfInterestStore
import org.groundplatform.android.util.Debug.logOnFailure
import org.groundplatform.domain.model.Survey
import org.groundplatform.domain.model.locationofinterest.LocationOfInterest
import org.groundplatform.domain.model.mutation.LocationOfInterestMutation
import org.groundplatform.domain.model.mutation.Mutation
import timber.log.Timber

/** Manages access to [LocationOfInterest] objects persisted in local storage. */
@Singleton
class RoomLocationOfInterestStore @Inject internal constructor() : LocalLocationOfInterestStore {
  @Inject lateinit var locationOfInterestDao: LocationOfInterestDao
  @Inject lateinit var locationOfInterestMutationDao: LocationOfInterestMutationDao
  @Inject lateinit var userStore: RoomUserStore
  @Inject lateinit var localDatabase: LocalDatabase

  /**
   * IDs of LOIs which may have been updated in place. Unbounded, so that writers never wait for
   * observers which are still loading.
   */
  private val writtenLoiIds = MutableSharedFlow<Set<String>>(extraBufferCapacity = Int.MAX_VALUE)

  override suspend fun getLoiCount(surveyId: String): Int =
    locationOfInterestDao.countByDeletionState(surveyId, EntityDeletionState.DEFAULT)

  override fun getValidLois(survey: Survey): Flow<Set<LocationOfInterest>> = flow {
    coroutineScope {
      val writtenIds = writtenLoiIds.onSubscription { emit(setOf()) }.produceIn(this)
      // Only start loading once subscribed, so that no update made in the meantime is missed.
      writtenIds.receive()
      val changes =
        merge(
            writtenIds.receiveAsFlow(),
            locationOfInterestDao.observeWrites(survey.id).map { setOf() },
          )
          .buffer(Channel.UNLIMITED)
          .produceIn(this)

      var lois: Map<String, LocationOfInterest?>? = null
      while (true) {
        val updatedLois = refresh(survey, lois.orEmpty(), changes.receiveAllPending())
        if (updatedLois != lois) {
          lois = updatedLois
          emit(updatedLois.values.filterNotNull().toSet())
        }
      }
    }
  }

  /**
   * Brings [current] up to date with the local db, reading only LOIs which are missing from it or
   * in [writtenIds], since reading all LOIs of a large survey is slow. LOIs which can't be
   * converted are mapped to null.
   */
  private suspend fun refresh(
    survey: Survey,
    current: Map<String, LocationOfInterest?>,
    writtenIds: Set<String>,
  ): Map<String, LocationOfInterest?> {
    val validIds = locationOfInterestDao.getIds(survey.id, EntityDeletionState.DEFAULT)
    val updated = LinkedHashMap<String, LocationOfInterest?>(current)
    updated.keys.retainAll(validIds.toSet())
    validIds
      .filter { it !in current || it in writtenIds }
      .chunked(MAX_SQL_VARIABLES)
      .forEach { ids ->
        locationOfInterestDao.getByIds(ids).forEach { entity ->
          val loi = logOnFailure { entity.toModelObject(survey) }
          // Keep the existing instance if equal, since the map may be holding on to its geometry.
          if (entity.id !in updated || updated[entity.id] != loi) updated[entity.id] = loi
        }
      }
    return updated
  }

  /** Waits for an element, then returns it combined with all others already available. */
  private suspend fun ReceiveChannel<Set<String>>.receiveAllPending(): Set<String> {
    val pending = receive().toMutableSet()
    while (true) pending += tryReceive().getOrNull() ?: return pending
  }

  /** Runs [write] and lets observers know that the LOIs with the given IDs may have changed. */
  private suspend fun writeLois(ids: Set<String>, write: suspend () -> Unit) {
    try {
      write()
    } finally {
      writtenLoiIds.tryEmit(ids)
    }
  }

  override suspend fun getLocationOfInterest(
    survey: Survey,
    locationOfInterestId: String,
  ): LocationOfInterest? =
    locationOfInterestDao.findById(locationOfInterestId)?.toModelObject(survey)

  // TODO: Apply pending local mutations before saving.
  // Issue URL: https://github.com/google/ground-android/issues/706
  override suspend fun merge(model: LocationOfInterest) {
    writeLois(setOf(model.id)) {
      locationOfInterestDao.insertOrUpdate(model.toLocalDataStoreObject())
    }
  }

  override suspend fun enqueue(mutation: LocationOfInterestMutation) =
    locationOfInterestMutationDao.insert(mutation.toLocalDataStoreObject())

  override suspend fun apply(mutation: LocationOfInterestMutation) {
    when (mutation.type) {
      Mutation.Type.CREATE,
      Mutation.Type.UPDATE -> {
        val user = userStore.getUser(mutation.userId)
        val entity = mutation.toLocalDataStoreObject(user)
        writeLois(setOf(entity.id)) { locationOfInterestDao.insertOrUpdate(entity) }
      }
      Mutation.Type.DELETE -> {
        val loiId = mutation.locationOfInterestId
        val entity = checkNotNull(locationOfInterestDao.findById(loiId))
        locationOfInterestDao.update(entity.copy(deletionState = EntityDeletionState.DELETED))
      }
      Mutation.Type.UNKNOWN -> {
        throw LocalDataStoreException("Unknown Mutation.Type")
      }
    }
  }

  override suspend fun applyAndEnqueue(mutation: LocationOfInterestMutation) {
    apply(mutation)
    enqueue(mutation)
  }

  override suspend fun updateAll(mutations: List<LocationOfInterestMutation>) {
    locationOfInterestMutationDao.updateAll(toLocationOfInterestMutationEntities(mutations))
  }

  private fun toLocationOfInterestMutationEntities(
    mutations: List<LocationOfInterestMutation>
  ): List<LocationOfInterestMutationEntity> = mutations.map { it.toLocalDataStoreObject() }

  override suspend fun deleteLocationOfInterest(locationOfInterestId: String) {
    Timber.d("Deleting local location of interest : $locationOfInterestId")
    locationOfInterestDao.findById(locationOfInterestId)?.let { locationOfInterestDao.delete(it) }
  }

  override suspend fun safeDeleteLocalLoi(locationOfInterestId: String) {
    // One transaction, so a mutation saved right now can't be cascaded away by the delete.
    localDatabase.withTransaction {
      val pending =
        locationOfInterestMutationDao.getMutations(
          locationOfInterestId,
          MutationEntitySyncStatus.PENDING,
          MutationEntitySyncStatus.IN_PROGRESS,
        )
      if (pending.isEmpty()) deleteLocationOfInterest(locationOfInterestId)
    }
  }

  override fun getAllSurveyMutations(survey: Survey): Flow<List<LocationOfInterestMutation>> =
    locationOfInterestMutationDao.getAllMutationsFlow().map { mutations ->
      mutations.filter { it.surveyId == survey.id }.map { it.toModelObject() }
    }

  override fun getAllMutationsFlow(): Flow<List<LocationOfInterestMutation>> =
    locationOfInterestMutationDao.getAllMutationsFlow().map { mutations ->
      mutations.map { it.toModelObject() }
    }

  override suspend fun findByLocationOfInterestId(
    id: String,
    vararg states: MutationEntitySyncStatus,
  ): List<LocationOfInterestMutationEntity> =
    locationOfInterestMutationDao.getMutations(id, *states)

  override suspend fun insertOrUpdate(loi: LocationOfInterest) {
    require(!loi.geometry.isEmpty()) { "Cannot save LOI with empty geometry" }
    writeLois(setOf(loi.id)) { locationOfInterestDao.insertOrUpdate(loi.toLocalDataStoreObject()) }
  }

  override suspend fun insertOrUpdateAll(lois: List<LocationOfInterest>) {
    val entities = lois.map {
      require(!it.geometry.isEmpty()) { "Cannot save LOI ${it.id} with empty geometry" }
      it.toLocalDataStoreObject()
    }
    writeLois(entities.map { it.id }.toSet()) { locationOfInterestDao.upsertAll(entities) }
  }

  override suspend fun countPendingCreatedLois(surveyId: String): Int =
    locationOfInterestMutationDao.countLocationOfInterestIds(
      surveyId,
      MutationEntityType.CREATE,
      MutationEntitySyncStatus.PENDING,
      MutationEntitySyncStatus.IN_PROGRESS,
    )

  override suspend fun deleteNotIn(surveyId: String, ids: Collection<String>) {
    val idsToKeep = ids.toSet()
    localDatabase.withTransaction {
      locationOfInterestDao
        .getIds(surveyId)
        .filterNot { it in idsToKeep }
        .chunked(MAX_SQL_VARIABLES)
        .forEach { locationOfInterestDao.deleteByIds(it) }
    }
  }
}
