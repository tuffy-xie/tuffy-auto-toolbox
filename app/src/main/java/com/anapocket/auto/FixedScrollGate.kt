package com.anapocket.auto

/** A semantic refusal from a real list may fall back; a lost source/scope must never cause a fallback gesture. */
internal object FixedScrollGate{
 fun perform(live:()->Boolean,currentNode:()->Boolean,input:()->Boolean):Boolean{
  check(live()&&currentNode()&&live()){"scoped_scroll_source_lost_no_fallback"}
  return input()
 }
}
