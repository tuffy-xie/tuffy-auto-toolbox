package com.anapocket.auto
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
class FixedPlainAuditIsolationTest{
 @Test fun optionalAllFilterMissingDoesNotHideOriginalProgressTab()=runBlocking{
  val events=mutableListOf<String>()
  FixedPlainAuditIsolation.optional({error("participating_filter_not_verified")},{true},{events.add(it)})
  events.add("original_progress");assertEquals(listOf("optional_review_unavailable_original_audit_continues","original_progress"),events)
 }
 @Test fun unsafeSurfaceAndCancellationDoNotRunOldNavigation()=runBlocking{
  assertTrue(runCatching{FixedPlainAuditIsolation.optional({error("lost")},{false},{})}.isFailure)
  assertTrue(runCatching{FixedPlainAuditIsolation.optional({throw CancellationException()},{true},{})}.exceptionOrNull() is CancellationException)
 }
}
