/*
 * Copyright 2020 Google LLC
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
package org.groundplatform.android.data.local

import app.cash.turbine.ReceiveTurbine
import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import dagger.hilt.android.testing.HiltAndroidTest
import javax.inject.Inject
import kotlin.test.assertFailsWith
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.advanceUntilIdle
import org.groundplatform.android.BaseHiltTest
import org.groundplatform.android.FakeData
import org.groundplatform.android.FakeData.FAKE_GENERAL_ACCESS
import org.groundplatform.android.data.local.room.LocalDataStoreException
import org.groundplatform.android.data.local.room.converter.formatVertices
import org.groundplatform.android.data.local.room.converter.parseVertices
import org.groundplatform.android.data.local.room.converter.toLocalDataStoreObject
import org.groundplatform.android.data.local.room.dao.LocationOfInterestDao
import org.groundplatform.android.data.local.room.dao.MAX_SQL_VARIABLES
import org.groundplatform.android.data.local.room.entity.LocationOfInterestEntity
import org.groundplatform.android.data.local.room.fields.EntityDeletionState
import org.groundplatform.android.data.local.room.fields.MutationEntitySyncStatus
import org.groundplatform.android.data.local.room.stores.RoomLocationOfInterestStore
import org.groundplatform.android.data.local.stores.LocalLocationOfInterestStore
import org.groundplatform.android.data.local.stores.LocalSubmissionStore
import org.groundplatform.android.data.local.stores.LocalSurveyStore
import org.groundplatform.android.data.local.stores.LocalUserStore
import org.groundplatform.domain.model.Survey
import org.groundplatform.domain.model.User
import org.groundplatform.domain.model.geometry.Coordinates
import org.groundplatform.domain.model.geometry.LineString
import org.groundplatform.domain.model.geometry.LinearRing
import org.groundplatform.domain.model.geometry.Point
import org.groundplatform.domain.model.geometry.Polygon
import org.groundplatform.domain.model.job.Job
import org.groundplatform.domain.model.job.Style
import org.groundplatform.domain.model.locationofinterest.LocationOfInterest
import org.groundplatform.domain.model.mutation.Mutation
import org.groundplatform.domain.model.mutation.Mutation.SyncStatus
import org.groundplatform.domain.model.mutation.SubmissionMutation
import org.groundplatform.domain.model.submission.TextTaskData
import org.groundplatform.domain.model.submission.ValueDelta
import org.groundplatform.domain.model.task.Task
import org.groundplatform.testing.FakeDataGenerator
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@HiltAndroidTest
@RunWith(RobolectricTestRunner::class)
class LocalLocationOfInterestStoreTest : BaseHiltTest() {

  @Inject lateinit var localLoiStore: LocalLocationOfInterestStore
  @Inject lateinit var localSurveyStore: LocalSurveyStore
  @Inject lateinit var localUserStore: LocalUserStore
  @Inject lateinit var localSubmissionStore: LocalSubmissionStore
  @Inject lateinit var localValueStore: LocalValueStore

  @Inject lateinit var locationOfInterestDao: LocationOfInterestDao

  @Test
  fun `apply and enqueue when inserts loi`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)

    localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)

    assertThat(
        localLoiStore
          .getLocationOfInterest(TEST_SURVEY, TEST_LOI_MUTATION.locationOfInterestId)
          ?.geometry
      )
      .isEqualTo(TEST_POINT)
  }

  @Test
  fun `apply and enqueue when inserts mutation`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)

    localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)
    advanceUntilIdle()

    localLoiStore.getAllSurveyMutations(TEST_SURVEY).test {
      assertThat(expectMostRecentItem()).isEqualTo(listOf(TEST_LOI_MUTATION))
    }
  }

  @Test
  fun `apply and enqueue when insert polygon loi`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)

    localLoiStore.applyAndEnqueue(TEST_POLYGON_LOI_MUTATION)

    assertThat(
        localLoiStore
          .getLocationOfInterest(TEST_SURVEY, TEST_POLYGON_LOI_MUTATION.locationOfInterestId)
          ?.geometry
      )
      .isEqualTo(TEST_POLYGON_LOI_MUTATION.geometry)
  }

  @Test
  fun `apply and enqueue when enqueues polygon loi mutation`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.applyAndEnqueue(TEST_POLYGON_LOI_MUTATION)

    localLoiStore.getAllSurveyMutations(TEST_SURVEY).test {
      assertThat(expectMostRecentItem()).isEqualTo(listOf(TEST_POLYGON_LOI_MUTATION))
    }
  }

  @Test
  fun `find locations of interest`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)

    val loi = localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)

    localLoiStore.getValidLois(TEST_SURVEY).test {
      assertThat(expectMostRecentItem()).isEqualTo(setOf(loi))
    }
  }

  @Test
  fun `getLoiCount returns 0 when no LOIs exist`() = runWithTestDispatcher {
    assertThat(localLoiStore.getLoiCount(TEST_SURVEY.id)).isEqualTo(0)
  }

  @Test
  fun `getLoiCount returns count when LOIs exist`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)

    assertThat(localLoiStore.getLoiCount(TEST_SURVEY.id)).isEqualTo(1)
  }

  @Test
  fun `merge loi`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)
    val loi = localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)!!
    val newLoi = loi.copy(geometry = TEST_POINT_2)
    localLoiStore.merge(newLoi)
    val newLoi2 = localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)
    assertThat(newLoi2?.geometry).isEqualTo(TEST_POINT_2)
  }

  @Test
  fun `merge polygon loi`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.applyAndEnqueue(TEST_POLYGON_LOI_MUTATION)
    val loi = localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)!!
    val newLoi = loi.copy(geometry = Polygon(LinearRing(TEST_POLYGON_2)))
    localLoiStore.merge(newLoi)
    val newLoi2 = localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)
    assertThat((newLoi2?.geometry as? Polygon)?.shell?.coordinates).isEqualTo(TEST_POLYGON_2)
  }

  @Test
  fun `delete loi`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)
    localSubmissionStore.applyAndEnqueue(TEST_SUBMISSION_MUTATION)

    // Assert that one LOI is streamed.
    val loi = localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)!!
    localLoiStore.getValidLois(TEST_SURVEY).test {
      assertThat(expectMostRecentItem()).isEqualTo(setOf(loi))
    }
    val mutation = TEST_LOI_MUTATION.copy(id = null, type = Mutation.Type.DELETE)

    // Calling applyAndEnqueue marks the local LOI as deleted.
    localLoiStore.applyAndEnqueue(mutation)

    // Verify that local entity exists but its state is updated to DELETED.
    assertThat(locationOfInterestDao.findById(FakeData.LOI_ID)?.deletionState)
      .isEqualTo(EntityDeletionState.DELETED)

    // Verify that the local LOI is now removed from the latest LOI stream.
    localLoiStore.getValidLois(TEST_SURVEY).test { assertThat(expectMostRecentItem()).isEmpty() }

    // After successful remote sync, delete LOI is called by LocalMutationSyncWorker.
    localLoiStore.deleteLocationOfInterest(FakeData.LOI_ID)

    // Verify that the LOI doesn't exist anymore
    assertThat(localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)).isNull()

    // Verify that the linked submission is also deleted.
    assertFailsWith<LocalDataStoreException> {
      localSubmissionStore.getSubmission(loi, "submission id")
    }
  }

  @Test
  fun safeDeleteLocalLoi() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    // Saved straight to the db, so nothing is queued for upload.
    localLoiStore.insertOrUpdate(FakeData.LOCATION_OF_INTEREST)

    localLoiStore.safeDeleteLocalLoi(FakeData.LOI_ID)

    assertThat(localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)).isNull()
  }

  @Test
  fun `deleteUnlessPendingUpload keeps an loi whose changes are still waiting`() =
    runWithTestDispatcher {
      localUserStore.insertOrUpdateUser(TEST_USER)
      localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
      localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)

      localLoiStore.safeDeleteLocalLoi(FakeData.LOI_ID)

      assertThat(localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)).isNotNull()
    }

  @Test
  fun `parse vertices when empty string`() {
    assertThat(parseVertices("")).isEqualTo(listOf<Any>())
  }

  @Test
  fun `format vertices when empty list`() {
    assertThat(formatVertices(listOf())).isNull()
  }

  @Test
  fun `terms of service accepted`() {
    localValueStore.isTermsOfServiceAccepted = true
    assertThat(localValueStore.isTermsOfServiceAccepted).isTrue()
  }

  @Test
  fun `terms of service not accepted`() {
    assertThat(localValueStore.isTermsOfServiceAccepted).isFalse()
  }

  @Test
  fun `getValidLois returns all LOIs including those with empty polygon coordinates`() =
    runWithTestDispatcher {
      localUserStore.insertOrUpdateUser(TEST_USER)
      localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)

      // Insert a valid LOI
      localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)

      // Directly insert an invalid LOI with empty coordinates (bypassing validation)
      val invalidLoi =
        FakeData.LOCATION_OF_INTEREST.copy(
          id = "invalid-loi-id",
          geometry = Polygon(LinearRing(emptyList())),
          surveyId = TEST_SURVEY.id,
          job = TEST_JOB,
        )
      // Use DAO directly to bypass validation
      locationOfInterestDao.insert(invalidLoi.toLocalDataStoreObject())

      // Verify that both LOIs are returned (store doesn't filter, repository does)
      localLoiStore.getValidLois(TEST_SURVEY).test {
        val lois = expectMostRecentItem()
        assertThat(lois.size).isEqualTo(2)
        assertThat(lois.map { it.id }).containsExactly(FakeData.LOI_ID, "invalid-loi-id")
      }
    }

  @Test
  fun `getValidLois streams the surviving LOIs after a bulk delete`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    val ids = (1..100).map { "loi-$it" }
    localLoiStore.insertOrUpdateAll(ids.map { testLoi(it) })

    localLoiStore.getValidLois(TEST_SURVEY).test {
      assertThat(expectMostRecentItem().map { it.id }).containsExactlyElementsIn(ids)

      // Simulate a re-sync dropping most LOIs while the stream is being observed.
      localLoiStore.deleteNotIn(TEST_SURVEY.id, listOf("loi-1"))

      assertThat(expectMostRecentItem().map { it.id }).containsExactly("loi-1")
    }
  }

  @Test
  fun `getValidLois reads only the LOIs that changed`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdateAll(listOf(testLoi("old"), testLoi("updated")))
    val readIds = mutableListOf<Set<String>>()

    withDao(recordingDao { readIds += it.toSet() }) {
      localLoiStore.getValidLois(TEST_SURVEY).test {
        awaitLoisUntil { it.size == 2 }
        readIds.clear()

        localLoiStore.insertOrUpdateAll(
          listOf(testLoi("updated", customId = "new name"), testLoi("added"))
        )

        val lois = awaitLoisUntil { lois ->
          lois.size == 3 && lois.any { it.customId == "new name" }
        }
        assertThat(lois.map { it.id }).containsExactly("old", "updated", "added")
        assertThat(readIds.flatten().toSet()).containsExactly("updated", "added")
        cancelAndIgnoreRemainingEvents()
      }
    }
  }

  @Test
  fun `getValidLois streams every kind of change`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdate(testLoi("other"))

    localLoiStore.getValidLois(TEST_SURVEY).test {
      awaitLoisUntil { it.map { loi -> loi.id } == listOf("other") }

      localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)
      val added = awaitLoisUntil { it.size == 2 }.single { it.id == FakeData.LOI_ID }

      localLoiStore.applyAndEnqueue(
        TEST_LOI_MUTATION.copy(id = null, type = Mutation.Type.UPDATE, geometry = TEST_POINT_2)
      )
      awaitLoisUntil { lois -> lois.any { it.id == added.id && it.geometry == TEST_POINT_2 } }

      localLoiStore.merge(added.copy(customId = "merged"))
      awaitLoisUntil { lois -> lois.any { it.customId == "merged" } }

      localLoiStore.insertOrUpdate(added.copy(customId = "saved"))
      awaitLoisUntil { lois -> lois.any { it.customId == "saved" } }

      localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION.copy(id = null, type = Mutation.Type.DELETE))
      awaitLoisUntil { it.map { loi -> loi.id } == listOf("other") }

      localLoiStore.deleteLocationOfInterest("other")
      awaitLoisUntil { it.isEmpty() }
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `getValidLois drops LOIs deleted along with their survey`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdate(testLoi("loi"))

    localLoiStore.getValidLois(TEST_SURVEY).test {
      awaitLoisUntil { it.size == 1 }

      localSurveyStore.deleteSurvey(TEST_SURVEY)

      awaitLoisUntil { it.isEmpty() }
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `getValidLois includes an update made during the first load`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdate(testLoi("loi"))
    var isFirstRead = true

    withDao(
      object : LocationOfInterestDao by locationOfInterestDao {
        override suspend fun getByIds(ids: List<String>): List<LocationOfInterestEntity> {
          val stale = locationOfInterestDao.getByIds(ids)
          if (isFirstRead) {
            isFirstRead = false
            localLoiStore.insertOrUpdate(testLoi("loi", customId = "updated"))
          }
          return stale
        }
      }
    ) {
      localLoiStore.getValidLois(TEST_SURVEY).test {
        awaitLoisUntil { lois -> lois.any { it.customId == "updated" } }
        cancelAndIgnoreRemainingEvents()
      }
    }
  }

  @Test
  fun `getValidLois doesn't emit when LOIs are saved without changes`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdate(testLoi("loi"))
    val stored = localLoiStore.getLocationOfInterest(TEST_SURVEY, "loi")!!

    localLoiStore.getValidLois(TEST_SURVEY).test {
      awaitLoisUntil { it.size == 1 }

      localLoiStore.insertOrUpdate(stored)
      localLoiStore.insertOrUpdate(testLoi("added"))

      // The next item is already the one with the added LOI.
      assertThat(awaitItem().map { it.id }).containsExactly("loi", "added")
      cancelAndIgnoreRemainingEvents()
    }
  }

  @Test
  fun `insertOrUpdate throws exception when attempting to save LOI with empty polygon coordinates`() =
    runWithTestDispatcher {
      localUserStore.insertOrUpdateUser(TEST_USER)
      localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)

      val invalidLoi =
        FakeData.LOCATION_OF_INTEREST.copy(
          geometry = Polygon(LinearRing(emptyList())),
          surveyId = TEST_SURVEY.id,
          job = TEST_JOB,
        )

      assertFailsWith<IllegalArgumentException> { localLoiStore.insertOrUpdate(invalidLoi) }
    }

  @Test
  fun `deleteNotIn deletes in chunks small enough for SQLite to bind`() = runWithTestDispatcher {
    val ids = (1..MAX_SQL_VARIABLES * 2 + 1).map { "loi-$it" }
    val chunkSizes = mutableListOf<Int>()

    withDao(
      object : LocationOfInterestDao by locationOfInterestDao {
        override suspend fun getIds(surveyId: String) = ids

        override suspend fun deleteByIds(ids: List<String>) {
          chunkSizes.add(ids.size)
        }
      }
    ) {
      localLoiStore.deleteNotIn(TEST_SURVEY.id, emptyList())
    }

    assertThat(chunkSizes.sum()).isEqualTo(ids.size)
    assertThat(chunkSizes.max()).isAtMost(MAX_SQL_VARIABLES)
  }

  @Test
  fun `deleteNotIn deletes LOIs missing from the given list`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdate(testLoi("keep"))
    localLoiStore.insertOrUpdate(testLoi("drop"))

    localLoiStore.deleteNotIn(TEST_SURVEY.id, listOf("keep"))

    assertThat(localLoiStore.getValidLois(TEST_SURVEY).first().map { it.id })
      .containsExactly("keep")
  }

  @Test
  fun `deleteNotIn leaves LOIs of other surveys untouched`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localSurveyStore.insertOrUpdateSurvey(OTHER_SURVEY)
    localLoiStore.insertOrUpdate(testLoi("mine"))
    localLoiStore.insertOrUpdate(testLoi("theirs", surveyId = OTHER_SURVEY.id))

    localLoiStore.deleteNotIn(TEST_SURVEY.id, emptyList())

    assertThat(localLoiStore.getLoiCount(TEST_SURVEY.id)).isEqualTo(0)
    assertThat(localLoiStore.getLoiCount(OTHER_SURVEY.id)).isEqualTo(1)
  }

  @Test
  fun `countPendingCreatedLois counts an loi with unsynced changes once`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdate(testLoi("queued"))
    localLoiStore.enqueue(queuedMutation("queued"))
    // A second queued change to the same LOI must not count it twice.
    localLoiStore.enqueue(
      queuedMutation("queued", type = Mutation.Type.UPDATE, status = SyncStatus.IN_PROGRESS)
    )

    assertThat(localLoiStore.countPendingCreatedLois(TEST_SURVEY.id)).isEqualTo(1)
  }

  @Test
  fun `countPendingCreatedLois skips queued deletes and synced changes`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdate(testLoi("going away"))
    localLoiStore.insertOrUpdate(testLoi("settled"))
    localLoiStore.enqueue(queuedMutation("going away", type = Mutation.Type.DELETE))
    localLoiStore.enqueue(queuedMutation("settled", status = SyncStatus.COMPLETED))

    assertThat(localLoiStore.countPendingCreatedLois(TEST_SURVEY.id)).isEqualTo(0)
  }

  @Test
  fun `countPendingCreatedLois skips an loi that only has a queued update`() =
    runWithTestDispatcher {
      localUserStore.insertOrUpdateUser(TEST_USER)
      localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
      localLoiStore.insertOrUpdate(testLoi("edited"))
      // The server already has this LOI, only the edit is waiting to upload.
      localLoiStore.enqueue(queuedMutation("edited", type = Mutation.Type.UPDATE))

      assertThat(localLoiStore.countPendingCreatedLois(TEST_SURVEY.id)).isEqualTo(0)
    }

  @Test
  fun `countPendingCreatedLois only counts the survey it was asked about`() =
    runWithTestDispatcher {
      localUserStore.insertOrUpdateUser(TEST_USER)
      localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
      localSurveyStore.insertOrUpdateSurvey(OTHER_SURVEY)
      localLoiStore.insertOrUpdate(testLoi("other", surveyId = OTHER_SURVEY.id))
      localLoiStore.enqueue(queuedMutation("other", surveyId = OTHER_SURVEY.id))

      assertThat(localLoiStore.countPendingCreatedLois(TEST_SURVEY.id)).isEqualTo(0)
      assertThat(localLoiStore.countPendingCreatedLois(OTHER_SURVEY.id)).isEqualTo(1)
    }

  @Test
  fun `insertOrUpdateAll inserts new LOIs and updates existing ones`() = runWithTestDispatcher {
    localUserStore.insertOrUpdateUser(TEST_USER)
    localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
    localLoiStore.insertOrUpdateAll(listOf(testLoi("a"), testLoi("b")))

    localLoiStore.insertOrUpdateAll(listOf(testLoi("b", customId = "updated"), testLoi("c")))

    val lois = localLoiStore.getValidLois(TEST_SURVEY).first()
    assertThat(lois.map { it.id }).containsExactly("a", "b", "c")
    assertThat(lois.first { it.id == "b" }.customId).isEqualTo("updated")
  }

  @Test
  fun `insertOrUpdateAll keeps submissions and pending mutations of existing LOIs`() =
    runWithTestDispatcher {
      localUserStore.insertOrUpdateUser(TEST_USER)
      localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)
      localLoiStore.applyAndEnqueue(TEST_LOI_MUTATION)
      localSubmissionStore.applyAndEnqueue(TEST_SUBMISSION_MUTATION)
      val loi = localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)!!

      // Simulate a re-sync returning an updated version of the same LOI.
      localLoiStore.insertOrUpdateAll(listOf(loi.copy(customId = "updated")))

      assertThat(localLoiStore.getLocationOfInterest(TEST_SURVEY, FakeData.LOI_ID)?.customId)
        .isEqualTo("updated")
      assertThat(localSubmissionStore.getSubmission(loi, "submission id").id)
        .isEqualTo("submission id")
      assertThat(
          localLoiStore.findByLocationOfInterestId(
            FakeData.LOI_ID,
            MutationEntitySyncStatus.PENDING,
          )
        )
        .hasSize(1)
      assertThat(
          localSubmissionStore.findByLocationOfInterestId(
            FakeData.LOI_ID,
            MutationEntitySyncStatus.PENDING,
          )
        )
        .hasSize(1)
    }

  @Test
  fun `insertOrUpdateAll throws exception when any LOI has empty coordinates`() =
    runWithTestDispatcher {
      localUserStore.insertOrUpdateUser(TEST_USER)
      localSurveyStore.insertOrUpdateSurvey(TEST_SURVEY)

      val invalidLoi = testLoi("invalid").copy(geometry = Polygon(LinearRing(emptyList())))

      assertFailsWith<IllegalArgumentException> {
        localLoiStore.insertOrUpdateAll(listOf(testLoi("valid"), invalidLoi))
      }
    }

  private suspend fun ReceiveTurbine<Set<LocationOfInterest>>.awaitLoisUntil(
    predicate: (Set<LocationOfInterest>) -> Boolean
  ): Set<LocationOfInterest> {
    while (true) awaitItem().let { if (predicate(it)) return it }
  }

  private fun recordingDao(onRead: (List<String>) -> Unit) =
    object : LocationOfInterestDao by locationOfInterestDao {
      override suspend fun getByIds(ids: List<String>): List<LocationOfInterestEntity> {
        onRead(ids)
        return locationOfInterestDao.getByIds(ids)
      }
    }

  private suspend fun withDao(dao: LocationOfInterestDao, block: suspend () -> Unit) {
    val store = localLoiStore as RoomLocationOfInterestStore
    val real = store.locationOfInterestDao
    store.locationOfInterestDao = dao
    try {
      block()
    } finally {
      store.locationOfInterestDao = real
    }
  }

  /** A mutation queued against an existing LOI, without touching the LOI itself. */
  private fun queuedMutation(
    loiId: String,
    surveyId: String = TEST_SURVEY.id,
    type: Mutation.Type = Mutation.Type.CREATE,
    status: SyncStatus = SyncStatus.PENDING,
  ) =
    FakeDataGenerator.newLoiMutation(
        mutationType = type,
        syncStatus = status,
        surveyId = surveyId,
        locationOfInterestId = loiId,
        geometry = TEST_POINT,
      )
      .copy(id = null)

  private fun testLoi(
    id: String,
    surveyId: String = TEST_SURVEY.id,
    customId: String = "",
  ): LocationOfInterest =
    FakeData.LOCATION_OF_INTEREST.copy(
      id = id,
      surveyId = surveyId,
      customId = customId,
      job = TEST_JOB,
      geometry = TEST_POINT,
    )

  companion object {
    private val TEST_USER = User(FakeData.USER_ID, "user@gmail.com", "user 1")
    private val TEST_TASK = Task("task id", 1, Task.Type.TEXT, "task label", false)
    private val TEST_STYLE = Style("#112233")
    private val TEST_JOB =
      Job(FakeData.JOB_ID, TEST_STYLE, "heading title", mapOf(Pair(TEST_TASK.id, TEST_TASK)))
    private val TEST_SURVEY =
      Survey(
        FakeData.SURVEY_ID,
        "survey 1",
        "foo description",
        mapOf(Pair(TEST_JOB.id, TEST_JOB)),
        generalAccess = FAKE_GENERAL_ACCESS,
      )
    private val OTHER_SURVEY =
      Survey(
        "other-survey-id",
        "survey 2",
        "bar description",
        mapOf(Pair(TEST_JOB.id, TEST_JOB)),
        generalAccess = FAKE_GENERAL_ACCESS,
      )
    private val TEST_POINT = Point(Coordinates(110.0, -23.1))
    private val TEST_POINT_2 = Point(Coordinates(51.0, 44.0))
    private val TEST_POLYGON_1 =
      listOf(
        Coordinates(49.874502, 8.655993),
        Coordinates(49.874099, 8.651173),
        Coordinates(49.872919, 8.651628),
        Coordinates(49.873164, 8.653515),
        Coordinates(49.874343, 8.653038),
        Coordinates(49.874502, 8.655993),
      )
    private val TEST_POLYGON_2 =
      listOf(
        Coordinates(49.865374, 8.646920),
        Coordinates(49.864241, 8.647286),
        Coordinates(49.864664, 8.650387),
        Coordinates(49.863102, 8.650445),
        Coordinates(49.863051, 8.647306),
        Coordinates(49.865374, 8.646920),
      )
    private val TEST_LOI_MUTATION = FakeDataGenerator.newLoiMutation(geometry = TEST_POINT)
    private val TEST_POLYGON_LOI_MUTATION =
      FakeDataGenerator.newLoiMutation(geometry = LineString(TEST_POLYGON_1))
    private val TEST_SUBMISSION_MUTATION =
      SubmissionMutation(
        job = TEST_JOB,
        submissionId = "submission id",
        deltas =
          listOf(ValueDelta("task id", Task.Type.TEXT, TextTaskData.fromString("updated value"))),
        id = 1L,
        type = Mutation.Type.CREATE,
        syncStatus = SyncStatus.PENDING,
        surveyId = FakeData.SURVEY_ID,
        locationOfInterestId = FakeData.LOI_ID,
        userId = FakeData.USER_ID,
        collectionId = "",
      )
  }
}
