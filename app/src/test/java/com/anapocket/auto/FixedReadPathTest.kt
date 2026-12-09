package com.anapocket.auto
import org.junit.Assert.*
import org.junit.Test
class FixedReadPathTest {
 @Test fun inspectingAbsentAndDamagedRowsNeverImports(){
  var writes=0
  assertNull(FixedReadPath.choose(true,{null as String?},{writes++;"legacy"}))
  assertTrue(runCatching{FixedReadPath.choose(true,{error("damaged")},{writes++;"legacy"})}.isFailure)
  assertEquals(0,writes)
 }
 @Test fun existingBusinessPathUnchanged(){
  assertEquals(17,FixedReadPath.choose(false,{error("wrong mode")},{17}))
 }
}
